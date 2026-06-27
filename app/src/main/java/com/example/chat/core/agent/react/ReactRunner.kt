package com.example.chat.core.agent.react

import android.util.Log
import com.example.chat.core.agent.context.ToolCallRecord
import com.example.chat.core.agent.humanassist.FailureDetector
import com.example.chat.core.agent.infra.ObservationEnricher
import com.example.chat.core.agent.model.AgentInput
import com.example.chat.core.agent.model.AgentOutput
import com.example.chat.core.agent.model.config.AgentConfig
import com.example.chat.core.agent.model.config.TerminateReason
import com.example.chat.core.agent.model.config.TerminationDetector
import com.example.chat.core.agent.prompt.EphemeralLayerInjector
import com.example.chat.core.agent.prompt.SystemPromptAssembler
import com.example.chat.core.agent.skill.SkillDefinition
import com.example.chat.core.agent.skill.SkillScope
import com.example.chat.core.agent.tool.ToolArgsFingerprint
import com.example.chat.core.agent.tool.ToolDispatcher
import com.example.chat.core.agent.tool.ToolParallelExecutor
import com.example.chat.core.agent.tool.ToolRegistry
import com.example.chat.core.agent.tool.TurnBudgetGuard
import com.example.chat.core.role.ModelContextWindowMap
import com.example.chat.core.agent.tool.artifact.ToolInterceptorChain
import com.example.chat.core.llm.LLMCaller
import com.example.chat.core.protocol.APIMessage
import com.example.chat.core.protocol.ToolCall
import com.example.chat.core.response.ResponseGenerator
import com.example.chat.core.response.ResponseToolCall
import com.example.chat.infra.storage.PreferencesStorage
import com.google.gson.Gson
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject
import javax.inject.Singleton

/**
 * ReAct 单循环引擎（Hermes 风格 ReAct）。
 *
 * - **没有 plan-then-execute 两阶段**：每轮 LLM 自己决定下一步（finish / 工具 / delegate / ask_user）
 * - **没有 SubAgent 包装**：所有工具直接由 ReactRunner 持有的 ToolDispatcher 执行
 * - **没有 submit_execution_plan 截断重试**：单工具调用截断 LLM 自然会重试
 * - **没有 subagent orchestrator 层**：单层 ReAct 循环 + delegate_tasks 工具实现并行委派
 *
 * 架构拆分（参考 Hermes god-file-decomposition）：
 * - [BuiltinToolHandler]：内建工具处理（finish / ask_user / delegate_tasks / load_skill）
 * - [ReactContextManager]：上下文压缩与消息重建
 * - [ObservationSanitizer]：Observation 净化
 * - [ToolDefinitionBuilder]：工具列表构建
 * - [DelegateTaskExecutor]：子任务委派执行
 * - [LoopGuardrail]：循环护栏（终止/反思/失败检测）
 */
