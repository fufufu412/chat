package com.example.chat.core.agent.sub.statemachine

import android.util.Log
import com.example.chat.core.agent.sub.SubAgentExecutionUtils.BudgetExtension
import com.example.chat.core.error.AgentError
import com.example.chat.core.error.ErrorContext
import com.example.chat.core.error.RetryExecutor
import com.example.chat.core.llm.LLMCaller
import com.example.chat.core.agent.model.AgentCallback
import com.example.chat.core.agent.model.action.AgentAction
import com.example.chat.core.agent.model.action.ReActStep
import com.example.chat.core.agent.model.config.ToolErrorClass
import com.example.chat.core.agent.model.config.ToolRetryPolicy
import com.example.chat.core.agent.model.subagent.PartialOutput
import com.example.chat.core.agent.model.subagent.SubAgentFailure
import com.example.chat.core.agent.model.subagent.SubAgentResult
import com.example.chat.core.agent.model.subagent.SubAgentTask
import com.example.chat.core.agent.sub.FailureClassifier
import com.example.chat.core.agent.sub.SubAgentExecutionUtils
import com.example.chat.core.agent.sub.SubAgentPromptBuilder
import com.example.chat.core.agent.sub.SubAgentReviewer
import com.example.chat.core.agent.sub.ToolDAGExecutor
import com.example.chat.core.agent.sub.model.DAGIterationRecord
import com.example.chat.core.agent.sub.model.SubAgentAction
import com.example.chat.core.agent.sub.model.ToolCallNode
import com.example.chat.core.agent.sub.model.ToolNodeOutput
import com.example.chat.core.agent.tool.ToolExecuteResult
import com.example.chat.core.agent.tool.ToolExecutor
import com.example.chat.core.agent.tool.ToolRegistry
import com.example.chat.core.protocol.APIMessage
import com.example.chat.core.protocol.ToolCall
import com.example.chat.core.protocol.ToolCallFunction
import com.example.chat.core.response.ResponseGenerator
import com.example.chat.core.response.ResponseToolCall
import com.example.chat.core.agent.protocol.toolcall.subagent.ExecuteToolsTool
import com.example.chat.core.agent.protocol.toolcall.subagent.SubAgentAskUserTool
import com.example.chat.core.agent.humanassist.AskUserReason
import com.example.chat.core.agent.humanassist.HumanAssistManager
import com.google.gson.Gson
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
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
    private val llmCaller: LLMCaller,
    private val toolExecutor: ToolExecutor,
    private val toolRegistry: ToolRegistry,
    private val toolDAGExecutor: ToolDAGExecutor,
    private val reviewer: SubAgentReviewer,
    private val gson: Gson,
    private val agentIndex: Int? = null,
    private val toolExecutionCallback: ResponseGenerator.ToolExecutionCallback? = null,
    /** 是否启用检查点 */
    private val enableCheckpoint: Boolean = true,
    /** Token 预算百分比警告阈值 */
    private val budgetWarningThreshold: Int = 80,
    /**
     * 单步 LLM 重试执行器（Hilt DI 注入）
     *
     * P1-网络-1: 通过构造函数注入 Hilt 单例 RetryExecutor，复用全局 ErrorClassifier + RetryPolicy。
     * 让 TRANSIENT 错误（网络抖动、5xx、超时、RateLimit）自动重试，
     * 仅 PERMANENT 错误（Auth、ContextLengthExceeded）一次性失败。
     */
    private val retryExecutor: RetryExecutor,
    /** 可观测性追踪器，用于包裹工具执行 span */
    private val tracer: com.example.chat.core.agent.infra.trace.AgentTracer? = null
) {
    companion object {
        private const val TAG = "SubAgentStatefulExec"
    }

    // 状态机组件
    private lateinit var stateMachine: SubAgentStateMachine
    private lateinit var taskId: String  // 生成的任务 ID
    private val checkpointManager = CheckpointManager()
    private val budgetController = BudgetController(
        tokenBudget = task.resolveContextBudget(),
        // P1-Token-3: 透传 task 的 timeoutMs，避免 BudgetController 使用默认 60s 而实际应为 180s
        timeoutMs = task.timeoutMs,
        maxIterations = task.maxSteps
    )
    private var extensionCount = 0
    /** v4: 时间弹性扩展次数 */
    private var timeExtensionCount = 0

    // MCP 工具结果压缩器（阈值跟模型上下文窗口动态计算）
    private val resultCompressor = McpToolResultCompressor(task.resolveContextBudget())

    // 执行状态
    private val history = mutableListOf<DAGIterationRecord>()
    private val reActSteps = mutableListOf<ReActStep>()
    private val allToolCalls = mutableListOf<ResponseToolCall>()
    /**
     * 部分产出：成功工具调用的产出快照，失败时仍可复用
     *
     * 线程安全：仅在 PLANNING/EXECUTING 单线程中写入，buildFinalResult 时读取
     */
    private val partialOutputs = mutableListOf<PartialOutput>()
    /** 用于同 key 去重计数 */
    private val outputKeyCounters = mutableMapOf<String, Int>()

    /**
     * 同子 agent 内的工具调用去重缓存：key = toolName + 规范化 args。
     *
     * 触发场景：LLM 反复调同一工具+同一参数（典型例子：getLocation 命中 30min 缓存仍被叫 3 次），
     * 浪费 token 同时延长用户等待。命中此缓存时跳过真正的 toolExecutor.execute()，
     * 直接返回上次结果并附加"重复调用：使用上次结果"的 LLM 可见提示，强烈暗示模型该 finish。
     *
     * 仅在同一子 agent 任务实例（同一个 SubAgentStatefulExecutor）内生效；
     * 跨子 agent 不去重（不同任务可能合理需要重新查）。
     */
    private val executedTools = mutableMapOf<String, ToolExecuteResult>()
    private lateinit var messageHistory: MessageHistoryManager
    private var totalTokens = 0
    private var terminationReason: TerminationReason? = null
    private var realToolNames: Set<String> = emptySet()
    private var finishAnswer: String? = null

    /**
     * v4: 工具重试策略
     */
    private val toolRetryPolicy = com.example.chat.core.agent.model.config.ToolRetryPolicy.DEFAULT
    /** 工具连续失败计数（按工具名统计） */
    private val toolConsecutiveFailures = mutableMapOf<String, Int>()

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
                    // 安全网：正常流程中 AskUser 在 executeAction 内处理，
                    // 此处仅处理意外进入 WAITING_USER 的情况
                    Log.w(TAG, "意外进入 WAITING_USER 状态，尝试等待用户回复")
                    executeAskUser("需要您的输入", emptyList(), "")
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
            maxTokens = task.resolveContextBudget(),
            timeoutMs = task.timeoutMs,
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
        val tools = toolRegistry.getAllToolDefinitions() + SubAgentAskUserTool(gson).definition()
        val statusContext = toolRegistry.getLocalStatusContext()

        val systemPrompt = promptBuilder.buildSystemPrompt(task, tools, statusContext)

        // 使用 MessageHistoryManager 管理消息历史（自动压缩）
        messageHistory = MessageHistoryManager(
            tokenBudget = task.resolveContextBudget(),
            keepRecentRounds = 3
        )
        messageHistory.addMessage(APIMessage(role = "system", content = systemPrompt), autoCompress = false)
        messageHistory.addMessage(APIMessage(role = "user", content = "执行任务。"), autoCompress = false)

        realToolNames = tools.map { it.function.name }.toSet()

        history.clear()
        reActSteps.clear()
        allToolCalls.clear()
        totalTokens = 0
        terminationReason = null
        finishAnswer = null
        extensionCount = 0
        timeExtensionCount = 0
    }

    private suspend fun executePlanningPhase(
        parentStepIndex: Int,
        iteration: Int,
        callback: AgentCallback?
    ) {
        val tools = toolRegistry.getAllToolDefinitions() + SubAgentAskUserTool(gson).definition()
        val toolDefs = promptBuilder.getFilteredTools(task, tools)

        stateMachine.transition(SubAgentEvent.LLMCallStart)

        val callerTag = "subagent:${task.skillId ?: "general"}"
        var llmResult = retryExecutor.execute(ErrorContext.SubAgent(agentIndex ?: 0)) { _ ->
            llmCaller.callWithMessages(messageHistory.getMessages(), toolDefs, task.maxOutputTokens, callerTag, task.messageId)
        }.getOrElse { error ->
            // ContextLengthExceeded：上下文超限时尝试强制压缩后重试一次
            // 这不是"真正的失败"，而是上下文膨胀导致的可恢复错误
            if (error is AgentError.LLMError.ContextLengthExceeded) {
                Log.w(TAG, "上下文超限（模型窗口=${error.contextWindow}），尝试强制压缩后重试")
                val tokensBefore = messageHistory.forceCompress()
                Log.i(TAG, "强制压缩完成（tokens $tokensBefore → ${messageHistory.getStats().estimatedTokens}），重试 LLM 调用")
                retryExecutor.execute(ErrorContext.SubAgent(agentIndex ?: 0)) { _ ->
                    llmCaller.callWithMessages(messageHistory.getMessages(), toolDefs, task.maxOutputTokens, callerTag, task.messageId)
                }.getOrNull()
            } else {
                null
            }
        }

        if (llmResult == null) {
            // iteration 是 0-based，显示时 +1 更友好
            Log.e(TAG, "LLM 调用失败且重试用尽，迭代 ${iteration + 1}")
            stateMachine.transition(SubAgentEvent.LLMCallFailed(
                error = AgentError.SubAgentError.LLMUnavailable(agentIndex ?: 0),
                isRetryable = false
            ))
            return
        }

        stateMachine.transition(SubAgentEvent.LLMCallComplete(
            toolCalls = llmResult.toolCalls,
            content = llmResult.content,
            tokensUsed = llmResult.tokensUsed
        ))
        totalTokens += llmResult.tokensUsed

        // Token 校准：将 LLM 返回的真实 token 数反馈给估算器
        messageHistory.recordRealTokenUsage(llmResult.tokensUsed)

        checkBudgetAndWarn()

        val action = decodeToolCalls(llmResult.toolCalls, llmResult.content, realToolNames)

        // 空 DAG 说明 LLM 生成了 malformed execute_tools 参数 — 发送错误反馈让 LLM 重试
        if (action is SubAgentAction.ExecuteDAG && action.nodes.isEmpty()) {
            Log.w(TAG, "execute_tools 解析后无有效节点，向 LLM 发送格式纠正反馈")
            messageHistory.addMessage(APIMessage(
                role = "assistant",
                content = llmResult.content ?: ""
            ))
            messageHistory.addMessage(APIMessage(
                role = "user",
                content = "你上次调用 execute_tools 的参数格式不正确，解析失败。请使用标准 JSON 格式重试，示例：\n" +
                    "{\"tools\": [{\"id\": \"t1\", \"tool\": \"工具名\", \"args\": {\"参数名\": \"值\"}}]}\n" +
                    "或者直接调用单个工具也可以。"
            ))
            stateMachine.transition(SubAgentEvent.ReviewComplete(ReviewDecision.Continue("execute_tools 参数格式错误")))
            return
        }

        // 回调使用 1-based 显示（用户友好）
        callback?.onSubAgentProgress(parentStepIndex, iteration + 1, describeAction(action))

        executeAction(action, iteration, llmResult, parentStepIndex, callback)
    }

    private suspend fun executeAction(
        action: SubAgentAction,
        iteration: Int,
        llmResult: LLMCaller.LLMCallResult,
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

            is SubAgentAction.AskUser -> {
                executeAskUser(action.question, action.options, action.context)
            }
        }
    }

    private suspend fun executeSingleTool(
        action: SubAgentAction.ExecuteSingle,
        iteration: Int,
        llmResult: LLMCaller.LLMCallResult,
        parentStepIndex: Int,
        callback: AgentCallback?
    ) {
        // iteration 是 0-based，显示时 +1 更友好
        Log.d(TAG, "迭代 ${iteration + 1}: 单工具 ${action.tool}")

        val callId = "call_${UUID.randomUUID().toString().take(8)}"

        messageHistory.addMessage(APIMessage(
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

        // 同子 agent 重复调用去重：命中则直接复用上次结果，跳过真实工具执行
        // 同时给结果文本追加显式提示，让 LLM 在下一轮立刻意识到"再调没用 → 该 finish 了"
        val dedupKey = makeDedupKey(action.tool, action.args)
        val cachedResult = executedTools[dedupKey]
        val toolResult = if (cachedResult != null) {
            Log.w(TAG, "去重命中: tool=${action.tool} args=${gson.toJson(action.args).take(120)} → 复用首次结果")
            cachedResult.copy(
                text = "${cachedResult.text}\n（重复调用：本工具+参数已在本任务内调用过，结果未变。请基于此结果立即调用 finish。）"
            )
        } else {
            // v4: 带重试的工具执行 — 仅对 TRANSIENT 错误重试，PERMANENT 错误直接返回
            executeToolWithRetry(action.tool, action.args)
        }
        // 仅成功且非去重命中的真实结果进入缓存（失败结果不缓存，让 LLM 下轮可重试）
        if (cachedResult == null && toolResult != null && !toolResult.isError) {
            executedTools[dedupKey] = toolResult
        }
        val isError = toolResult?.isError ?: true
        val resultText = toolResult?.text ?: "错误: 工具执行失败"

        toolExecutionCallback?.onToolResult(action.tool, resultText, isError, toolResult?.serverId, toolResult?.invokeResult)
        // 透传系统 extra（LLM 不可见的元数据）
        if (!toolResult?.extra.isNullOrEmpty()) {
            toolExecutionCallback?.onToolExtra(action.tool, toolResult!!.extra)
        }
        allToolCalls.add(ResponseToolCall(
            id = callId, name = action.tool, arguments = gson.toJson(action.args),
            result = resultText, isSuccess = !isError
        ))

        // 登记部分产出：成功且有内容的工具调用结果进入资产清单
        // - 失败不进资产（避免脏数据污染下轮 replan）
        // - 空结果（isEmpty=true）不进资产（无信息量）
        // - confidence 依据 resultText 长度启发式
        if (!isError && toolResult?.isEmpty != true && resultText.isNotBlank()) {
            recordPartialOutput(
                toolName = action.tool,
                args = action.args,
                result = toolResult,
                iteration = iteration
            )
        }

        // 空结果使用占位符，避免发送无意义内容给 LLM
        // MCP 工具结果智能压缩：解析 JSON → 过滤无用字段 → 截断长内容 → 控制总量
        // 仅压缩 messageHistory 中的文本，reActSteps/allToolCalls 仍保留完整结果
        val rawHistoryText = if (toolResult?.isEmpty == true) "执行成功（无返回内容）" else resultText
        val historyText = if (toolResult?.isEmpty != true && resultText.length > resultCompressor.maxResultChars) {
            resultCompressor.compress(resultText, action.tool)
        } else {
            rawHistoryText
        }
        messageHistory.addMessage(APIMessage(role = "tool", content = historyText, toolCallId = callId))

        // 快照去重：新 UI 树/截图使旧的过期，节省上下文 token
        messageHistory.invalidateOlderSnapshots(action.tool)

        history.add(DAGIterationRecord(
            iteration = iteration,
            nodes = listOf(ToolCallNode("single", action.tool, action.args)),
            results = mapOf("single" to ToolNodeOutput(
                nodeId = "single", result = resultText, isError = isError,
                output = toolResult?.structured ?: emptyMap(),
                durationMs = 0
            ))
        ))

        reActSteps.add(ReActStep(
            index = iteration, thought = llmResult.content ?: "",
            action = AgentAction.ToolCall(action.tool, action.args),
            observation = resultText,
            durationMs = 0
        ))

        stateMachine.transition(SubAgentEvent.ReviewComplete(
            ReviewDecision.Continue(if (isError) "工具执行失败: $resultText" else "")
        ))
    }

    /**
     * v4: 带重试的工具执行
     *
     * 对 TRANSIENT 错误（网络超时、5xx、RateLimit）按 ToolRetryPolicy 指数退避重试，
     * PERMANENT 错误（Auth、参数错误、工具不存在）直接返回。
     * 连续失败超限时停止重试，让 LLM 换策略。
     */
    private suspend fun executeToolWithRetry(
        toolName: String,
        args: Map<String, Any?>
    ): ToolExecuteResult {
        var lastResult: ToolExecuteResult? = null
        var lastException: Exception? = null

        for (attempt in 0..toolRetryPolicy.maxRetries) {
            try {
                val result = if (tracer != null) {
                    tracer.trace("tool:$toolName", kind = com.example.chat.core.agent.infra.trace.SpanKind.TOOL_CALL, attributes = mapOf(
                        "toolName" to toolName,
                        "sessionId" to task.sessionId,
                        "retryAttempt" to attempt
                    )) {
                        toolExecutor.execute(toolName, args, task.sessionId)
                    }
                } else {
                    toolExecutor.execute(toolName, args, task.sessionId)
                }

                // 成功 → 重置连续失败计数，返回结果
                if (!result.isError) {
                    toolConsecutiveFailures.remove(toolName)
                    return result
                }

                lastResult = result
                // 错误分类：PERMANENT → 不重试，TRANSIENT → 继续重试
                val errorClass = classifyToolError(result.text)
                if (errorClass == ToolErrorClass.PERMANENT) {
                    Log.w(TAG, "工具 $toolName 返回 PERMANENT 错误，不重试: ${result.text.take(100)}")
                    toolConsecutiveFailures[toolName] = (toolConsecutiveFailures[toolName] ?: 0) + 1
                    return result
                }

                // 连续失败超限 → 停止重试，让 LLM 换策略
                val consecutiveCount = (toolConsecutiveFailures[toolName] ?: 0) + 1
                if (consecutiveCount >= toolRetryPolicy.consecutiveFailureLimit) {
                    Log.w(TAG, "工具 $toolName 连续失败 $consecutiveCount 次达上限，停止重试让 LLM 换策略")
                    toolConsecutiveFailures[toolName] = consecutiveCount
                    return result
                }

                // TRANSIENT 错误且还有重试次数 → 退避等待后重试
                if (attempt < toolRetryPolicy.maxRetries) {
                    val backoffMs = toolRetryPolicy.backoffMs(attempt)
                    Log.i(TAG, "工具 $toolName TRANSIENT 错误 (attempt ${attempt + 1}/${toolRetryPolicy.maxRetries})，${backoffMs}ms 后重试")
                    delay(backoffMs)
                } else {
                    // 重试用尽，记录连续失败
                    toolConsecutiveFailures[toolName] = consecutiveCount
                    Log.w(TAG, "工具 $toolName 重试 ${toolRetryPolicy.maxRetries} 次后仍失败")
                }
            } catch (e: Exception) {
                lastException = e
                // 异常分类
                if (!isRetriableException(e)) {
                    Log.w(TAG, "工具 $toolName 抛出 PERMANENT 异常，不重试: ${e.message?.take(100)}")
                    toolConsecutiveFailures[toolName] = (toolConsecutiveFailures[toolName] ?: 0) + 1
                    return ToolExecuteResult(
                        text = "错误: ${e.message ?: e.javaClass.simpleName}",
                        isError = true
                    )
                }

                // 可重试异常
                val consecutiveCount = (toolConsecutiveFailures[toolName] ?: 0) + 1
                if (consecutiveCount >= toolRetryPolicy.consecutiveFailureLimit) {
                    Log.w(TAG, "工具 $toolName 连续异常 $consecutiveCount 次达上限，停止重试")
                    toolConsecutiveFailures[toolName] = consecutiveCount
                    return ToolExecuteResult(
                        text = "错误: ${e.message ?: e.javaClass.simpleName}",
                        isError = true
                    )
                }

                if (attempt < toolRetryPolicy.maxRetries) {
                    val backoffMs = toolRetryPolicy.backoffMs(attempt)
                    Log.i(TAG, "工具 $toolName 可重试异常 (attempt ${attempt + 1}/${toolRetryPolicy.maxRetries})，${backoffMs}ms 后重试: ${e.message?.take(80)}")
                    delay(backoffMs)
                } else {
                    toolConsecutiveFailures[toolName] = consecutiveCount
                    Log.w(TAG, "工具 $toolName 重试 ${toolRetryPolicy.maxRetries} 次后仍异常: ${e.message?.take(100)}")
                }
            }
        }

        // 所有重试耗尽，返回最后一次结果或异常
        if (lastResult != null) return lastResult
        return ToolExecuteResult(
            text = "错误: ${lastException?.message ?: "工具执行失败（重试耗尽）"}",
            isError = true
        )
    }

    /**
     * v4: 工具错误分类
     *
     * TRANSIENT: 可重试的临时错误（网络、超时、服务端临时故障）
     * PERMANENT: 不可重试的永久错误（认证、参数、逻辑错误）
     */
    private fun classifyToolError(errorText: String): ToolErrorClass {
        val lower = errorText.lowercase()
        // PERMANENT 错误特征
        val permanentPatterns = listOf(
            "auth", "unauthorized", "forbidden", "401", "403",
            "invalid", "参数错误", "参数无效", "not found", "404",
            "contextlengthexceeded", "context_length_exceeded",
            "工具不存在", "unknown tool", "tool not found",
            "permission denied", "权限"
        )
        for (pattern in permanentPatterns) {
            if (lower.contains(pattern)) return ToolErrorClass.PERMANENT
        }
        // 默认为 TRANSIENT（网络超时、5xx、RateLimit 等临时错误）
        return ToolErrorClass.TRANSIENT
    }

    /**
     * v4: 判断异常是否可重试
     *
     * 可重试：网络异常、超时、IOException
     * 不可重试：Auth、参数错误、CancellationException
     */
    private fun isRetriableException(e: Exception): Boolean {
        // 协程取消不重试
        if (e is kotlinx.coroutines.CancellationException) return false
        // 常见可重试异常
        return e is java.io.IOException ||
            e is java.net.SocketTimeoutException ||
            e is java.net.ConnectException ||
            e is java.util.concurrent.TimeoutException ||
            e::class.simpleName?.contains("Timeout") == true ||
            e::class.simpleName?.contains("IOException") == true
    }

    private suspend fun executeDAGTools(
        action: SubAgentAction.ExecuteDAG,
        iteration: Int,
        llmResult: LLMCaller.LLMCallResult,
        parentStepIndex: Int,
        callback: AgentCallback?
    ) {
        // iteration 是 0-based，显示时 +1 更友好
        Log.d(TAG, "迭代 ${iteration + 1}: DAG ${action.nodes.size} 节点")

        val callId = "call_${UUID.randomUUID().toString().take(8)}"
        val originalToolCalls = llmResult.toolCalls
        val isMultiToolCall = originalToolCalls != null && originalToolCalls.size > 1

        // 始终从 decoded nodes 重建 clean tool_calls，防止 malformed JSON args 进入 history 导致 HTTP 400
        val cleanToolCalls = if (isMultiToolCall) {
            action.nodes.mapIndexed { i, node ->
                ToolCall(
                    id = originalToolCalls!!.getOrNull(i)?.id ?: "call_${UUID.randomUUID().toString().take(8)}",
                    type = "function",
                    function = ToolCallFunction(name = node.tool, arguments = gson.toJson(node.args))
                )
            }
        } else {
            listOf(ToolCall(
                id = originalToolCalls?.firstOrNull()?.id ?: callId,
                type = "function",
                function = ToolCallFunction(
                    name = "execute_tools",
                    arguments = gson.toJson(mapOf("tools" to action.nodes.map { node ->
                        mapOf("id" to node.id, "tool" to node.tool, "args" to node.args, "depends_on" to node.dependsOn)
                    }))
                )
            ))
        }

        messageHistory.addMessage(APIMessage(
            role = "assistant", content = llmResult.content,
            toolCalls = cleanToolCalls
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
                // 登记 DAG 中成功的工具产出
                if (!output.isError && output.result.isNotBlank() && !output.isEmpty) {
                    recordDAGPartialOutput(
                        toolName = node.tool,
                        args = node.args,
                        resultText = output.result,
                        iteration = iteration
                    )
                    // 同步登记到去重缓存：DAG 内成功执行过的工具+参数下次（包括下一轮单工具调用）
                    // 命中即复用，配合 executeSingleTool 的拦截构成完整保护
                    val dedupKey = makeDedupKey(node.tool, node.args)
                    if (!executedTools.containsKey(dedupKey)) {
                        executedTools[dedupKey] = ToolExecuteResult(
                            text = output.result,
                            isError = output.isError,
                            isEmpty = output.isEmpty,
                        )
                    }
                }
            }
        }

        val dagSummary = buildDAGResultSummary(action.nodes, dagResult.nodeOutputs)

        if (isMultiToolCall) {
            for ((index, tc) in cleanToolCalls.withIndex()) {
                val nodeId = action.nodes.getOrNull(index)?.id ?: "tc_$index"
                val output = dagResult.nodeOutputs[nodeId]
                val resultText = output?.result ?: "无结果"
                val toolName = action.nodes.getOrNull(index)?.tool ?: ""
                // 空结果使用占位符，避免发送无意义内容给 LLM
                // MCP 工具结果智能压缩：仅压缩 messageHistory，不影响 reActSteps/allToolCalls
                val rawHistoryText = if (output?.isEmpty == true) "执行成功（无返回内容）" else resultText
                val historyText = if (output?.isEmpty != true && resultText.length > resultCompressor.maxResultChars) {
                    resultCompressor.compress(resultText, toolName)
                } else {
                    rawHistoryText
                }
                messageHistory.addMessage(APIMessage(
                    role = "tool", content = historyText,
                    toolCallId = tc.id
                ))
            }
        } else {
            // execute_tools 单工具调用：dagSummary 通常较短，但安全起见也压缩
            val compressedSummary = if (dagSummary.length > resultCompressor.maxResultChars) {
                resultCompressor.compress(dagSummary, action.nodes.firstOrNull()?.tool ?: "")
            } else {
                dagSummary
            }
            messageHistory.addMessage(APIMessage(
                role = "tool", content = compressedSummary,
                toolCallId = cleanToolCalls.first().id
            ))
        }

        history.add(DAGIterationRecord(iteration = iteration, nodes = action.nodes, results = dagResult.nodeOutputs))

        reActSteps.add(ReActStep(
            index = iteration, thought = llmResult.content ?: "",
            action = AgentAction.ToolCall("execute_tools", mapOf("tools" to action.nodes.map { it.tool })),
            observation = dagSummary,
            durationMs = 0
        ))

        val reviewDecision = when (val verdict = reviewer.review(dagResult, history, iteration)) {
            is com.example.chat.core.agent.sub.ReviewVerdict.Continue -> ReviewDecision.Continue(verdict.feedback)
            is com.example.chat.core.agent.sub.ReviewVerdict.Replan -> {
                messageHistory.addMessage(APIMessage(role = "user", content = "审阅反馈: ${verdict.reason}\n请调整策略重试。"))
                history.lastOrNull()?.let { record ->
                    history[history.lastIndex] = record.copy(reviewFeedback = verdict.reason)
                }
                if (enableCheckpoint) {
                    checkpointManager.saveCheckpoint(
                        taskId = taskId, iteration = iteration, state = stateMachine.currentState,
                        messageHistory = messageHistory.getMessages(),
                        toolResults = dagResult.nodeOutputs, tokensUsed = totalTokens
                    )
                }
                ReviewDecision.Replan(verdict.reason)
            }
        }

        stateMachine.transition(SubAgentEvent.ReviewComplete(reviewDecision))
    }

    /**
     * 执行 AskUser：向用户提问并等待回复
     *
     * 流程：
     * 1. 记录 assistant 的 ask_user 工具调用到消息历史
     * 2. 暂停超时计时（用户思考时间不算执行超时）
     * 3. 调用 HumanAssistManager 挂起等待用户回复
     * 4. 恢复超时计时
     * 5. 记录用户回复到消息历史
     * 6. 状态机通过 ReviewComplete.Continue 从 EXECUTING 转回 PLANNING
     *
     * v4 修复：
     * - AskUser 等待期间暂停超时计时，避免用户思考时间被算入执行超时
     * - AskUser 超时后优雅退出（标记 WAITING_USER + 返回部分成果），
     *   而非静默继续让 LLM 瞎猜
     *
     * 注意：跳过 REVIEWING 阶段（AskUser 不需要审阅），
     * ReviewComplete.Continue 会从 EXECUTING 直接转到 PLANNING（状态机已支持）。
     */
    private suspend fun executeAskUser(
        question: String,
        options: List<String>,
        context: String
    ) {
        Log.d(TAG, "AskUser: ${question.take(100)}")

        val callId = "call_${UUID.randomUUID().toString().take(8)}"

        // 记录 assistant 的 ask_user 工具调用
        messageHistory.addMessage(APIMessage(
            role = "assistant",
            content = "",
            toolCalls = listOf(ToolCall(
                id = callId,
                type = "function",
                function = ToolCallFunction(
                    name = "ask_user",
                    arguments = gson.toJson(mapOf(
                        "question" to question,
                        "options" to options,
                        "context" to context
                    ))
                )
            ))
        ))

        // v4: 暂停超时计时 — 用户思考时间不算执行超时
        val ctxBefore = stateMachine.getContext()
        if (!ctxBefore.isPaused) {
            stateMachine.updateContextFromPause(ctxBefore.enterPause())
            Log.d(TAG, "AskUser: 超时计时已暂停 (已暂停 ${ctxBefore.totalPausedMs}ms)")
        }

        // 调用 HumanAssistManager 挂起等待用户回复
        val userResponse = HumanAssistManager.askUser(
            sessionId = task.sessionId,
            reason = AskUserReason.AGENT_ASK,
            question = question,
            options = options,
            context = context
        )

        // v4: 恢复超时计时
        val ctxAfter = stateMachine.getContext()
        if (ctxAfter.isPaused) {
            stateMachine.updateContextFromPause(ctxAfter.exitPause())
            Log.d(TAG, "AskUser: 超时计时已恢复 (累计暂停 ${ctxAfter.totalPausedMs}ms)")
        }

        // v4: AskUser 超时/被拒后优雅退出，而非静默继续
        if (userResponse == null) {
            Log.w(TAG, "AskUser: 用户未回复（超时、跳过或配额耗尽），标记 WAITING_USER 优雅退出")
            // 记录到消息历史，让 LLM 知道等待失败
            messageHistory.addMessage(APIMessage(
                role = "tool",
                content = "用户未回复。任务暂停等待用户输入。",
                toolCallId = callId
            ))
            // 标记终止原因为 WAITING_USER，保留部分成果
            terminationReason = TerminationReason.WAITING_USER
            // 不走 ReviewComplete.Continue（不浪费步数），直接终止
            stateMachine.tryTransition(SubAgentEvent.Fail(
                RuntimeException("等待用户输入超时或配额耗尽")
            ))
            return
        }

        // 记录用户回复到消息历史
        messageHistory.addMessage(APIMessage(
            role = "tool",
            content = userResponse,
            toolCallId = callId
        ))

        // 记录到执行历史
        val iteration = stateMachine.getContext().iteration
        history.add(DAGIterationRecord(
            iteration = iteration,
            nodes = listOf(ToolCallNode("ask_user", "ask_user", mapOf("question" to question))),
            results = mapOf("ask_user" to ToolNodeOutput("ask_user", userResponse, false))
        ))

        reActSteps.add(ReActStep(
            index = iteration,
            thought = "向用户提问: $question",
            action = AgentAction.AskUser(question, options, context),
            observation = userResponse,
            durationMs = 0
        ))

        allToolCalls.add(ResponseToolCall(
            id = callId, name = "ask_user",
            arguments = gson.toJson(mapOf("question" to question, "options" to options)),
            result = userResponse, isSuccess = true
        ))

        // 状态机：EXECUTING → PLANNING（通过 ReviewComplete.Continue，跳过 REVIEWING）
        stateMachine.transition(SubAgentEvent.ReviewComplete(
            ReviewDecision.Continue("")
        ))
    }

    private fun checkTerminationConditions(): TerminationReason? {
        val reason = stateMachine.checkShouldTerminate()

        // v4: 对 MAX_ITERATIONS 做步数弹性扩展
        // 对 TIMEOUT 做时间弹性扩展（如果近期有进展，延长超时）
        // 注意：BUDGET_EXHAUSTED 不再由 shouldTerminate() 返回（上下文由 MessageHistoryManager 压缩管理）
        when (reason) {
            TerminationReason.MAX_ITERATIONS -> {
                // 检查是否还能扩展步数
                if (extensionCount >= BudgetExtension.MAX_EXTENSIONS) return reason

                // 检查最近步骤是否有进展
                if (hasRecentProgress()) {
                    extensionCount++
                    extendBudget(BudgetExtension.EXTENSION_STEPS)
                    // v4: 步数扩展同时扩展超时时间
                    extendTimeout(BudgetExtension.TIME_EXTENSION_MS)
                    Log.i(TAG, "预算扩展 #$extensionCount: +${BudgetExtension.EXTENSION_STEPS} 步 +${BudgetExtension.TIME_EXTENSION_MS / 1000}s (检测到进展)")
                    return null  // 不终止，继续执行
                }
                return reason  // 无进展，正常终止
            }
            TerminationReason.TIMEOUT -> {
                // v4: 超时弹性扩展 — 如果近期有进展，延长超时时间
                if (timeExtensionCount >= BudgetExtension.MAX_TIME_EXTENSIONS) return reason
                if (hasRecentProgress()) {
                    timeExtensionCount++
                    extendTimeout(BudgetExtension.TIME_EXTENSION_MS)
                    Log.i(TAG, "超时扩展 #$timeExtensionCount: +${BudgetExtension.TIME_EXTENSION_MS / 1000}s (检测到进展)")
                    return null  // 不终止，继续执行
                }
                return reason  // 无进展，正常终止
            }
            else -> return reason
        }
    }

    /**
     * 检查最近 N 步是否有有效进展（窗口大小由 SubAgentExecutionUtils.PROGRESS_WINDOW 定义）
     *
     * 进展定义：至少有 1 个成功的工具调用
     */
    private fun hasRecentProgress(): Boolean =
        SubAgentExecutionUtils.hasRecentProgress(reActSteps)

    /**
     * 扩展步数预算
     */
    private fun extendBudget(additionalSteps: Int) {
        val ctx = stateMachine.getContext()
        val newMax = ctx.maxIterations + additionalSteps
        stateMachine.updateMaxIterations(newMax)
    }

    /**
     * v4: 扩展超时时间
     */
    private fun extendTimeout(additionalMs: Long) {
        val ctx = stateMachine.getContext()
        val newTimeout = ctx.timeoutMs + additionalMs
        stateMachine.updateContextFromPause(ctx.copy(timeoutMs = newTimeout))
        Log.i(TAG, "超时更新: ${ctx.timeoutMs / 1000}s → ${newTimeout / 1000}s")
    }

    private fun checkBudgetAndWarn() {
        val context = stateMachine.getContext()
        budgetController.getBudgetWarning(context)?.let { Log.w(TAG, it.message) }
        budgetController.logBudgetCheck(context)
    }

    private fun handleTermination(reason: TerminationReason) {
        val event = when (reason) {
            TerminationReason.MAX_ITERATIONS -> SubAgentEvent.MaxIterationsReached(stateMachine.getContext().iteration)
            TerminationReason.BUDGET_EXHAUSTED -> SubAgentEvent.BudgetExhausted(totalTokens, task.contextBudget)
            TerminationReason.TIMEOUT -> {
                // 修复历史：之前硬编码 60_000L，导致 Timeout 事件中的 timeoutMs
                // 与实际 task.timeoutMs 不一致，日志/审计不可信。改用 context 字段。
                val ctx = stateMachine.getContext()
                SubAgentEvent.Timeout(System.currentTimeMillis() - ctx.startTime, ctx.timeoutMs)
            }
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
            messageHistory.clear()
            messageHistory.addMessages(latestCheckpoint.messageHistory, autoCompress = false)
            totalTokens = latestCheckpoint.tokensUsed
            stateMachine.transition(SubAgentEvent.CheckpointRestored(latestCheckpoint))
        } else {
            stateMachine.transition(SubAgentEvent.RecoveryFailed(RuntimeException("检查点恢复失败")))
        }
    }

    private fun buildFinalResult(startTime: Long): SubAgentResult =
        buildFinalResult(startTime, terminationReason)

    /**
     * 构建最终结果（允许外部指定终止原因）
     *
     * 用于 spawner 外层超时兜底：协程被取消时仍可读取本执行器已累积的
     * history/allToolCalls/reActSteps/totalTokens，把"已发生但未完成"的状态
     * 完整地交给编排器走续跑路径（NEEDS_MORE_STEPS），而不是丢弃为 tokens=0。
     */
    fun snapshotPartialResult(reason: TerminationReason): SubAgentResult =
        buildFinalResult(System.currentTimeMillis(), reason)

    private fun buildFinalResult(startTime: Long, reason: TerminationReason?): SubAgentResult {
        // 保留传入原因（用于超时快照），不修改实例字段以免影响后续逻辑
        val effectiveReason = reason ?: terminationReason
        val success = effectiveReason == TerminationReason.FINISHED

        val termination = classifyTermination(effectiveReason)
        val completionRatio = computeCompletionRatio()
        val failure = if (!success) buildFailureFor(effectiveReason) else null

        val structuredOutput = aggregateStructuredOutput(history)
        if (structuredOutput.isNotEmpty()) {
            val topKeys = structuredOutput.keys.filter { it != "_byTool" }
            Log.d(TAG, "结构化 output keys=$topKeys (顶层提升), 旁路工具=${(structuredOutput["_byTool"] as? Map<*, *>)?.keys}")
        }

        return SubAgentResult(
            summary = finishAnswer ?: buildPartialSummary(history),
            output = structuredOutput,
            toolCalls = allToolCalls,
            steps = reActSteps,
            tokensUsed = totalTokens,
            success = success,
            agentIndex = agentIndex,
            termination = termination,
            // v3：失败时携带部分产出与失败详情
            partialOutputs = partialOutputs.toList(),
            failure = failure,
            completionRatio = completionRatio
        )
    }

    /**
     * 计算完成度：reActSteps 中成功 observation 的比例
     *
     * 算法：成功 observation 计数 / 总 observation 计数
     * - 空 steps → 0.0
     * - 全成功 → 1.0
     */
    private fun computeCompletionRatio(): Float {
        if (reActSteps.isEmpty()) return 0.0f
        val successCount = reActSteps.count { step ->
            val obs = step.observation
            obs != null && obs.isNotBlank() && !com.example.chat.core.agent.infra.ObservationUtils.isErrorObservation(obs)
        }
        return successCount.toFloat() / reActSteps.size
    }

    /**
     * 构造失败描述：基于最近失败原因分类
     */
    private fun buildFailureFor(reason: TerminationReason?): SubAgentFailure {
        val classifier = FailureClassifier()
        val lastErrorStep = reActSteps.lastOrNull {
            com.example.chat.core.agent.infra.ObservationUtils.isErrorObservation(it.observation)
        }
        val lastErrorText = lastErrorStep?.observation
        val recentObs = reActSteps.takeLast(3).mapNotNull { it.observation }

        // 1) 优先从最近错误步骤中尝试匹配工具名（基于 ReActStep.action）
        val lastToolName = (lastErrorStep?.action as? AgentAction.ToolCall)?.tool
        return if (lastToolName != null && lastErrorText != null) {
            classifier.classifyToolFailure(
                toolName = lastToolName,
                failedAtIteration = lastErrorStep.index,
                throwable = null,
                resultText = lastErrorText
            )
        } else {
            classifier.classifySubAgentStuck(
                agentIndex = agentIndex,
                failedAtIteration = stateMachine.getContext().iteration,
                recentObservations = recentObs
            )
        }
    }

    /**
     * 登记单工具调用的部分产出
     */
    private fun recordPartialOutput(
        toolName: String,
        args: Map<String, Any?>,
        result: com.example.chat.core.agent.tool.ToolExecuteResult,
        iteration: Int
    ) {
        val key = nextOutputKey(toolName)
        val value = extractOutputValue(result)
        val confidence = computeConfidence(result.text)
        partialOutputs.add(
            PartialOutput(
                key = key,
                value = value,
                source = "step${iteration}_$toolName",
                toolName = toolName,
                confidence = confidence,
                reusable = !isLikelyToBeDirty(result.text, args)
            )
        )
    }

    /**
     * 登记 DAG 中单个工具调用的部分产出
     */
    private fun recordDAGPartialOutput(
        toolName: String,
        args: Map<String, Any?>,
        resultText: String,
        iteration: Int
    ) {
        val key = nextOutputKey(toolName)
        val confidence = computeConfidence(resultText)
        partialOutputs.add(
            PartialOutput(
                key = key,
                value = resultText,
                source = "step${iteration}_$toolName",
                toolName = toolName,
                confidence = confidence,
                reusable = !isLikelyToBeDirty(resultText, args)
            )
        )
    }

    /**
     * 生成自增的产出键（如 searchWeb / searchWeb_#1 / searchWeb_#2）
     */
    private fun nextOutputKey(toolName: String): String {
        val counter = outputKeyCounters.getOrDefault(toolName, 0)
        outputKeyCounters[toolName] = counter + 1
        return PartialOutput.keyFor(toolName, counter)
    }

    /**
     * 从工具结果中提取最可能作为「结构化产出」的值
     *
     * 优先级：result.text > result.extra 中的非内部字段
     */
    private fun extractOutputValue(result: com.example.chat.core.agent.tool.ToolExecuteResult): Any? {
        val text = result.text
        if (text.isNotBlank()) return text
        // extra 中的字段优先（系统结构化数据）
        return result.extra["message"] ?: result.extra["data"]
    }

    /**
     * 启发式：根据 result 文本长度估计 confidence
     *
     * - 太短（< 20 字符）→ confidence 较低（可能只是状态码）
     * - 适中（20~500）→ 高
     * - 很长（> 2000）→ 略降（可能是 LLM 在那里自言自语）
     */
    private fun computeConfidence(resultText: String): Float = when {
        resultText.length < 20 -> 0.5f
        resultText.length <= 2000 -> 0.9f
        else -> 0.8f
    }

    /**
     * 启发式：结果是否可能为「脏数据」
     *
     * 保守起见仅在明确可疑时返回 true：
     * - 含错误前缀但 isError=false（异常路径）
     * - 含 STUCK 关键词
     * - 含"部分失败"等可疑文案
     */
    private fun isLikelyToBeDirty(resultText: String, @Suppress("UNUSED_PARAMETER") args: Map<String, Any?>): Boolean {
        val lower = resultText.lowercase()
        return lower.startsWith("错误") ||
            lower.contains("stuck") ||
            lower.contains("部分失败") ||
            lower.contains("invalid")
    }

    /**
     * 分类终止类型
     */
    private fun classifyTermination(): SubAgentTermination =
        classifyTermination(terminationReason)

    /**
     * 分类终止类型（允许外部指定原因）
     *
     * 修复：TIMEOUT 不再一律 STUCK。如果最近 PROGRESS_WINDOW 步内有成功工具调用，
     * 说明子 agent 仍在推进中，外层超时只是"还没跑完"，应归为 NEEDS_MORE_STEPS
     * 让编排器走续跑路径（ContinuationManager 缓存 steps，下一轮注入 prompt）。
     * 真正卡死（无进展）才归为 STUCK。
     */
    private fun classifyTermination(reason: TerminationReason?): SubAgentTermination {
        return when (reason) {
            TerminationReason.FINISHED -> SubAgentTermination.SUCCEEDED
            TerminationReason.MAX_ITERATIONS -> {
                // 步数耗尽 + 已达最大扩展 → 判断是 NEEDS_MORE 还是 STUCK
                if (hasRecentProgress()) SubAgentTermination.NEEDS_MORE_STEPS
                else SubAgentTermination.STUCK
            }
            TerminationReason.BUDGET_EXHAUSTED -> {
                if (hasRecentProgress()) SubAgentTermination.NEEDS_MORE_STEPS
                else SubAgentTermination.STUCK
            }
            TerminationReason.TIMEOUT -> {
                if (hasRecentProgress()) SubAgentTermination.NEEDS_MORE_STEPS
                else SubAgentTermination.STUCK
            }
            TerminationReason.WAITING_USER -> SubAgentTermination.WAITING_USER
            TerminationReason.ERROR, TerminationReason.CANCELLED -> SubAgentTermination.FAILED
            TerminationReason.ESCALATED -> SubAgentTermination.NEEDS_MORE_STEPS
            null -> {
                if (history.isNotEmpty()) SubAgentTermination.SUCCEEDED
                else SubAgentTermination.FAILED
            }
        }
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
                }.filter { it.tool.isNotBlank() }

                if (nodes.isNotEmpty()) {
                    SubAgentAction.ExecuteDAG(nodes)
                } else {
                    // 基础解析产生空节点 — 使用 ExecuteToolsTool 的鲁棒解析（修复畸形 JSON、逐对象提取等）
                    Log.w(TAG, "execute_tools 基础解析产生空节点，尝试鲁棒解析")
                    val robustAction = ExecuteToolsTool(gson).decode(first.function.arguments)
                    SubAgentAction.ExecuteDAG(robustAction.nodes)
                }
            } catch (e: Exception) {
                Log.w(TAG, "execute_tools 解析失败: ${e.message}")
                SubAgentAction.ExecuteDAG(emptyList())
            }
        }

        if (funcName == "finish") {
            return try {
                val args = parseArgs(first.function.arguments)
                val rawAnswer = args["answer"] as? String ?: "任务完成"
                // 清洗：LLM 偶尔把 <tool_call>...</tool_call> 框架当 answer 字面值写进来。
                // 若清洗后为空（如 <tool_call></tool_call>），回退到 textContent 或占位文本，
                // 避免空标签向上传播污染 finalAnswer。
                val cleaned = com.example.chat.core.agent.infra.ObservationUtils
                    .stripInternalLabels(rawAnswer)
                val effective = cleaned.ifBlank { textContent?.takeIf { it.isNotBlank() } ?: "任务完成" }
                SubAgentAction.Finish(effective)
            } catch (e: Exception) {
                SubAgentAction.Finish(textContent ?: "任务完成")
            }
        }

        if (funcName == "ask_user") {
            return try {
                SubAgentAskUserTool(gson).decode(first.function.arguments)
            } catch (e: Exception) {
                Log.w(TAG, "ask_user 解析失败: ${e.message}")
                SubAgentAction.AskUser(question = textContent ?: "需要您的输入")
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

    private fun parseArgs(argsJson: String): Map<String, Any?> =
        SubAgentExecutionUtils.parseArgs(gson, argsJson)

    private fun describeAction(action: SubAgentAction): String =
        SubAgentExecutionUtils.describeAction(action)

    private fun buildDAGResultSummary(nodes: List<ToolCallNode>, outputs: Map<String, ToolNodeOutput>): String =
        SubAgentExecutionUtils.buildDAGResultSummary(nodes, outputs)

    private fun aggregateStructuredOutput(history: List<DAGIterationRecord>): Map<String, Any?> =
        SubAgentExecutionUtils.aggregateStructuredOutput(history)

    private fun buildPartialSummary(history: List<DAGIterationRecord>): String =
        SubAgentExecutionUtils.buildPartialSummary(history)

    /**
     * 生成同子 agent 内的工具调用去重 key。
     *
     * 规范化：args 的键按字典序排序后再 toJson，确保 `{"a":1,"b":2}` 与 `{"b":2,"a":1}`
     * 视为同一调用。仅用于内存去重缓存，不参与跨进程持久化，无安全敏感性。
     */
    private fun makeDedupKey(toolName: String, args: Map<String, Any?>): String {
        val sortedArgs = args.toSortedMap()
        return "$toolName::${gson.toJson(sortedArgs)}"
    }

}