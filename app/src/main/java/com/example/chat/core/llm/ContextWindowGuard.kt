package com.example.chat.core.llm

/**
 * 上下文窗口保护工具
 *
 * Token 感知消息裁剪：从消息列表尾部保留最新消息，直到估算 token 不超过预算。
 * 用于普通聊天场景和 Agent 场景的上下文窗口保护。
 *
 * 估算逻辑与 MessageHistoryManager.estimateTextTokens() 保持一致：
 * - CJK 字符：2 token/字
 * - ASCII 可打印字符：0.3 token/字（cl100k_base 平均 3.3 字符/token）
 * - 其他字符：1 token/字符
 */
object ContextWindowGuard {

    /** 输出 token 预留（防止上下文填满导致输出截断） */
    const val OUTPUT_RESERVE_TOKENS = 4_000

    /** 系统 prompt 预留（不在消息列表中，需单独计算） */
    const val SYSTEM_PROMPT_RESERVE_TOKENS = 2_000

    /** 每条消息的结构开销（role、元数据等） */
    private const val MESSAGE_OVERHEAD_TOKENS = 5

    /**
     * Token 感知裁剪：从消息列表尾部保留最新消息，直到估算 token 不超过预算。
     *
     * @param messages 按时间顺序的消息列表（最旧在前）
     * @param tokenEstimator 每条消息的 token 估算函数
     * @param contextWindow 模型上下文窗口大小
     * @param systemPrompt 系统提示词（不在 messages 中，需单独计算）
     * @param maxOutputTokens 预留给输出的 token 数
     * @return 裁剪后的消息列表（保持原顺序）
     */
    fun <T> trimToFit(
        messages: List<T>,
        tokenEstimator: (T) -> Int,
        contextWindow: Int,
        systemPrompt: String? = null,
        maxOutputTokens: Int = OUTPUT_RESERVE_TOKENS
    ): List<T> {
        val systemTokens = systemPrompt?.let { estimateTextTokens(it) } ?: SYSTEM_PROMPT_RESERVE_TOKENS
        val reserveTokens = systemTokens + maxOutputTokens
        val budget = contextWindow - reserveTokens
        if (budget <= 0 || messages.isEmpty()) return emptyList()

        var used = 0
        val result = mutableListOf<T>()
        // 从最新消息开始，向前累积
        for (msg in messages.reversed()) {
            val tokens = tokenEstimator(msg)
            if (used + tokens > budget) break
            used += tokens
            result.add(0, msg) // 保持原顺序
        }
        return result
    }

    /**
     * 估算文本的 token 数量
     *
     * 与 MessageHistoryManager.estimateTextTokens() 保持一致。
     * 单次遍历 O(n)，无需正则。
     */
    fun estimateTextTokens(text: String): Int {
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
                // CJK 扩展（surrogate pair）
                code in 0xD800..0xDBFF -> {
                    tokens += 2; i += 2
                }
                // ASCII 可打印字符 → 按字符数 × 0.3 估算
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
        return tokens + 4 // 结构开销
    }

    /**
     * 估算消息的 token 数量（用于 APIMessage 类型的消息）
     *
     * @param content 消息内容
     * @return 估算的 token 数（包含消息结构开销）
     */
    fun estimateMessageTokens(content: String): Int {
        return estimateTextTokens(content) + MESSAGE_OVERHEAD_TOKENS
    }
}
