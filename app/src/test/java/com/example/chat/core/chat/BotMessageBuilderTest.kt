package com.example.chat.core.chat

import com.example.chat.core.memory.Sender
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * BotMessageBuilder 单元测试。
 *
 * 关注：
 * - 拆分后第一条复用 ctx.messageId（启用日志/引用关联），其余为新 UUID
 * - 所有条目共享同一个 logMessageId
 * - timestamp 单调递增
 * - 空文本返回空列表
 * - startIndex > 0 时第一条也用新 UUID（避免与 MCP App 消息 id 冲突）
 */
class BotMessageBuilderTest {

    private val builder = BotMessageBuilder()

    private fun ctx(messageId: String = "msg-1", startIndex: Int = 0) = BotMessageBuilder.Context(
        messageId = messageId,
        sessionId = "sess-1",
        baseTimestamp = 1_000_000L,
        startIndex = startIndex,
        intent = "CHAT",
    )

    @Test
    fun `空文本返回空列表`() {
        assertTrue(builder.buildSentences("", ctx()).isEmpty())
        assertTrue(builder.buildSentences("   ", ctx()).isEmpty())
    }

    @Test
    fun `单句返回单条 ChatUiMessage`() {
        val out = builder.buildSentences("你好。", ctx())
        assertEquals(1, out.size)
        assertEquals("你好。", out[0].content)
        assertEquals(Sender.BOT, out[0].sender)
        assertEquals("TEXT", out[0].type)
    }

    @Test
    fun `多句拆成多条 ChatUiMessage`() {
        val out = builder.buildSentences("第一句。第二句！第三句？", ctx())
        assertEquals(3, out.size)
        assertEquals("第一句。", out[0].content)
        assertEquals("第二句！", out[1].content)
        assertEquals("第三句？", out[2].content)
    }

    @Test
    fun `首条复用 ctx_messageId 其余为新 UUID`() {
        val out = builder.buildSentences("第一句。第二句。", ctx(messageId = "fixed-id"))
        assertEquals("fixed-id", out[0].id)
        assertNotEquals("fixed-id", out[1].id)
        // UUID 默认 36 位带连字符，仅做形态校验
        assertTrue("应为 UUID 形态", out[1].id.contains('-') && out[1].id.length >= 32)
    }

    @Test
    fun `startIndex 大于 0 时第一条也用新 UUID`() {
        // 当 MCP App 消息已经占用了 ctx.messageId 时，文本气泡都应用新 UUID
        val out = builder.buildSentences("一句话。", ctx(messageId = "shared-id", startIndex = 2))
        assertNotEquals("shared-id", out[0].id)
    }

    @Test
    fun `所有气泡共享同一个 logMessageId`() {
        val out = builder.buildSentences("第一句。第二句。第三句。", ctx(messageId = "log-1"))
        out.forEach { msg ->
            assertEquals("log-1", msg.logMessageId)
        }
    }

    @Test
    fun `timestamp 单调递增`() {
        val out = builder.buildSentences("第一句。第二句。第三句。", ctx())
        for (i in 1 until out.size) {
            assertTrue("timestamp 应单调递增: ${out[i - 1].timestamp} → ${out[i].timestamp}",
                out[i].timestamp > out[i - 1].timestamp)
        }
    }

    @Test
    fun `Markdown 块作为独立气泡`() {
        val text = """
            看代码。
            ```kotlin
            val x = 1
            ```
            就这样。
        """.trimIndent()
        val out = builder.buildSentences(text, ctx())
        assertEquals(3, out.size)
        assertEquals("看代码。", out[0].content)
        assertTrue("中间气泡是代码块", out[1].content.startsWith("```kotlin"))
        assertEquals("就这样。", out[2].content)
    }

    @Test
    fun `intent 字段透传`() {
        val out = builder.buildSentences("一句。两句。", ctx().copy(intent = "DEBUG"))
        out.forEach { assertEquals("DEBUG", it.intent) }
    }
}
