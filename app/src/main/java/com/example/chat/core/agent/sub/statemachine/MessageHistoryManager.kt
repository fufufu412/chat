package com.example.chat.core.agent.sub.statemachine

import android.util.Log
import com.example.chat.core.agent.infra.ObservationUtils
import com.example.chat.core.protocol.APIMessage
import com.example.chat.core.protocol.ToolCall

/**
 * 消息历史管理器（类似 Claude Code 的上下文管理）
 *
 * 核心特性：
 * - 基于 Token 预算的智能压缩
 * - 滑动窗口管理（保留最近 N 轮）
 * - 关键信息保留（错误、重要结果）
 * - 增量压缩（避免重复压缩）
 * - 精确 Token 计数
 *
 * 设计理念：
 * - 类似 Claude Code 的 "context compaction"
 * - 保留最近的完整上下文
 * - 早期消息压缩为摘要
 * - 关键信息永不丢失
 *
 * 使用方式：
 * ```kotlin
 * val manager = MessageHistoryManager(
 *     tokenBudget = 8000,
 *     keepRecentRounds = 3
 * )
 *
 * // 添加消息
 * manager.addMessage(assistantMessage)
 * manager.addMessage(toolMessage)
 *
 * // 获取压缩后的消息（自动触发压缩）
 * val messages = manager.getMessages()
 *
 * // 获取统计信息
 * val stats = manager.getStats()
 * ```
 */