@Singleton
class ReactRunner @Inject constructor(
    private val llmCaller: LLMCaller,
    private val toolRegistry: ToolRegistry,
    private val skillRegistry: com.example.chat.core.agent.skill.SkillRegistry,
    private val toolParallelExecutor: ToolParallelExecutor,
    private val toolInterceptorChain: ToolInterceptorChain,
    private val systemPromptAssembler: SystemPromptAssembler,
    private val ephemeralLayerInjector: EphemeralLayerInjector,
    private val gson: Gson,
    private val builtinToolHandler: BuiltinToolHandler,
    private val contextManager: ReactContextManager,
    private val observationEnricher: ObservationEnricher,
    private val observationSanitizer: ObservationSanitizer,
    private val turnBudgetGuard: TurnBudgetGuard,
    private val toolDefinitionBuilder: ToolDefinitionBuilder,
    private val loopGuardrail: LoopGuardrail,
    private val agentConfigLoader: com.example.chat.core.agent.config.AgentConfigLoader,
    private val preferencesStorage: PreferencesStorage,
    /**
     * ✅ Phase 3.1: 工具保留策略分类器,用于在创建 ToolCallRecord 时标注可逆性/TTL/优先级。
     * 压缩阶段根据这些标签决定是否豁免截断（错误/只读/不可逆永不截断）。
     */
    private val toolRetentionClassifier: com.example.chat.core.agent.context.ToolRetentionClassifier,
    /**
     * JSONL 事件存储,用于跨重启保留 tool_call 历史与压缩摘要。
     * P0 修复:重启后自动恢复 lastContextSummary,避免重复 LLM 摘要调用。
     */
    private val jsonlEventStorage: com.example.chat.infra.cache.JsonlEventStorage
) {
    companion object {
        private const val TAG = "ReactRunner"
        private const val FLOW_TAG = "AgentFlow"
        /** system prompt 缓存最大 session 数(超 LRU 淘汰最旧) */
        private const val MAX_PROMPT_CACHE_SIZE = 100
        /** 缓存 TTL（30 分钟），超时后即使 fingerprint 匹配也重建，防止低频 session 长期占位 */
        private const val PROMPT_CACHE_TTL_MS = 30 * 60 * 1000L
    }

    /**
     * 会话级 system prompt 缓存（Hermes _cached_system_prompt 风格,LRU 改造）。
     *
     * key = sessionId，value = Triple(fingerprint, prompt, timestamp)。
     * 当同一会话连续两次 fingerprint 相同且未超 TTL 时，直接复用缓存的 system prompt，
     * 避免重复调用 SystemPromptAssembler.assemble()，同时保证 LLM 侧 prompt caching 命中。
     *
     * fingerprint 变化（稳定层更新）时自动失效重建。
     * 超过 30 分钟未访问的条目自动淘汰（TTL），不靠 LRU 容量。
     *
     * P0 修复：从 ConcurrentHashMap 改为 LRU(100) LinkedHashMap,防止长跑会话累积内存泄漏。
     */
    private val systemPromptCache = object : LinkedHashMap<String, Triple<String, String, Long>>(
        16, 0.75f, /* accessOrder = */ true
    ) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Triple<String, String, Long>>?): Boolean {
            return size > MAX_PROMPT_CACHE_SIZE
        }
    }

    /**
     * 获取或构建 system prompt（静态前缀缓存 + 动态后缀拼接）。
     *
     * ✅ Phase 2.1: 对齐 Hermes 设计 — 缓存只基于静态前缀 (Layer 1-3, 7-9)，
     * 动态后缀 (Layer 4-6: emotion/relationship/memory) 每轮重建后拼接在后面。
     * 两条合为单条 system 消息，保证所有 Provider 兼容。
     *
     * 与 Hermes run_agent._cached_system_prompt + ephemeral_system_prompt 逻辑一致：
     * - 同一 session 内，如果 snapshot 的静态层没变且缓存未超 TTL → 复用静态前缀
     * - 动态后缀每轮重建，拼接到静态前缀后面
     * - 最终 system prompt = staticPrefix + "\n\n" + dynamicSuffix
     */
    private fun getOrAssembleSystemPrompt(
        sessionId: String,
        snapshot: ContextSnapshot,
        skills: List<SkillDefinition>
    ): String {
        val fingerprint = systemPromptAssembler.staticFingerprint(snapshot.stable, skills)
        val now = System.currentTimeMillis()
        val staticPrefix: String
        synchronized(systemPromptCache) {
            val cached = systemPromptCache[sessionId]
            if (cached != null
                && cached.first == fingerprint
                && now - cached.third < PROMPT_CACHE_TTL_MS
            ) {
                Log.d(FLOW_TAG, "system_prompt.static_cache_hit session=$sessionId")
                staticPrefix = cached.second
            } else {
                staticPrefix = systemPromptAssembler.assembleStaticPrefix(snapshot.stable, skills)
                systemPromptCache[sessionId] = Triple(fingerprint, staticPrefix, now)
                Log.d(FLOW_TAG, "system_prompt.static_cache_miss session=$sessionId rebuilt=${staticPrefix.length}chars")
            }
        }
        val dynamicSuffix = systemPromptAssembler.assembleDynamicSuffix(snapshot.stable)
        return if (dynamicSuffix.isNotBlank()) {
            staticPrefix + "\n\n" + dynamicSuffix
        } else {
            staticPrefix
        }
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
        toolExecutionCallback: ResponseGenerator.ToolExecutionCallback? = null,
        depth: Int = 0
    ): AgentOutput = withContext(Dispatchers.IO) {
        val agentStartedAt = System.currentTimeMillis()
        val state = ReactLoopState(sessionId = input.sessionId)
        val maxIterations = config.terminationPolicy.maxSteps

        // P0 修复:从 JSONL 恢复最近一次压缩摘要,跨重启保留压缩状态
        try {
            val restoredSummary = jsonlEventStorage.loadLastSummary(input.sessionId)
            if (restoredSummary != null) {
                state.lastContextSummary = restoredSummary
                Log.i(FLOW_TAG, "summary.restored session=${input.sessionId} length=${restoredSummary.length}")
            }
        } catch (e: Exception) {
            Log.w(FLOW_TAG, "恢复摘要失败: ${e.message}")
        }

        // 迭代 1:从 JSONL 重建完整 APIMessage 历史(含 tool_call/tool_result),
        // 让跨重启的 ReAct 循环能继续未完成的工具任务,而不是只看到摘要。
        // ✅ 修复 MCP App 重复触发：若短期记忆显示上一轮已完成（存在 BOT 最终回复），
        //    则跳过 JSONL 中 tool_call/tool_result 的恢复，避免 LLM 误以为需要再次调用工具。
        val previousTurnCompleted = contextManager.isPreviousTurnCompleted(input.sessionId)
        if (!previousTurnCompleted) {
            try {
                val restoredMessages = jsonlEventStorage.loadAPIMessages(
                    input.sessionId,
                    skipSystem = true  // system prompt 由 getOrAssembleSystemPrompt 重新构建
                )
                if (restoredMessages.isNotEmpty()) {
                    state.messages.addAll(restoredMessages.filterIsInstance<APIMessage>())
                    Log.i(FLOW_TAG, "messages.restored session=${input.sessionId} count=${state.messages.size}")
                }
            } catch (e: Exception) {
                Log.w(FLOW_TAG, "恢复消息历史失败: ${e.message}")
            }
        } else {
            Log.i(FLOW_TAG, "messages.restore_skipped session=${input.sessionId} previous_turn_completed")
        }

        // ✅ P0 修复:从 loadAPIMessages 还原的 messages 中清理 finish 痕迹(兜底旧数据)。
        // 新数据下 finish 不会持久化(见主循环中 appendAPIMessage 的 hasFinish 跳过),
        // 但旧版本可能残留了 finish 的 assistant(tool_calls) + tool 消息。
        // 短期记忆中已包含 finalAnswer,这里清理后避免下次 LLM 调用上下文重复。
        cleanupFinishArtifacts(state)

        // ✅ v4 修复:从 JSONL 重建 toolCallHistory,让 TTL 驱逐机制跨重启生效。
        // 否则 toolCallHistory 重启后为空,evictExpiredToolRecords 永远 no-op,
        // 从 loadAPIMessages 还原的旧 messages 中的 tool 消息无法被 TTL 清理,
        // 只会被 maybeCompress 按 token 阈值裁剪,在阈值以下持续累积 → 无限上下文。
        // 启动时立即调用一次驱逐,避免陈旧 record 占用 toolCallHistory 浪费内存。
        try {
            val events = jsonlEventStorage.loadToolCallResultsForReplay(input.sessionId)
            if (events.isNotEmpty()) {
                val restoredRecords = events.mapNotNull { event ->
                    val toolCallId = event.data["toolCallId"] as? String
                        ?: return@mapNotNull null
                    val toolName = event.data["toolName"] as? String
                        ?: return@mapNotNull null
                    val isError = event.data["isError"] as? Boolean ?: false
                    val sequence = (event.data["sequence"] as? Number)?.toInt() ?: 0
                    val observation = event.data["observation"] as? String ?: ""
                    val cls = toolRetentionClassifier.classify(
                        toolName = toolName,
                        success = !isError,
                        isError = isError
                    )
                    ToolCallRecord(
                        sequence = sequence,
                        toolCallId = toolCallId,
                        toolName = toolName,
                        observation = observation,
                        success = !isError,
                        startedAt = event.ts,
                        reversibility = cls.reversibility,
                        recomputable = cls.recomputable,
                        priority = cls.priority,
                        expiresAtMs = if (cls.neverExpires) 0L else event.ts + cls.ttlMs
                    )
                }
                state.toolCallHistory.addAll(restoredRecords)
                Log.i(FLOW_TAG, "tool_history.restored session=${input.sessionId} count=${state.toolCallHistory.size}")
            }
        } catch (e: Exception) {
            Log.w(FLOW_TAG, "恢复 tool 历史失败: ${e.message}")
        }
        val terminationDetector = TerminationDetector(config.terminationPolicy)

        // 1. 获取全量工具名（用于 skill body 扫描）
        val allToolNames = toolRegistry.getAllToolDefinitions().map { it.function.name }.toSet()

        // 2. 列出可见 skill
        val skills = skillRegistry.listActive(skillScope, allToolNames)

        // 3. 分层构建工具白名单
        var tools = toolDefinitionBuilder.build(skills, state)

        // 4. 构建 system prompt（基于 fingerprint 缓存，同会话稳定层不变时复用）
        val systemPrompt = getOrAssembleSystemPrompt(input.sessionId, snapshot, skills)

        // 5. 构建 user message：ephemeral 层注入
        val userContent = ephemeralLayerInjector.inject(input.userMessage, snapshot.ephemeral, snapshot.multimodal)

        state.messages.add(APIMessage(role = "system", content = systemPrompt))

        // ✅ Phase 2.3: 系统约束（危机/保护模式）独立为 system 消息注入，
        //    不再混入 user message，防止 LLM 将约束与用户输入混淆。
        val systemConstraints = ephemeralLayerInjector.extractSystemConstraints(snapshot.ephemeral, snapshot.stable)
        if (!systemConstraints.isNullOrBlank()) {
            state.messages.add(APIMessage(role = "system", content = systemConstraints))
        }

        // ─── Hermes 风格分层：注入多轮对话历史（Token 预算优先） ───
        val contextWindow = ModelContextWindowMap.getContextWindow(
            preferencesStorage.currentModelId ?: "",
            preferencesStorage.currentProvider
        )
        val historyTokenBudget = (contextWindow * ReactContextManager.HISTORY_TOKEN_BUDGET_RATIO).toInt()
        val historyMessages = contextManager.buildHistoryMessages(
            sessionId = input.sessionId,
            tokenBudget = historyTokenBudget
        )
        if (historyMessages.isNotEmpty()) {
            // ✅ P1 修复:historyMessages 末尾的 user 消息是当前轮(由
            // AgentChatCoordinator.processUserMessage 在调用 ReactRunner.run() 之前
            // 已经 slidingWindowMemory.remember(userMessage)),与下面的
            // state.messages.add(userContent) 重复,需移除。
            // 注意:用 role 判断而非 content 比较 — userContent 包含 ephemeral 注入
            // (任务记忆/情感/KG),与 slidingWindowMemory 中 remember 的 messageContent
            // 文本不完全相等。
            // dropLastWhile 从末尾向前连续删除 user 消息:
            //   - 末尾是 user(当前轮)→ 删除,避免重复
            //   - 末尾是 assistant(已完整交替)→ 不删,保留
            val dedupedHistory = historyMessages.dropLastWhile { it.role == "user" }
            state.messages.addAll(dedupedHistory)
            Log.i(FLOW_TAG, "history.injected session=${input.sessionId} count=${dedupedHistory.size} tokenBudget=$historyTokenBudget")
        }

        state.messages.add(APIMessage(role = "user", content = userContent))

        Log.i(FLOW_TAG, "══════ REACT START ══════ session=${input.sessionId} maxIter=$maxIterations tools=${tools.size} skills=${skills.size}")

        // 6. 主循环
        while (state.iterationCount < maxIterations) {
            currentCoroutineContext().ensureActive()
            state.iterationCount++

            // 上下文窗口保护：超预算时触发压缩
            contextManager.maybeCompress(state, config)

            // ✅ TTL 过期驱逐：过期的可重获工具结果从上下文中移除（独立于压缩，每轮都检查）
            contextManager.evictExpiredToolRecords(state)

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
            val assistantMessage = APIMessage(
                role = "assistant",
                content = llmResult.content,
                toolCalls = toolCalls
            )
            state.messages.add(assistantMessage)
            // ✅ P0 修复:finish 工具触发的 assistant(tool_calls=[finish]) 消息不应持久化。
            // finalAnswer 已经通过 [BotResponseProcessor] 存入 short_term_memory,
            // 持久化此处会导致下次会话 [loadAPIMessages] 还原后 LLM 上下文出现 finalAnswer
            // 文本的多次重复注入。finish 对应的 assistant 消息由 cleanupFinishArtifacts
            // 在循环终止时统一从 state.messages 中清除。
            val hasFinish = toolCalls.any { it.function.name == com.example.chat.core.agent.tool.builtin.BuiltinToolNames.FINISH }
            if (!hasFinish) {
                try {
                    jsonlEventStorage.appendAPIMessage(input.sessionId, assistantMessage, role = "assistant")
                } catch (e: Exception) {
                    Log.w(FLOW_TAG, "持久化 assistant 消息失败: ${e.message}")
                }
            }

            var finishedAnswer: String? = null
            // 收集本轮需要延迟注入的 skill body system 消息
            val pendingSkillInjections = mutableListOf<APIMessage>()

            val parallelConfig = agentConfigLoader.effectiveParallelConfig(preferencesStorage)
            val rawExecutions = toolParallelExecutor.execute(
                toolCalls = toolCalls,
                config = parallelConfig,
                sessionId = input.sessionId,
                onToolStart = { tc ->
                    toolExecutionCallback?.onToolStart(tc.id, tc.function.name, tc.function.arguments, serverId = null)
                }
            )
            // P0 整轮字符预算兜底:按 contextWindow 动态阈值,把超额的最大项强制协议化
            val contextWindow = ModelContextWindowMap.getContextWindow(
                preferencesStorage.currentModelId ?: "",
                preferencesStorage.currentProvider
            )
            val executions = turnBudgetGuard.enforceTurnBudget(rawExecutions, contextWindow)
            Log.i(FLOW_TAG, "react.tools_executed count=${executions.size} parallel=${parallelConfig.enabled}")

            for (execution in executions) {
                currentCoroutineContext().ensureActive()
                val toolCall = execution.toolCall
                when (val dispatchResult = execution.result) {
                    is ToolDispatcher.DispatchResult.BuiltinIntercepted -> {
                        val handleResult = builtinToolHandler.handle(
                            builtinName = dispatchResult.name,
                            argumentsJson = dispatchResult.argumentsJson,
                            toolCall = toolCall,
                            state = state,
                            input = input,
                            config = config,
                            messageId = messageId,
                            skillScope = skillScope,
                            snapshot = snapshot,
                            allToolNames = allToolNames,
                            skills = skills,
                            toolExecutionCallback = toolExecutionCallback,
                            depth = depth,
                            runnerRun = { subInput, subConfig, subMsgId, subScope, subSnapshot, subDepth ->
                                run(subInput, subConfig, subMsgId, subScope, subSnapshot, depth = subDepth)
                            }
                        )
                        if (handleResult.finishedAnswer != null) {
                            finishedAnswer = handleResult.finishedAnswer
                        }
                        if (handleResult.pendingSkillInjection != null) {
                            pendingSkillInjections.add(handleResult.pendingSkillInjection)
                        }
                        if (handleResult.shouldRebuildTools) {
                            tools = toolDefinitionBuilder.build(skills, state)
                        }
                    }

                    is ToolDispatcher.DispatchResult.ToolResult -> {
                        val stopMessage = processToolResult(
                            toolCall = toolCall,
                            dispatchResult = dispatchResult,
                            startedAt = execution.startedAt,
                            durationMs = execution.durationMs,
                            state = state,
                            llmContent = llmResult.content,
                            input = input,
                            config = config,
                            toolExecutionCallback = toolExecutionCallback
                        )
                        if (stopMessage != null) {
                            finishedAnswer = stopMessage
                        }
                    }
                }

                if (finishedAnswer != null) break
            }

            // 本轮所有 tool result 追加完毕后，再统一注入 skill body system 消息
            pendingSkillInjections.forEach { state.messages.add(it) }

            // 本轮加载了 skill body 后，把对应 extra tools 注入到下一轮的 tools 参数
            if (state.activeSkillTools.isNotEmpty()) {
                tools = toolDefinitionBuilder.build(skills, state)
            }

            // 终止检测
            val actionSummary = toolCalls.joinToString(",") { tc ->
                val args = loopGuardrail.parseArgsForRecord(tc.function.arguments)
                "${tc.function.name}:${ToolArgsFingerprint.compute(args)}"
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
                if (terminateReason is TerminateReason.Stalled &&
                    state.stalledReflectCount < config.maxReplanCount
                ) {
                    val injected = loopGuardrail.injectStalledReflection(
                        state = state,
                        toolCalls = toolCalls,
                        repeatedAction = terminateReason.repeatedAction,
                        input = input
                    )
                    if (injected) {
                        state.stalledReflectCount++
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
                    loopGuardrail.buildTerminationMessage(terminateReason),
                    input
                )
            }

            if (finishedAnswer != null) {
                // ✅ P0 修复:finish 触发循环终止,从 state.messages 中清理掉 finish
                // 对应的 assistant(tool_calls) 消息与 tool 消息,避免与短期记忆中的
                // bot 回复(finalAnswer)在下次会话注入时重复。
                cleanupFinishArtifacts(state)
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

    // ───────────────────────── output helpers ─────────────────────────

    private suspend fun appendToolResponse(state: ReactLoopState, toolCall: ToolCall, text: String) {
        val toolMessage = APIMessage(
            role = "tool",
            content = text,
            toolCallId = toolCall.id
        )
        state.messages.add(toolMessage)
        // 迭代 1:持久化完整 tool 响应消息,跨重启可重建
        try {
            jsonlEventStorage.appendAPIMessage(state.sessionId, toolMessage, role = "tool")
        } catch (e: Exception) {
            Log.w(FLOW_TAG, "持久化 tool 响应失败: ${e.message}")
        }
    }

    /**
     * ✅ P0 修复:从 state.messages / toolCallHistory 中清理 finish 工具的所有痕迹。
     *
     * 背景:
     * - finish 的 output(finalAnswer)已经通过 [com.example.chat.core.chat.BotResponseProcessor]
     *   存入 short_term_memory,下次会话由 [com.example.chat.core.agent.react.ReactContextManager.buildHistoryMessages]
     *   注入到 LLM 上下文。
     * - 若 state.messages 中保留 `assistant(tool_calls=[finish(answer=xxx)])` +
     *   `tool(content="ok")`,LLM 上下文会出现 finalAnswer 文本的多次重复注入。
     *
     * 清理范围:
     * 1. state.messages:删除包含 finish toolCallId 的 assistant(tool_calls) 消息
     * 2. state.messages:删除 toolCallId 匹配 finish 的 tool 消息
     * 3. state.toolCallHistory:删除 toolName == "finish" 的 record(避免 v4 TTL 重建时还原)
     *
     * 调用时机:
     * - 主循环 finishedAnswer != null 循环终止时
     * - 启动时 loadAPIMessages 还原后(兜底旧数据)
     */
    private fun cleanupFinishArtifacts(state: ReactLoopState) {
        val finishToolCallIds = state.toolCallHistory
            .filter { it.toolName == com.example.chat.core.agent.tool.builtin.BuiltinToolNames.FINISH }
            .map { it.toolCallId }
            .toSet()
        if (finishToolCallIds.isEmpty()) return

        // 1. 移除包含 finish toolCallId 的 assistant(tool_calls) 消息
        val beforeAssistant = state.messages.count {
            it.role == "assistant" && !it.toolCalls.isNullOrEmpty() &&
                it.toolCalls.any { tc -> tc.id in finishToolCallIds }
        }
        state.messages.removeAll { msg ->
            msg.role == "assistant" && !msg.toolCalls.isNullOrEmpty() &&
                msg.toolCalls.any { tc -> tc.id in finishToolCallIds }
        }

        // 2. 移除 finish 对应的 tool 消息(理论上 finish 不写 tool 消息,但兜底清理)
        val beforeTool = state.messages.count {
            it.role == "tool" && it.toolCallId != null && it.toolCallId in finishToolCallIds
        }
        state.messages.removeAll { msg ->
            msg.role == "tool" && msg.toolCallId != null && msg.toolCallId in finishToolCallIds
        }

        // 3. 从 toolCallHistory 中删除 finish record(避免 v4 TTL 重建时还原)
        state.toolCallHistory.removeAll { it.toolName == com.example.chat.core.agent.tool.builtin.BuiltinToolNames.FINISH }

        if (beforeAssistant > 0 || beforeTool > 0) {
            Log.i(
                FLOW_TAG,
                "context.finish_cleanup finish_ids=${finishToolCallIds.size} " +
                    "assistant_removed=$beforeAssistant tool_removed=$beforeTool " +
                    "remaining_messages=${state.messages.size}"
            )
        }
    }

    /**
     * 处理单个裸工具执行结果：富化、记录、追加消息、UI 回调、失败检测。
     *
     * @return 如果失败检测要求终止，返回终止消息；否则返回 null。
     */
    private suspend fun processToolResult(
        toolCall: ToolCall,
        dispatchResult: ToolDispatcher.DispatchResult.ToolResult,
        startedAt: Long,
        durationMs: Long,
        state: ReactLoopState,
        llmContent: String,
        input: AgentInput,
        config: AgentConfig,
        toolExecutionCallback: ResponseGenerator.ToolExecutionCallback?
    ): String? {
        val rawResult = dispatchResult.result
        val enrichedResult = observationEnricher.enrich(
            toolName = dispatchResult.toolName,
            skillId = dispatchResult.skillId,
            result = rawResult
        )
        val sanitizedObservation = observationSanitizer.sanitize(
            toolName = dispatchResult.toolName,
            text = enrichedResult.text,
            isError = rawResult.isError
        )

        val record = run {
            // ✅ Phase 3.1: 单次分类,避免重复调用 classifier
            val cls = toolRetentionClassifier.classify(
                toolName = dispatchResult.toolName,
                success = !rawResult.isError,
                isError = rawResult.isError
            )
            ToolCallRecord(
                sequence = state.toolCallHistory.size + 1,
                toolCallId = toolCall.id,
                toolName = dispatchResult.toolName,
                toolArgs = loopGuardrail.parseArgsForRecord(toolCall.function.arguments),
                skillId = null,
                thought = llmContent,
                observation = sanitizedObservation,
                success = !rawResult.isError,
                durationMs = durationMs,
                startedAt = startedAt,
                partialOutputs = rawResult.structured,
                artifact = enrichedResult.outputArtifact,
                reversibility = cls.reversibility,
                recomputable = cls.recomputable,
                priority = cls.priority,
                expiresAtMs = if (cls.neverExpires) 0L else startedAt + cls.ttlMs
            )
        }
        state.toolCallHistory.add(record)
        state.stateSignatures.add(FailureDetector.extractSignature(sanitizedObservation))
        if (!rawResult.isError) state.consecutiveFailureCount = 0
        else state.consecutiveFailureCount++

        appendToolResponse(state, toolCall, sanitizedObservation)

        // P0 修复:持久化 tool_call 与 tool_result 到 JSONL,跨重启保留工具调用历史
        try {
            jsonlEventStorage.appendEvent(
                sessionId = input.sessionId,
                event = com.example.chat.infra.cache.JsonlEventStorage.Event(
                    type = com.example.chat.infra.cache.JsonlEventStorage.EVENT_TOOL_RESULT,
                    ts = System.currentTimeMillis(),
                    // ✅ 修复：完整存 observation（详情页需要），
                    //    observationSummary 仅作列表摘要
                    data = mapOf(
                        "toolCallId" to toolCall.id,
                        "toolName" to dispatchResult.toolName,
                        "sequence" to record.sequence,
                        "isError" to rawResult.isError,
                        "observationSummary" to sanitizedObservation.take(200),
                        "observation" to sanitizedObservation
                    )
                )
            )
        } catch (e: Exception) {
            Log.w(FLOW_TAG, "持久化 tool_result 失败: ${e.message}")
        }

        // 拦截器链：把 tool 结果转为 UI artifact
        toolInterceptorChain.interceptAll(
            toolName = dispatchResult.toolName,
            args = loopGuardrail.parseArgsForRecord(toolCall.function.arguments),
            result = enrichedResult
        )

        // 灵动岛 / UI 进度通知
        val serverId = enrichedResult.serverId
        toolExecutionCallback?.onToolResult(
            toolCallId = toolCall.id,
            toolName = dispatchResult.toolName,
            result = enrichedResult.text,
            isError = enrichedResult.isError,
            serverId = serverId,
            invokeResult = enrichedResult.invokeResult
        )
        if (enrichedResult.extra.isNotEmpty()) {
            toolExecutionCallback?.onToolExtra(dispatchResult.toolName, enrichedResult.extra)
        }

        // 失败检测
        return loopGuardrail.checkFailure(state, input, config)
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
