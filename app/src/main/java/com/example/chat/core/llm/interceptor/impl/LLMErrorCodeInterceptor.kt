package com.example.chat.core.llm.interceptor.impl

import android.util.Log
import com.example.chat.core.error.AgentError
import com.example.chat.core.error.ErrorClassifier
import com.example.chat.core.llm.interceptor.LLMCallInterceptor
import com.example.chat.core.llm.interceptor.LLMCallRequest
import com.example.chat.core.llm.interceptor.LLMCallResponse
import com.example.chat.infra.llm.LLMHttpException
import javax.inject.Inject

/**
 * LLM Provider 错误码解析拦截器
 *
 * 链中位置（order=190）：
 *   - 比 ErrorCapturingInterceptor(order=200) 早执行 afterCompletion
 *   - 拿到 [LLMHttpException] 后，调用 [ErrorClassifier.classifyHttp] 解析
 *     → 友好 [AgentError.LLMError]（Auth/Server/NotFound/ContentFiltered/RateLimit）
 *
 * 解析结果写入 [LLMCallRequest.attributes]：
 *   - "llm.classifiedError"  → 分类后的 AgentError，供后续拦截器/日志读取
 *   - "llm.providerErrorCode" → 远端 provider 错误码（如 invalid_api_key / insufficient_quota）
 *   - "llm.httpStatus"        → HTTP 状态码
 *
 * 之所以放在拦截器层（而不是在 connector / classifier 入口直接转 AgentError）：
 *   - 保持 [com.example.chat.infra.llm.LLMConnector] 契约（返回 Result，不抛 AgentError）
 *   - 与现有 [ErrorCapturingInterceptor] / [LLMCallLoggingInterceptor] 风格一致
 *   - 后续若需"按 provider 错误码触发不同策略"（如自动重试一次 429），可直接在 afterCompletion 注入
 */
class LLMErrorCodeInterceptor @Inject constructor(
    private val classifier: ErrorClassifier
) : LLMCallInterceptor {

    companion object {
        private const val TAG = "LLMErrorCodeInterceptor"
        /** AgentError 落地到 request.attributes 的 key（供后续拦截器读取） */
        const val ATTR_CLASSIFIED_ERROR = "llm.classifiedError"
        /** Provider 错误码字符串，便于日志/UI 直接展示 */
        const val ATTR_PROVIDER_ERROR_CODE = "llm.providerErrorCode"
        /** HTTP 状态码 */
        const val ATTR_HTTP_STATUS = "llm.httpStatus"
    }

    override fun getOrder(): Int = 190

    override suspend fun afterCompletion(
        request: LLMCallRequest,
        response: LLMCallResponse?,
        exception: Throwable?
    ) {
        if (exception !is LLMHttpException) return

        val classified: AgentError = classifier.classifyHttp(
            httpCode = exception.httpCode,
            errorBody = exception.errorBody,
            provider = exception.provider,
            cause = exception
        )

        // 写入 request.attributes，供同链后续拦截器/诊断使用
        request.attributes[ATTR_CLASSIFIED_ERROR] = classified
        (classified as? AgentError.LLMError)
            ?.let { extractProviderCode(it) }
            ?.let { request.attributes[ATTR_PROVIDER_ERROR_CODE] = it }
        request.attributes[ATTR_HTTP_STATUS] = exception.httpCode

        Log.w(
            TAG,
            "provider=${exception.provider} http=${exception.httpCode} " +
                "classified=${classified::class.simpleName} " +
                "caller=${request.callerTag} model=${request.model} " +
                "body=${exception.errorBody.take(120)}"
        )
    }

    private fun extractProviderCode(err: AgentError.LLMError): String? = when (err) {
        is AgentError.LLMError.Auth -> err.providerErrorCode
        is AgentError.LLMError.Server -> err.providerErrorCode
        is AgentError.LLMError.NotFound -> err.providerErrorCode
        is AgentError.LLMError.ContentFiltered -> err.providerErrorCode
        else -> null
    }
}
