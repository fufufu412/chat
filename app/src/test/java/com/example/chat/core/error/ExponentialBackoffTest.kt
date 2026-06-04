package com.example.chat.core.error

import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Test

class ExponentialBackoffTest {

    @Test
    fun `non-retryable error returns null`() = runTest {
        val policy = ExponentialBackoff()
        val result = policy.nextDelayMs(1, AgentError.LLMError.Auth(), elapsedMs = 0)
        assertNull(result)
    }

    @Test
    fun `exceeds maxAttempts returns null`() = runTest {
        val policy = ExponentialBackoff(maxAttempts = 3)
        val error = AgentError.LLMError.Network()
        val result = policy.nextDelayMs(3, error, elapsedMs = 0)
        assertNull(result)
    }

    @Test
    fun `retryable error returns positive delay within jitter range`() = runTest {
        val policy = ExponentialBackoff(maxAttempts = 3, baseMs = 500, jitterRatio = 0.0)
        val result = policy.nextDelayMs(1, AgentError.LLMError.Network(), elapsedMs = 0)
        assertEquals(500L, result)
    }

    @Test
    fun `server error uses exponential`() = runTest {
        val policy = ExponentialBackoff(maxAttempts = 5, baseMs = 100, maxMs = 8_000, jitterRatio = 0.0)
        assertEquals(100L, policy.nextDelayMs(1, AgentError.LLMError.Server(), 0))
        assertEquals(200L, policy.nextDelayMs(2, AgentError.LLMError.Server(), 0))
        assertEquals(400L, policy.nextDelayMs(3, AgentError.LLMError.Server(), 0))
        assertEquals(800L, policy.nextDelayMs(4, AgentError.LLMError.Server(), 0))
    }

    @Test
    fun `capped at maxMs`() = runTest {
        val policy = ExponentialBackoff(maxAttempts = 20, baseMs = 1_000, maxMs = 4_000, jitterRatio = 0.0)
        val result = policy.nextDelayMs(10, AgentError.LLMError.Server(), 0)
        assertEquals(4_000L, result)
    }

    @Test
    fun `RateLimit prefers retryAfterMs`() = runTest {
        val policy = ExponentialBackoff(maxAttempts = 3, baseMs = 500, jitterRatio = 0.0)
        val error = AgentError.LLMError.RateLimit(retryAfterMs = 30_000)
        val result = policy.nextDelayMs(1, error, 0)
        assertEquals(30_000L, result)
    }

    @Test
    fun `jitter stays within ratio`() = runTest {
        val policy = ExponentialBackoff(maxAttempts = 5, baseMs = 1_000, jitterRatio = 0.2)
        repeat(100) {
            val result = policy.nextDelayMs(1, AgentError.LLMError.Network(), 0) ?: error("should not be null")
            assertTrue("delay=$result out of range", result in 800L..1_200L)
        }
    }
}
