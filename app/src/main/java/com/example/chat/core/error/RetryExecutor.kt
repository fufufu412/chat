package com.example.chat.core.error

import android.util.Log
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class RetryExecutor @Inject constructor(
    private val classifier: ErrorClassifier,
    private val policy: RetryPolicy
) {
    companion object {
        private const val TAG = "RetryExecutor"
    }

    suspend fun <T> execute(
        context: ErrorContext,
        block: suspend (attempt: Int) -> T
    ): Result<T> {
        val start = System.currentTimeMillis()
        var attempt = 0
        while (true) {
            attempt++
            try {
                return Result.success(block(attempt))
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e  // 取消必须透传，结构化并发要求
            } catch (e: Throwable) {
                val error = classifier.classify(e, context) as? AgentError
                    ?: return Result.failure(e)
                val elapsed = System.currentTimeMillis() - start
                val delay = policy.nextDelayMs(attempt, error, elapsed)
                if (delay == null) {
                    Log.w(TAG, "Retry exhausted at attempt=$attempt, error=${error::class.simpleName}")
                    return Result.failure(error.cause ?: RuntimeException(error::class.simpleName))
                }
                Log.d(TAG, "Retry attempt=$attempt after ${delay}ms, error=${error::class.simpleName}")
                kotlinx.coroutines.delay(delay)
            }
        }
    }
}
