package com.example.chat.core.llm.interceptor

import android.util.Log
import com.example.chat.core.llm.LLMCaller

/**
 * LLM 调用拦截器链（对标 Spring HandlerExecutionChain）
 *
 * 执行顺序（同 Spring）：
 * preHandle(1) → preHandle(2) → 实际 LLM 调用
 *   → postHandle(2) → postHandle(1)
 *   → afterCompletion(2) → afterCompletion(1)
 *
 * 如果 preHandle 返回 false：
 *   → afterCompletion(已执行的拦截器，逆序) → 返回 null
 */
class LLMCallInterceptorChain {
    companion object {
        private const val TAG = "LLMCallInterceptorChain"
    }

    private val interceptors: MutableList<LLMCallInterceptor> = mutableListOf()

    fun addInterceptor(interceptor: LLMCallInterceptor) {
        interceptors.add(interceptor)
        interceptors.sortBy { it.getOrder() }
    }

    suspend fun execute(
        request: LLMCallRequest,
        actualCall: suspend () -> LLMCaller.LLMCallResult?
    ): LLMCaller.LLMCallResult? {
        val executed = mutableListOf<LLMCallInterceptor>()
        var exception: Throwable? = null

        // 1. preHandle 正序
        for (interceptor in interceptors) {
            try {
                if (!interceptor.preHandle(request)) {
                    Log.d(TAG, "preHandle 中断: ${interceptor::class.simpleName}")
                    triggerAfterCompletion(executed, request, null, null)
                    return null
                }
            } catch (e: Throwable) {
                Log.e(TAG, "preHandle 异常: ${e.message}")
                triggerAfterCompletion(executed, request, null, e)
                return null
            }
            executed.add(interceptor)
        }

        // 2. 实际 LLM 调用
        val result = try {
            actualCall()
        } catch (e: Throwable) {
            exception = e
            null
        }

        // 3. 构建 response（仅成功时）
        val response = if (result != null) {
            LLMCallResponse(
                promptTokens = result.promptTokens,
                completionTokens = result.completionTokens,
                totalTokens = result.tokensUsed,
                durationMs = System.currentTimeMillis() - request.startTimeMs,
                success = true,
                rawResponseBody = result.rawResponseBody,
                statusCode = 200,
                cachedTokens = result.cachedTokens,
                cacheCreatedTokens = result.cacheCreatedTokens
            )
        } else {
            null
        }

        // 4. postHandle 逆序（仅成功时）
        if (exception == null && response != null) {
            for (interceptor in executed.reversed()) {
                try {
                    interceptor.postHandle(request, response)
                } catch (e: Throwable) {
                    Log.e(TAG, "postHandle 异常: ${e.message}")
                }
            }
        }

        // 5. afterCompletion 逆序（始终执行）
        triggerAfterCompletion(executed, request, response, exception)

        // 如果有异常，重新抛出
        if (exception != null) throw exception

        return result
    }

    private suspend fun triggerAfterCompletion(
        executed: List<LLMCallInterceptor>,
        request: LLMCallRequest,
        response: LLMCallResponse?,
        exception: Throwable?
    ) {
        for (interceptor in executed.reversed()) {
            try {
                interceptor.afterCompletion(request, response, exception)
            } catch (e: Throwable) {
                Log.e(TAG, "afterCompletion 异常: ${e.message}")
            }
        }
    }
}
