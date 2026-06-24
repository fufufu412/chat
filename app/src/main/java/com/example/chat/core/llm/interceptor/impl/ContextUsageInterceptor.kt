package com.example.chat.core.llm.interceptor.impl

import android.util.Log
import com.example.chat.core.agent.context.ContextBudgetCalculator
import com.example.chat.core.agent.config.AgentConfigLoader
import com.example.chat.core.llm.ContextWindowGuard
import com.example.chat.core.llm.LLMCaller
import com.example.chat.core.llm.interceptor.LLMCallInterceptor
import com.example.chat.core.llm.interceptor.LLMCallRequest
import com.example.chat.core.llm.interceptor.LLMCallResponse
import com.example.chat.core.role.ModelContextWindowMap
import com.example.chat.infra.event.ContextUsageBus
import com.example.chat.infra.storage.PreferencesStorage

/**
 * 上下文使用率拦截器
 *
 * 每次 LLM 调用成功后，自动将精确的 promptTokens 上报到 [ContextUsageBus]，
 * 驱动 UI 层的上下文窗口指示器实时更新。
 *
 * 优势：
 * - 覆盖所有 LLM 调用场景（react/摘要/规划/自定义），而非仅 ReactRunner 主循环
 * - 使用 API 返回的精确 promptTokens，替代 ReactRunner 中的估算值
 * - 遵循拦截器架构，无需在各调用点手动 emit
 *
 * order=90：在 TokenTrackingInterceptor(100) 之前执行 postHandle（逆序时先于它执行），
 * 确保 UI 尽快收到更新。
 */
class ContextUsageInterceptor(
    private val contextUsageBus: ContextUsageBus,
    private val preferencesStorage: PreferencesStorage,
    private val agentConfigLoader: AgentConfigLoader
) : LLMCallInterceptor {

    companion object {
        private const val TAG = "ContextUsageInterceptor"
    }

    override fun getOrder(): Int = 90

    override suspend fun postHandle(request: LLMCallRequest, response: LLMCallResponse) {
        try {
            // 只有用 promptTokens > 0 的响应才有意义（API 确实返回了 token 用量）
            if (response.promptTokens <= 0) return

            val contextWindow = ModelContextWindowMap.getContextWindow(request.model, preferencesStorage.currentProvider)
            if (contextWindow <= 0) return

            val thresholdRatio = agentConfigLoader.effectiveCompressionThresholdRatio(preferencesStorage)
            val cfg = agentConfigLoader.contextBudget
            val thresholdTokens = ContextBudgetCalculator.thresholdTokens(
                contextWindow = contextWindow,
                thresholdRatio = thresholdRatio,
                outputReserve = cfg.outputReserveTokens,
                systemPromptReserve = cfg.systemPromptReserveTokens
            )

            contextUsageBus.emit(
                ContextUsageBus.Snapshot(
                    currentTokens = response.promptTokens,
                    contextWindow = contextWindow,
                    thresholdTokens = thresholdTokens,
                    didCompress = false
                )
            )
        } catch (e: Exception) {
            Log.e(TAG, "上报上下文使用率失败: ${e.message}")
        }
    }
}
