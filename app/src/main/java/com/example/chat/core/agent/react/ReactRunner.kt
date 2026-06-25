package com.example.chat.core.agent.react

import android.util.Log
import com.example.chat.core.agent.context.ToolCallRecord
import com.example.chat.core.agent.context.ContextBudgetCalculator
import com.example.chat.core.agent.humanassist.AskUserReason
import com.example.chat.core.agent.humanassist.FailureDetector
import com.example.chat.core.agent.humanassist.HumanAssistManager
import com.example.chat.core.agent.infra.CompressedContext
import com.example.chat.core.agent.infra.ContextCompressor
import com.example.chat.core.agent.infra.ObservationUtils
import com.example.chat.core.agent.model.AgentInput
import com.example.chat.core.agent.model.AgentOutput
import com.example.chat.core.agent.model.config.AgentConfig
import com.example.chat.core.agent.model.config.TerminateReason
import com.example.chat.core.agent.model.config.TerminationDetector
import com.example.chat.core.agent.prompt.EphemeralLayerInjector
import com.example.chat.core.agent.prompt.SystemPromptAssembler
import com.example.chat.core.agent.skill.SkillDefinition
import com.example.chat.core.agent.skill.SkillInjector
import com.example.chat.core.agent.skill.SkillRegistry
import com.example.chat.core.agent.skill.SkillScope
import com.example.chat.core.agent.tool.DelegateTasksScheduler
import com.example.chat.core.agent.tool.ToolDispatcher
import com.example.chat.core.agent.tool.ToolReflector
import com.example.chat.core.agent.tool.ToolRegistry
import com.example.chat.core.agent.tool.artifact.ToolInterceptorChain
import com.example.chat.core.agent.tool.builtin.BuiltinToolDefinitions
import com.example.chat.core.agent.tool.builtin.BuiltinToolNames
import com.example.chat.core.agent.tool.dsl.ToolSchema
import com.example.chat.core.llm.ContextWindowGuard
import com.example.chat.core.llm.LLMCaller
import com.example.chat.core.memory.SlidingWindowMemory
import com.example.chat.core.role.ModelContextWindowMap
import com.example.chat.infra.event.ContextUsageBus
import com.example.chat.core.protocol.APIMessage
import com.example.chat.core.protocol.ToolCall
import com.example.chat.core.protocol.ToolDefinition
import com.example.chat.core.response.ResponseGenerator
import com.example.chat.core.response.ResponseToolCall
import com.google.gson.Gson
import com.google.gson.JsonObject
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton

/**
 * ReAct 单循环引擎（Hermes 风格 ReAct）。
 *
 * - **没有 plan-then-execute 两阶段**：每轮 LLM 自己决定下一步（finish / 工具 / delegate / ask_user）
 * - **没有 SubAgent 包装**：所有工具直接由 ReactRunner 持有的 ToolDispatcher 执行
 * - **没有 submit_execution_plan 截断重试**：单工具调用截断 LLM 自然会重试
 * - **没有 subagent orchestrator 层**：单层 ReAct 循环 + delegate_tasks 工具实现并行委派
 */
