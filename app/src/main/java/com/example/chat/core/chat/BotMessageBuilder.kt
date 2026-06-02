package com.example.chat.core.chat

import com.example.chat.core.chat.split.MarkdownAwareSplitStrategy
import com.example.chat.core.chat.split.SentenceSplitStrategy
import com.example.chat.core.chat.split.SentenceUnit
import com.example.chat.core.memory.Sender
import com.example.chat.ui.chat.ChatUiMessage
import java.util.UUID

/**
 * Bot 消息构造器：将分句策略产出的 [SentenceUnit] 序列映射为 [ChatUiMessage] 列表。
 *
 * 设计目标：
 * 1. 分句逻辑与消息构造解耦，coordinator 只需调用 [buildSentences]
 * 2. 共享 logMessageId / timestamp 顺序递增 / intent 透传
 * 3. 支持注入不同的 [SentenceSplitStrategy]（默认 [MarkdownAwareSplitStrategy]）
 */
class BotMessageBuilder(
    private val splitStrategy: SentenceSplitStrategy = MarkdownAwareSplitStrategy(),
) {

    /**
     * 构造上下文：携带共享元数据，确保分句后的消息保持一致性。
     *
     * @param messageId 共享的 logMessageId（用于日志关联）
     * @param sessionId 会话 ID（当前未使用，预留扩展）
     * @param baseTimestamp 基准时间戳
     * @param startIndex MCP App 消息之后开始计数（用于 timestamp 偏移）
     * @param intent 意图标签（透传到 ChatUiMessage）
     */
    data class Context(
        val messageId: String,
        val sessionId: String,
        val baseTimestamp: Long,
        val startIndex: Int,
        val intent: String?,
    )

    /**
     * 将文本分句并构造为 [ChatUiMessage] 列表。
     *
     * @param text 模型回复文本
     * @param ctx 构造上下文
     * @return 分句后的消息列表（每个单元对应一个气泡）
     */
    fun buildSentences(text: String, ctx: Context): List<ChatUiMessage> {
        if (text.isBlank()) return emptyList()

        val units = splitStrategy.split(text)
        return units.mapIndexed { index, unit ->
            ChatUiMessage(
                id = if (index == 0 && ctx.startIndex == 0) ctx.messageId
                     else UUID.randomUUID().toString(),
                sender = Sender.BOT,
                type = "TEXT",
                content = unit.content,
                timestamp = ctx.baseTimestamp + ctx.startIndex + index,
                intent = ctx.intent,
                logMessageId = ctx.messageId,
            )
        }
    }
}
