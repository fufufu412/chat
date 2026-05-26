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
    }

    suspend fun run(
        parentStepIndex: Int = 0,
        callback: AgentCallback? = null
    ): SubAgentResult = withContext(Dispatchers.IO) {
        // 从全量工具池取工具，由 SubAgentPromptBuilder 根据 skill 的 toolNames 过滤
        val tools = toolRegistry.getAllToolDefinitions()
        // 状态上下文由 SubAgentPromptBuilder 根据 skill 是否需要设备操控工具来决定注入
        val statusContext = toolRegistry.getLocalStatusContext()

        val steps = mutableListOf<ReActStep>()
        val allToolCalls = mutableListOf<ResponseToolCall>()
        var totalTokens = 0
        val scratchpad = mutableListOf<ReActStep>()

        // 跟踪已重试的工具
        val retriedTools = mutableSetOf<String>()

        // UI 状态签名：用于检测交替操作但界面无变化的死循环
        val stateSignatures = mutableListOf<FailureDetector.StateSignature>()

        for (stepIndex in 1..task.maxSteps) {
            // 取消检查：用户点击停止时快速退出
            ensureActive()

            val stepStart = System.currentTimeMillis()

            // 0. 上下文压缩
            val compressedContext = contextCompressor.compress(scratchpad)

            // 1. Plan（使用压缩后的上下文）
            val planResult = planner.plan(task, tools, compressedContext, stepIndex, statusContext)
            totalTokens += planResult.tokensUsed
            callback?.onSubAgentProgress(parentStepIndex, stepIndex, planResult.thought)

            val action = planResult.action

            // 2. Finish
            if (action is AgentAction.Finish) {
                val answer = action.answer
                val step = ReActStep(stepIndex, planResult.thought, action, null,
                    System.currentTimeMillis() - stepStart)
                steps.add(step)

                return@withContext SubAgentResult(
                    summary = answer,
                    toolCalls = allToolCalls,
                    steps = steps,
                    tokensUsed = totalTokens,
                    success = true,
                    agentIndex = agentIndex
                )
            }

            // 3. Execute tool_call
            if (action is AgentAction.ToolCall) {
                // 拦截参数解析错误：避免用错误参数真正调用工具
                val argsError = action.args[ArgsJsonParser.ARGS_PARSE_ERROR_KEY] as? String
                if (argsError != null) {
                    Log.w(TAG, "参数解析错误，跳过工具调用: ${action.tool}, $argsError")
                    // 给 LLM 简洁的正确示例，不回显原始错误内容（避免自我否定循环）
                    val errorObs = "参数格式不正确，请直接用以下格式重试：\n" +
                        "## Action\n" +
                        "type: tool_call\n" +
                        "tool: ${action.tool}\n" +
                        "args: {\"参数名\": 值}"
                    toolExecutionCallback?.onToolStart(action.tool, "{}")
                    toolExecutionCallback?.onToolResult(action.tool, errorObs, true)
                    val step = ReActStep(stepIndex, planResult.thought, action, errorObs,
                        System.currentTimeMillis() - stepStart)
                    steps.add(step)
                    scratchpad.add(step)
                    continue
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

                // 4. Review
                val decision = reviewToolCall(action, observation, isError, retriedTools)

                when (decision) {
                    is ReviewDecision.Continue -> {
                        Log.d(TAG, "SubAgent Observation: ${observation.take(200)}")
                        val step = ReActStep(stepIndex, planResult.thought, action, observation,
                            System.currentTimeMillis() - stepStart)
                        steps.add(step)
                        scratchpad.add(step)
                    }
                    is ReviewDecision.Retry -> {
                        Log.d(TAG, "SubAgent Retry: ${decision.reason}")
                        toolExecutionCallback?.onToolStart(action.tool, gson.toJson(action.args))
                        val retryResult = withTimeoutOrNull(timeoutMs) {
                            toolExecutor.execute(action.tool, action.args, task.sessionId)
                        }
                        val retryObservation: String
                        if (retryResult != null) {
                            retryObservation = retryResult.text
                            allToolCalls.add(ResponseToolCall(
                                id = UUID.randomUUID().toString(),
                                name = action.tool,
                                arguments = gson.toJson(action.args),
                                result = retryObservation,
                                isSuccess = !retryResult.isError
                            ))
                            toolExecutionCallback?.onToolResult(action.tool, retryObservation, retryResult.isError)
                        } else {
                            retryObservation = "错误: 工具执行超时"
                            toolExecutionCallback?.onToolResult(action.tool, retryObservation, true)
                        }
                        val step = ReActStep(stepIndex, planResult.thought, action, retryObservation,
                            System.currentTimeMillis() - stepStart)
                        steps.add(step)
                        scratchpad.add(step)
                    }
                    is ReviewDecision.Replan -> {
                        Log.d(TAG, "SubAgent Replan: ${decision.feedback}")
                        val step = ReActStep(stepIndex, planResult.thought, action,
                            "${observation}\n[审查反馈] ${decision.feedback}",
                            System.currentTimeMillis() - stepStart)
                        steps.add(step)
                        scratchpad.add(step)
                    }
                }

                // 收集状态签名（用于 UI 状态循环检测）
                val finalObs = steps.last().observation
                stateSignatures.add(FailureDetector.extractSignature(finalObs))
            }

            // 5. 失败检测：检测循环/Token溢出，触发人工协助
            val detection = FailureDetector.detect(steps, totalTokens, stateSignatures, tokenOverflowAskEnabled)
            if (detection.detected && detection.reason != null) {
                Log.w(TAG, "失败检测触发: ${detection.reason}, ${detection.message}")
                val userInput = HumanAssistManager.askUser(
                    sessionId = task.sessionId,
                    reason = detection.reason,
                    question = detection.message
                )
                if (userInput != null) {
                    val assistStep = ReActStep(
                        stepIndex, "用户协助介入", null,
                        "[用户协助] $userInput",
                        0
                    )
                    scratchpad.add(assistStep)
                    steps.add(assistStep)
                }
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

    private fun reviewToolCall(
        action: AgentAction.ToolCall,
        observation: String,
        isError: Boolean,
        retriedTools: MutableSet<String>
    ): ReviewDecision {
        val toolKey = "sub:${action.tool}"

        // 优先使用结构化 isError 字段，再用文本匹配兜底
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
        // 空结果检查：仅 isBlank 判定，不使用长度阈值（避免误判合法短回复如"成功"）
        if (observation.isBlank()) {
            return ReviewDecision.Replan("工具返回空结果，请换用其他方式")
        }
        // 中英文双语匹配：授权 / 超时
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
