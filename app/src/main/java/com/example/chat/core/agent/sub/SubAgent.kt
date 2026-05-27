package com.example.chat.core.agent.sub

import android.util.Log
import com.example.chat.core.agent.model.AgentCallback
import com.example.chat.core.agent.model.subagent.SubAgentResult
import com.example.chat.core.agent.model.subagent.SubAgentTask
import com.example.chat.core.agent.model.action.AgentAction
import com.example.chat.core.agent.model.action.ReActStep
import com.example.chat.core.agent.sub.model.DAGIterationRecord
import com.example.chat.core.agent.sub.model.SubAgentAction
import com.example.chat.core.agent.sub.model.ToolCallNode
import com.example.chat.core.agent.sub.model.ToolNodeOutput
import com.example.chat.core.agent.sub.protocol.ExecuteToolsTool
import com.example.chat.core.agent.sub.protocol.SubAgentFinishTool
import com.example.chat.core.agent.sub.protocol.SubAgentTool
import com.example.chat.core.agent.infra.AgentLLMCaller
import com.example.chat.core.agent.tool.ToolExecutor
import com.example.chat.core.agent.tool.ToolRegistry
import com.example.chat.core.protocol.APIMessage
import com.example.chat.core.protocol.ToolCall
import com.example.chat.core.protocol.ToolCallFunction
import com.example.chat.core.protocol.ToolDefinition
import com.example.chat.core.response.ResponseGenerator
import com.example.chat.core.response.ResponseToolCall
import com.google.gson.Gson
import com.google.gson.reflect.TypeToken
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.util.UUID

/**
 * SubAgent：tool_call 多轮对话模式
 *
 * 执行流程：
 * 1. 构建初始消息 [system, user]
 * 2. LLM 返回 tool_calls → 追加 assistant 消息
 * 3. 执行工具 → 追加 tool response 消息
 * 4. 循环：LLM 看到完整对话历史，决定下一步或 finish
 */
