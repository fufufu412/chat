package com.example.chat.core.agent.react

import android.util.Log
import com.example.chat.core.agent.config.AgentConfigLoader
import com.example.chat.core.agent.context.ContextBudgetCalculator
import com.example.chat.core.agent.context.ToolCallRecord
import com.example.chat.core.agent.infra.CompressedContext
import com.example.chat.core.agent.infra.ContextCompressor
import com.example.chat.core.llm.ContextWindowGuard
import com.example.chat.core.memory.Sender
import com.example.chat.core.memory.SlidingWindowMemory
import com.example.chat.core.protocol.APIMessage
import com.example.chat.core.role.ModelContextWindowMap
import com.example.chat.infra.event.ContextUsageBus
import com.example.chat.infra.storage.PreferencesStorage
import javax.inject.Inject
import javax.inject.Singleton

/**
 * 上下文管理器（Hermes 风格拆分，对应 Hermes 的 context_engine + turn_context 部分）。
 *
 * 职责：
 * 1. 上下文窗口保护：超预算时触发压缩
 * 2. 消息重建：用压缩结果重建 messages，保持工具对完整性
 * 3. 工具对清理：清理 dangling tool_call / tool_result
 * 4. 上下文使用率上报
 * 5. Token 估算
 * 6. 历史消息构建（从滑动窗口记忆注入最近 N 轮对话）
 *
 * 从 [ReactRunner] 抽取，供主循环和子代理复用。
 */
