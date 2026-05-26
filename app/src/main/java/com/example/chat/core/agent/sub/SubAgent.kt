package com.example.chat.core.agent.sub

import android.util.Log
import com.example.chat.core.agent.model.action.AgentAction
import com.example.chat.core.agent.model.AgentCallback
import com.example.chat.core.agent.model.action.ReActStep
import com.example.chat.core.agent.model.action.ReviewDecision
import com.example.chat.core.agent.model.subagent.SubAgentResult
import com.example.chat.core.agent.model.subagent.SubAgentTask
import com.example.chat.core.agent.humanassist.FailureDetector
import com.example.chat.core.agent.humanassist.HumanAssistManager
import com.example.chat.core.agent.infra.ContextCompressor
import com.example.chat.core.agent.parser.ArgsJsonParser
import com.example.chat.core.agent.tool.ToolExecutor
import com.example.chat.core.agent.tool.ToolRegistry
import com.example.chat.core.response.ResponseGenerator
import com.example.chat.core.response.ResponseToolCall
import com.google.gson.Gson
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.util.UUID

class SubAgent(
    private val task: SubAgentTask,
    private val planner: SubAgentPlanner,
    private val planGenerator: SubAgentPlanGenerator,
    private val toolExecutor: ToolExecutor,
    private val toolRegistry: ToolRegistry,
    private val contextCompressor: ContextCompressor,
    private val gson: Gson,
    private val agentIndex: Int? = null,
    private val toolExecutionCallback: ResponseGenerator.ToolExecutionCallback? = null,
    private val tokenOverflowAskEnabled: Boolean = true
) {
    companion object {
        private const val TAG = "SubAgent"
        /** 连续失败触发 Replan 的阈值 */
        private const val REPLAN_FAILURE_THRESHOLD = 2
    }

    suspend fun run(
        parentStepIndex: Int = 0,
        callback: AgentCallback? = null
    ): SubAgentResult = withContext(Dispatchers.IO) {
        val tools = toolRegistry.getAllToolDefinitions()
        val statusContext = toolRegistry.getLocalStatusContext()

        val steps = mutableListOf<ReActStep>()
        val allToolCalls = mutableListOf<ResponseToolCall>()
        var totalTokens = 0
        val scratchpad = mutableListOf<ReActStep>()
        val retriedTools = mutableSetOf<String>()
        val stateSignatures = mutableListOf<FailureDetector.StateSignature>()

        // 决定执行模式：Plan-Execute 或纯 ReAct
        val usePlanMode = task.maxSteps >= SubAgentPlanGenerator.PLAN_MODE_THRESHOLD
        val memory = WorkingMemory()

        if (usePlanMode) {
            // Phase 1: 生成计划（消耗 1 步配额）
            val plan = planGenerator.generatePlan(task, tools)
            if (plan.isNotEmpty()) {
                memory.plan.addAll(plan)
                memory.stateSummary = "计划已生成，共 ${plan.size} 步"
                totalTokens += 200 // 估算 plan 生成的 token 消耗
                Log.d(TAG, "Plan-Execute 模式启动，计划 ${plan.size} 步")
            } else {
                Log.d(TAG, "计划生成失败，回退到纯 ReAct 模式")
            }
        }

        // Phase 2: 执行循环
        for (stepIndex in 1..task.maxSteps) {
            ensureActive()
            val stepStart = System.currentTimeMillis()

            // 上下文压缩
            val compressedContext = contextCompressor.compress(scratchpad)

            // 确定当前 PlanStep（Plan-Execute 模式）
            val currentPlanStep = if (memory.plan.isNotEmpty()) {
                memory.nextPendingStep()?.also { it.status = PlanStepStatus.IN_PROGRESS }
            } else null

            // 规划：根据模式选择 prompt 构建方式
            val planResult = if (memory.plan.isNotEmpty() && currentPlanStep != null) {
                planner.planWithMemory(
                    task, tools, compressedContext, stepIndex,
                    memory, currentPlanStep, statusContext
                )
            } else {
                planner.plan(task, tools, compressedContext, stepIndex, statusContext)
            }
            totalTokens += planResult.tokensUsed
            callback?.onSubAgentProgress(parentStepIndex, stepIndex, planResult.thought)

            val action = planResult.action

            // Finish 处理
            if (action is AgentAction.Finish) {
                val step = ReActStep(stepIndex, planResult.thought, action, null,
                    System.currentTimeMillis() - stepStart)
                steps.add(step)
                return@withContext SubAgentResult(
                    summary = action.answer,
                    toolCalls = allToolCalls,
                    steps = steps,
                    tokensUsed = totalTokens,
                    success = true,
                    agentIndex = agentIndex
                )
            }

            // ToolCall 执行
            if (action is AgentAction.ToolCall) {
                val observation = executeToolCall(
                    action, task, planResult, stepIndex, stepStart,
                    steps, scratchpad, allToolCalls, retriedTools,
                    stateSignatures, callback, parentStepIndex
                )

                // Phase 3: Reflect — 更新 WorkingMemory
                if (currentPlanStep != null && observation != null) {
                    reflectOnStep(currentPlanStep, action, observation, memory)
                }

                // Replan 检查
                if (memory.plan.isNotEmpty() && memory.consecutiveFailures() >= REPLAN_FAILURE_THRESHOLD) {
                    Log.d(TAG, "连续失败 ${memory.consecutiveFailures()} 次，触发 Replan")
                    val newPlan = planGenerator.replan(task, tools, memory)
                    if (newPlan.isNotEmpty()) {
                        memory.plan.removeAll { it.status == PlanStepStatus.PENDING }
                        memory.plan.addAll(newPlan)
                        memory.stateSummary = "已重新规划，新增 ${newPlan.size} 步"
                        totalTokens += 200
                    }
                }
            }

            // 失败检测
            val detection = FailureDetector.detect(steps, totalTokens, stateSignatures, tokenOverflowAskEnabled)
            if (detection.detected && detection.reason != null) {
                Log.w(TAG, "失败检测触发: ${detection.reason}, ${detection.message}")
                val userInput = HumanAssistManager.askUser(
                    sessionId = task.sessionId,
                    reason = detection.reason,
                    question = detection.message
                )
                if (userInput != null) {
                    val assistStep = ReActStep(stepIndex, "用户协助介入", null, "[用户协助] $userInput", 0)
                    scratchpad.add(assistStep)
                    steps.add(assistStep)
                }
            }

            // Plan-Execute 模式：所有步骤完成则提前结束
            if (memory.allStepsCompleted()) {
                Log.d(TAG, "所有计划步骤已完成")
                val summary = buildPlanSummary(memory)
                return@withContext SubAgentResult(
                    summary = summary,
                    toolCalls = allToolCalls,
                    steps = steps,
                    tokensUsed = totalTokens,
                    success = true,
                    agentIndex = agentIndex
                )
            }
        }

        Log.w(TAG, "SubAgent 超过最大步数 ${task.maxSteps}")
        val lastThought = steps.lastOrNull()?.thought ?: "子任务执行未完成"
        SubAgentResult(
            summary = buildPartialSummary(steps, lastThought),
            toolCalls = allToolCalls,
            steps = steps,
            tokensUsed = totalTokens,
            success = false,
            agentIndex = agentIndex
        )
    }

    /**
     * 执行单个 ToolCall 并返回 observation（用于 Reflect）
     */
    private suspend fun executeToolCall(
        action: AgentAction.ToolCall,
        task: SubAgentTask,
        planResult: com.example.chat.core.agent.model.action.PlanResult,
        stepIndex: Int,
        stepStart: Long,
        steps: MutableList<ReActStep>,
        scratchpad: MutableList<ReActStep>,
        allToolCalls: MutableList<ResponseToolCall>,
        retriedTools: MutableSet<String>,
        stateSignatures: MutableList<FailureDetector.StateSignature>,
        callback: AgentCallback?,
        parentStepIndex: Int
    ): String? {
        // 拦截参数解析错误
        val argsError = action.args[ArgsJsonParser.ARGS_PARSE_ERROR_KEY] as? String
        if (argsError != null) {
            Log.w(TAG, "参数解析错误，跳过工具调用: ${action.tool}")
            val errorObs = "参数格式不正确，请直接用以下格式重试：\n" +
                "## Action\ntype: tool_call\ntool: ${action.tool}\nargs: {\"参数名\": 值}"
            toolExecutionCallback?.onToolStart(action.tool, "{}")
            toolExecutionCallback?.onToolResult(action.tool, errorObs, true)
            val step = ReActStep(stepIndex, planResult.thought, action, errorObs,
                System.currentTimeMillis() - stepStart)
            steps.add(step)
            scratchpad.add(step)
            return errorObs
        }

        callback?.onSubAgentToolCall(parentStepIndex, action.tool, gson.toJson(action.args))
        toolExecutionCallback?.onToolStart(action.tool, gson.toJson(action.args))

        val timeoutMs = toolExecutor.getTimeoutMs(action.tool)
        val toolResult = withTimeoutOrNull(timeoutMs) {
            toolExecutor.execute(action.tool, action.args, task.sessionId)
        }
        val observation: String
        val isError: Boolean
        if (toolResult != null) {
            observation = toolResult.text
            isError = toolResult.isError
            allToolCalls.add(ResponseToolCall(
                id = UUID.randomUUID().toString(),
                name = action.tool,
                arguments = gson.toJson(action.args),
                result = observation,
                isSuccess = !isError
            ))
            toolExecutionCallback?.onToolResult(action.tool, observation, isError)
        } else {
            observation = "错误: 工具执行超时"
            isError = true
            toolExecutionCallback?.onToolResult(action.tool, observation, true)
        }

        // Review
        val decision = reviewToolCall(action, observation, isError, retriedTools)
        when (decision) {
            is ReviewDecision.Continue -> {
                val step = ReActStep(stepIndex, planResult.thought, action, observation,
                    System.currentTimeMillis() - stepStart)
                steps.add(step)
                scratchpad.add(step)
            }
            is ReviewDecision.Retry -> {
                toolExecutionCallback?.onToolStart(action.tool, gson.toJson(action.args))
                val retryResult = withTimeoutOrNull(timeoutMs) {
                    toolExecutor.execute(action.tool, action.args, task.sessionId)
                }
                val retryObs = retryResult?.text ?: "错误: 工具执行超时"
                if (retryResult != null) {
                    allToolCalls.add(ResponseToolCall(
                        id = UUID.randomUUID().toString(),
                        name = action.tool,
                        arguments = gson.toJson(action.args),
                        result = retryObs,
                        isSuccess = !retryResult.isError
                    ))
                    toolExecutionCallback?.onToolResult(action.tool, retryObs, retryResult.isError)
                } else {
                    toolExecutionCallback?.onToolResult(action.tool, retryObs, true)
                }
                val step = ReActStep(stepIndex, planResult.thought, action, retryObs,
                    System.currentTimeMillis() - stepStart)
                steps.add(step)
                scratchpad.add(step)
            }
            is ReviewDecision.Replan -> {
                val step = ReActStep(stepIndex, planResult.thought, action,
                    "${observation}\n[审查反馈] ${decision.feedback}",
                    System.currentTimeMillis() - stepStart)
                steps.add(step)
                scratchpad.add(step)
            }
        }

        // 收集状态签名
        stateSignatures.add(FailureDetector.extractSignature(steps.last().observation))
        return steps.last().observation
    }

    /**
     * Reflect 阶段：根据工具执行结果更新 WorkingMemory
     */
    private fun reflectOnStep(
        planStep: PlanStep,
        action: AgentAction.ToolCall,
        observation: String,
        memory: WorkingMemory
    ) {
        val isError = observation.startsWith("错误:") || observation.startsWith("错误：")
                || observation.contains("[审查反馈]")

        if (isError) {
            planStep.status = PlanStepStatus.FAILED
            planStep.result = "失败: ${observation.take(100)}"
            memory.failedAttempts.add(FailedAttempt(
                stepId = planStep.id,
                tool = action.tool,
                reason = observation.take(200)
            ))
        } else {
            planStep.status = PlanStepStatus.COMPLETED
            planStep.result = observation.take(150)
            // 将关键结果存入 findings
            memory.addFinding(planStep.id, observation.take(200))
        }

        // 更新状态摘要
        val completed = memory.plan.count { it.status == PlanStepStatus.COMPLETED }
        val total = memory.plan.size
        memory.stateSummary = "进度 $completed/$total，当前完成: ${planStep.description}"
    }

    private fun reviewToolCall(
        action: AgentAction.ToolCall,
        observation: String,
        isError: Boolean,
        retriedTools: MutableSet<String>
    ): ReviewDecision {
        val toolKey = "sub:${action.tool}"

        val hasError = isError ||
            observation.startsWith("错误:") || observation.startsWith("错误：")

        if (hasError) {
            return if (toolKey !in retriedTools) {
                retriedTools.add(toolKey)
                ReviewDecision.Retry("工具执行出错，重试一次: $observation")
            } else {
                ReviewDecision.Replan("工具执行失败: $observation")
            }
        }
        if (observation.isBlank()) {
            return ReviewDecision.Replan("工具返回空结果，请换用其他方式")
        }
        val obsLower = observation.lowercase()
        if (observation.contains("需要授权") || obsLower.contains("unauthorized") ||
            obsLower.contains("forbidden") || obsLower.contains("403")) {
            return ReviewDecision.Replan("工具需要用户授权，请换用其他方式或直接回答")
        }
        if (observation.contains("超时") || obsLower.contains("timeout") ||
            obsLower.contains("timed out")) {
            return ReviewDecision.Replan("工具执行超时，请简化请求或换用其他方式")
        }
        return ReviewDecision.Continue
    }

    private fun buildPlanSummary(memory: WorkingMemory): String {
        val sb = StringBuilder()
        for (step in memory.plan.filter { it.status == PlanStepStatus.COMPLETED }) {
            sb.appendLine("- ${step.description}: ${step.result?.take(100) ?: "完成"}")
        }
        return sb.toString().ifBlank { "任务已完成" }
    }

    private fun buildPartialSummary(steps: List<ReActStep>, lastThought: String): String {
        val sb = StringBuilder()
        sb.appendLine("任务未完全完成。已执行 ${steps.size} 步:")
        for (step in steps.takeLast(3)) {
            sb.appendLine("- Step ${step.index}: ${step.thought.take(100)}")
            if (step.observation != null) {
                sb.appendLine("  结果: ${step.observation.take(200)}")
            }
        }
        sb.appendLine("最后状态: $lastThought")
        return sb.toString()
    }
}