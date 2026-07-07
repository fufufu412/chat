package com.example.chat.core.error

import org.junit.Assert.*
import org.junit.Test

class AgentCircuitBreakerTest {

    @Test
    fun `tool circuit opens after 3 consecutive failures`() {
        // 修复：产品代码默认 failureThreshold=5（Layer 3 兜底），需显式传 3 测试 3 次熔断
        val cb = AgentCircuitBreaker(failureThreshold = 3)
        cb.recordToolFailure("s1", "webSearch")
        cb.recordToolFailure("s1", "webSearch")
        assertTrue(cb.canCallTool("s1", "webSearch"))
        cb.recordToolFailure("s1", "webSearch")
        assertFalse(cb.canCallTool("s1", "webSearch"))
    }

    @Test
    fun `tool circuit is per session`() {
        val cb = AgentCircuitBreaker(failureThreshold = 3)
        repeat(3) { cb.recordToolFailure("s1", "webSearch") }
        assertFalse(cb.canCallTool("s1", "webSearch"))
        assertTrue(cb.canCallTool("s2", "webSearch"))
    }

    @Test
    fun `success resets consecutive failures`() {
        val cb = AgentCircuitBreaker(failureThreshold = 3)
        cb.recordToolFailure("s1", "webSearch")
        cb.recordToolFailure("s1", "webSearch")
        cb.recordToolSuccess("s1", "webSearch")
        cb.recordToolFailure("s1", "webSearch")
        assertTrue(cb.canCallTool("s1", "webSearch"))
    }

    @Test
    fun `LLM circuit opens after 3 failures per provider-model`() {
        val cb = AgentCircuitBreaker(failureThreshold = 3)
        repeat(3) { cb.recordLLMFailure("openai", "gpt-4") }
        assertFalse(cb.canCallLLM("openai", "gpt-4"))
        assertTrue(cb.canCallLLM("openai", "gpt-3.5"))
        assertTrue(cb.canCallLLM("anthropic", "gpt-4"))
    }

    @Test
    fun `cooldown moves circuit to half-open`() {
        val cb = AgentCircuitBreaker(failureThreshold = 3, cooldownMs = 10L)
        repeat(3) { cb.recordToolFailure("s1", "webSearch") }
        assertFalse(cb.canCallTool("s1", "webSearch"))
        Thread.sleep(20)
        assertTrue(cb.canCallTool("s1", "webSearch")) // half-open 允许试探
    }

    @Test
    fun `resetSession clears tool circuits`() {
        val cb = AgentCircuitBreaker(failureThreshold = 3)
        repeat(3) { cb.recordToolFailure("s1", "webSearch") }
        cb.resetSession("s1")
        assertTrue(cb.canCallTool("s1", "webSearch"))
    }
}
