package com.example.chat.core.agent.sub

import android.util.Log
import com.example.chat.core.agent.model.AgentCallback
import com.example.chat.core.agent.model.subagent.SubAgentResult
import com.example.chat.core.agent.sub.SubAgentExecutionUtils.BudgetExtension
import com.example.chat.core.agent.model.subagent.SubAgentTask
import com.example.chat.core.agent.model.action.AgentAction
import com.example.chat.core.agent.model.action.ReActStep
import com.example.chat.core.agent.sub.model.DAGIterationRecord
import com.example.chat.core.agent.sub.model.SubAgentAction
import com.example.chat.core.agent.sub.model.ToolCallNode
import com.example.chat.core.agent.sub.statemachine.MessageHistoryManager
import com.example.chat.core.agent.sub.statemachine.SubAgentTermination
import com.example.chat.core.agent.sub.model.ToolNodeOutput
import com.example.chat.core.agent.protocol.toolcall.subagent.ExecuteToolsTool
import com.example.chat.core.agent.protocol.toolcall.subagent.SubAgentAskUserTool
import com.example.chat.core.agent.humanassist.AskUserReason
import com.example.chat.core.agent.humanassist.HumanAssistManager
import com.example.chat.core.agent.protocol.toolcall.subagent.SubAgentFinishTool
import com.example.chat.core.agent.protocol.toolcall.subagent.SubAgentTool
import com.example.chat.core.llm.LLMCaller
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
    private val llmCaller: LLMCaller,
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
        /** 简单 skill：通常 1-2 个工具调用即可完成，不需要 DAG/batch */
        private val SIMPLE_SKILL_IDS = setOf(
            "reminder",
            "app_manage",
            "image_generate",
            "location"
        )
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

        var effectiveMaxIterations = task.maxSteps
        val history = mutableListOf<DAGIterationRecord>()
        val reActSteps = mutableListOf<ReActStep>()
        val allToolCalls = mutableListOf<ResponseToolCall>()
        var totalTokens = 0
        var extensionCount = 0
        var finished = false

        // 构建初始多轮消息（使用 MessageHistoryManager 自动压缩）
        val systemPrompt = promptBuilder.buildSystemPrompt(task, tools, statusContext)
        val messageHistory = MessageHistoryManager(
            tokenBudget = task.resolveContextBudget(),
            keepRecentRounds = 3
        )
        messageHistory.addMessage(APIMessage(role = "system", content = systemPrompt), autoCompress = false)
        messageHistory.addMessage(APIMessage(role = "user", content = "执行任务。"), autoCompress = false)

        var iteration = 0
        while (iteration < effectiveMaxIterations) {
            iteration++
            ensureActive()

            // 1. LLM 调用（底层 DefaultLLMConnector 已有超时重试，此处不叠加，避免阻塞放大）
            val callerTag = "subagent:${task.skillId ?: "general"}"
            val llmResult = llmCaller.callWithMessages(messageHistory.getMessages(), toolDefs, task.maxOutputTokens, callerTag, task.messageId)
            if (llmResult == null) {
                Log.e(TAG, "LLM 调用失败，迭代 $iteration")
                break
            }
            totalTokens += llmResult.tokensUsed

            // Token 校准：将 LLM 返回的真实 token 数反馈给估算器
            messageHistory.recordRealTokenUsage(llmResult.tokensUsed)

            // 2. DECODE
            val action = decodeToolCalls(llmResult.toolCalls, llmResult.content, realToolNames)
            callback?.onSubAgentProgress(parentStepIndex, iteration, describeAction(action))

            // 3. EXECUTE + 消息追加
            when (action) {
                is SubAgentAction.Finish -> {
                    Log.d(TAG, "任务完成: ${action.answer.take(100)}")
                    finished = true
                    val structuredOutput = aggregateStructuredOutput(history)
                    if (structuredOutput.isNotEmpty()) {
                        // P0 修复后定位用：确认 output 顶层 key 是业务字段而非工具名
                        val topKeys = structuredOutput.keys.filter { it != "_byTool" }
                        Log.d(TAG, "结构化 output keys=$topKeys (顶层提升), 旁路工具=${(structuredOutput["_byTool"] as? Map<*, *>)?.keys}")
                    }
                    return@withContext SubAgentResult(
                        summary = action.answer,
                        output = structuredOutput,
                        toolCalls = allToolCalls,
                        steps = reActSteps,
                        tokensUsed = totalTokens,
                        success = true,
                        agentIndex = agentIndex,
                        termination = SubAgentTermination.SUCCEEDED
                    )
                }

                is SubAgentAction.ExecuteSingle -> {
                    Log.d(TAG, "迭代 $iteration: 单工具 ${action.tool}")

                    // 追加 assistant 消息（带 tool_calls）
                    val callId = "call_${UUID.randomUUID().toString().take(8)}"
                    messageHistory.addMessage(APIMessage(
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

                    // 先通知工具开始执行（灵动岛显示 Loading）
                    toolExecutionCallback?.onToolStart(action.tool, gson.toJson(action.args), null)
                    callback?.onSubAgentToolCall(parentStepIndex, action.tool, gson.toJson(action.args))

                    val toolResult = toolExecutor.execute(action.tool, action.args, task.sessionId)
                    val isError = toolResult?.isError ?: true
                    val resultText = toolResult?.text ?: "错误: 工具执行失败"

                    // 通知工具执行结果（灵动岛显示 Success/Error）
                    toolExecutionCallback?.onToolResult(action.tool, resultText, isError, toolResult?.serverId, toolResult?.invokeResult)
                    // 透传系统内部 extra（LLM 不可见的元数据，如 filePath）
                    if (!toolResult?.extra.isNullOrEmpty()) {
                        toolExecutionCallback?.onToolExtra(action.tool, toolResult!!.extra)
                    }
                    allToolCalls.add(ResponseToolCall(
                        id = callId,
                        name = action.tool,
                        arguments = gson.toJson(action.args),
                        result = resultText,
                        isSuccess = !isError
                    ))

                    // 追加 tool response 消息
                    messageHistory.addMessage(APIMessage(
                        role = "tool",
                        content = resultText,
                        toolCallId = callId
                    ))

                    // 快照去重：新 UI 树/截图使旧的过期，节省上下文 token
                    messageHistory.invalidateOlderSnapshots(action.tool)

                    val nodeOutput = ToolNodeOutput(
                        nodeId = "single",
                        result = resultText,
                        isError = isError,
                        output = toolResult?.structured ?: emptyMap(),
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
                    messageHistory.addMessage(APIMessage(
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
                    messageHistory.addMessage(APIMessage(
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
                            messageHistory.addMessage(APIMessage(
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

                is SubAgentAction.AskUser -> {
                    Log.d(TAG, "迭代 $iteration: AskUser ${action.question.take(50)}")

                    val callId = "call_${UUID.randomUUID().toString().take(8)}"
                    messageHistory.addMessage(APIMessage(
                        role = "assistant",
                        content = "",
                        toolCalls = listOf(ToolCall(
                            id = callId,
                            type = "function",
                            function = ToolCallFunction(
                                name = "ask_user",
                                arguments = gson.toJson(mapOf(
                                    "question" to action.question,
                                    "options" to action.options,
                                    "context" to action.context
                                ))
                            )
                        ))
                    ))

                    val userResponse = HumanAssistManager.askUser(
                        sessionId = task.sessionId,
                        reason = AskUserReason.AGENT_ASK,
                        question = action.question,
                        options = action.options,
                        context = action.context
                    )

                    val responseText = userResponse ?: "用户未回复（超时或跳过）"
                    messageHistory.addMessage(APIMessage(
                        role = "tool",
                        content = responseText,
                        toolCallId = callId
                    ))

                    history.add(DAGIterationRecord(
                        iteration = iteration,
                        nodes = listOf(ToolCallNode("ask_user", "ask_user", mapOf("question" to action.question))),
                        results = mapOf("ask_user" to ToolNodeOutput("ask_user", responseText, userResponse == null))
                    ))

                    reActSteps.add(ReActStep(
                        index = iteration,
                        thought = "向用户提问: ${action.question}",
                        action = AgentAction.AskUser(action.question, action.options, action.context),
                        observation = responseText,
                        durationMs = 0
                    ))

                    allToolCalls.add(ResponseToolCall(
                        id = callId, name = "ask_user",
                        arguments = gson.toJson(mapOf("question" to action.question, "options" to action.options)),
                        result = responseText, isSuccess = userResponse != null
                    ))
                }
            }

            // 检查是否达到迭代上限，尝试扩展
            if (iteration >= effectiveMaxIterations && !finished) {
                if (extensionCount < BudgetExtension.MAX_EXTENSIONS && hasRecentProgress(reActSteps)) {
                    extensionCount++
                    effectiveMaxIterations += BudgetExtension.EXTENSION_STEPS
                    Log.i(TAG, "预算扩展 #$extensionCount: +${BudgetExtension.EXTENSION_STEPS} 步 (检测到进展)")
                }
            }
        }

        Log.w(TAG, "SubAgent 超过最大迭代数 $effectiveMaxIterations")
        val termination = if (hasRecentProgress(reActSteps)) SubAgentTermination.NEEDS_MORE_STEPS
                          else SubAgentTermination.STUCK
        SubAgentResult(
            summary = buildPartialSummary(history),
            toolCalls = allToolCalls,
            steps = reActSteps,
            tokensUsed = totalTokens,
            success = false,
            agentIndex = agentIndex,
            termination = termination
        )
    }

    private fun hasRecentProgress(reActSteps: List<ReActStep>): Boolean =
        SubAgentExecutionUtils.hasRecentProgress(reActSteps)

    /**
     * 构建完整工具定义：skill 过滤后的真实工具 + 元工具
     *
     * 简单 skill（info_query_agent 等）只添加 finish 元工具，跳过 execute_tools 以节省 token。
     */
    private fun buildToolDefinitions(allTools: List<ToolDefinition>): List<ToolDefinition> {
        val filteredTools = promptBuilder.getFilteredTools(task, allTools)
        val metaDefs = if (isSimpleSkill()) {
            // 简单 skill 只需 finish，不需要 DAG 批量调用
            listOfNotNull(metaTools["finish"]?.definition())
        } else {
            metaTools.values.map { it.definition() }
        }
        return filteredTools + metaDefs
    }

    /** 判断当前 task 是否为简单 skill（通常 1-2 个工具调用即可完成） */
    private fun isSimpleSkill(): Boolean {
        return task.skillId in SIMPLE_SKILL_IDS
    }

    private fun buildMetaTools(): Map<String, SubAgentTool> {
        val tools = listOf(
            ExecuteToolsTool(gson),
            SubAgentFinishTool(gson),
            SubAgentAskUserTool(gson)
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

    private fun parseArgs(argsJson: String): Map<String, Any?> =
        SubAgentExecutionUtils.parseArgs(gson, argsJson)

    private fun describeAction(action: SubAgentAction): String =
        SubAgentExecutionUtils.describeAction(action)

    private fun buildDAGResultSummary(
        nodes: List<ToolCallNode>,
        outputs: Map<String, ToolNodeOutput>
    ): String = SubAgentExecutionUtils.buildDAGResultSummary(nodes, outputs)

    private fun aggregateStructuredOutput(history: List<DAGIterationRecord>): Map<String, Any?> =
        SubAgentExecutionUtils.aggregateStructuredOutput(history)

    private fun buildPartialSummary(history: List<DAGIterationRecord>): String =
        SubAgentExecutionUtils.buildPartialSummary(history)
}
