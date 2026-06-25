package com.example.chat.core.llm.interceptor.impl

import android.util.Log
import com.example.chat.core.llm.interceptor.LLMCallInterceptor
import com.example.chat.core.llm.interceptor.LLMCallRequest
import com.example.chat.core.llm.interceptor.LLMCallResponse
import com.example.chat.infra.storage.TokenUsageDao
import com.example.chat.infra.storage.TokenUsageEntity
import java.util.UUID

/**
 * Token 用量统计拦截器
 *
 * 在 postHandle 阶段将每次 LLM 调用的 token 用量写入 Room 数据库。
 * order=100 确保在其他拦截器之后执行 preHandle（最后进入），
 * 但由于 postHandle 逆序执行，它会第一个记录结果。
 */
class TokenTrackingInterceptor(
    private val tokenUsageDao: TokenUsageDao
) : LLMCallInterceptor {

    companion object {
        private const val TAG = "TokenTrackingInterceptor"
    }

    override fun getOrder(): Int = 100

    override suspend fun postHandle(request: LLMCallRequest, response: LLMCallResponse) {
        try {
            tokenUsageDao.insert(
                TokenUsageEntity(
                    id = UUID.randomUUID().toString(),
                    callerTag = request.callerTag,
                    model = request.model,
                    provider = request.provider,
                    promptTokens = response.promptTokens,
                    completionTokens = response.completionTokens,
                    totalTokens = response.totalTokens,
                    durationMs = response.durationMs,
                    timestamp = System.currentTimeMillis(),
                    cachedTokens = response.cachedTokens,
                    cacheCreatedTokens = response.cacheCreatedTokens
                )
            )
        } catch (e: Exception) {
            Log.e(TAG, "写入 token 用量记录失败: ${e.message}")
        }
    }
}