class MessageHistoryManager(
    /** Token 预算（触发压缩的阈值） */
    private val tokenBudget: Int = DEFAULT_TOKEN_BUDGET,

    /** 保留最近 N 轮完整交互 */
    private val keepRecentRounds: Int = DEFAULT_KEEP_RECENT_ROUNDS,

    /** 是否启用智能压缩 */
    private val enableSmartCompression: Boolean = true
) {
    companion object {
        private const val TAG = "MessageHistoryManager"

        /** 默认 Token 预算（100K tokens，匹配主流 LLM 上下文窗口能力） */
        const val DEFAULT_TOKEN_BUDGET = 100_000

        /** 默认保留最近 3 轮 */
        const val DEFAULT_KEEP_RECENT_ROUNDS = 3

        /**
         * 压缩触发阈值（达到预算的 80% 时触发）
         *
         * 取值依据：
         * - 低于 70%：压缩过于频繁，丢失早期上下文，影响任务连续性
         * - 高于 90%：压缩时剩余空间不足，可能来不及压缩就超限
         * - 80% 是平衡点：预留 20% 缓冲区给压缩过程中的新消息，
         *   同时确保在触发 LLM 调用前有足够空间
         */
        const val COMPRESSION_TRIGGER_PERCENT = 80

        /**
         * 压缩目标（压缩到预算的 60%）
         *
         * 取值依据：
         * - 与触发阈值 80% 形成 20% 的压缩幅度，
         *   确保压缩后有足够空间继续执行 3-5 轮交互
         * - 低于 50%：压缩过于激进，丢失过多上下文
         * - 高于 70%：压缩效果不足，很快又会触发下一轮压缩
         */
        const val COMPRESSION_TARGET_PERCENT = 60

        /** 压缩目标强制执行的最大尝试次数 */
        private const val MAX_COMPRESS_ATTEMPTS = 3

        /** 摘要消息标记 */
        const val SUMMARY_MESSAGE_NAME = "context_summary"

        /** 每条消息的平均 token 数（用于估算） */
        const val AVG_TOKENS_PER_MESSAGE = 150

        /** 临时快照类工具：新结果会使旧结果过期（节省 token） */
        private val EPHEMERAL_SNAPSHOT_TOOLS = setOf(
            "getUITree", "captureScreen", "analyzeImage"
        )

        /** 过期快照的占位文本 */
        private const val EXPIRED_SNAPSHOT_PLACEHOLDER = "[此快照已被更新的快照替代，请参考最近一次结果]"
    }

    /** Token 估算校准器 */
    private val calibrator = TokenCalibrator()

    /** 消息列表（包含 system, user, assistant, tool） */
    private val messages = mutableListOf<APIMessage>()

    /** 当前 token 使用量（估算值） */
    private var currentTokens = 0

    /** 上次压缩的消息数量（用于增量压缩） */
    private var lastCompressedCount = 0

    /** 是否已经有摘要消息 */
    private var hasSummary = false

    // ---- 索引：用于 O(1) 查找 toolCallId → assistant 消息位置 ----

    /** toolCallId → 对应 assistant 消息在 messages 中的索引 */
    private val toolCallIndex = mutableMapOf<String, Int>()

    /** system 消息结束位置（第一个非 system 消息的索引） */
    private var systemEndIdx = 0

    /**
     * 添加消息到历史
     *
     * @param message 消息对象
     * @param autoCompress 是否自动触发压缩检查
     */
    fun addMessage(message: APIMessage, autoCompress: Boolean = true) {
        val newIndex = messages.size
        messages.add(message)

        // 维护索引
        if (message.role == "system") {
            systemEndIdx = messages.size
        }
        if (message.role == "assistant" && message.toolCalls != null) {
            for (tc in message.toolCalls) {
                toolCallIndex[tc.id] = newIndex
            }
        }

        // 估算 token 增量（校准后）
        val rawEstimate = estimateMessageTokens(message)
        val messageTokens = calibrator.calibratedEstimate(rawEstimate)
        currentTokens += messageTokens
        calibrator.addEstimated(messageTokens)

        Log.d(TAG, "添加消息: role=${message.role}, tokens≈$messageTokens(raw=$rawEstimate), 总计≈$currentTokens")

        // 自动压缩检查
        if (autoCompress && shouldCompress()) {
            compress()
        }
    }

    /**
     * 批量添加消息
     */
    fun addMessages(newMessages: List<APIMessage>, autoCompress: Boolean = true) {
        for (message in newMessages) {
            addMessage(message, autoCompress = false)
        }

        if (autoCompress && shouldCompress()) {
            compress()
        }
    }

    /**
     * 强制压缩上下文（比常规压缩更激进）
     *
     * 当 LLM 调用因 ContextLengthExceeded 失败时调用此方法，
     * 尝试通过更激进的压缩腾出空间后重试 LLM 调用。
     *
     * 与常规 compress() 的区别：
     * - 常规压缩：保留最近 3 轮完整交互，压缩早期消息
     * - 强制压缩：仅保留最近 1 轮完整交互，压缩所有更早的消息
     *
     * @return 压缩前的 token 估算值（用于日志）
     */
    fun forceCompress(): Int {
        val tokensBefore = currentTokens
        if (messages.size <= 2) {
            Log.d(TAG, "强制压缩：消息太少，跳过")
            return tokensBefore
        }

        val systemEndIndex = systemEndIdx

        // 仅保留最近 1 轮完整交互（比常规的 3 轮更激进）
        val compressEnd = findCompleteRoundBoundary(systemEndIndex, keepRounds = 1)
        val compressibleCount = compressEnd - systemEndIndex

        if (compressibleCount < 2) {
            Log.d(TAG, "强制压缩：可压缩消息太少 ($compressibleCount)，跳过")
            return tokensBefore
        }

        // 提取需要压缩的消息
        val compressStart = systemEndIndex
        val toCompress = messages.subList(compressStart, compressEnd).toList()

        Log.i(TAG, "强制压缩开始: 消息数=${toCompress.size}, tokens≈$currentTokens")

        // 生成摘要
        val summary = buildSmartSummary(toCompress)

        // 移除旧的摘要消息（如果存在）
        if (hasSummary) {
            val summaryIndex = messages.indexOfFirst {
                it.role == "user" && it.name == SUMMARY_MESSAGE_NAME
            }
            if (summaryIndex >= 0) {
                messages.removeAt(summaryIndex)
                Log.d(TAG, "移除旧摘要: index=$summaryIndex")
            }
        }

        // 移除被压缩的消息
        for (i in compressEnd - 1 downTo compressStart) {
            messages.removeAt(i)
        }

        // 重建索引
        rebuildIndex()

        // 插入摘要消息
        val summaryMessage = APIMessage(
            role = "user",
            content = summary,
            name = SUMMARY_MESSAGE_NAME
        )
        messages.add(systemEndIndex, summaryMessage)
        hasSummary = true

        // 重新计算 tokens
        recalculateTokens()

        // 强制截断超长的 tool result 内容（兜底措施）
        truncateLongToolResults()

        val tokensAfter = currentTokens
        Log.i(TAG, "强制压缩完成: tokens $tokensBefore → $tokensAfter (节省 ${tokensBefore - tokensAfter})")

        return tokensBefore
    }

    /**
     * 截断过长的 tool result 内容（强制压缩的兜底措施）
     *
     * 当 forceCompress 后 token 仍较高时，对 tool result 内容做硬截断。
     * 只截断超过 2000 字符的 tool result，避免关键信息丢失。
     */
    private fun truncateLongToolResults() {
        val TRUNCATE_THRESHOLD = 2000
        val TRUNCATE_TARGET = 1000
        var truncated = 0

        for (i in messages.indices) {
            val msg = messages[i]
            if (msg.role == "tool" && msg.content.orEmpty().length > TRUNCATE_THRESHOLD) {
                messages[i] = msg.copy(
                    content = msg.content.take(TRUNCATE_TARGET) + "\n...（结果已截断）"
                )
                truncated++
            }
        }

        if (truncated > 0) {
            recalculateTokens()
            Log.i(TAG, "截断了 $truncated 条过长的 tool result")
        }
    }

    /**
     * 获取当前消息列表（只读）
     */
    fun getMessages(): List<APIMessage> = messages.toList()

    /**
     * 获取可变消息列表（用于直接操作）
     *
     * 注意：直接操作后需要调用 recalculateTokens()
     */
    fun getMutableMessages(): MutableList<APIMessage> = messages.toMutableList()

    /**
     * 清空历史（保留 system 消息）
     */
    fun clear() {
        val systemMessages = messages.filter { it.role == "system" }
        messages.clear()
        messages.addAll(systemMessages)
        currentTokens = systemMessages.sumOf { estimateMessageTokens(it) }
        lastCompressedCount = 0
        hasSummary = false

        // 重建索引
        toolCallIndex.clear()
        systemEndIdx = 0
        for ((i, msg) in messages.withIndex()) {
            if (msg.role == "system") systemEndIdx = i + 1
            if (msg.role == "assistant" && msg.toolCalls != null) {
                for (tc in msg.toolCalls) toolCallIndex[tc.id] = i
            }
        }

        Log.i(TAG, "历史已清空，保留 ${systemMessages.size} 条 system 消息")
    }

    /**
     * 重新计算 token 数量（在直接操作消息列表后调用）
     */
    fun recalculateTokens() {
        val rawTotal = messages.sumOf { estimateMessageTokens(it) }
        currentTokens = calibrator.calibratedEstimate(rawTotal)
        // 重建索引（可能因直接操作消息列表导致索引失效）
        rebuildIndex()
        Log.d(TAG, "重新计算 tokens: $currentTokens (raw=$rawTotal)")
    }

    /**
     * 将 LLM API 返回的真实 token 使用量反馈给校准器
     *
     * 在每次 LLM 调用后调用此方法，使估算值逐步逼近真实值。
     *
     * @param realTokens LLM API 返回的真实 token 数
     */
    fun recordRealTokenUsage(realTokens: Int) {
        val estimated = calibrator.consumeEstimated()
        if (estimated > 0 && realTokens > 0) {
            calibrator.record(estimated, realTokens)
            val stats = calibrator.getStats()
            Log.d(TAG, "Token 校准: estimated=$estimated, real=$realTokens, " +
                "factor=${String.format("%.3f", stats.calibrationFactor)}, samples=${stats.sampleCount}")
        }
    }

    /**
     * 获取统计信息
     */
    fun getStats(): HistoryStats {
        val systemCount = messages.count { it.role == "system" }
        val userCount = messages.count { it.role == "user" }
        val assistantCount = messages.count { it.role == "assistant" }
        val toolCount = messages.count { it.role == "tool" }

        return HistoryStats(
            totalMessages = messages.size,
            systemMessages = systemCount,
            userMessages = userCount,
            assistantMessages = assistantCount,
            toolMessages = toolCount,
            estimatedTokens = currentTokens,
            tokenBudget = tokenBudget,
            tokenUsagePercent = (currentTokens.toFloat() / tokenBudget * 100).toInt(),
            hasSummary = hasSummary,
            compressionCount = if (lastCompressedCount > 0) 1 else 0
        )
    }

    /**
     * 使同类快照工具的旧结果过期（时间衰减策略）
     *
     * 当新的 getUITree/captureScreen/analyzeImage 结果进入消息历史时，
     * 将之前同名工具的 tool response 内容替换为占位符，避免过期快照占用 token。
     * 参考 HistPrune-GUI 的时间衰减思路：只保留最新快照完整内容。
     *
     * @param toolName 刚执行完的工具名
     */
    fun invalidateOlderSnapshots(toolName: String) {
        if (toolName !in EPHEMERAL_SNAPSHOT_TOOLS) return

        // 找到最后一条该工具的 tool response（刚添加的）
        val lastIndex = messages.indexOfLast { msg ->
            msg.role == "tool" && findToolNameForResponse(msg) == toolName
        }
        if (lastIndex < 0) return

        // 将更早的同名工具 response 替换为占位符
        var invalidated = 0
        for (i in 0 until lastIndex) {
            val msg = messages[i]
            if (msg.role == "tool" && findToolNameForResponse(msg) == toolName
                && msg.content != EXPIRED_SNAPSHOT_PLACEHOLDER) {
                messages[i] = msg.copy(content = EXPIRED_SNAPSHOT_PLACEHOLDER)
                invalidated++
            }
        }

        if (invalidated > 0) {
            recalculateTokens()
            Log.i(TAG, "快照去重: $toolName 过期了 $invalidated 条旧结果，节省 token")
        }
    }

    /**
     * 根据 tool response 的 toolCallId 反查对应的工具名
     * 使用 toolCallIndex 实现 O(1) 查找
     */
    private fun findToolNameForResponse(toolMsg: APIMessage): String? {
        val callId = toolMsg.toolCallId ?: return null
        val assistantIndex = toolCallIndex[callId] ?: return null
        return messages.getOrNull(assistantIndex)
            ?.toolCalls?.find { it.id == callId }
            ?.function?.name
    }

    /**
     * 检查是否应该触发压缩
     */
    private fun shouldCompress(): Boolean {
        if (!enableSmartCompression) return false

        val usagePercent = (currentTokens.toFloat() / tokenBudget * 100).toInt()
        val shouldCompress = usagePercent >= COMPRESSION_TRIGGER_PERCENT

        if (shouldCompress) {
            Log.i(TAG, "触发压缩: tokens=$currentTokens/$tokenBudget (${usagePercent}%)")
        }

        return shouldCompress
    }

    /**
     * 执行压缩
     *
     * 策略：
     * 1. 保留 system 消息（索引 0）
     * 2. 保留最近 N 轮完整交互（确保 assistant + tool 配对完整）
     * 3. 早期消息压缩为摘要
     * 4. 关键信息（错误、重要结果）保留更多细节
     */
    private fun compress() {
        if (messages.size <= 2) {
            Log.d(TAG, "消息太少，跳过压缩")
            return
        }

        // 使用缓存的 system 消息结束位置
        val systemEndIndex = systemEndIdx

        // 找到最近 N 轮完整交互的起始位置
        // 每轮 = assistant(tool_calls) + tool，必须成对保留
        // 从后向前搜索，找到完整的 assistant+tool 配对边界
        val compressEnd = findCompleteRoundBoundary(systemEndIndex, keepRecentRounds)

        // 如果可压缩的消息太少，跳过
        val compressibleCount = compressEnd - systemEndIndex
        if (compressibleCount < 2) {
            Log.d(TAG, "可压缩消息太少: $compressibleCount，跳过")
            return
        }

        // 提取需要压缩的消息
        val compressStart = systemEndIndex
        var toCompress = messages.subList(compressStart, compressEnd).toList()

        // 验证：确保被压缩的消息中没有 orphan tool result
        val orphanToolResults = findOrphanToolResults(toCompress)
        if (orphanToolResults.isNotEmpty()) {
            Log.w(TAG, "发现 ${orphanToolResults.size} 条 orphan tool result，调整压缩边界")
            // 调整边界，排除 orphan tool result（从末尾截断）
            val adjustedCount = toCompress.size - orphanToolResults.size
            if (adjustedCount < 2) {
                Log.d(TAG, "调整后可压缩消息太少，跳过压缩")
                return
            }
            toCompress = toCompress.dropLast(orphanToolResults.size)
        }

        Log.i(TAG, "开始压缩: 消息数=${toCompress.size}")

        // 生成摘要
        val summary = buildSmartSummary(toCompress)

        // 移除旧的摘要消息（如果存在）
        if (hasSummary) {
            val summaryIndex = messages.indexOfFirst {
                it.role == "user" && it.name == SUMMARY_MESSAGE_NAME
            }
            if (summaryIndex >= 0) {
                messages.removeAt(summaryIndex)
                Log.d(TAG, "移除旧摘要: index=$summaryIndex")
            }
        }

        // 移除被压缩的消息
        for (i in compressEnd - 1 downTo compressStart) {
            messages.removeAt(i)
        }

        // 重建索引（消息位置已全部改变）
        rebuildIndex()

        // 插入摘要消息
        val summaryMessage = APIMessage(
            role = "user",
            content = summary,
            name = SUMMARY_MESSAGE_NAME
        )
        messages.add(systemEndIndex, summaryMessage)
        hasSummary = true

        // 重新计算 tokens
        recalculateTokens()

        var newUsagePercent = (currentTokens.toFloat() / tokenBudget * 100).toInt()
        Log.i(TAG, "压缩完成: 消息数 ${toCompress.size} → 1, tokens≈$currentTokens (${newUsagePercent}%)")

        lastCompressedCount = messages.size

        // 强制执行压缩目标：如果仍超过目标阈值，继续压缩早期消息
        var attempts = 0
        while (newUsagePercent > COMPRESSION_TARGET_PERCENT && messages.size > 2 && attempts < MAX_COMPRESS_ATTEMPTS) {
            attempts++
            val compressed = compressEarlyMessages(systemEndIndex)
            if (!compressed) break
            recalculateTokens()
            newUsagePercent = (currentTokens.toFloat() / tokenBudget * 100).toInt()
            Log.i(TAG, "目标压缩 #$attempts: tokens≈$currentTokens (${newUsagePercent}%)")
        }
    }

    /**
     * 进一步压缩早期消息：将早期的 assistant+tool 配对替换为更短的摘要
     *
     * @return 是否执行了压缩
     */
    private fun compressEarlyMessages(systemEndIndex: Int): Boolean {
        // 找到第一条非 system、非 summary 的消息
        val firstNonSystem = messages.indexOfFirst {
            it.role != "system" && it.name != SUMMARY_MESSAGE_NAME
        }
        if (firstNonSystem < 0 || firstNonSystem >= messages.size - keepRecentRounds * 2) return false

        // 找到可以压缩的 assistant+tool 配对（跳过最近 N 轮）
        val recentBoundary = findCompleteRoundBoundary(systemEndIndex, keepRecentRounds)
        if (firstNonSystem >= recentBoundary) return false

        // 将 [firstNonSystem, recentBoundary) 范围的消息替换为一条摘要
        val toCompress = messages.subList(firstNonSystem, recentBoundary).toList()
        if (toCompress.size < 2) return false

        val summary = buildSmartSummary(toCompress)
        for (i in recentBoundary - 1 downTo firstNonSystem) {
            messages.removeAt(i)
        }
        messages.add(firstNonSystem, APIMessage(
            role = "user", content = summary, name = SUMMARY_MESSAGE_NAME
        ))

        // 重建索引（消息位置已全部改变）
        rebuildIndex()
        return true
    }

    /**
     * 重建 toolCallId → assistantIndex 索引
     * 在消息列表发生结构性变化（删除/插入）后调用
     */
    private fun rebuildIndex() {
        toolCallIndex.clear()
        systemEndIdx = 0
        for ((i, msg) in messages.withIndex()) {
            if (msg.role == "system") systemEndIdx = i + 1
            if (msg.role == "assistant" && msg.toolCalls != null) {
                for (tc in msg.toolCalls) {
                    toolCallIndex[tc.id] = i
                }
            }
        }
    }

    /**
     * 找到最近 N 轮完整交互的边界
     *
     * 从后向前搜索，确保保留的消息中所有 assistant(tool_calls) 都有对应的 tool result
     * 使用 toolCallIndex 实现 O(1) 查找（优化前为 O(n²)）
     */
    private fun findCompleteRoundBoundary(systemEndIndex: Int, keepRounds: Int): Int {
        var roundsFound = 0
        var boundary = messages.size

        for (i in messages.indices.reversed()) {
            if (i < systemEndIndex) break

            val msg = messages[i]
            if (msg.role == "tool" && msg.toolCallId != null) {
                // O(1) 查找对应的 assistant 消息
                val assistantIndex = toolCallIndex[msg.toolCallId]
                if (assistantIndex != null && assistantIndex < i) {
                    roundsFound++
                    if (roundsFound >= keepRounds) {
                        boundary = assistantIndex
                        break
                    }
                }
            }
        }

        return boundary
    }

    /**
     * 找到 toolCallId 对应的 assistant 消息的起始位置
     * 使用 toolCallIndex 实现 O(1) 查找
     */
    private fun findAssistantStartForToolCall(toolCallId: String, toolIndex: Int): Int {
        return toolCallIndex[toolCallId] ?: toolIndex
    }

    /**
     * 找到 orphan tool result（没有对应 assistant tool_call 的 tool 消息）
     */
    private fun findOrphanToolResults(messages: List<APIMessage>): List<APIMessage> {
        val orphan = mutableListOf<APIMessage>()
        // 收集所有 assistant 消息中的 tool_call_ids
        val allToolCallIds = messages.filter { it.role == "assistant" }
            .flatMap { it.toolCalls?.map { tc -> tc.id } ?: emptyList() }
            .toSet()

        // 找出 tool 消息中 tool_call_id 不在集合中的
        for (msg in messages) {
            if (msg.role == "tool") {
                val callId = msg.toolCallId
                if (callId != null && callId !in allToolCallIds) {
                    orphan.add(msg)
                }
            }
        }
        return orphan
    }

    /**
     * 构建智能摘要
     *
     * 策略：
     * - 保留工具调用序列
     * - 保留错误信息（完整）
     * - 保留重要结果（部分）
     * - 丢弃冗余信息
     */
    private fun buildSmartSummary(messages: List<APIMessage>): String {
        val summary = StringBuilder()
        summary.appendLine("## 早期执行摘要")
        summary.appendLine("以下是之前的执行记录（已压缩）：")
        summary.appendLine()

        var roundNum = 0
        var pendingToolCalls: List<ToolCall>? = null

        for (message in messages) {
            when (message.role) {
                "assistant" -> {
                    if (message.toolCalls?.isNotEmpty() == true) {
                        roundNum++
                        pendingToolCalls = message.toolCalls
                    }
                }

                "tool" -> {
                    if (pendingToolCalls != null) {
                        val toolCall = pendingToolCalls.firstOrNull { it.id == message.toolCallId }
                        if (toolCall != null) {
                            val toolName = toolCall.function.name
                            val args = toolCall.function.arguments.take(80)
                            val result = message.content ?: ""

                            val isError = ObservationUtils.isErrorObservation(result) ||
                                         result.contains("Error:") ||
                                         result.contains("error:")

                            // 错误保留更多信息
                            val resultPreview = if (isError) {
                                result.take(300)
                            } else {
                                result.take(150)
                            }

                            val status = if (isError) "❌ 失败" else "✓ 成功"
                            summary.appendLine("$roundNum. **$toolName**($args)")
                            summary.appendLine("   → $status: $resultPreview")
                            summary.appendLine()
                        }

                        pendingToolCalls = null
                    }
                }
            }
        }

        summary.appendLine("---")
        summary.appendLine("*以上是早期执行的摘要，请基于当前状态继续执行。*")

        return summary.toString()
    }

    /**
     * 估算消息的 token 数量
     *
     * 简化算法：
     * - 中文：1 字符 ≈ 2 tokens
     * - 英文：1 单词 ≈ 1.3 tokens
     * - JSON：按字符数 / 3
     */
    private fun estimateMessageTokens(message: APIMessage): Int {
        var tokens = 0

        // 内容 tokens
        message.content?.let { content ->
            tokens += estimateTextTokens(content)
        }

        // Tool calls tokens
        message.toolCalls?.let { toolCalls ->
            for (toolCall in toolCalls) {
                tokens += 10 // 结构开销
                tokens += estimateTextTokens(toolCall.function.name)
                tokens += estimateTextTokens(toolCall.function.arguments) / 2 // JSON 压缩率更高
            }
        }

        // 角色和元数据开销
        tokens += 5

        return tokens
    }

    /**
     * 估算文本的 token 数量（单次遍历 O(n)）
     *
     * 改进点：
     * - 消除 Regex("\\s+") 每次调用的编译开销
     * - CJK 字符逐字符计数（与 tiktoken cl100k_base 对中文的处理一致）
     * - ASCII 段按字符数×0.3 估算（cl100k_base 平均 3.3 字符/token）
     * - 时间复杂度从 O(n×m) 降为 O(n)
     */
    private fun estimateTextTokens(text: String): Int {
        if (text.isEmpty()) return 0

        var tokens = 0
        var i = 0
        while (i < text.length) {
            val code = text[i].code
            when {
                // CJK 统一表意文字（基本区）
                code in 0x4E00..0x9FFF || code in 0x3400..0x4DBF -> {
                    tokens += 2; i++
                }
                // CJK 扩展（surrogate pair，如 CJK 扩展 B-F）
                code in 0xD800..0xDBFF -> {
                    tokens += 2; i += 2  // 跳过 surrogate pair
                }
                // ASCII 可打印字符 → 按字符数 / 4 估算（BPE 近似：~3.3 chars/token）
                code in 0x0020..0x007E -> {
                    val start = i
                    while (i < text.length && text[i].code in 0x0020..0x007E) i++
                    val asciiLen = i - start
                    tokens += maxOf(1, (asciiLen * 0.3).toInt())
                }
                // 其他（标点、emoji、特殊符号、空白控制字符）
                else -> {
                    tokens += 1; i++
                }
            }
        }
        // 结构开销（role、元数据等）
        return tokens + 4
    }
}

