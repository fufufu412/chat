package com.example.chat.core.agent.interceptor.impl

import android.util.Log
import com.example.chat.core.agent.interceptor.LLMCallContext
import com.example.chat.core.agent.interceptor.LLMCallInterceptor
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

    override suspend fun postHandle(context: LLMCallContext) {
        try {
            tokenUsageDao.insert(
                TokenUsageEntity(
                    id = UUID.randomUUID().toString(),
                    callerTag = context.callerTag,
                    model = context.model,
                    promptTokens = context.promptTokens,
                    completionTokens = context.completionTokens,
                    totalTokens = context.totalTokens,
                    durationMs = context.durationMs,
                    timestamp = System.currentTimeMillis()
                )
            )
        } catch (e: Exception) {
            Log.e(TAG, "写入 token 用量记录失败: ${e.message}")
        }
    }
}
