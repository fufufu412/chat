package com.example.chat.core.emotion.analyzer

import android.util.Log
import com.example.chat.core.emotion.model.EmotionResult
import com.example.chat.core.emotion.model.EmotionTrend
import com.example.chat.core.emotion.model.EmotionType
import com.example.chat.core.emotion.model.EmotionVector
import com.example.chat.core.prompt.PromptRuntime
import com.example.chat.core.protocol.APIMessage
import com.example.chat.core.role.ModelConfig
import com.example.chat.infra.llm.ChatCompletionRequest
import com.example.chat.infra.llm.LLMProviderFactory
import com.example.chat.infra.storage.PreferencesStorage
import com.example.chat.infra.storage.SecureStorage
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import javax.inject.Inject
import javax.inject.Singleton

/**
 * LLM-backed emotion analysis layer.
 *
 * This class owns model selection, prompt rendering, LLM invocation and JSON parsing.
 * EmotionAnalyzer remains the stable facade used by chat preprocessing.
 */
@Singleton
class LLMEmotionAnalyzer @Inject constructor(
    private val secureStorage: SecureStorage,
    private val preferencesStorage: PreferencesStorage,
    private val promptRuntime: PromptRuntime
) {
    companion object {
        private const val TAG = "LLMEmotionAnalyzer"
    }

    private val json = Json { ignoreUnknownKeys = true }

    suspend fun analyze(text: String, context: String? = null): EmotionResult? {
        return try {
            val config = getEmotionModelConfig()
            if (config == null) {
                Log.d(TAG, "skip: no emotion model config available")
                return null
            }

            Log.d(TAG, "start provider=${config.provider}, model=${config.modelId}")

            val connector = LLMProviderFactory.create(
                config.provider,
                ModelConfig(
                    modelId = config.modelId,
                    provider = config.provider,
                    baseUrl = config.baseUrl,
                    apiKey = config.apiKey.orEmpty()
                )
            )

            val request = ChatCompletionRequest(
                model = config.modelId,
                messages = listOf(
                    APIMessage(role = "system", content = buildSystemPrompt()),
                    APIMessage(role = "user", content = buildUserPrompt(text, context))
                ),
                stream = false,
                temperature = 0.1f,
                maxTokens = 500,
                apiKey = config.apiKey.orEmpty(),
                url = config.baseUrl
            )

            val response = connector.complete(request)
            val content = response.getOrNull()?.choices?.firstOrNull()?.message?.content
            if (content.isNullOrBlank()) {
                Log.w(TAG, "empty LLM response")
                null
            } else {
                Log.d(TAG, "success content=${content.take(120)}")
                parseResponse(content)
            }
        } catch (e: Exception) {
            Log.e(TAG, "failed: ${e.message}", e)
            null
        }
    }

    private suspend fun buildSystemPrompt(): String {
        promptRuntime.ensureInitialized()
        val result = promptRuntime.render(PromptRuntime.EMOTION_ANALYSIS, emptyMap())
        return if (result.success) {
            result.result
        } else {
            Log.w(TAG, "prompt render failed: ${result.errors}")
            buildFallbackSystemPrompt()
        }
    }

    private fun buildUserPrompt(text: String, context: String?): String = buildString {
        appendLine("需要分析的情绪文本：$text")
        if (!context.isNullOrBlank()) {
            appendLine("上下文：$context")
        }
    }

    private fun buildFallbackSystemPrompt(): String {
        return """
你是一个情绪分析专家。请分析用户输入的主要情绪，只返回 JSON，不要输出解释。

可选情绪类型：JOY, SADNESS, ANGER, ANXIETY, NEUTRAL

返回格式：{"emotion":"NEUTRAL","intensity":0.0}
intensity 范围为 0.0 到 1.0。
        """.trimIndent()
    }

    private fun parseResponse(content: String): EmotionResult {
        return try {
            val parsed = json.decodeFromString<LLMSimpleEmotionResponse>(extractJson(content))
            val emotionType = runCatching { EmotionType.valueOf(parsed.emotion.uppercase()) }
                .getOrElse {
                    Log.w(TAG, "unknown emotion type: ${parsed.emotion}")
                    EmotionType.NEUTRAL
                }
            EmotionResult.Success(
                emotionVector = EmotionVector.fromSingle(emotionType, parsed.intensity),
                trend = EmotionTrend.STABLE,
                cause = null,
                recommendedStrategies = emptyList(),
                rawAnalysis = content
            )
        } catch (e: Exception) {
            Log.e(TAG, "parse failed: ${e.message}")
            EmotionResult.Error(errorMessage = e.message ?: "Parse failed")
        }
    }

    private fun extractJson(content: String): String {
        val startIndex = content.indexOf('{')
        val endIndex = content.lastIndexOf('}')
        return if (startIndex >= 0 && endIndex > startIndex) {
            content.substring(startIndex, endIndex + 1)
        } else {
            content
        }
    }

    private fun getEmotionModelConfig(): EmotionModelConfig? {
        secureStorage.getEmotionModelConfig()?.let { emotionConfig ->
            return EmotionModelConfig(
                provider = emotionConfig.provider,
                apiKey = emotionConfig.apiKey,
                baseUrl = emotionConfig.baseUrl,
                modelId = emotionConfig.modelId
            )
        }

        val provider = preferencesStorage.currentProvider
        val baseUrl = preferencesStorage.currentBaseUrl ?: getDefaultBaseUrl(provider)
        val modelId = preferencesStorage.currentModelId ?: return null
        val apiKey = secureStorage.getModelApiKey(provider).takeUnless { it.isNullOrBlank() }
            ?: secureStorage.getApiKey()

        if (apiKey.isNullOrBlank()) return null

        return EmotionModelConfig(
            provider = provider,
            apiKey = apiKey,
            baseUrl = baseUrl,
            modelId = modelId
        )
    }

    private fun getDefaultBaseUrl(provider: String): String {
        return when (provider) {
            "openai" -> ModelConfig.Companion.Defaults.OPENAI_BASE_URL
            "doubao", "volcano", "ark" -> ModelConfig.Companion.Defaults.DOUBAO_BASE_URL
            "qwen", "quest", "aliyun" -> ModelConfig.Companion.Defaults.QWEN_BASE_URL
            "deepseek" -> ModelConfig.Companion.Defaults.DEEPSEEK_BASE_URL
            "anthropic" -> ModelConfig.Companion.Defaults.ANTHROPIC_BASE_URL
            "local" -> ModelConfig.Companion.Defaults.LOCAL_BASE_URL
            else -> ModelConfig.Companion.Defaults.OPENAI_BASE_URL
        }
    }

    @Serializable
    private data class LLMSimpleEmotionResponse(
        val emotion: String,
        val intensity: Float
    )

    private data class EmotionModelConfig(
        val provider: String,
        val apiKey: String?,
        val baseUrl: String,
        val modelId: String
    )
}