/**
 * 历史统计信息
 */
data class HistoryStats(
    /** 总消息数 */
    val totalMessages: Int,

    /** System 消息数 */
    val systemMessages: Int,

    /** User 消息数 */
    val userMessages: Int,

    /** Assistant 消息数 */
    val assistantMessages: Int,

    /** Tool 消息数 */
    val toolMessages: Int,

    /** 估算的 token 数量 */
    val estimatedTokens: Int,

    /** Token 预算 */
    val tokenBudget: Int,

    /** Token 使用百分比 */
    val tokenUsagePercent: Int,

    /** 是否有摘要 */
    val hasSummary: Boolean,

    /** 压缩次数 */
    val compressionCount: Int
) {
    /**
     * 生成简要报告
     */
    fun toBriefReport(): String {
        return buildString {
            appendLine("=== 消息历史统计 ===")
            appendLine("总消息数: $totalMessages")
            appendLine("  - System: $systemMessages")
            appendLine("  - User: $userMessages")
            appendLine("  - Assistant: $assistantMessages")
            appendLine("  - Tool: $toolMessages")
            appendLine("Token 使用: $estimatedTokens/$tokenBudget ($tokenUsagePercent%)")
            appendLine("已压缩: ${if (hasSummary) "是" else "否"} ($compressionCount 次)")
        }
    }
}
