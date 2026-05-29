package com.example.chat.core.agent.sub.statemachine

import android.util.Log
import com.example.chat.core.agent.infra.AgentLLMCaller
import com.example.chat.core.agent.model.AgentCallback
import com.example.chat.core.agent.model.action.AgentAction
import com.example.chat.core.agent.model.action.ReActStep
import com.example.chat.core.agent.model.subagent.SubAgentResult
import com.example.chat.core.agent.model.subagent.SubAgentTask
import com.example.chat.core.agent.sub.SubAgentPromptBuilder
import com.example.chat.core.agent.sub.SubAgentReviewer
import com.example.chat.core.agent.sub.ToolDAGExecutor
import com.example.chat.core.agent.sub.model.DAGIterationRecord
import com.example.chat.core.agent.sub.model.SubAgentAction
import com.example.chat.core.agent.sub.model.ToolCallNode
import com.example.chat.core.agent.sub.model.ToolNodeOutput
import com.example.chat.core.agent.tool.ToolExecutor
import com.example.chat.core.agent.tool.ToolRegistry
import com.example.chat.core.protocol.APIMessage
import com.example.chat.core.protocol.ToolCall
import com.example.chat.core.protocol.ToolCallFunction
import com.example.chat.core.response.ResponseGenerator
import com.example.chat.core.response.ResponseToolCall
import com.google.gson.Gson
import com.google.gson.reflect.TypeToken
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.util.UUID

/**
 * 状态机驱动的 SubAgent 执行器
 *
 * 使用状态机模式重构 SubAgent 执行流程，提供：
 * - 显式状态管理
 * - 检查点支持
 * - 预算控制
 * - 详细日志
 *
 * 使用方式：
 * ```kotlin
 * val executor = SubAgentStatefulExecutor(
 *     task = task,
 *     promptBuilder = promptBuilder,
 *     llmCaller = llmCaller,
 *     ...
 * )
 * val result = executor.run()
 * ```
 */
