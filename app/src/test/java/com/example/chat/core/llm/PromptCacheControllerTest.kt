package com.example.chat.core.llm

import com.example.chat.core.protocol.APIMessage
import com.example.chat.core.protocol.CacheControlMark
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * PromptCacheController 单元测试
 *
 * 覆盖：
 * 1. OFF 策略不打标
 * 2. 非 Anthropic provider 不打标
 * 3. Anthropic provider 在 system + 最后 N 条非 system 上打标
 * 4. 断点数量符合策略定义（SYSTEM_AND_3 = 1 system + 3 tail = 最多 4）
 * 5. 不含 system 时仅在 tail 打标
 */
class PromptCacheControllerTest {

    private fun mkMessages(count: Int): List<APIMessage> = (0 until count).map { i ->
        when {
            i == 0 -> APIMessage(role = "system", content = "system prompt")
            i % 2 == 1 -> APIMessage(role = "user", content = "user $i")
            else -> APIMessage(role = "assistant", content = "assistant $i")
        }
    }

    @Test
    fun `OFF strategy does not mark any message`() {
        val ctrl = PromptCacheController(strategy = PromptCacheStrategy.OFF)
        val messages = mkMessages(5)
        val marked = ctrl.markMessages(messages, "anthropic")
        assertEquals(messages, marked)
    }

    @Test
    fun `non-Anthropic provider does not mark messages`() {
        val ctrl = PromptCacheController(strategy = PromptCacheStrategy.SYSTEM_AND_3)
        val messages = mkMessages(5)
        val marked = ctrl.markMessages(messages, "openai")
        marked.forEach { msg ->
            assertNull("non-Anthropic path should not inject cache_control, got $msg", msg.cacheControl)
        }
    }

    @Test
    fun `Anthropic SYSTEM_AND_3 marks system and last 3 non-system messages`() {
        val ctrl = PromptCacheController(strategy = PromptCacheStrategy.SYSTEM_AND_3)
        val messages = mkMessages(7)  // 1 system + 3 user + 3 assistant
        val marked = ctrl.markMessages(messages, "anthropic")

        // system message should be marked
        assertEquals(CacheControlMark(), marked[0].cacheControl)
        // 最后 3 条非 system 应被打标
        assertEquals(CacheControlMark(), marked[marked.size - 1].cacheControl)
        assertEquals(CacheControlMark(), marked[marked.size - 2].cacheControl)
        assertEquals(CacheControlMark(), marked[marked.size - 3].cacheControl)
        // 中间消息不应被打标
        assertNull(marked[1].cacheControl)
        assertNull(marked[2].cacheControl)
        assertNull(marked[3].cacheControl)
    }

    @Test
    fun `Anthropic SYSTEM_TOOLS_AND_2 marks system and last 2 non-system`() {
        val ctrl = PromptCacheController(strategy = PromptCacheStrategy.SYSTEM_TOOLS_AND_2)
        val messages = mkMessages(7)
        val marked = ctrl.markMessages(messages, "anthropic")

        assertEquals(CacheControlMark(), marked[0].cacheControl)
        assertEquals(CacheControlMark(), marked[marked.size - 1].cacheControl)
        assertEquals(CacheControlMark(), marked[marked.size - 2].cacheControl)
        assertNull(marked[marked.size - 3].cacheControl)
    }

    @Test
    fun `claude provider name is also recognized as Anthropic`() {
        val ctrl = PromptCacheController(strategy = PromptCacheStrategy.SYSTEM_AND_3)
        val messages = mkMessages(3)
        val marked = ctrl.markMessages(messages, "claude")
        assertEquals(CacheControlMark(), marked[0].cacheControl)
    }

    @Test
    fun `messages without system only get tail marks`() {
        val ctrl = PromptCacheController(strategy = PromptCacheStrategy.SYSTEM_AND_3)
        val messages = listOf(
            APIMessage(role = "user", content = "u1"),
            APIMessage(role = "assistant", content = "a1"),
            APIMessage(role = "user", content = "u2"),
            APIMessage(role = "assistant", content = "a2")
        )
        val marked = ctrl.markMessages(messages, "anthropic")
        // 无 system,仅最后 3 条非 system 打标
        assertNull(marked[0].cacheControl)
        assertEquals(CacheControlMark(), marked[1].cacheControl)
        assertEquals(CacheControlMark(), marked[2].cacheControl)
        assertEquals(CacheControlMark(), marked[3].cacheControl)
    }

    @Test
    fun `empty message list returns empty list`() {
        val ctrl = PromptCacheController(strategy = PromptCacheStrategy.SYSTEM_AND_3)
        val marked = ctrl.markMessages(emptyList(), "anthropic")
        assertTrue(marked.isEmpty())
    }

    @Test
    fun `case-insensitive provider matching`() {
        val ctrl = PromptCacheController(strategy = PromptCacheStrategy.SYSTEM_AND_3)
        val messages = mkMessages(3)
        val markedUpper = ctrl.markMessages(messages, "Anthropic")
        val markedLower = ctrl.markMessages(messages, "anthropic")
        assertEquals(markedUpper[0].cacheControl, markedLower[0].cacheControl)
        assertNotNull(markedUpper[0].cacheControl)
    }

    @Test
    fun `breakpoint count does not exceed Anthropic limit of 4`() {
        val ctrl = PromptCacheController(strategy = PromptCacheStrategy.SYSTEM_AND_3)
        val messages = mkMessages(20)
        val marked = ctrl.markMessages(messages, "anthropic")
        val markedCount = marked.count { it.cacheControl != null }
        // 1 system + 3 tail = 4 ≤ Anthropic 协议上限
        assertTrue("breakpoint count should be <= 4, got $markedCount", markedCount <= 4)
    }
}