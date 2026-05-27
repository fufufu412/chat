package com.example.chat.core.agent.infra

import android.util.Log
import com.example.chat.core.agent.orchestrator.OrchestratorPromptBuilder
import com.example.chat.core.response.LocationInfo
import com.example.chat.core.role.BotRole
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Agent 结果润色器
 *
 * 对编排器的 rawAnswer 进行角色风格润色，
 * 注入角色行为方式和对话风格，生成自然回复。
 */
@Singleton
class AgentSummarizer @Inject constructor(
    private val promptBuilder: OrchestratorPromptBuilder,
    private val llmCaller: AgentLLMCaller
) {
    companion object {
        private const val TAG = "AgentSummarizer"
        private const val SUMMARIZE_TIMEOUT_MS = 30_000L // 30秒超时
    }

    suspend fun summarize(
        rawAnswer: String,
        role: BotRole,
        locationInfo: LocationInfo? = null
    ): String = withContext(Dispatchers.IO) {
        try {
            withTimeout(SUMMARIZE_TIMEOUT_MS) {
                val summarizePrompt = promptBuilder.buildSummarizePrompt(
                    role = role,
                    reactResult = rawAnswer,
                    locationInfo = locationInfo
                )
                val userPrompt = "请根据以上信息，以你的角色风格回复用户。"
                Log.d(TAG, "========== Summarize Prompt ==========")
                Log.d(TAG, "System:\n$summarizePrompt")
                Log.d(TAG, "User:\n$userPrompt")
                Log.d(TAG, "======================================")
                val llmResult = llmCaller.call(
                    summarizePrompt, userPrompt,
                    maxTokens = AgentLLMCaller.SUMMARIZER_MAX_TOKENS,
                    callerTag = "summarizer"
                )
                if (llmResult == null) {
                    Log.w(TAG, "Summarize LLM call failed, using raw answer")
                    rawAnswer
                } else {
                    val result = llmResult.content.trim()
                    result.ifEmpty {
                        Log.w(TAG, "Summarize result is empty, using raw answer")
                        rawAnswer
                    }
                }
            }
        } catch (e: Exception) {
            Log.w(TAG, "Summarize failed, using raw answer: ${e.message}")
            rawAnswer
        }
    }
}