@Singleton
class ReactRunner @Inject constructor(
    private val llmCaller: LLMCaller,
    private val toolRegistry: ToolRegistry,
    private val skillRegistry: SkillRegistry,
    private val toolDispatcher: ToolDispatcher,
    private val toolInterceptorChain: ToolInterceptorChain,
    private val systemPromptAssembler: SystemPromptAssembler,
    private val ephemeralLayerInjector: EphemeralLayerInjector,
    private val contextCompressor: ContextCompressor,
    private val gson: Gson,
    private val agentConfigLoader: com.example.chat.core.agent.config.AgentConfigLoader,
    private val preferencesStorage: com.example.chat.infra.storage.PreferencesStorage,
    private val slidingWindowMemory: SlidingWindowMemory,
    private val contextUsageBus: ContextUsageBus,
    private val toolReflector: ToolReflector,
    /** P1 协议化重构:长输出落盘 + 协议化,注入在 sanitize 之前 */
    private val observationEnricher: com.example.chat.core.agent.infra.ObservationEnricher
) {
    companion object {
        private const val TAG = "ReactRunner"
        private const val FLOW_TAG = "AgentFlow"

        /** 注入到 LLM 的历史对话条数（约 10 轮完整 user/assistant） */
        private const val HISTORY_INJECT_LIMIT = 20
    }

    private val skillInjector = SkillInjector()
    private val delegateScheduler = DelegateTasksScheduler()

    /**
     * 从滑动窗口记忆构建最近 N 轮 user/assistant 对话，转换为 LLM 消息格式注入。
     *
     * 协议约束（必须遵守，避免破坏 LLM 协议）：
     * 1. user/assistant 必须严格交替 → 用 expectedRole 强制以 user 开头
     * 2. 不混入 tool 消息 → 过滤 sender 为 TYPING 的消息
     * 3. 已撤回消息排除 → 过滤 metadata["isRevoked"] == true
     * 4. 空内容消息排除（避免破坏 assistant 结尾）
     * 5. 永远以 user 开头（system 已在前面）→ 若首条是 assistant，跳过该条
     *
     * 不注入 assistant(tool_calls) 和 tool(tool_call_id) 配对组——本轮 ReAct 循环
     * 产生的 tool 调用由 state.messages 后续追加，历史对话只承担"多轮文本对话"职责。
     */
    private fun buildHistoryMessages(
        sessionId: String,
        limit: Int
    ): List<APIMessage> {
        if (limit <= 0) return emptyList()

        val recentMessages = slidingWindowMemory.getRecentMessages(sessionId, limit)
            .filter { it.sender != com.example.chat.core.memory.Sender.TYPING }
            .filter { it.metadata["isRevoked"] != true }
            .filter { it.content.isNotBlank() }

        // 规整为 user → assistant 严格交替，且以 user 开头
        val result = mutableListOf<APIMessage>()
        var expectedRole = "user"  // 第一条必须是 user
        for (msg in recentMessages) {
            val role = if (msg.sender == com.example.chat.core.memory.Sender.USER) "user" else "assistant"
            if (role != expectedRole) {
                // 跳过不配对的消息（连续两个 user / 连续两个 assistant）
                continue
            }
            result.add(APIMessage(role = role, content = msg.content))
            expectedRole = if (expectedRole == "user") "assistant" else "user"
        }

        return result
    }

    /**
     * 单轮对话主入口。
     *
     * @param input 用户消息 + 角色 + 会话上下文（multimodal 等）
     * @param config 终止策略 / token 预算等
     * @param messageId 当前 LLM 调用关联的消息 ID（供 tracer / 日志）
     * @param skillScope 会话级 skill 可见范围，默认全开
     * @param snapshot 完整上下文快照；驱动 Hermes 10 层 prompt assembly + ephemeral 层注入
     * @return [AgentOutput] 含最终回复、工具调用记录、token 统计
     */
    suspend fun run(
        input: AgentInput,
        config: AgentConfig,
        messageId: String? = null,
        skillScope: SkillScope = SkillScope.ALL,
        snapshot: ContextSnapshot,
        toolExecutionCallback: ResponseGenerator.ToolExecutionCallback? = null
    ): AgentOutput = withContext(Dispatchers.IO) {
        val agentStartedAt = System.currentTimeMillis()
        val state = ReactLoopState()
        val maxIterations = config.terminationPolicy.maxSteps
        val terminationDetector = TerminationDetector(config.terminationPolicy)

        // 1. 获取全量工具名（用于 skill body 扫描）
        val allToolNames = toolRegistry.getAllToolDefinitions().map { it.function.name }.toSet()

        // 2. 列出可见 skill（传入 allToolNames 以扫描 body 中的工具引用）
        val skills = skillRegistry.listActive(skillScope, allToolNames)

        // 3. 分层构建工具白名单（two-tier: always-inject + skill-scoped）
        var tools = buildToolDefinitions(skills, state)

        // 3. 构建 system prompt（必须基于 snapshot，AgentChatCoordinator 始终提供）
        val systemPrompt = systemPromptAssembler.assemble(snapshot, skills)

        // 2. 构建 user message：ephemeral 层注入
        val userContent = ephemeralLayerInjector.inject(input.userMessage, snapshot)

        state.messages.add(APIMessage(role = "system", content = systemPrompt))

        // ─── Hermes 风格分层：注入多轮对话历史（修复"失忆"） ───
        // system 之后、本轮 user 之前，插入最近 N 轮 user/assistant 完整消息，
        // 让 LLM 看到真正的多轮交替历史，而不是只靠 system prompt 内的零散片段
        val historyMessages = buildHistoryMessages(input.sessionId, HISTORY_INJECT_LIMIT)
        if (historyMessages.isNotEmpty()) {
            state.messages.addAll(historyMessages)
            Log.i(FLOW_TAG, "history.injected session=${input.sessionId} count=${historyMessages.size}")
        }

        state.messages.add(APIMessage(role = "user", content = userContent))

        Log.i(FLOW_TAG, "══════ REACT START ══════ session=${input.sessionId} maxIter=$maxIterations tools=${tools.size} skills=${skills.size}")

        // 3. 主循环
        while (state.iterationCount < maxIterations) {
            currentCoroutineContext().ensureActive()
            state.iterationCount++

            // 上下文窗口保护：超预算时触发压缩
            maybeCompressMessages(state, config)

            val llmResult = llmCaller.callWithMessages(
                messages = state.messages,
                tools = tools,
                maxTokens = LLMCaller.REACT_MAX_TOKENS,
                callerTag = "react",
                messageId = messageId
            )

            if (llmResult == null) {
                Log.w(FLOW_TAG, "react.llm_null iter=${state.iterationCount}")
                return@withContext buildFallbackOutput(
                    state,
                    agentStartedAt,
                    "抱歉，模型暂时无响应，请稍后重试。",
                    input
                )
            }

            state.totalTokensUsed += llmResult.tokensUsed
            state.maxPromptTokens = maxOf(state.maxPromptTokens, llmResult.promptTokens)

            val toolCalls = llmResult.toolCalls
            // 情况 A：LLM 直接返回文本（无工具调用）→ 当作 finish 处理
            if (toolCalls.isNullOrEmpty()) {
                val answer = llmResult.content.trim().ifEmpty { "（无回复内容）" }
                Log.i(FLOW_TAG, "react.text_finish iter=${state.iterationCount} len=${answer.length}")
                return@withContext buildOutput(state, agentStartedAt, answer, input, isFastPath = true)
            }

            // 情况 B：LLM 返回工具调用 → 逐个 dispatch
            state.messages.add(APIMessage(
                role = "assistant",
                content = llmResult.content,
                toolCalls = toolCalls
            ))

            var finishedAnswer: String? = null
            // 收集本轮需要注入的 skill body system 消息，延迟到所有 tool result 之后追加，
            // 避免破坏 assistant(tool_calls) → tool(tool_call_id) 的连续性
            val pendingSkillInjections = mutableListOf<APIMessage>()
            for (toolCall in toolCalls) {
                currentCoroutineContext().ensureActive()
                val toolName = toolCall.function.name
                val toolArgsJson = toolCall.function.arguments
                val toolCallId = toolCall.id

                // === 灵动岛 / UI 进度通知：工具开始执行 ===
                toolExecutionCallback?.onToolStart(toolCallId, toolName, toolArgsJson, serverId = null)

                val dispatchStartMs = System.currentTimeMillis()
                val dispatchResult = toolDispatcher.dispatch(toolCall, input.sessionId)
                when (dispatchResult) {
                    is ToolDispatcher.DispatchResult.BuiltinIntercepted -> {
                        when (dispatchResult.name) {
                            BuiltinToolNames.FINISH -> {
                                finishedAnswer = parseFinishAnswer(dispatchResult.argumentsJson)
                                appendToolResponse(state, toolCall, "ok")
                                // === 灵动岛：finish 完成（不显示为工具卡片） ===
                            }
                            BuiltinToolNames.ASK_USER -> {
                                val question = parseAskUserQuestion(dispatchResult.argumentsJson)
                                if (question.isNotBlank()) {
                                    val userReply = HumanAssistManager.askUser(
                                        sessionId = input.sessionId,
                                        reason = AskUserReason.AGENT_ASK,
                                        question = question
                                    )
                                    if (userReply != null) {
                                        appendToolResponse(state, toolCall, "用户回复：$userReply")
                                        toolExecutionCallback?.onToolResult(
                                            toolCallId,
                                            BuiltinToolNames.ASK_USER,
                                            userReply,
                                            isError = false,
                                            serverId = null,
                                            invokeResult = null
                                        )
                                    } else {
                                        appendToolResponse(state, toolCall, "（等待用户回复超时）")
                                        finishedAnswer = "等待用户回复超时，任务已暂停。"
                                    }
                                } else {
                                    appendToolResponse(state, toolCall, "（问题为空）")
                                    finishedAnswer = "（问题为空）"
                                }
                            }
                            BuiltinToolNames.DELEGATE_TASKS -> {
                                val summary = executeDelegateTasks(
                                    argsJson = dispatchResult.argumentsJson,
                                    input = input,
                                    config = config,
                                    messageId = messageId,
                                    parentSkillScope = skillScope,
                                    parentSnapshot = snapshot,
                                    state = state
                                )
                                val sanitizedSummary = sanitizeObservation(BuiltinToolNames.DELEGATE_TASKS, summary)
                                appendToolResponse(state, toolCall, sanitizedSummary)
                                val hasError = summary.contains("失败") || summary.contains("✗")
                                toolExecutionCallback?.onToolResult(
                                    toolCallId,
                                    BuiltinToolNames.DELEGATE_TASKS,
                                    summary,
                                    isError = hasError,
                                    serverId = null,
                                    invokeResult = null
                                )
                            }
                            BuiltinToolNames.LOAD_SKILL -> {
                                // Hermes skill_view 风格：LLM 显式调用 load_skill 激活一个 skill
                                // FIFO 策略：同一时刻只有一个 skill 的完整信息在上下文中
                                val skillId = parseLoadSkillId(dispatchResult.argumentsJson)
                                val skillDef = skillRegistry.findById(skillId, allToolNames)
                                if (skillDef != null) {
                                    val isNew = state.activateSkill(skillId, skillDef.scripts)
                                    // 注入 SKILL.md body（新 skill 或切换 skill 时才注入）
                                    //
                                    // P0 修复:必须走 [pendingSkillInjections],**不能**直接 state.messages.add。
                                    //
                                    // 错误背景:旧实现直接 add 会导致 messages 序列变成
                                    //   [assistant(tool_calls=[load_skill])]
                                    //   [user name=skill_body]               ← 旧实现插入到这里
                                    //   [tool toolCallId=load_skill]
                                    // MiniMax / OpenAI 协议要求 assistant(tool_calls=...) 之后必须
                                    // **紧邻** 对应 toolCallId 的 tool 消息,中间不能有 user/system。
                                    // 违反时会收到 HTTP 400: tool call result does not follow tool call (2013)。
                                    //
                                    // 副作用:SKILL.md body 会延迟一轮才被 LLM 看到 — 同一轮的下一轮
                                    // tool 调用拿不到 body,但下一轮 assistant 决策时能看到。这是协议正确性
                                    // 的合理代价,优于触发 400 错误。
                                    if (isNew) {
                                        enqueueSkillBodyInjection(
                                            skillDef = skillDef,
                                            pendingSkillInjections = pendingSkillInjections
                                        )
                                    }
                                    // FIFO 驱逐旧 + 注入新 tools
                                    state.activeSkillTools.addAll(skillDef.tools)
                                    tools = buildToolDefinitions(skills, state)
                                    val msg = if (isNew) "已加载技能「${skillDef.name}」" else "已激活技能「${skillDef.name}」"
                                    appendToolResponse(state, toolCall, msg)
                                    toolExecutionCallback?.onToolResult(
                                        toolCallId,
                                        BuiltinToolNames.LOAD_SKILL,
                                        msg,
                                        isError = false,
                                        serverId = null,
                                        invokeResult = null
                                    )
                                } else {
                                    val err = "技能「$skillId」不存在或已被禁用"
                                    appendToolResponse(state, toolCall, err)
                                    toolExecutionCallback?.onToolResult(
                                        toolCallId,
                                        BuiltinToolNames.LOAD_SKILL,
                                        err,
                                        isError = true,
                                        serverId = null,
                                        invokeResult = null
                                    )
                                }
                            }
                        }
                    }
                    is ToolDispatcher.DispatchResult.ToolResult -> {
                        val rawResult = dispatchResult.result
                        // P1 协议化重构:先 enricher 落盘 + 协议化(长输出 → <output> 标签)
                        val enrichedResult = observationEnricher.enrich(
                            toolName = dispatchResult.toolName,
                            skillId = null,
                            result = rawResult
                        )
                        val sanitizedObservation = sanitizeObservation(dispatchResult.toolName, enrichedResult.text)

                        val record = ToolCallRecord(
                            sequence = state.toolCallHistory.size + 1,
                            toolCallId = toolCall.id,
                            toolName = dispatchResult.toolName,
                            toolArgs = parseArgsForRecord(toolCall.function.arguments),
                            skillId = null,
                            thought = llmResult.content,
                            observation = sanitizedObservation,
                            success = !rawResult.isError,
                            durationMs = System.currentTimeMillis() - dispatchStartMs,
                            startedAt = dispatchStartMs,
                            partialOutputs = rawResult.structured,
                            artifact = enrichedResult.outputArtifact
                        )
                        state.toolCallHistory.add(record)
                        state.stateSignatures.add(FailureDetector.extractSignature(sanitizedObservation))
                        if (!rawResult.isError) state.consecutiveFailureCount = 0
                        else state.consecutiveFailureCount++

                        appendToolResponse(state, toolCall, sanitizedObservation)

                        // === 拦截器链：把 tool 结果转为 UI artifact（文件卡片 / MCP App / 图片 / 脚本产物）===
                        // P1:这里传 enrichedResult,让 ScriptOutputInterceptor 能看到 outputArtifact
                        // 解耦自旧 AgentChatCoordinator 内嵌的 if-else 逻辑，新增 artifact 类型只需加一个拦截器
                        toolInterceptorChain.interceptAll(
                            toolName = dispatchResult.toolName,
                            args = parseArgsForRecord(toolCall.function.arguments),
                            result = enrichedResult
                        )

                        // === 灵动岛 / UI 进度通知：工具执行结果 ===
                        // P1:这里传 enrichedResult.text,UI 渲染的也是协议化后的产物标签
                        val serverId = enrichedResult.serverId
                        toolExecutionCallback?.onToolResult(
                            toolCallId = toolCallId,
                            toolName = dispatchResult.toolName,
                            result = enrichedResult.text,
                            isError = enrichedResult.isError,
                            serverId = serverId,
                            invokeResult = enrichedResult.invokeResult
                        )
                        // === 灵动岛 / UI 进度通知：文件创建等 extra 数据 ===
                        if (enrichedResult.extra.isNotEmpty()) {
                            toolExecutionCallback?.onToolExtra(dispatchResult.toolName, enrichedResult.extra)
                        }

                        // === 失败检测：循环 / UI 卡死 ===
                        val failureStopMessage = handleFailureDetection(state, input, config)
                        if (failureStopMessage != null) {
                            finishedAnswer = failureStopMessage
                            break
                        }
                    }
                }

                if (finishedAnswer != null) break
            }

            // 本轮所有 tool result 追加完毕后，再统一注入 skill body system 消息，
            // 确保 MiniMax / OpenAI 协议要求的 assistant(tool_calls) → tool 连续性不被打断
            pendingSkillInjections.forEach { state.messages.add(it) }

            // 本轮加载了 skill body 后，把对应 extra tools 注入到下一轮的 tools 参数
            if (state.activeSkillTools.isNotEmpty()) {
                tools = buildToolDefinitions(skills, state)
            }

            // 终止检测：actionSummary 带上参数指纹，让"同名不同参"的合理调用不被算重复
            // success 取本轮所有工具的整体状态；只要有一次失败就视为本步失败，
            // stalled 检测只对连续失败的相同动作触发
            val actionSummary = toolCalls.joinToString(",") { tc ->
                val args = parseArgsForRecord(tc.function.arguments)
                "${tc.function.name}:${com.example.chat.core.agent.tool.ToolArgsFingerprint.compute(args)}"
            }
            val stepSuccess = state.toolCallHistory
                .takeLast(toolCalls.size)
                .all { it.success }
            terminationDetector.recordAction(actionSummary, success = stepSuccess)
            val lastRecord = state.toolCallHistory.lastOrNull()
            terminationDetector.recordOutcome(
                TerminationDetector.StepOutcome(
                    hasObservation = lastRecord != null,
                    isSuccess = lastRecord?.success ?: false
                )
            )
            val terminateReason = terminationDetector.shouldTerminate(state.iterationCount, llmConfidence = null)
            if (terminateReason != null) {
                // Stalled 不直接终止：先送入反思层，让 LLM 在下一轮自主换方向
                // 超过 maxReplanCount 后再走真终止（与 FailureDetector → askUser 同口径）
                if (terminateReason is TerminateReason.Stalled &&
                    state.stalledReflectCount < config.maxReplanCount
                ) {
                    val injected = injectStalledReflection(
                        state = state,
                        toolCalls = toolCalls,
                        repeatedAction = terminateReason.repeatedAction,
                        input = input
                    )
                    if (injected) {
                        state.stalledReflectCount++
                        // 清空动作窗口，避免同一序列下一轮立即再次触发 Stalled
                        terminationDetector.reset()
                        Log.i(
                            FLOW_TAG,
                            "react.stalled_reflect count=${state.stalledReflectCount}/${config.maxReplanCount} " +
                                "action=${terminateReason.repeatedAction}"
                        )
                        if (finishedAnswer != null) {
                            Log.i(FLOW_TAG, "react.finish iter=${state.iterationCount} tools=${state.toolCallHistory.size}")
                            return@withContext buildOutput(state, agentStartedAt, finishedAnswer, input)
                        }
                        continue
                    }
                }
                Log.i(FLOW_TAG, "react.terminate reason=$terminateReason iter=${state.iterationCount}")
                return@withContext buildFallbackOutput(
                    state,
                    agentStartedAt,
                    buildTerminationMessage(terminateReason),
                    input
                )
            }

            if (finishedAnswer != null) {
                Log.i(FLOW_TAG, "react.finish iter=${state.iterationCount} tools=${state.toolCallHistory.size}")
                return@withContext buildOutput(state, agentStartedAt, finishedAnswer, input)
            }
        }

        // 达到最大迭代数 → fallback
        Log.w(FLOW_TAG, "react.max_iter iter=${state.iterationCount} tools=${state.toolCallHistory.size}")
        buildFallbackOutput(
            state,
            agentStartedAt,
            "任务执行步数超出限制，请缩小范围或分步进行。",
            input
        )
    }

    // ───────────────────────── helpers ─────────────────────────

    /**
     * 解析 delegate_tasks 元工具参数，按 Kahn 拓扑分层并行执行子任务，
     * 把所有子任务的 summary 聚合成单条 tool_response 返回给主循环。
     *
     * 每个子任务执行 = 嵌套一次 `run(...)`，共享 LLMCaller / ToolRegistry / SkillRegistry / Dispatcher。
     * 子任务的 ContextSnapshot 隔离（不复用父任务的 message history）。
     */
    private suspend fun executeDelegateTasks(
        argsJson: String,
        input: AgentInput,
        config: AgentConfig,
        messageId: String?,
        parentSkillScope: SkillScope,
        parentSnapshot: ContextSnapshot,
        state: ReactLoopState
    ): String {
        val tasks = parseDelegateTasks(argsJson)
        if (tasks.isEmpty()) return "[delegate_tasks 调用为空，跳过执行]"

        Log.i(FLOW_TAG, "delegate.start count=${tasks.size}")
        val outcomes = try {
            delegateScheduler.execute(tasks) { task, upstreams ->
                executeSingleDelegated(
                    task = task,
                    upstreams = upstreams,
                    input = input,
                    config = config,
                    messageId = messageId,
                    parentSkillScope = parentSkillScope,
                    parentSnapshot = parentSnapshot
                )
            }
        } catch (e: IllegalArgumentException) {
            Log.w(FLOW_TAG, "delegate.invalid_dag: ${e.message}")
            return "[delegate_tasks 拓扑错误：${e.message}]"
        }

        // 累加 tokens
        val tokensFromDelegates = outcomes.sumOf { it.tokensUsed }
        state.totalTokensUsed += tokensFromDelegates

        // 聚合 summary
        return buildString(capacity = 1024) {
            appendLine("delegate_tasks 执行结果：")
            outcomes.forEach { o ->
                val status = if (o.success) "✓" else "✗"
                appendLine("- [$status] ${o.id}: ${o.summary.take(400)}")
            }
        }
    }

    private suspend fun executeSingleDelegated(
        task: DelegateTasksScheduler.Task,
        upstreams: Map<String, DelegateTasksScheduler.TaskOutcome>,
        input: AgentInput,
        config: AgentConfig,
        messageId: String?,
        parentSkillScope: SkillScope,
        parentSnapshot: ContextSnapshot
    ): DelegateTasksScheduler.TaskOutcome {
        // 拼接 prompt：原始 prompt + 上游产出
        val effectivePrompt = if (upstreams.isEmpty()) {
            task.prompt
        } else buildString {
            appendLine("## 上游任务产出")
            upstreams.forEach { (id, o) -> appendLine("- $id: ${o.summary.take(500)}") }
            appendLine()
            appendLine("## 你的任务")
            append(task.prompt)
        }

        val subInput = input.copy(userMessage = effectivePrompt)
        val subScope = if (task.skillId != null) {
            SkillScope.only(task.skillId)
        } else parentSkillScope

        val subSnapshot = buildFilteredSnapshot(parentSnapshot)
        val output = run(subInput, config, messageId, subScope, snapshot = subSnapshot)

        val hasFailedTool = output.toolCalls.any { !it.isSuccess }
        val hasFailureInAnswer = ObservationUtils.hasFailureSignal(output.finalAnswer)
        val success = !hasFailedTool && !hasFailureInAnswer && output.finalAnswer.isNotBlank()

        return DelegateTasksScheduler.TaskOutcome(
            id = task.id,
            summary = output.finalAnswer,
            success = success,
            tokensUsed = output.totalTokensUsed
        )
    }

    @Suppress("UNCHECKED_CAST")
    private fun parseDelegateTasks(argsJson: String): List<DelegateTasksScheduler.Task> {
        if (argsJson.isBlank()) return emptyList()
        return try {
            val obj = gson.fromJson(argsJson, JsonObject::class.java)
            val rawArray = obj.getAsJsonArray("tasks") ?: return emptyList()
            rawArray.mapNotNull { el ->
                val o = el.asJsonObject
                val id = o.get("id")?.asString?.trim().orEmpty()
                val prompt = o.get("prompt")?.asString?.trim().orEmpty()
                if (id.isEmpty() || prompt.isEmpty()) return@mapNotNull null
                val skillId = o.get("skill_id")?.takeIf { !it.isJsonNull }?.asString?.takeIf { it.isNotBlank() }
                val dependsOn = o.getAsJsonArray("depends_on")?.mapNotNull { it.asString } ?: emptyList()
                DelegateTasksScheduler.Task(
                    id = id,
                    prompt = prompt,
                    skillId = skillId,
                    dependsOn = dependsOn
                )
            }
        } catch (e: Exception) {
            Log.w(TAG, "Failed to parse delegate_tasks args: ${e.message}")
            emptyList()
        }
    }

    /**
     * 分层构建工具列表（two-tier injection + 动态 enum 增强）。
     *
     * Tier 1: always-inject 基础工具（[ToolRegistry.ALWAYS_INJECT_TOOLS]）。
     * Tier 2: skill-scoped 工具（从已激活 skill 的 [SkillDefinition.tools] 聚合）。
     * Tier 3: 内建元工具（finish / ask_user / delegate_tasks）。
     *
     * 动态增强：当有 skill 被激活时，替换 executeScript 的 ToolDefinition，
     * 在 skillId/script 参数中注入 enum 约束，防止 LLM 幻觉出不存在脚本名。
     */
    private fun buildToolDefinitions(
        skills: List<SkillDefinition>,
        state: ReactLoopState
    ): List<ToolDefinition> {
        val base = toolRegistry.getBaseToolDefinitions()
        // 仅通过 load_skill 显式激活的 skill 才注入其 tools
        val skillTools = toolRegistry.getToolDefinitionsByNames(state.activeSkillTools)
        val combined = (base + skillTools).distinctBy { it.function.name }.toMutableList()

        // 动态替换 executeScript：注入当前可用 skillId 和脚本名的 enum 约束
        if (state.currentSkillId != null) {
            val allSkillIds = skills.map { it.id }
            val currentScripts = state.skillScripts[state.currentSkillId] ?: emptyList()
            val enhancedDef = ToolSchema.tool(
                name = "executeScript",
                description = "执行 skill 捆绑的脚本文件（.py/.sh），通过 Termux RunCommandService 运行。" +
                    "skillId 和 script 必须从 enum 列表中选择，严禁自行编造。"
            ) {
                string("skillId", "skill 目录名", required = true, enumValues = allSkillIds)
                string("script", "脚本文件名", required = true, enumValues = currentScripts.ifEmpty { null })
                string("args", "命令行参数", required = true)
            }
            combined.replaceAll { if (it.function.name == "executeScript") enhancedDef else it }
        }

        return combined + BuiltinToolDefinitions.all
    }

    /**
     * 子任务继承父快照的稳定层，清除属于父轮次的 ephemeral 层，避免子任务被无关上下文干扰。
     */
    private fun buildFilteredSnapshot(parentSnapshot: ContextSnapshot): ContextSnapshot {
        return parentSnapshot.copy(
            userEmotionState = null,
            userEmotionHistory = null,
            crisisDetected = false,
            kgEnhancedContext = null,
            conversationFocus = null,
            imageFilePaths = emptyList(),
            attachedFiles = emptyList(),
            quotedImageBase64 = null
        )
    }

    /**
     * 按工具类型截断/净化 observation，防止原始 UI 树、文件内容等污染上下文。
     *
     * 截断时必须在顶部插入 `<observation truncated />` 标记，让 LLM 知道信息不完整，
     * 而不是看到尾部 "...[内容过长，已截断]" 后误以为"完整但很短"的内容。
     */
    private fun sanitizeObservation(toolName: String, text: String): String {
        val stripped = ObservationUtils.stripInternalLabels(text)
        // P1 协议化重构:若 text 已是 `<output ...>...</output>` 协议标签,信任不切。
        // 协议化标签由 [ObservationEnricher] 在 sanitize 之前生成,标签内 summary 已经被截断到合理大小。
        // 整段保留,避免破坏 `<output>` 标签的完整性 / 抹掉 `path=` 让 LLM 无法按需深读。
        if (ObservationUtils.isStructuredObservation(stripped)) {
            return stripped
        }
        // user-level 偏好 > agent_config.json 默认值（运行时生效）
        val obsCfg = agentConfigLoader.effectiveObservationConfig(preferencesStorage)
        val heavyMax = obsCfg.heavyMaxChars
        val defaultMax = obsCfg.defaultMaxChars
        val maxChars = when (toolName) {
            "getUITree", "readFile", "getScreenContent", "adb_shell", "screenshot_analyze" -> heavyMax
            else -> defaultMax
        }
        return if (stripped.length > maxChars) {
            // 截断后保留头部 + 尾部更有价值（错误信息、最终状态通常在末尾）
            val headChars = (maxChars * obsCfg.headRatio).toInt()
            val tailChars = maxChars - headChars - 200  // 200 留给两个标记
            "${com.example.chat.core.agent.skill.SkillInjector.TRUNCATED_MARKER}\n" +
                "原长度 ${stripped.length} 字符，已截断（保留头 ${headChars} + 尾 ${tailChars} 字符）。\n" +
                "---HEAD---\n${stripped.take(headChars)}\n---TAIL---\n${stripped.takeLast(tailChars)}"
        } else stripped
    }

    /**
     * 估算当前 messages 的 token 数（仅用于上下文预算判断）。
     */
    private fun estimateMessagesTokens(messages: List<APIMessage>): Int {
        return messages.sumOf { msg ->
            ContextWindowGuard.estimateMessageTokens(msg.content) +
                (msg.toolCalls?.sumOf { tc -> ContextWindowGuard.estimateTextTokens(tc.function.arguments) } ?: 0)
        }
    }

    /**
     * 上下文窗口保护：基于当前模型窗口的比例阈值触发压缩，重建 messages 保护工具对完整性。
     *
     * 与旧版差异（参考 docs/design/context-compression-redesign.md）：
     * - 旧：固定 3000 token 绝对预算，与模型窗口无关
     * - 新：thresholdTokens = (contextWindow - outputReserve - systemReserve) × thresholdRatio
     *       并调用 ContextCompressor.compressByBudget 实现四阶段算法
     */
    private suspend fun maybeCompressMessages(state: ReactLoopState, config: AgentConfig) {
        if (!agentConfigLoader.effectiveCompressionEnabled(preferencesStorage)) return
        if (state.messages.size <= 2) return

        val contextWindow = currentContextWindow()
        val thresholdRatio = agentConfigLoader.effectiveCompressionThresholdRatio(preferencesStorage)
        val targetRatio = agentConfigLoader.effectiveCompressionTargetRatio(preferencesStorage)
        val protectLastN = agentConfigLoader.effectiveProtectLastN(preferencesStorage)
        val cfg = agentConfigLoader.contextBudget

        val thresholdTokens = ContextBudgetCalculator.thresholdTokens(
            contextWindow = contextWindow,
            thresholdRatio = thresholdRatio,
            outputReserve = cfg.outputReserveTokens,
            systemPromptReserve = cfg.systemPromptReserveTokens
        )

        val currentTokens = estimateMessagesTokens(state.messages)
        if (currentTokens <= thresholdTokens) return

        val tailBudgetTokens = ContextBudgetCalculator.tailBudgetTokens(thresholdTokens, targetRatio)

        Log.i(
            FLOW_TAG,
            "context.budget_exceeded tokens=$currentTokens threshold=$thresholdTokens " +
                "window=$contextWindow ratio=$thresholdRatio"
        )

        val compressed = contextCompressor.compressByBudget(
            records = state.toolCallHistory,
            contextWindow = contextWindow,
            thresholdTokens = thresholdTokens,
            tailBudgetTokens = tailBudgetTokens,
            protectLastN = protectLastN,
            protectFirstN = cfg.protectFirstN,
            previousSummary = state.lastContextSummary
        )

        // 保存本次摘要，供下次压缩迭代更新
        state.lastContextSummary = compressed.summary ?: state.lastContextSummary

        // 用压缩结果重建 messages
        rebuildMessages(state, compressed)

        val remainingTokens = estimateMessagesTokens(state.messages)
        Log.i(
            FLOW_TAG,
            "context.compressed tokens=$remainingTokens threshold=$thresholdTokens " +
                "didSummarize=${compressed.didSummarize}"
        )

        // 上报使用率（触发压缩后）
        emitContextUsage(currentTokens = remainingTokens, contextWindow = contextWindow, didCompress = true)
    }

    /**
     * 上报压缩后的上下文使用率到 [ContextUsageBus]。
     * 仅在 maybeCompressMessages 触发压缩后调用，标记 didCompress=true。
     * 常规 LLM 调用的上下文使用率由 [ContextUsageInterceptor] 自动上报。
     */
    private fun emitContextUsage(currentTokens: Int, contextWindow: Int, didCompress: Boolean) {
        val thresholdRatio = agentConfigLoader.effectiveCompressionThresholdRatio(preferencesStorage)
        val cfg = agentConfigLoader.contextBudget
        val thresholdTokens = ContextBudgetCalculator.thresholdTokens(
            contextWindow = contextWindow,
            thresholdRatio = thresholdRatio,
            outputReserve = cfg.outputReserveTokens,
            systemPromptReserve = cfg.systemPromptReserveTokens
        )
        contextUsageBus.emit(
            ContextUsageBus.Snapshot(
                currentTokens = currentTokens,
                contextWindow = contextWindow,
                thresholdTokens = thresholdTokens,
                didCompress = didCompress
            )
        )
    }

    /**
     * 获取当前调用方模型的上下文窗口 token 数。
     * 模型未知时由 ModelContextWindowMap 兜底为 8192。
     */
    private fun currentContextWindow(): Int {
        val modelId = preferencesStorage.currentModelId ?: ""
        val provider = preferencesStorage.currentProvider
        return ModelContextWindowMap.getContextWindow(modelId, provider)
    }

    /**
     * 用压缩结果重建 messages：
     * 1. 头部保留 system + 首次 user
     * 2. 插入 compactionNotice（首次压缩）
     * 3. 插入摘要消息（避免连续同角色）
     * 4. 尾部只保留与 recentRecords 对应的 tool 结果 + 生成它们的 assistant(tool_calls)
     * 5. 用压缩后的 observation 替换 tail 中 tool 消息内容
     * 6. 调用 sanitizeToolPairs 清理 dangling
     */
    private fun rebuildMessages(state: ReactLoopState, compressed: CompressedContext) {
        // 1. 头部保留（system + 首次 user）
        val head = mutableListOf<APIMessage>()
        state.messages.firstOrNull { it.role == "system" }?.let { head += it }
        state.messages.firstOrNull { it.role == "user" }?.let { head += it }

        // 2. 首次压缩通知
        compressed.compactionNotice?.let {
            head += APIMessage(role = "system", content = it)
        }

        // 3. 摘要消息（避免连续同角色）
        compressed.effectiveSummary?.let { summaryText ->
            val lastHeadRole = head.lastOrNull()?.role
            val summaryRole = if (lastHeadRole == "system") "assistant" else "system"
            head += APIMessage(role = summaryRole, content = "【历史摘要】\n$summaryText")
        }

        // 4. 尾部消息：只保留与 recentRecords 对应的 tool 结果 + 生成它们的 assistant(tool_calls)
        val keepToolCallIds = compressed.recentRecords.map { it.toolCallId }.toSet()
        val tailMessages = state.messages.filter { msg ->
            when (msg.role) {
                "tool" -> msg.toolCallId != null && msg.toolCallId in keepToolCallIds
                "assistant" -> msg.toolCalls?.any { it.id in keepToolCallIds } == true
                else -> false
            }
        }

        // 5. 用压缩后的 observation 替换 tail 中 tool 消息内容
        val observationById = compressed.recentRecords.associate { it.toolCallId to it.observation }
        val replacedTail = tailMessages.map { msg ->
            if (msg.role == "tool" && msg.toolCallId != null) {
                observationById[msg.toolCallId]?.let { newObs -> msg.copy(content = newObs) } ?: msg
            } else msg
        }

        // 6. 清理 dangling tool pairs
        val sanitizedTail = sanitizeToolPairs(replacedTail)

        state.messages.clear()
        state.messages.addAll(head)
        state.messages.addAll(sanitizedTail)
    }

    /**
     * 清理 dangling tool_call / tool_result：
     * - assistant 的 toolCalls 中某 id 没有对应 tool 消息 → 注入占位 tool 结果
     * - tool 消息的 toolCallId 没有对应 assistant toolCalls → 删除该 tool 消息
     */
    private fun sanitizeToolPairs(messages: List<APIMessage>): List<APIMessage> {
        // 第一遍：收集所有 assistant tool_call id
        val assistantToolCallIds = mutableSetOf<String>()
        messages.forEach { msg ->
            if (msg.role == "assistant" && !msg.toolCalls.isNullOrEmpty()) {
                msg.toolCalls!!.forEach { assistantToolCallIds += it.id }
            }
        }

        // 第二遍：过滤 + 注入占位
        val result = mutableListOf<APIMessage>()
        val seenToolCallIds = mutableSetOf<String>()
        for (msg in messages) {
            when (msg.role) {
                "tool" -> {
                    val id = msg.toolCallId
                    if (id != null && id in assistantToolCallIds && id !in seenToolCallIds) {
                        seenToolCallIds += id
                        result += msg
                    }
                    // dangling tool 消息（id 不在 assistant 中或重复）→ 丢弃
                }
                "assistant" -> {
                    if (msg.toolCalls.isNullOrEmpty()) {
                        result += msg
                    } else {
                        // 为每个缺少 tool 响应的 tool_call 注入占位
                        val missing = msg.toolCalls!!.filter { it.id !in seenToolCallIds }
                        if (missing.isNotEmpty()) {
                            for (tc in missing) {
                                seenToolCallIds += tc.id
                                result += APIMessage(
                                    role = "tool",
                                    content = "[工具结果已移除]",
                                    toolCallId = tc.id
                                )
                            }
                        }
                        result += msg
                    }
                }
                else -> result += msg
            }
        }
        return result
    }

    /**
     * 失败检测：若发现工具循环或 UI 无变化，请人协助或 fallback。
     *
     * @return 非 null 时表示需要停止循环并返回该消息；null 表示继续执行。
     */
    private suspend fun handleFailureDetection(
        state: ReactLoopState,
        input: AgentInput,
        config: AgentConfig
    ): String? {
        val detection = FailureDetector.detect(state.toolCallHistory, state.stateSignatures)
        if (!detection.detected) return null

        if (state.replanCount >= config.maxReplanCount) {
            return "${detection.message}（已达最大协助次数）"
        }

        val reply = HumanAssistManager.askUser(
            sessionId = input.sessionId,
            reason = detection.reason ?: AskUserReason.LOOP_DETECTED,
            question = detection.message
        )
        return if (reply != null) {
            state.messages.add(APIMessage(role = "user", content = "【系统提示】检测到循环，用户指导：$reply"))
            state.replanCount++
            null
        } else {
            detection.message
        }
    }

    private fun buildTerminationMessage(reason: TerminateReason): String = when (reason) {
        is TerminateReason.ConfidenceReached -> "任务置信度已达标（${(reason.confidence * 100).toInt()}%），提前完成。"
        is TerminateReason.Stalled -> "检测到重复动作「${reason.repeatedAction}」，多次反思后仍无法绕过，停止执行。"
        TerminateReason.MaxStepsReached -> "任务执行步数超出限制，请缩小范围或分步进行。"
    }

    /**
     * Stalled 触发时把 [ToolReflector] 生成的反思文本以 user 消息注入回上下文，
     * 让 LLM 在下一轮自己换工具 / 换参数 / 走 finish。
     *
     * 反思层选择：取最近一次失败工具记录的 [com.example.chat.core.agent.tool.ToolErrorCategory] 推断；
     * 没有失败记录或反思器无素材时，注入一条最小化的"换方向"提示作为兜底。
     *
     * @param toolCalls 本轮 LLM 产出的工具调用列表，用于提取被反复调用的工具名
     * @return true 表示已注入反思消息；false 表示无任何素材可注入（外层应继续走真终止）
     */
    private fun injectStalledReflection(
        state: ReactLoopState,
        toolCalls: List<ToolCall>,
        repeatedAction: String,
        input: AgentInput
    ): Boolean {
        // 优先用本轮第一个工具名；fallback 解析 actionSummary 前缀
        val primaryTool = toolCalls.firstOrNull()?.function?.name
            ?: repeatedAction.substringBefore(":").substringBefore(",").takeIf { it.isNotBlank() }
            ?: return false

        // 推断反思层：最近一次失败有 category 时按 SAME_ERROR，否则按 SAME_ARGS
        val lastFailed = state.toolCallHistory.lastOrNull { !it.success }
        val layer = if (lastFailed != null) ToolReflector.Layer.SAME_ERROR
        else ToolReflector.Layer.SAME_ARGS

        val reflection = toolReflector.buildReflection(
            sessionId = input.sessionId,
            toolName = primaryTool,
            triggeredLayer = layer
        )

        val content = if (reflection != null) {
            "【系统反思】检测到连续重复动作「$repeatedAction」。$reflection\n" +
                "请在下一轮换工具 / 换参数 / 调用 finish 汇报当前进展，不要再重复同一动作。"
        } else {
            // 反思器无素材（例如工具反复 EMPTY 返回成功但语义不匹配）→ 注入最小化提示
            "【系统反思】检测到连续重复动作「$repeatedAction」。" +
                "请停下来分析：这个动作没有推进任务，应当换工具 / 换参数 / 调用 finish 汇报进展，避免继续重复。"
        }
        state.messages.add(APIMessage(role = "user", content = content))
        return true
    }

    /**
     * 把 SKILL.md body 注入请求加入待注入队列。
     *
     * P0 修复:必须通过此 helper 走 [pendingSkillInjections],**禁止**直接 state.messages.add。
     *
     * 为什么不能直接 add:见 [BuiltinToolNames.LOAD_SKILL] 分支内的 MiniMax 2013 错误说明。
     *
     * @param skillDef 要注入的 skill 定义
     * @param pendingSkillInjections 当前轮的待注入队列(在所有 tool 处理完后由 line 412 统一入栈)
     */
    private fun enqueueSkillBodyInjection(
        skillDef: SkillDefinition,
        pendingSkillInjections: MutableList<APIMessage>,
    ) {
        val bodyMsg = skillInjector.buildInjectionMessage(
            skill = skillDef,
            maxSkillBodyChars = agentConfigLoader.effectiveReflectorConfig(preferencesStorage).maxSkillBodyChars,
        ) ?: return
        pendingSkillInjections.add(bodyMsg)
    }

    private fun appendToolResponse(state: ReactLoopState, toolCall: ToolCall, text: String) {
        state.messages.add(APIMessage(
            role = "tool",
            content = text,
            toolCallId = toolCall.id
        ))
    }

    private fun parseFinishAnswer(argsJson: String): String {
        return try {
            val obj = gson.fromJson(argsJson, JsonObject::class.java)
            obj.get("answer")?.asString?.trim().orEmpty().ifEmpty { "（任务完成）" }
        } catch (e: Exception) {
            Log.w(TAG, "Failed to parse finish.answer: ${e.message}")
            "（任务完成）"
        }
    }

    private fun parseAskUserQuestion(argsJson: String): String {
        return try {
            val obj = gson.fromJson(argsJson, JsonObject::class.java)
            obj.get("question")?.asString?.trim().orEmpty()
        } catch (e: Exception) {
            ""
        }
    }

    private fun parseLoadSkillId(argsJson: String): String {
        return try {
            val obj = gson.fromJson(argsJson, JsonObject::class.java)
            obj.get("skill_id")?.asString?.trim().orEmpty()
        } catch (e: Exception) {
            ""
        }
    }

    @Suppress("UNCHECKED_CAST")
    private fun parseArgsForRecord(argsJson: String): Map<String, Any?> {
        if (argsJson.isBlank()) return emptyMap()
        return try {
            gson.fromJson(argsJson, Map::class.java) as? Map<String, Any?> ?: emptyMap()
        } catch (e: Exception) {
            emptyMap()
        }
    }

    private fun buildOutput(
        state: ReactLoopState,
        agentStartedAt: Long,
        answer: String,
        input: AgentInput,
        isFastPath: Boolean = false
    ): AgentOutput {
        val toolCalls = state.toolCallHistory.map { record ->
            ResponseToolCall(
                id = record.toolCallId,
                name = record.toolName,
                arguments = gson.toJson(record.toolArgs),
                result = record.observation,
                isSuccess = record.success
            )
        }
        return AgentOutput(
            finalAnswer = answer,
            toolCalls = toolCalls,
            totalTokensUsed = state.totalTokensUsed,
            plannerTokensUsed = state.totalTokensUsed,
            executorTokensUsed = 0,
            contextPromptTokens = state.maxPromptTokens,
            isFastPath = isFastPath,
            question = input.userMessage,
            startedAt = agentStartedAt
        )
    }

    private fun buildFallbackOutput(
        state: ReactLoopState,
        agentStartedAt: Long,
        answer: String,
        input: AgentInput
    ): AgentOutput = buildOutput(state, agentStartedAt, answer, input)
}
