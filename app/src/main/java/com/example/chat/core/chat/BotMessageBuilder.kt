package com.example.chat.core.chat

import com.example.chat.core.memory.Sender
import com.example.chat.ui.chat.ChatUiMessage
import java.util.UUID

/**
 * Bot 消息构造器：把模型回复拆成多个气泡。
 *
 * 拆分规则委托给 [SentenceSplitter]：
 * - Markdown 块（代码块、表格、长列表、引用、标题）整块作为一个气泡
 * - 块外纯文本按句末标点（默认 `。！？.!?` + 双换行）拆句，每句一个气泡
 *
 * 仍由渲染层（Markwon）做 Markdown 解析，本类只决定"切成几条 ChatUiMessage"。
 *
 * [splitter] 由 DI 注入（携带从 yaml 加载的运行时配置）。无参构造保留默认实例，
 * 便于单元测试与不依赖 DI 的调用方使用。
 */
class BotMessageBuilder(
    private val splitter: SentenceSplitter = SentenceSplitter.DEFAULT,
) {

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
     * 把模型回复文本拆成有序的 [ChatUiMessage] 列表。
     *
     * - 第一条复用 [Context.messageId]，让长按引用 / 双击查日志的关联保留在头条上
     * - 后续每条用新 UUID，timestamp 单调递增以保持气泡排序稳定
     * - 所有条目共享同一个 `logMessageId`，撤回 / 日志查询仍可一次定位整段回复
     */
    fun buildSentences(text: String, ctx: Context): List<ChatUiMessage> {
        if (text.isBlank()) return emptyList()

        val segments = splitter.split(text)
        if (segments.isEmpty()) return emptyList()

        return segments.mapIndexed { i, seg ->
            val msgId = if (i == 0 && ctx.startIndex == 0) ctx.messageId else UUID.randomUUID().toString()
            ChatUiMessage(
                id = msgId,
                sender = Sender.BOT,
                type = "TEXT",
                content = seg,
                timestamp = ctx.baseTimestamp + ctx.startIndex + i,
                intent = ctx.intent,
                logMessageId = ctx.messageId,
            )
        }
    }
}