class SubAgent(
    private val task: SubAgentTask,
    private val promptBuilder: SubAgentPromptBuilder,
    private val llmCaller: AgentLLMCaller,
    private val toolExecutor: ToolExecutor,
    private val toolRegistry: ToolRegistry,
    private val toolDAGExecutor: ToolDAGExecutor,
    private val reviewer: SubAgentReviewer,
    private val gson: Gson,
    private val agentIndex: Int? = null,
    private val toolExecutionCallback: ResponseGenerator.ToolExecutionCallback? = null
) {
    companion object {
        private const val TAG = "SubAgent"
        /** 保留最近 N 条消息不压缩（约 3 轮完整交互） */
        private const val KEEP_RECENT_MESSAGES = 8
        /** 早期 tool response 截断长度 */
        private const val TRUNCATED_TOOL_RESPONSE_LENGTH = 300
    }

    /** 元工具注册表 */
    private val metaTools: Map<String, SubAgentTool> = buildMetaTools()

    suspend fun run(
        parentStepIndex: Int = 0,
        callback: AgentCallback? = null
    ): SubAgentResult = withContext(Dispatchers.IO) {
        val tools = toolRegistry.getAllToolDefinitions()
        val statusContext = toolRegistry.getLocalStatusContext()

        // 构建完整工具定义列表：skill 过滤后的真实工具 + 元工具
        val toolDefs = buildToolDefinitions(tools)
        // 真实工具名集合（用于 decode 时区分元工具和真实工具）
        val realToolNames = tools.map { it.function.name }.toSet()

        val maxIterations = task.maxSteps
        val history = mutableListOf<DAGIterationRecord>()
        val reActSteps = mutableListOf<ReActStep>()
        val allToolCalls = mutableListOf<ResponseToolCall>()
        var totalTokens = 0

        // 构建初始多轮消息
        val systemPrompt = promptBuilder.buildSystemPrompt(task, tools, statusContext)
        val messages = mutableListOf<Any>(
            APIMessage(role = "system", content = systemPrompt),
            APIMessage(role = "user", content = "请开始执行任务。根据任务目标，调用合适的工具。")
        )

        for (iteration in 1..maxIterations) {
            ensureActive()

            // 1. LLM 调用（传入完整多轮消息，按 skill 分级的 maxTokens）
            val callerTag = "subagent:${task.skillId ?: "general"}"
            val llmResult = llmCaller.callWithMessages(messages, toolDefs, task.maxTokens, callerTag)
            if (llmResult == null) {
                Log.e(TAG, "LLM 调用失败，迭代 $iteration")
                break
            }
            totalTokens += llmResult.tokensUsed

            // 2. DECODE
            val action = decodeToolCalls(llmResult.toolCalls, llmResult.content, realToolNames)
            callback?.onSubAgentProgress(parentStepIndex, iteration, describeAction(action))

            // 3. EXECUTE + 消息追加
            when (action) {
                is SubAgentAction.Finish -> {
                    Log.d(TAG, "任务完成: ${action.answer.take(100)}")
                    return@withContext SubAgentResult(
                        summary = action.answer,
                        output = aggregateStructuredOutput(history),
                        toolCalls = allToolCalls,
                        steps = reActSteps,
                        tokensUsed = totalTokens,
                        success = true,
                        agentIndex = agentIndex
                    )
                }

                is SubAgentAction.ExecuteSingle -> {
                    Log.d(TAG, "迭代 $iteration: 单工具 ${action.tool}")

                    // 追加 assistant 消息（带 tool_calls）
                    val callId = "call_${UUID.randomUUID().toString().take(8)}"
                    messages.add(APIMessage(
                        role = "assistant",
                        content = llmResult.content,
                        toolCalls = listOf(ToolCall(
                            id = callId,
                            type = "function",
                            function = ToolCallFunction(
                                name = action.tool,
                                arguments = gson.toJson(action.args)
                            )
                        ))
                    ))

                    // 执行工具
                    callback?.onSubAgentToolCall(parentStepIndex, action.tool, gson.toJson(action.args))

                    val toolResult = toolExecutor.execute(action.tool, action.args, task.sessionId)
                    val isError = toolResult?.isError ?: true
                    val resultText = toolResult?.text ?: "错误: 工具执行失败"

                    // 传递 serverId 和 invokeResult，确保 MCP App WebView 能收到后续工具结果
                    toolExecutionCallback?.onToolStart(action.tool, gson.toJson(action.args), toolResult?.serverId)
                    toolExecutionCallback?.onToolResult(action.tool, resultText, isError, toolResult?.serverId, toolResult?.invokeResult)
                    allToolCalls.add(ResponseToolCall(
                        id = callId,
                        name = action.tool,
                        arguments = gson.toJson(action.args),
                        result = resultText,
                        isSuccess = !isError
                    ))

                    // 追加 tool response 消息
                    messages.add(APIMessage(
                        role = "tool",
                        content = resultText,
                        toolCallId = callId
                    ))

                    val nodeOutput = ToolNodeOutput(
                        nodeId = "single",
                        result = resultText,
                        isError = isError,
                        durationMs = 0
                    )
                    history.add(DAGIterationRecord(
                        iteration = iteration,
                        nodes = listOf(ToolCallNode("single", action.tool, action.args)),
                        results = mapOf("single" to nodeOutput)
                    ))

                    // 记录 ReActStep 供续接使用
                    reActSteps.add(ReActStep(
                        index = iteration,
                        thought = llmResult.content ?: "",
                        action = AgentAction.ToolCall(action.tool, action.args),
                        observation = resultText,
                        durationMs = 0
                    ))
                }

                is SubAgentAction.ExecuteDAG -> {
                    Log.d(TAG, "迭代 $iteration: DAG ${action.nodes.size} 节点")

                    // 追加 assistant 消息（带 execute_tools 的 tool_call）
                    val callId = "call_${UUID.randomUUID().toString().take(8)}"
                    val originalToolCalls = llmResult.toolCalls
                    messages.add(APIMessage(
                        role = "assistant",
                        content = llmResult.content,
                        toolCalls = originalToolCalls ?: listOf(ToolCall(
                            id = callId,
                            type = "function",
                            function = ToolCallFunction(
                                name = "execute_tools",
                                arguments = gson.toJson(mapOf("tools" to action.nodes))
                            )
                        ))
                    ))

                    // 执行 DAG
                    val dagResult = toolDAGExecutor.execute(
                        action.nodes, task.sessionId, toolExecutionCallback
                    )

                    // 收集工具调用记录
                    for ((nodeId, output) in dagResult.nodeOutputs) {
                        val node = action.nodes.find { it.id == nodeId }
                        if (node != null) {
                            callback?.onSubAgentToolCall(parentStepIndex, node.tool, gson.toJson(node.args))
                            allToolCalls.add(ResponseToolCall(
                                id = UUID.randomUUID().toString(),
                                name = node.tool,
                                arguments = gson.toJson(node.args),
                                result = output.result,
                                isSuccess = !output.isError
                            ))
                        }
                    }

                    // 追加 tool response 消息（汇总 DAG 结果）
                    val dagSummary = buildDAGResultSummary(action.nodes, dagResult.nodeOutputs)
                    val responseCallId = originalToolCalls?.firstOrNull()?.id ?: callId
                    messages.add(APIMessage(
                        role = "tool",
                        content = dagSummary,
                        toolCallId = responseCallId
                    ))

                    history.add(DAGIterationRecord(
                        iteration = iteration,
                        nodes = action.nodes,
                        results = dagResult.nodeOutputs
                    ))

                    // 记录 ReActStep 供续接使用（DAG 整体作为一步）
                    val dagObservation = dagSummary
                    reActSteps.add(ReActStep(
                        index = iteration,
                        thought = llmResult.content ?: "",
                        action = AgentAction.ToolCall(
                            "execute_tools",
                            mapOf("tools" to action.nodes.map { it.tool })
                        ),
                        observation = dagObservation,
                        durationMs = 0
                    ))

                    // 4. REVIEW
                    when (val verdict = reviewer.review(dagResult, history, iteration)) {
                        is ReviewVerdict.Replan -> {
                            Log.w(TAG, "Reviewer 触发 Replan: ${verdict.reason}")
                            history.last().let { record ->
                                history[history.lastIndex] = record.copy(
                                    reviewFeedback = verdict.reason
                                )
                            }
                            // 注入审阅反馈作为 user 消息
                            messages.add(APIMessage(
                                role = "user",
                                content = "审阅反馈: ${verdict.reason}\n请调整策略重试。"
                            ))
                        }
                        is ReviewVerdict.Continue -> {
                            if (verdict.feedback.isNotEmpty()) {
                                history.last().let { record ->
                                    history[history.lastIndex] = record.copy(
                                        reviewFeedback = verdict.feedback
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }

        Log.w(TAG, "SubAgent 超过最大迭代数 $maxIterations")
        SubAgentResult(
            summary = buildPartialSummary(history),
            toolCalls = allToolCalls,
            steps = reActSteps,
            tokensUsed = totalTokens,
            success = false,
            agentIndex = agentIndex
        )
    }

    /**
     * 构建完整工具定义：skill 过滤后的真实工具 + 元工具（execute_tools, finish）
     */
    private fun buildToolDefinitions(allTools: List<ToolDefinition>): List<ToolDefinition> {
        val filteredTools = promptBuilder.getFilteredTools(task, allTools)
        val metaDefs = metaTools.values.map { it.definition() }
        return filteredTools + metaDefs
    }

    private fun buildMetaTools(): Map<String, SubAgentTool> {
        val tools = listOf(
            ExecuteToolsTool(gson),
            SubAgentFinishTool(gson)
        )
        return tools.associateBy { it.name }
    }

    /**
     * 解码 LLM 返回的 tool_calls 为 SubAgentAction
     */
    private fun decodeToolCalls(
        toolCalls: List<ToolCall>?,
        textContent: String,
        realToolNames: Set<String>
    ): SubAgentAction {
        // 无 tool_calls 时，将文本内容作为 finish
        if (toolCalls.isNullOrEmpty()) {
            return if (textContent.isNotBlank()) {
                SubAgentAction.Finish(textContent)
            } else {
                SubAgentAction.Finish("任务执行完毕")
            }
        }

        val first = toolCalls.first()
        val funcName = first.function.name

        // 元工具优先
        val metaTool = metaTools[funcName]
        if (metaTool != null) {
            return try {
                metaTool.decode(first.function.arguments)
            } catch (e: Exception) {
                Log.e(TAG, "元工具 $funcName 解码失败: ${e.message}")
                SubAgentAction.Finish("工具调用格式错误: ${e.message}")
            }
        }

        // 单个真实工具调用
        if (toolCalls.size == 1 && funcName in realToolNames) {
            val args = parseArgs(first.function.arguments)
            return SubAgentAction.ExecuteSingle(funcName, args)
        }

        // 多个真实工具调用 → 包装为无依赖的并行 DAG
        val nodes = toolCalls.mapIndexed { i, tc ->
            val args = parseArgs(tc.function.arguments)
            ToolCallNode(
                id = "tc_$i",
                tool = tc.function.name,
                args = args
            )
        }
        return SubAgentAction.ExecuteDAG(nodes)
    }

    private fun parseArgs(argsJson: String): Map<String, Any?> {
        return try {
            gson.fromJson<Map<String, Any?>>(
                argsJson, object : TypeToken<Map<String, Any?>>() {}.type
            ) ?: emptyMap()
        } catch (e: Exception) {
            Log.w(TAG, "参数解析失败: ${e.message}")
            emptyMap()
        }
    }

    private fun describeAction(action: SubAgentAction): String {
        return when (action) {
            is SubAgentAction.Finish -> "finish: ${action.answer.take(50)}"
            is SubAgentAction.ExecuteSingle -> "tool: ${action.tool}"
            is SubAgentAction.ExecuteDAG -> "dag: ${action.nodes.joinToString(",") { it.tool }}"
        }
    }

    /**
     * 构建 DAG 执行结果摘要，作为 tool response 返回给 LLM
     */
    private fun buildDAGResultSummary(
        nodes: List<ToolCallNode>,
        outputs: Map<String, ToolNodeOutput>
    ): String {
        val sb = StringBuilder()
        for (node in nodes) {
            val output = outputs[node.id]
            val status = when {
                output == null -> "未执行"
                output.isError -> "失败"
                else -> "成功"
            }
            sb.appendLine("[${node.id}] ${node.tool} → $status: ${output?.result ?: "无结果"}")
        }
        return sb.toString()
    }

    /**
     * 聚合所有迭代中成功工具调用的结构化输出
     *
     * 以工具名为 key，如果同一工具被调用多次，后者覆盖前者。
     * 这样下游通过 {{nodeId.output.getLatestNews}} 就能精确引用工具原始结构化数据，
     * 而不是靠 OutputExtractor 从 summary 文本里猜测。
     */
    private fun aggregateStructuredOutput(history: List<DAGIterationRecord>): Map<String, Any?> {
        val aggregated = mutableMapOf<String, Any?>()
        for (record in history) {
            for ((nodeId, output) in record.results) {
                if (output.isError) continue
                val node = record.nodes.find { it.id == nodeId }
                val key = node?.tool ?: nodeId
                // 优先使用已提取的结构化 output，否则保留原始 result 文本
                if (output.output.isNotEmpty()) {
                    aggregated[key] = output.output
                } else if (output.result.isNotBlank()) {
                    aggregated[key] = output.result
                }
            }
        }
        return aggregated
    }

    private fun buildPartialSummary(history: List<DAGIterationRecord>): String {
        if (history.isEmpty()) return "任务未完成"
        val sb = StringBuilder("任务未完全完成。已执行 ${history.size} 轮:\n")
        for (record in history.takeLast(3)) {
            sb.appendLine("迭代 ${record.iteration}:")
            for ((nodeId, output) in record.results) {
                val node = record.nodes.find { it.id == nodeId }
                val status = if (output.isError) "失败" else "成功"
                sb.appendLine("  - [${node?.tool ?: nodeId}] $status: ${output.result.take(100)}")
            }
        }
        return sb.toString()
    }
}
