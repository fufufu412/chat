package com.example.chat.core.llm.interceptor.impl

import android.util.Log
import com.example.chat.core.error.ErrorClassifier
import com.example.chat.core.error.ErrorContext
import com.example.chat.core.llm.interceptor.LLMCallInterceptor
import com.example.chat.core.llm.interceptor.LLMCallRequest
import com.example.chat.core.llm.interceptor.LLMCallResponse
import javax.inject.Inject

/**
 * 错误归类拦截器
 *
 * 在 afterCompletion 阶段将异常分类为 AgentError，附加到 LLMCallRequest 的可观测流。
 * 不做重试 — 重试由 RetryPolicy 处理。
 *
 * order=200 确保最后执行 afterCompletion（最先看到异常）。
 */
class ErrorCapturingInterceptor @Inject constructor(
    private val classifier: ErrorClassifier
) : LLMCallInterceptor {

    companion object {
        private const val TAG = "ErrorCapturingInterceptor"
    }

    override fun getOrder(): Int = 200

    override suspend fun afterCompletion(
        request: LLMCallRequest,
        response: LLMCallResponse?,
        exception: Throwable?
    ) {
        if (exception != null) {
            val classified = classifier.classify(exception, ErrorContext.LLM)
            Log.d(TAG, "Captured error: ${classified::class.simpleName} for caller=${request.callerTag}")
        }
    }
}
