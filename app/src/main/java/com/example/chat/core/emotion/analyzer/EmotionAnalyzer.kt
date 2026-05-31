package com.example.chat.core.emotion.analyzer

import android.util.Log
import com.example.chat.core.emotion.model.EmotionResult
import com.example.chat.core.emotion.model.EmotionType
import com.example.chat.core.emotion.model.EmotionVector
import com.example.chat.core.emotion.model.UserEmotionState
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Stable facade for emotion analysis.
 *
 * The LLM implementation lives in LLMEmotionAnalyzer so chat preprocessing does not
 * depend on model selection, prompt rendering, provider creation, or JSON parsing details.
 */
@Singleton
class EmotionAnalyzer @Inject constructor(
    private val llmEmotionAnalyzer: LLMEmotionAnalyzer
) {
    companion object {
        private const val TAG = "EmotionAnalyzer"
        private const val LLM_TIMEOUT_MS = 30_000L
    }

    suspend fun analyze(text: String, context: String? = null): EmotionResult = withContext(Dispatchers.Default) {
        try {
            withTimeout(LLM_TIMEOUT_MS) {
                llmEmotionAnalyzer.analyze(text, context)
            } ?: EmotionResult.Error(errorMessage = "LLM returned null")
        } catch (e: TimeoutCancellationException) {
            Log.w(TAG, "timeout after ${LLM_TIMEOUT_MS}ms")
            EmotionResult.Timeout(timeoutMs = LLM_TIMEOUT_MS)
        } catch (e: Exception) {
            Log.e(TAG, "failed: ${e.message}", e)
            EmotionResult.Error(errorMessage = e.message ?: "Unknown error")
        }
    }

    suspend fun analyzeUserInput(text: String, recentContext: String? = null): UserEmotionState {
        val result = analyze(text, recentContext)
        val textPreview = if (text.length > 50) text.take(50) + "..." else text

        return when (result) {
            is EmotionResult.Success -> UserEmotionState(
                emotionType = result.emotionVector.getDominantEmotion(),
                intensity = result.emotionVector.getDominantIntensity(),
                emotionVector = result.emotionVector,
                timestamp = System.currentTimeMillis(),
                textPreview = textPreview,
                cause = result.cause,
                recommendedStrategies = result.recommendedStrategies
            )
            is EmotionResult.Timeout,
            is EmotionResult.Error -> neutralUserState(textPreview)
        }
    }

    private fun neutralUserState(textPreview: String): UserEmotionState {
        return UserEmotionState(
            emotionType = EmotionType.NEUTRAL,
            intensity = 0f,
            emotionVector = EmotionVector.neutral(),
            timestamp = System.currentTimeMillis(),
            textPreview = textPreview,
            cause = null,
            recommendedStrategies = emptyList()
        )
    }
}
