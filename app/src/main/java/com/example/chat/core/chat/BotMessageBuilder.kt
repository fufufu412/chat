package com.example.chat.core.chat

import com.example.chat.core.memory.Sender
import com.example.chat.ui.chat.ChatUiMessage
import java.util.UUID

/**
 * Bot 消息构造器：把模型回复整体包装为单个 [ChatUiMessage]，由 Markdown 渲染层
 * 负责处理换行、代码块、列表等格式。
 *
 * 设计目标：
 * 1. 不再做基于标点的分句，避免同一段回复被切碎
 * 2. 整段文本作为一条消息展示，由 Markdown 解析器按换行 / 块级语法渲染
 * 3. 保留 logMessageId / intent 透传能力
 */
class BotMessageBuilder {

    /**
     * 构造上下文：携带共享元数据，确保消息保持一致性。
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
     * 将模型回复文本作为单条 [ChatUiMessage] 返回。
     *
     * @param text 模型回复文本
     * @param ctx 构造上下文
     * @return 单条消息列表（Markdown 解析由渲染层负责）
     */
    fun buildSentences(text: String, ctx: Context): List<ChatUiMessage> {
        if (text.isBlank()) return emptyList()

        val msgId = if (ctx.startIndex == 0) ctx.messageId else UUID.randomUUID().toString()
        return listOf(
            ChatUiMessage(
                id = msgId,
                sender = Sender.BOT,
                type = "TEXT",
                content = text,
                timestamp = ctx.baseTimestamp + ctx.startIndex,
                intent = ctx.intent,
                logMessageId = ctx.messageId,
            )
        )
    }
}
