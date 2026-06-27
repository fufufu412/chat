package com.example.chat.ui.chat.widget

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 验证 [TypingStreamStore] 在 stop / restart 场景下的清空语义。
 *
 * **为什么这个测试重要**：
 * - TypingStreamStore 是 Hilt @Singleton，跨 ChatActivity 重建保留 streamLog。
 * - 用户反馈"stop 后立即 send 新消息"时，store 残留旧内容会让
 *   新 TypingMessageViewHolder.bind() 撞上陈旧数据。
 * - 修复点：`stopGeneration` / `sendMessage` / `sendEmojiMessage`
 *   都同步调 `typingStreamStore.clear(TYPING_INDICATOR_ID)`。
 *
 * 本测试验证 store 自身的清空逻辑（被谁调不重要，关键是清完后能正确释放）。
 */
class TypingStreamStoreClearTest {

    @Test
    fun `clear removes streamLog and resets currentMessageId`() {
        val store = TypingStreamStore()
        val log = store.acquire("typing_indicator")
        log.appendLine(ThinkingStreamLog.Level.THOUGHT, "thinking...")
        log.appendLine(ThinkingStreamLog.Level.CONTENT, "answer")

        // 先验证有数据
        assertEquals(2, log.snapshot().size)
        assertTrue(store.hasStream("typing_indicator"))

        // 关键：clear 后 store 不应再持有 streamLog
        store.clear("typing_indicator")
        assertFalse(store.hasStream("typing_indicator"))

        // 验证：下次 acquire 拿到的是新 streamLog（旧引用已被释放）
        val newLog = store.acquire("typing_indicator")
        assertNotSame("clear 后 acquire 应返回新对象", log, newLog)
        assertEquals("新 streamLog 应为空", 0, newLog.snapshot().size)
    }

    @Test
    fun `clear with mismatched messageId is no-op`() {
        val store = TypingStreamStore()
        val log = store.acquire("typing_indicator")
        log.appendLine(ThinkingStreamLog.Level.THOUGHT, "thinking...")

        // 用不同的 messageId clear，不应影响 store
        store.clear("other_message_id")
        assertTrue("store 应仍持有原 streamLog", store.hasStream("typing_indicator"))

        // 同一个引用仍能读到旧内容
        assertEquals(1, log.snapshot().size)
    }

    @Test
    fun `acquire with same messageId returns same streamLog instance`() {
        val store = TypingStreamStore()
        val log1 = store.acquire("typing_indicator")
        log1.appendLine(ThinkingStreamLog.Level.CONTENT, "hello")

        val log2 = store.acquire("typing_indicator")
        assertSame("同一 messageId 应返回同一 streamLog 实例（保留内容）", log1, log2)
        assertEquals("保留已写入的内容", 1, log2.snapshot().size)
    }

    @Test
    fun `acquire with different messageId creates new streamLog`() {
        val store = TypingStreamStore()
        val log1 = store.acquire("typing_indicator")
        log1.appendLine(ThinkingStreamLog.Level.CONTENT, "hello")

        val log2 = store.acquire("different_message_id")
        assertNotSame("不同 messageId 应返回不同的 streamLog 实例", log1, log2)
        assertEquals("新 streamLog 应为空", 0, log2.snapshot().size)
        // 原 streamLog 仍持有旧内容（虽然 store 内部已不再追踪它）
        assertEquals("原 streamLog 内容仍在（被外部持有）", 1, log1.snapshot().size)
    }

    /**
     * 关键场景：模拟 stop → restart 时序
     *
     * 修复前：
     * - 旧 store.acquire("typing_indicator") 返回旧 streamLog（被 Activity 重建恢复）
     * - 但 stop 后 store 没有立即 clear
     * - 下次 sendMessage 时新 bind 拿到 store.acquire 返回的还是**同一个旧 streamLog**
     * - 因为 acquire 内部 `if (currentMessageId != messageId || currentStreamLog == null)`
     *   条件不满足（messageId 一致 + 不为 null），不会重建
     * - 结果：新 ViewHolder 看到旧内容（标题还是"Thinking..."、内容是上次的）
     *
     * 修复后：
     * - stop 同步 clear → store 释放旧 streamLog 引用
     * - 下次 sendMessage 时 acquire 内部条件触发重建 → 新 ViewHolder 拿到新空 streamLog
     */
    @Test
    fun `stopRestart_scenario_acquireReturnsFreshLogAfterClear`() {
        val store = TypingStreamStore()
        val TYPING_ID = "typing_indicator"

        // ── 第一轮 typing ──
        val firstLog = store.acquire(TYPING_ID)
        firstLog.appendLine(ThinkingStreamLog.Level.THOUGHT, "first thinking...")
        firstLog.appendLine(ThinkingStreamLog.Level.CONTENT, "first answer")
        assertEquals(2, firstLog.snapshot().size)

        // ── stop：同步清空 store ──
        store.clear(TYPING_ID)
        assertFalse("stop 后 store 不应再持有 streamLog", store.hasStream(TYPING_ID))

        // 旧引用虽然还在，但 store 已不再追踪它
        // （ViewHolder 端持有旧引用也无意义——bind() 会走"非空 + lastRenderedSize<0"分支，
        //  但 store 端已清空，streamLog.snapshot() 为空，会落到正常 Connecting 路径）

        // ── 第二轮 sendMessage：重新 acquire ──
        val secondLog = store.acquire(TYPING_ID)
        assertNotSame("stop→send 后 acquire 必须返回新对象", firstLog, secondLog)
        assertEquals("新 streamLog 应为空，不应残留旧内容", 0, secondLog.snapshot().size)

        // 新一轮正常追加
        secondLog.appendLine(ThinkingStreamLog.Level.CONTENT, "second answer")
        assertEquals(1, secondLog.snapshot().size)
    }

    /**
     * 验证 clear 后，streamLog 对象本身的 clear() 也被调用（不仅置空 store 内部引用）。
     * 这是 TypingStreamStore.clear 的语义保证：
     * "先 currentStreamLog?.clear() 再置 null"
     * —— 让所有持有 streamLog 引用的 ViewHolder 在下次访问时看到空内容。
     */
    @Test
    fun `clear also clears streamLog internal content`() {
        val store = TypingStreamStore()
        val log = store.acquire("typing_indicator")
        log.appendLine(ThinkingStreamLog.Level.CONTENT, "hello world")
        assertEquals(1, log.snapshot().size)

        store.clear("typing_indicator")

        // 即便外部还持有 log 引用，log 内部已被清空
        assertEquals("clear 后旧 streamLog 引用也应被清空", 0, log.snapshot().size)
    }
}