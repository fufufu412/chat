package com.example.chat.core.agent.react

import android.util.Log
import com.example.chat.core.agent.orchestrator.OrchestratorPromptBuilder
import com.example.chat.core.response.LocationInfo
import com.example.chat.core.role.BotRole
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import javax.inject.Inject
import javax.inject.Singleton

/**
 * ReAct 结果润色器
 *
 * 对 ReAct 的 rawAnswer 进行角色风格润色，
 * 注入角色行为方式和对话风格，生成自然回复。
 */
@Singleton
class ReActSummarizer @Inject constructor(
    private val promptBuilder: OrchestratorPromptBuilder,
    private val llmCaller: ReActLLMCaller
) {
    companion object {
        private const val TAG = "ReActSummarizer"
    }

    suspend fun summarize(
        rawAnswer: String,
        role: BotRole,
        locationInfo: LocationInfo? = null
    ): String = withContext(Dispatchers.IO) {
        try {
            val summarizePrompt = promptBuilder.buildSummarizePrompt(
                role = role,
                reactResult = rawAnswer,
                locationInfo = locationInfo
            )
            val llmResult = llmCaller.call(summarizePrompt, "请根据以上信息，以你的角色风格回复用户。")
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
        } catch (e: Exception) {
            Log.w(TAG, "Summarize failed, using raw answer: ${e.message}")
            rawAnswer
        }
    }
}
