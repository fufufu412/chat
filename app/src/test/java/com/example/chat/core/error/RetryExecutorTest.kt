package com.example.chat.core.error

import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Test

class RetryExecutorTest {

    private val classifier = ErrorClassifier()
    private val backoff = ExponentialBackoff(maxAttempts = 3, baseMs = 1, jitterRatio = 0.0)
    private val executor = RetryExecutor(classifier, backoff)

    @Test
    fun `returns success on first try`() = runTest {
        val result = executor.execute(ErrorContext.LLM) { _ -> "ok" }
        assertTrue(result.isSuccess)
        assertEquals("ok", result.getOrNull())
    }

    @Test
    fun `retries on retryable error then succeeds`() = runTest {
        var attempts = 0
        val result = executor.execute(ErrorContext.LLM) { _ ->
            attempts++
            if (attempts < 3) throw java.net.SocketTimeoutException("transient")
            "ok"
        }
        assertTrue(result.isSuccess)
        assertEquals(3, attempts)
    }

    @Test
    fun `gives up on non-retryable error`() = runTest {
        var attempts = 0
        val result = executor.execute(ErrorContext.LLM) { _ ->
            attempts++
            throw IllegalStateException("weird")
        }
        assertTrue(result.isFailure)
        assertEquals(1, attempts)
    }

    @Test
    fun `gives up after maxAttempts exhausted`() = runTest {
        var attempts = 0
        val result = executor.execute(ErrorContext.LLM) { _ ->
            attempts++
            throw java.net.SocketTimeoutException("always")
        }
        assertTrue(result.isFailure)
        assertEquals(3, attempts)
    }

    @Test
    fun `CancellationException propagates instead of returning failure`() = runTest {
        try {
            executor.execute(ErrorContext.LLM) { _ ->
                throw kotlinx.coroutines.CancellationException("cancelled by user")
            }
            fail("expected CancellationException to propagate")
        } catch (e: kotlinx.coroutines.CancellationException) {
            // expected
        }
    }
}