@Singleton
class ReactContextManager @Inject constructor(
    private val contextCompressor: ContextCompressor,
    private val slidingWindowMemory: SlidingWindowMemory,
    private val contextUsageBus: ContextUsageBus,
    private val agentConfigLoader: AgentConfigLoader,
    private val preferencesStorage: PreferencesStorage,
    /**
     * JSONL 事件存储,用于持久化压缩摘要与 tool_call 历史。
     * P0 修复:摘要跨重启保留,避免重复触发 LLM 摘要调用。
     */
    private val jsonlEventStorage: com.example.chat.infra.cache.JsonlEventStorage
) {
    companion object {
        private const val FLOW_TAG = "AgentFlow"

        /** 注入到 LLM 的历史对话最大条数（约 10 轮完整 user/assistant，兜底上限） */
        const val HISTORY_INJECT_LIMIT = 20

        /** 历史消息占上下文窗口的比例上限（默认 15%，超额时按 token 裁剪） */
        const val HISTORY_TOKEN_BUDGET_RATIO = 0.15

        /**
         * 占位 tool 消息文案。
         *
         * 关键设计：明确告知 LLM "原 observation 在上下文清理时被移除"，
         * 避免 LLM 误以为工具调用失败或返回空结果。提示 LLM 可重新调用。
         */
        const val PLACEHOLDER_TOOL_RESULT =
            "[工具结果不可用：原 observation 在上下文清理时被移除。" +
                "如需该工具的实际输出，请重新调用或告知我。]"
    }

    /**
     * 上下文窗口保护：基于当前模型窗口的比例阈值触发压缩，重建 messages 保护工具对完整性。
     *
     * @return true 表示触发了压缩
     */
    suspend fun maybeCompress(state: ReactLoopState, config: com.example.chat.core.agent.model.config.AgentConfig): Boolean {
        if (!agentConfigLoader.effectiveCompressionEnabled(preferencesStorage)) return false
        if (state.messages.size <= 2) return false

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
        if (currentTokens <= thresholdTokens) return false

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

        // P0 修复:将本次摘要持久化到 JSONL,跨重启保留
        if (compressed.summary != null) {
            try {
                jsonlEventStorage.appendEvent(
                    sessionId = state.sessionId,
                    event = com.example.chat.infra.cache.JsonlEventStorage.Event(
                        type = com.example.chat.infra.cache.JsonlEventStorage.EVENT_SUMMARY,
                        ts = System.currentTimeMillis(),
                        data = mapOf(
                            "summary" to compressed.summary,
                            "summaryLine" to compressed.summaryLine,
                            "didSummarize" to compressed.didSummarize,
                            "condensedCount" to compressed.condensedRecords.size,
                            "recentCount" to compressed.recentRecords.size
                        )
                    )
                )
            } catch (e: Exception) {
                Log.w(FLOW_TAG, "持久化摘要失败: ${e.message}")
            }
        }

        // 用压缩结果重建 messages
        rebuildMessages(state, compressed)

        // P0 修复:裁剪 toolCallHistory，只保留 recentRecords 对应的记录，
        // 防止 toolCallHistory 只增不减导致内存泄漏和后续压缩效率下降。
        val keptIds = compressed.recentRecords.map { it.toolCallId }.toSet()
        val beforeCount = state.toolCallHistory.size
        state.toolCallHistory.removeAll { it.toolCallId !in keptIds }
        val removedCount = beforeCount - state.toolCallHistory.size
        if (removedCount > 0) {
            Log.i(FLOW_TAG, "context.trim_history removed=$removedCount kept=${state.toolCallHistory.size}")
        }

        val remainingTokens = estimateMessagesTokens(state.messages)
        Log.i(
            FLOW_TAG,
            "context.compressed tokens=$remainingTokens threshold=$thresholdTokens " +
                "didSummarize=${compressed.didSummarize}"
        )

        // 上报使用率
        emitContextUsage(currentTokens = remainingTokens, contextWindow = contextWindow, didCompress = true)
        return true
    }

    /**
     * 从滑动窗口记忆构建最近 N 轮 user/assistant 对话，转换为 LLM 消息格式注入。
     *
     * ✅ Phase 1.5: 历史窗口从"固定条数"改为"Token 预算优先"。
     * - 按 contextWindow × HISTORY_TOKEN_BUDGET_RATIO（15%）计算 token 预算
     * - 从最近向前累加 token，超预算停止
     * - limit 保留为最大条数上限（防极短消息无限注入）
     *
     * 协议约束（必须遵守，避免破坏 LLM 协议）：
     * 1. user/assistant 必须严格交替 → 用 expectedRole 强制以 user 开头
     * 2. 不混入 tool 消息 → 过滤 sender 为 TYPING 的消息
     * 3. 已撤回消息排除 → 过滤 metadata["isRevoked"] == true
     * 4. 空内容消息排除（避免破坏 assistant 结尾）
     * 5. 永远以 user 开头 → 若首条是 assistant，跳过该条
     */
    fun buildHistoryMessages(
        sessionId: String,
        limit: Int = HISTORY_INJECT_LIMIT,
        tokenBudget: Int = 0
    ): List<APIMessage> {
        if (limit <= 0) return emptyList()

        val recentMessages = slidingWindowMemory.getRecentMessages(sessionId, limit)
            .filter { it.sender != Sender.TYPING }
            .filter { it.metadata["isRevoked"] != true }
            .filter { it.content.isNotBlank() }

        // Token 预算：从最近向前累加
        val effectiveBudget = if (tokenBudget > 0) tokenBudget else Int.MAX_VALUE

        // 规整为 user → assistant 严格交替，且以 user 开头
        val result = mutableListOf<APIMessage>()
        var expectedRole = "user"
        var usedTokens = 0
        for (msg in recentMessages.reversed()) {
            val role = if (msg.sender == Sender.USER) "user" else "assistant"
            if (role != expectedRole) {
                continue
            }
            val msgTokens = ContextWindowGuard.estimateMessageTokens(msg.content)
            if (usedTokens + msgTokens > effectiveBudget && result.isNotEmpty()) break
            result.add(0, APIMessage(role = role, content = msg.content))
            usedTokens += msgTokens
            expectedRole = if (expectedRole == "user") "assistant" else "user"
        }

        return result
    }

    /**
     * 估算当前 messages 的 token 数（仅用于上下文预算判断）。
     */
    fun estimateMessagesTokens(messages: List<APIMessage>): Int {
        return messages.sumOf { msg ->
            ContextWindowGuard.estimateMessageTokens(msg.content) +
                (msg.toolCalls?.sumOf { tc -> ContextWindowGuard.estimateTextTokens(tc.function.arguments) } ?: 0)
        }
    }

    /**
     * 判断上一轮对话是否已经完成（存在 BOT 文本最终回复）。
     *
     * 用途：避免把 JSONL 中已完成的 tool_call/tool_result 序列重新注入 LLM 上下文，
     * 导致模型误以为需要再次调用工具（例如 ScheduleTool MCP App 卡片反复触发）。
     *
     * 判断逻辑：短期记忆中最近两条为 [BOT, USER]，说明上一轮以 BOT 回复结束、
     * 当前是新的 user 轮次，无需恢复旧 tool 历史。
     *
     * @return true 表示上一轮已完成；false 表示可能未完成的跨重启任务，应恢复 tool 历史。
     */
    fun isPreviousTurnCompleted(sessionId: String): Boolean {
        val recent = slidingWindowMemory.getRecentMessages(sessionId, 2)
        return recent.size >= 2 && recent[0].sender == Sender.BOT && recent[1].sender == Sender.USER
    }

    // ─── 内部方法 ───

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
     *
     * P0 修复：占位文案从"[工具结果已移除]"改为明确说明,
     * 防止 LLM 误判为"工具失败"。孤立 tool 消息丢弃加 Log.d 便于排查。
     */
    internal fun sanitizeToolPairs(messages: List<APIMessage>): List<APIMessage> {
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
                    } else {
                        Log.d(FLOW_TAG, "sanitizeToolPairs: dropped orphan tool msg id=$id " +
                            "(not in assistantToolCallIds or duplicate)")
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
                                    content = PLACEHOLDER_TOOL_RESULT,
                                    toolCallId = tc.id
                                )
                                Log.d(FLOW_TAG, "sanitizeToolPairs: injected placeholder for " +
                                    "dangling tool_call id=${tc.id} name=${tc.function.name}")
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
     * TTL 过期驱逐：主动将已过期的 tool_call 关联消息从 context 彻底移除。
     *
     * ✅ Phase 3.1 修复：之前仅设置了 expiresAtMs 但无代码做主动驱逐，
     * 导致中午 12 点的工具调用到下午 4 点仍占用上下文。
     *
     * ✅ v5 修复：不再替换为 TTL 占位文本，而是**整条删除** `assistant(tool_calls)` 消息 + `tool` 消息。
     * 彻底失效，LLM 视为从未发生过；避免占位文本误导 LLM 误以为工具结果仍有效。
     * 所有工具（包括 IRREVERSIBLE / 错误记录）都参与 TTL 驱逐，不再有 `recomputable` 限制。
     *
     * 对被驱逐的记录：
     * 1. 从 toolCallHistory 中移除
     * 2. 从 messages 中删除对应的 `tool` 消息
     * 3. 从 messages 中删除包含过期 toolCallId 的 `assistant(tool_calls)` 消息整条
     *
     * 协议注意事项：assistant 消息整条删除后，其 content（LLM 思考）也一并丢弃。
     * 这意味着 30 分钟前的 LLM 思考记录也会被抹除——按"全部失效"诉求，视为无需追溯。
     *
     * @return 驱逐的 record 数量
     */
    fun evictExpiredToolRecords(state: ReactLoopState): Int {
        val nowMs = System.currentTimeMillis()

        // 第一遍：找出 toolCallHistory 中已过期的记录（不再要求 recomputable）
        val expiredRecords = state.toolCallHistory.filter { it.isExpired(nowMs) }
        if (expiredRecords.isEmpty()) return 0

        val expiredIdsSet = expiredRecords.map { it.toolCallId }.toSet()

        // 从 toolCallHistory 移除
        state.toolCallHistory.removeAll { it.isExpired(nowMs) }

        // 从 messages 中删除：对应 tool 消息 + 包含过期 toolCallId 的 assistant(tool_calls) 消息
        // 整条删除，不替换为占位文本——彻底失效
        val messagesBefore = state.messages.size
        state.messages.removeAll { msg ->
            (msg.role == "tool" && msg.toolCallId in expiredIdsSet) ||
                (msg.role == "assistant" && msg.toolCalls?.any { it.id in expiredIdsSet } == true)
        }
        val messagesRemoved = messagesBefore - state.messages.size

        Log.i(
            FLOW_TAG,
            "context.ttl_eviction evicted=${expiredRecords.size} messages_removed=$messagesRemoved " +
                "tools=${expiredRecords.map { it.toolName }.distinct()} " +
                "remaining_history=${state.toolCallHistory.size} " +
                "remaining_messages=${state.messages.size}"
        )
        return expiredRecords.size
    }

    /**
     * 上报压缩后的上下文使用率到 [ContextUsageBus]。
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
}