class SubAgentStatefulExecutor(
    private val task: SubAgentTask,
    private val promptBuilder: SubAgentPromptBuilder,
    private val llmCaller: AgentLLMCaller,
    private val toolExecutor: ToolExecutor,
    private val toolRegistry: ToolRegistry,
    private val toolDAGExecutor: ToolDAGExecutor,
    private val reviewer: SubAgentReviewer,
    private val gson: Gson,
    private val agentIndex: Int? = null,
    private val toolExecutionCallback: ResponseGenerator.ToolExecutionCallback? = null,
    /** 是否启用检查点 */
    private val enableCheckpoint: Boolean = false,
    /** Token 预算百分比警告阈值 */
    private val budgetWarningThreshold: Int = 80
) {
    companion object {
        private const val TAG = "SubAgentStatefulExec"

        /** 保留最近 N 轮完整交互 */
        private const val KEEP_RECENT_ITERATIONS = 2
        /** 早期工具结果截断长度 */
        private const val TRUNCATED_RESULT_LENGTH = 200
        /** 压缩后的历史摘要最大长度 */
        private const val HISTORY_SUMMARY_MAX_LENGTH = 400
        /** 触发压缩的消息阈值 */
        private const val COMPRESS_THRESHOLD = 6
        /** 摘要消息的 name 标记 */
        private const val HISTORY_SUMMARY_NAME = "history_summary"
    }

    // 状态机组件
    private lateinit var stateMachine: SubAgentStateMachine
    private lateinit var taskId: String  // 生成的任务 ID
    private val checkpointManager = CheckpointManager()
    private val budgetController = BudgetController(
        tokenBudget = task.maxTokens,
        maxIterations = task.maxSteps
    )

    // 执行状态
    private val history = mutableListOf<DAGIterationRecord>()
    private val reActSteps = mutableListOf<ReActStep>()
    private val allToolCalls = mutableListOf<ResponseToolCall>()
    private val messages = mutableListOf<Any>()
    private var totalTokens = 0
    private var terminationReason: TerminationReason? = null
    private var realToolNames: Set<String> = emptySet()
    private var finishAnswer: String? = null

    /**
     * 执行任务
     */
    suspend fun run(
        parentStepIndex: Int = 0,
        callback: AgentCallback? = null
    ): SubAgentResult = withContext(Dispatchers.IO) {
        val startTime = System.currentTimeMillis()

        // 初始化状态机
        initStateMachine()

        // 准备执行环境
        prepareExecution()

        // 主执行循环
        while (stateMachine.currentState.canAcceptEvent()) {
            ensureActive()

            // 根据当前状态执行动作
            when (stateMachine.currentState) {
                SubAgentState.CREATED -> {
                    stateMachine.transition(SubAgentEvent.Start)
                }

                SubAgentState.PLANNING -> {
                    // 在 PLANNING 开始前检查终止条件
                    val shouldTerminate = checkTerminationConditions()
                    if (shouldTerminate != null) {
                        terminationReason = shouldTerminate
                        handleTermination(shouldTerminate)
                        break
                    }

                    // 使用当前 iteration（0-based，表示"第 N+1 次迭代"）
                    val currentIteration = stateMachine.getContext().iteration
                    executePlanningPhase(parentStepIndex, currentIteration, callback)
                }

                SubAgentState.EXECUTING,
                SubAgentState.REVIEWING -> {
                    // 这些状态由 PLANNING 阶段内部处理
                }

                SubAgentState.CHECKPOINTED -> {
                    handleCheckpointState()
                }

                SubAgentState.RECOVERING -> {
                    handleRecoveryState()
                }

                SubAgentState.WAITING_USER -> {
                    stateMachine.transition(SubAgentEvent.Cancel)
                }

                else -> break
            }
        }

        // 构建最终结果
        buildFinalResult(startTime)
    }

    private fun initStateMachine() {
        // SubAgentTask 没有 id 字段，生成唯一标识
        taskId = "${task.sessionId}_${System.currentTimeMillis()}"

        val context = SubAgentContext(
            taskId = taskId,
            skillId = task.skillId,
            sessionId = task.sessionId,
            maxIterations = task.maxSteps,
            maxTokens = task.maxTokens,
            timeoutMs = 60_000L,
            startTime = System.currentTimeMillis(),
            currentState = SubAgentState.CREATED,
            iteration = 0,
            tokensUsed = 0
        )

        stateMachine = SubAgentStateMachine(context)
        stateMachine.onStateChange = { old, new, event ->
            Log.i(TAG, "状态变更: $old -> $new (事件: ${event::class.simpleName})")
        }
        stateMachine.onError = { error ->
            Log.e(TAG, "状态转换错误: ${error.message}")
        }
    }

    private fun prepareExecution() {
        val tools = toolRegistry.getAllToolDefinitions()
        val statusContext = toolRegistry.getLocalStatusContext()

        val systemPrompt = promptBuilder.buildSystemPrompt(task, tools, statusContext)
        messages.clear()
        messages.add(APIMessage(role = "system", content = systemPrompt))
        messages.add(APIMessage(role = "user", content = "执行任务。"))

        realToolNames = tools.map { it.function.name }.toSet()

        history.clear()
        reActSteps.clear()
        allToolCalls.clear()
        totalTokens = 0
        terminationReason = null
        finishAnswer = null
    }

    private suspend fun executePlanningPhase(
        parentStepIndex: Int,
        iteration: Int,
        callback: AgentCallback?
    ) {
        val tools = toolRegistry.getAllToolDefinitions()
        val toolDefs = promptBuilder.getFilteredTools(task, tools)

        stateMachine.transition(SubAgentEvent.LLMCallStart)

        val callerTag = "subagent:${task.skillId ?: "general"}"
        val llmResult = llmCaller.callWithMessages(messages, toolDefs, task.maxTokens, callerTag)

        if (llmResult == null) {
            // iteration 是 0-based，显示时 +1 更友好
            Log.e(TAG, "LLM 调用失败，迭代 ${iteration + 1}")
            stateMachine.transition(SubAgentEvent.LLMCallFailed(
                error = RuntimeException("LLM 调用返回 null"),
                isRetryable = true
            ))
            return
        }

        stateMachine.transition(SubAgentEvent.LLMCallComplete(
            toolCalls = llmResult.toolCalls,
            content = llmResult.content,
            tokensUsed = llmResult.tokensUsed
        ))
        totalTokens += llmResult.tokensUsed

        checkBudgetAndWarn()

        val action = decodeToolCalls(llmResult.toolCalls, llmResult.content, realToolNames)
        // 回调使用 1-based 显示（用户友好）
        callback?.onSubAgentProgress(parentStepIndex, iteration + 1, describeAction(action))

        executeAction(action, iteration, llmResult, parentStepIndex, callback)
    }

    private suspend fun executeAction(
        action: SubAgentAction,
        iteration: Int,
        llmResult: AgentLLMCaller.LLMCallResult,
        parentStepIndex: Int,
        callback: AgentCallback?
    ) {
        when (action) {
            is SubAgentAction.Finish -> {
                Log.d(TAG, "任务完成: ${action.answer.take(100)}")
                finishAnswer = action.answer
                terminationReason = TerminationReason.FINISHED
                stateMachine.transition(SubAgentEvent.ReviewComplete(ReviewDecision.Finish(action.answer)))
            }

            is SubAgentAction.ExecuteSingle -> {
                executeSingleTool(action, iteration, llmResult, parentStepIndex, callback)
            }

            is SubAgentAction.ExecuteDAG -> {
                executeDAGTools(action, iteration, llmResult, parentStepIndex, callback)
            }
        }
    }

    private suspend fun executeSingleTool(
        action: SubAgentAction.ExecuteSingle,
        iteration: Int,
        llmResult: AgentLLMCaller.LLMCallResult,
        parentStepIndex: Int,
        callback: AgentCallback?
    ) {
        // iteration 是 0-based，显示时 +1 更友好
        Log.d(TAG, "迭代 ${iteration + 1}: 单工具 ${action.tool}")

        val callId = "call_${UUID.randomUUID().toString().take(8)}"

        messages.add(APIMessage(
            role = "assistant",
            content = llmResult.content,
            toolCalls = listOf(ToolCall(
                id = callId,
                type = "function",
                function = ToolCallFunction(name = action.tool, arguments = gson.toJson(action.args))
            ))
        ))

        toolExecutionCallback?.onToolStart(action.tool, gson.toJson(action.args), null)
        callback?.onSubAgentToolCall(parentStepIndex, action.tool, gson.toJson(action.args))

        val toolResult = toolExecutor.execute(action.tool, action.args, task.sessionId)
        val isError = toolResult?.isError ?: true
        val resultText = toolResult?.text ?: "错误: 工具执行失败"

        toolExecutionCallback?.onToolResult(action.tool, resultText, isError, toolResult?.serverId, toolResult?.invokeResult)
        allToolCalls.add(ResponseToolCall(
            id = callId, name = action.tool, arguments = gson.toJson(action.args),
            result = resultText, isSuccess = !isError
        ))

        messages.add(APIMessage(role = "tool", content = resultText, toolCallId = callId))

        history.add(DAGIterationRecord(
            iteration = iteration,
            nodes = listOf(ToolCallNode("single", action.tool, action.args)),
            results = mapOf("single" to ToolNodeOutput("single", resultText, isError, durationMs = 0))
        ))

        reActSteps.add(ReActStep(
            index = iteration, thought = llmResult.content ?: "",
            action = AgentAction.ToolCall(action.tool, action.args),
            observation = resultText,
            durationMs = 0
        ))

        compressMessagesIfNeeded(messages, iteration)

        stateMachine.transition(SubAgentEvent.ReviewComplete(
            ReviewDecision.Continue(if (isError) "工具执行失败: $resultText" else "")
        ))
    }

    private suspend fun executeDAGTools(
        action: SubAgentAction.ExecuteDAG,
        iteration: Int,
        llmResult: AgentLLMCaller.LLMCallResult,
        parentStepIndex: Int,
        callback: AgentCallback?
    ) {
        // iteration 是 0-based，显示时 +1 更友好
        Log.d(TAG, "迭代 ${iteration + 1}: DAG ${action.nodes.size} 节点")

        val callId = "call_${UUID.randomUUID().toString().take(8)}"
        val originalToolCalls = llmResult.toolCalls

        messages.add(APIMessage(
            role = "assistant", content = llmResult.content,
            toolCalls = originalToolCalls ?: listOf(ToolCall(
                id = callId, type = "function",
                function = ToolCallFunction(name = "execute_tools", arguments = gson.toJson(mapOf("tools" to action.nodes)))
            ))
        ))

        val dagResult = toolDAGExecutor.execute(action.nodes, task.sessionId, toolExecutionCallback)

        for ((nodeId, output) in dagResult.nodeOutputs) {
            val node = action.nodes.find { it.id == nodeId }
            if (node != null) {
                callback?.onSubAgentToolCall(parentStepIndex, node.tool, gson.toJson(node.args))
                allToolCalls.add(ResponseToolCall(
                    id = UUID.randomUUID().toString(), name = node.tool,
                    arguments = gson.toJson(node.args), result = output.result, isSuccess = !output.isError
                ))
            }
        }

        val dagSummary = buildDAGResultSummary(action.nodes, dagResult.nodeOutputs)
        messages.add(APIMessage(
            role = "tool", content = dagSummary,
            toolCallId = originalToolCalls?.firstOrNull()?.id ?: callId
        ))

        history.add(DAGIterationRecord(iteration = iteration, nodes = action.nodes, results = dagResult.nodeOutputs))

        reActSteps.add(ReActStep(
            index = iteration, thought = llmResult.content ?: "",
            action = AgentAction.ToolCall("execute_tools", mapOf("tools" to action.nodes.map { it.tool })),
            observation = dagSummary,
            durationMs = 0
        ))

        val verdict = reviewer.review(dagResult, history, iteration)
        val reviewDecision = when (verdict) {
            is com.example.chat.core.agent.sub.ReviewVerdict.Continue -> ReviewDecision.Continue(verdict.feedback)
            is com.example.chat.core.agent.sub.ReviewVerdict.Replan -> {
                messages.add(APIMessage(role = "user", content = "审阅反馈: ${verdict.reason}\n请调整策略重试。"))
                history.lastOrNull()?.let { record ->
                    history[history.lastIndex] = record.copy(reviewFeedback = verdict.reason)
                }
                if (enableCheckpoint) {
                    checkpointManager.saveCheckpoint(
                        taskId = taskId, iteration = iteration, state = stateMachine.currentState,
                        messageHistory = messages.filterIsInstance<APIMessage>(),
                        toolResults = dagResult.nodeOutputs, tokensUsed = totalTokens
                    )
                }
                ReviewDecision.Replan(verdict.reason)
            }
        }

        compressMessagesIfNeeded(messages, iteration)
        stateMachine.transition(SubAgentEvent.ReviewComplete(reviewDecision))
    }

    private fun checkTerminationConditions(): TerminationReason? = stateMachine.checkShouldTerminate()

    private fun checkBudgetAndWarn() {
        val context = stateMachine.getContext()
        budgetController.getBudgetWarning(context)?.let { Log.w(TAG, it.message) }
        budgetController.logBudgetCheck(context)
    }

    private fun handleTermination(reason: TerminationReason) {
        val event = when (reason) {
            TerminationReason.MAX_ITERATIONS -> SubAgentEvent.MaxIterationsReached(stateMachine.getContext().iteration)
            TerminationReason.BUDGET_EXHAUSTED -> SubAgentEvent.BudgetExhausted(totalTokens, task.maxTokens)
            TerminationReason.TIMEOUT -> SubAgentEvent.Timeout(System.currentTimeMillis() - stateMachine.getContext().startTime, 60_000L)
            else -> SubAgentEvent.Cancel
        }
        stateMachine.tryTransition(event)
    }

    private fun handleCheckpointState() {
        val latestCheckpoint = checkpointManager.getLatestCheckpoint(taskId)
        if (latestCheckpoint != null) {
            stateMachine.transition(SubAgentEvent.RestoreFromCheckpoint(latestCheckpoint.checkpointId))
        } else {
            stateMachine.transition(SubAgentEvent.Fail(RuntimeException("无可用检查点")))
        }
    }

    private fun handleRecoveryState() {
        val latestCheckpoint = checkpointManager.getLatestCheckpoint(taskId)
        if (latestCheckpoint != null) {
            messages.clear()
            messages.addAll(latestCheckpoint.messageHistory)
            totalTokens = latestCheckpoint.tokensUsed
            stateMachine.transition(SubAgentEvent.CheckpointRestored(latestCheckpoint))
        } else {
            stateMachine.transition(SubAgentEvent.RecoveryFailed(RuntimeException("检查点恢复失败")))
        }
    }

    private fun buildFinalResult(startTime: Long): SubAgentResult {
        val durationMs = System.currentTimeMillis() - startTime
        val success = terminationReason == TerminationReason.FINISHED || (terminationReason == null && history.isNotEmpty())

        return SubAgentResult(
            summary = finishAnswer ?: buildPartialSummary(history),
            output = aggregateStructuredOutput(history),
            toolCalls = allToolCalls,
            steps = reActSteps,
            tokensUsed = totalTokens,
            success = success,
            agentIndex = agentIndex
        )
    }

    // === 辅助方法 ===

    private fun decodeToolCalls(toolCalls: List<ToolCall>?, textContent: String?, realToolNames: Set<String>): SubAgentAction {
        if (toolCalls.isNullOrEmpty()) return SubAgentAction.Finish(textContent?.takeIf { it.isNotBlank() } ?: "任务执行完毕")

        val first = toolCalls.first()
        val funcName = first.function.name

        if (funcName == "execute_tools") {
            return try {
                val args = parseArgs(first.function.arguments)
                @Suppress("UNCHECKED_CAST")
                val toolsList = args["tools"] as? List<Map<String, Any?>> ?: emptyList()
                val nodes = toolsList.mapIndexed { i, toolMap ->
                    @Suppress("UNCHECKED_CAST")
                    ToolCallNode(
                        id = toolMap["id"] as? String ?: "tc_$i",
                        tool = toolMap["tool"] as? String ?: "",
                        args = toolMap["args"] as? Map<String, Any?> ?: emptyMap(),
                        dependsOn = (toolMap["dependsOn"] as? List<String>) ?: emptyList()
                    )
                }
                SubAgentAction.ExecuteDAG(nodes)
            } catch (e: Exception) {
                SubAgentAction.Finish("工具调用格式错误: ${e.message}")
            }
        }

        if (funcName == "finish") {
            return try {
                val args = parseArgs(first.function.arguments)
                SubAgentAction.Finish(args["answer"] as? String ?: "任务完成")
            } catch (e: Exception) {
                SubAgentAction.Finish(textContent ?: "任务完成")
            }
        }

        if (toolCalls.size == 1 && funcName in realToolNames) {
            return SubAgentAction.ExecuteSingle(funcName, parseArgs(first.function.arguments))
        }

        val nodes = toolCalls.mapIndexed { i, tc ->
            ToolCallNode(id = "tc_$i", tool = tc.function.name, args = parseArgs(tc.function.arguments))
        }
        return SubAgentAction.ExecuteDAG(nodes)
    }

    private fun parseArgs(argsJson: String): Map<String, Any?> = try {
        gson.fromJson(argsJson, object : TypeToken<Map<String, Any?>>() {}.type) ?: emptyMap()
    } catch (e: Exception) {
        emptyMap()
    }

    private fun describeAction(action: SubAgentAction): String = when (action) {
        is SubAgentAction.Finish -> "finish: ${action.answer.take(50)}"
        is SubAgentAction.ExecuteSingle -> "tool: ${action.tool}"
        is SubAgentAction.ExecuteDAG -> "dag: ${action.nodes.joinToString(",") { it.tool }}"
    }

    private fun buildDAGResultSummary(nodes: List<ToolCallNode>, outputs: Map<String, ToolNodeOutput>): String = buildString {
        for (node in nodes) {
            val output = outputs[node.id]
            val status = when {
                output == null -> "未执行"
                output.isError -> "失败"
                else -> "成功"
            }
            appendLine("[${node.id}] ${node.tool} → $status: ${output?.result ?: "无结果"}")
        }
    }

    private fun aggregateStructuredOutput(history: List<DAGIterationRecord>): Map<String, Any?> {
        val aggregated = mutableMapOf<String, Any?>()
        for (record in history) {
            for ((nodeId, output) in record.results) {
                if (output.isError) continue
                val node = record.nodes.find { it.id == nodeId }
                val key = node?.tool ?: nodeId
                aggregated[key] = output.output.ifEmpty { output.result }
            }
        }
        return aggregated
    }

    private fun buildPartialSummary(history: List<DAGIterationRecord>): String {
        if (history.isEmpty()) return "任务未完成"
        return buildString {
            appendLine("任务未完全完成。已执行 ${history.size} 轮:")
            for (record in history.takeLast(3)) {
                appendLine("迭代 ${record.iteration}:")
                for ((nodeId, output) in record.results) {
                    val node = record.nodes.find { it.id == nodeId }
                    appendLine("  - [${node?.tool ?: nodeId}] ${if (output.isError) "失败" else "成功"}: ${output.result.take(100)}")
                }
            }
        }
    }

    private fun compressMessagesIfNeeded(messages: MutableList<Any>, currentIteration: Int) {
        if (messages.size <= COMPRESS_THRESHOLD) return

        val keepRecentCount = KEEP_RECENT_ITERATIONS * 2
        var compressStart = 2

        while (compressStart < messages.size) {
            val msg = messages.getOrNull(compressStart)
            if (msg is APIMessage && msg.name == HISTORY_SUMMARY_NAME) compressStart++ else break
        }

        val compressEnd = messages.size - keepRecentCount
        if (compressEnd - compressStart < 2) return

        val earlyMessages = messages.subList(compressStart, compressEnd).toList()
        val summary = buildEarlyHistorySummary(earlyMessages)

        for (i in compressEnd - 1 downTo compressStart) messages.removeAt(i)

        var insertPos = 2
        while (insertPos < messages.size) {
            val msg = messages.getOrNull(insertPos)
            if (msg is APIMessage && msg.name == HISTORY_SUMMARY_NAME) messages.removeAt(insertPos) else break
        }

        messages.add(2, APIMessage(role = "user", content = "## 早期执行摘要\n$summary\n\n请继续执行任务。", name = HISTORY_SUMMARY_NAME))
    }

    private fun buildEarlyHistorySummary(earlyMessages: List<Any>): String = buildString {
        var iterationNum = 0
        var pendingTool: String? = null
        var pendingArgs: String? = null

        for (msg in earlyMessages) {
            when {
                msg is APIMessage && msg.role == "assistant" && msg.toolCalls?.isNotEmpty() == true -> {
                    iterationNum++
                    pendingTool = msg.toolCalls.first().function.name
                    pendingArgs = msg.toolCalls.first().function.arguments.take(80)
                }
                msg is APIMessage && msg.role == "tool" && pendingTool != null -> {
                    val content = msg.content ?: ""
                    append("$iterationNum. $pendingTool($pendingArgs) → ${if (content.startsWith("错误")) "失败" else "成功"}: ${content.take(TRUNCATED_RESULT_LENGTH)}\n")
                    pendingTool = null
                    pendingArgs = null
                }
            }
        }
    }.take(HISTORY_SUMMARY_MAX_LENGTH)
}