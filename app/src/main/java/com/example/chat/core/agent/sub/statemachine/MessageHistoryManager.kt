package com.example.chat.core.agent.sub.statemachine

import android.util.Log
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

        /** 压缩触发阈值（达到预算的 80% 时触发） */
        const val COMPRESSION_TRIGGER_PERCENT = 80

        /** 压缩目标（压缩到预算的 60%） */
        const val COMPRESSION_TARGET_PERCENT = 60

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

    /** 消息列表（包含 system, user, assistant, tool） */
    private val messages = mutableListOf<APIMessage>()

    /** 当前 token 使用量（估算值） */
    private var currentTokens = 0

    /** 上次压缩的消息数量（用于增量压缩） */
    private var lastCompressedCount = 0

    /** 是否已经有摘要消息 */
    private var hasSummary = false

    /**
     * 添加消息到历史
     *
     * @param message 消息对象
     * @param autoCompress 是否自动触发压缩检查
     */
    fun addMessage(message: APIMessage, autoCompress: Boolean = true) {
        messages.add(message)

        // 估算 token 增量
        val messageTokens = estimateMessageTokens(message)
        currentTokens += messageTokens

        Log.d(TAG, "添加消息: role=${message.role}, tokens≈$messageTokens, 总计≈$currentTokens")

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
     * 获取当前消息列表（只读）
     */
    fun getMessages(): List<APIMessage> = messages.toList()

    /**
     * 获取可变消息列表（用于直接操作）
     *
     * 注意：直接操作后需要调用 recalculateTokens()
     */
    fun getMutableMessages(): MutableList<APIMessage> = messages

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

        Log.i(TAG, "历史已清空，保留 ${systemMessages.size} 条 system 消息")
    }

    /**
     * 重新计算 token 数量（在直接操作消息列表后调用）
     */
    fun recalculateTokens() {
        currentTokens = messages.sumOf { estimateMessageTokens(it) }
        Log.d(TAG, "重新计算 tokens: $currentTokens")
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
     */
    private fun findToolNameForResponse(toolMsg: APIMessage): String? {
        val callId = toolMsg.toolCallId ?: return null
        // 向前搜索最近的 assistant 消息，找到匹配的 tool_call
        for (i in messages.indices.reversed()) {
            val msg = messages[i]
            if (msg.role == "assistant" && msg.toolCalls != null) {
                val matched = msg.toolCalls.find { it.id == callId }
                if (matched != null) return matched.function.name
            }
        }
        return null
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

        // 找到 system 消息的结束位置
        var systemEndIndex = 0
        while (systemEndIndex < messages.size && messages[systemEndIndex].role == "system") {
            systemEndIndex++
        }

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

        val newUsagePercent = (currentTokens.toFloat() / tokenBudget * 100).toInt()
        Log.i(TAG, "压缩完成: 消息数 ${toCompress.size} → 1, tokens≈$currentTokens (${newUsagePercent}%)")

        lastCompressedCount = messages.size
    }

    /**
     * 找到最近 N 轮完整交互的边界
     *
     * 从后向前搜索，确保保留的消息中所有 assistant(tool_calls) 都有对应的 tool result
     */
    private fun findCompleteRoundBoundary(systemEndIndex: Int, keepRounds: Int): Int {
        // 从最后一条消息向前搜索
        var roundsFound = 0
        var boundary = messages.size

        for (i in messages.indices.reversed()) {
            if (i < systemEndIndex) break

            val msg = messages[i]
            if (msg.role == "tool") {
                // 找到 tool result，向前找对应的 assistant
                val toolCallId = msg.toolCallId
                if (toolCallId != null) {
                    // 检查是否有对应的 assistant 消息
                    val hasMatchingAssistant = messages.indices.reversed().any { j ->
                        j >= i && messages[j].role == "assistant" &&
                        messages[j].toolCalls?.any { it.id == toolCallId } == true
                    }
                    if (hasMatchingAssistant) {
                        roundsFound++
                        if (roundsFound >= keepRounds) {
                            // 找到足够的完整轮次，确定边界
                            // 边界应该是这轮 assistant 之前的位置
                            boundary = findAssistantStartForToolCall(toolCallId, i)
                            break
                        }
                    }
                }
            }
        }

        return boundary
    }

    /**
     * 找到 toolCallId 对应的 assistant 消息的起始位置
     */
    private fun findAssistantStartForToolCall(toolCallId: String, toolIndex: Int): Int {
        for (j in toolIndex downTo 0) {
            val msg = messages[j]
            if (msg.role == "assistant" && msg.toolCalls?.any { it.id == toolCallId } == true) {
                return j
            }
        }
        return toolIndex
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

                            // 判断是否是错误
                            val isError = result.startsWith("错误:") ||
                                         result.startsWith("错误：") ||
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
     * 估算文本的 token 数量
     */
    private fun estimateTextTokens(text: String): Int {
        if (text.isEmpty()) return 0

        // 统计中文字符
        val chineseChars = text.count { it.code in 0x4E00..0x9FFF }

        // 统计英文单词（简化：按空格分割）
        val englishWords = text.split(Regex("\\s+")).size

        // 中文：1 字符 ≈ 2 tokens
        // 英文：1 单词 ≈ 1.3 tokens
        return (chineseChars * 2 + englishWords * 1.3).toInt()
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
