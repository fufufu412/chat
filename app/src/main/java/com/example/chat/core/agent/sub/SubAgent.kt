package com.example.chat.core.agent.sub

import android.util.Log
import com.example.chat.core.agent.model.AgentAction
import com.example.chat.core.agent.model.AgentCallback
import com.example.chat.core.agent.model.ReActStep
import com.example.chat.core.agent.model.ReviewDecision
import com.example.chat.core.agent.model.SubAgentResult
import com.example.chat.core.agent.model.SubAgentTask
import com.example.chat.core.agent.react.ContextCompressor
import com.example.chat.core.agent.tool.ToolExecutor
import com.example.chat.core.agent.tool.ToolRegistry
import com.example.chat.core.response.ResponseGenerator
import com.example.chat.core.response.ResponseToolCall
import com.google.gson.Gson
import kotlinx.coroutines.Dispatchers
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
    private val toolExecutionCallback: ResponseGenerator.ToolExecutionCallback? = null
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

        for (stepIndex in 1..task.maxSteps) {
            val stepStart = System.currentTimeMillis()

            // 0. 上下文压缩
            val compressedScratchpad = contextCompressor.compress(scratchpad)

            // 1. Plan（使用压缩后的 scratchpad）
            val planResult = planner.plan(task, tools, compressedScratchpad, stepIndex, statusContext)
            totalTokens += planResult.tokensUsed
            callback?.onSubAgentProgress(parentStepIndex, stepIndex, planResult.thought)

            val action = planResult.action

            // 2. Finish 或无法解析
            if (action == null || action is AgentAction.Finish) {
                val answer = (action as? AgentAction.Finish)?.answer ?: planResult.thought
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
                callback?.onSubAgentToolCall(parentStepIndex, action.tool, gson.toJson(action.args))
                toolExecutionCallback?.onToolStart(action.tool, gson.toJson(action.args))

                val timeoutMs = toolExecutor.getTimeoutMs(action.tool)
                val observation = withTimeoutOrNull(timeoutMs) {
                    val result = toolExecutor.execute(action.tool, action.args, task.sessionId)
                    val isSuccess = !result.text.startsWith("错误:")
                    allToolCalls.add(ResponseToolCall(
                        id = UUID.randomUUID().toString(),
                        name = action.tool,
                        arguments = gson.toJson(action.args),
                        result = result.text,
                        isSuccess = isSuccess
                    ))
                    toolExecutionCallback?.onToolResult(action.tool, result.text, !isSuccess)
                    result.text
                } ?: run {
                    toolExecutionCallback?.onToolResult(action.tool, "错误: 工具执行超时", true)
                    "错误: 工具执行超时"
                }

                // 4. Review
                val decision = reviewToolCall(action, observation, retriedTools)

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
                        val retryObservation = withTimeoutOrNull(timeoutMs) {
                            val result = toolExecutor.execute(action.tool, action.args, task.sessionId)
                            val isSuccess = !result.text.startsWith("错误:")
                            allToolCalls.add(ResponseToolCall(
                                id = UUID.randomUUID().toString(),
                                name = action.tool,
                                arguments = gson.toJson(action.args),
                                result = result.text,
                                isSuccess = isSuccess
                            ))
                            toolExecutionCallback?.onToolResult(action.tool, result.text, !isSuccess)
                            result.text
                        } ?: run {
                            toolExecutionCallback?.onToolResult(action.tool, "错误: 工具执行超时", true)
                            "错误: 工具执行超时"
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
        retriedTools: MutableSet<String>
    ): ReviewDecision {
        val toolKey = "sub:${action.tool}"

        if (observation.startsWith("错误:") || observation.startsWith("错误：")) {
            return if (toolKey !in retriedTools) {
                retriedTools.add(toolKey)
                ReviewDecision.Retry("工具执行出错，重试一次: $observation")
            } else {
                ReviewDecision.Replan("工具执行失败: $observation")
            }
        }
        if (observation.isBlank() || observation.length < 5) {
            return ReviewDecision.Replan("工具返回空结果，请换用其他方式")
        }
        if (observation.contains("需要授权")) {
            return ReviewDecision.Replan("工具需要用户授权，请换用其他方式或直接回答")
        }
        if (observation.contains("超时")) {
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
