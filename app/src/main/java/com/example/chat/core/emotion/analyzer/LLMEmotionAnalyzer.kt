package com.example.chat.core.emotion.analyzer

import android.util.Log
import com.example.chat.core.emotion.model.EmotionResult
import com.example.chat.core.emotion.model.EmotionTrend
import com.example.chat.core.emotion.model.EmotionType
import com.example.chat.core.emotion.model.EmotionVector
import com.example.chat.core.error.AgentCircuitBreaker
import com.example.chat.core.error.ErrorContext
import com.example.chat.core.error.RetryExecutor
import com.example.chat.core.llm.LLMCaller
import com.example.chat.core.prompt.PromptRuntime
import com.example.chat.core.protocol.APIMessage
import com.example.chat.core.role.ModelConfig
import com.example.chat.infra.llm.ChatCompletionRequest
import com.example.chat.infra.storage.PreferencesStorage
import com.example.chat.infra.storage.SecureStorage
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.withTimeout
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
    private val promptRuntime: PromptRuntime,
    private val llmCaller: LLMCaller,
    private val retryExecutor: RetryExecutor,
    private val circuitBreaker: AgentCircuitBreaker
) {
    companion object {
        private const val TAG = "LLMEmotionAnalyzer"

        /** 用户情感分析单次 LLM 调用超时（毫秒），由 EmotionAnalyzer 二次保护 */
        private const val LLM_TIMEOUT_MS = 12_000L
    }

    private val json = Json { ignoreUnknownKeys = true }

    suspend fun analyze(text: String, context: String? = null): EmotionResult? {
        val config = getEmotionModelConfig()
        if (config == null) {
            Log.d(TAG, "skip: no emotion model config available")
            return null
        }

        // 熔断检查：模型连续失败时不发请求，直接降级
        if (!circuitBreaker.canCallLLM(config.provider, config.modelId)) {
            Log.w(TAG, "circuit open for ${config.provider}/${config.modelId}, skip analyze")
            return null
        }

        Log.d(TAG, "start provider=${config.provider}, model=${config.modelId}")

        // 复用 RetryExecutor，自动指数退避；单次 LLM 调用加 withTimeout 防止卡死
        val ctx = ErrorContext.LLM
        return retryExecutor.execute(ctx) { _ ->
            try {
                withTimeout(LLM_TIMEOUT_MS) {
                    val request = ChatCompletionRequest(
                        model = config.modelId,
                        messages = listOf(
                            APIMessage(role = "system", content = buildSystemPrompt()),
                            APIMessage(role = "user", content = buildUserPrompt(text, context))
                        ),
                        stream = false,
                        temperature = 0.1f,
                        maxTokens = 800,
                        apiKey = config.apiKey.orEmpty(),
                        url = config.baseUrl,
                        // 关闭推理模型的深度思考，情感分析不需要 reasoning，可从 40s 降到 2-3s
                        extraParams = mapOf("thinking" to mapOf("type" to "disabled"))
                    )

                    val result = llmCaller.callWithCustomRequest(request, callerTag = "emotion_analyzer")
                    val content = result?.content
                    if (content.isNullOrBlank()) {
                        Log.w(TAG, "empty LLM response")
                        circuitBreaker.recordLLMSuccess(config.provider, config.modelId)
                        null
                    } else {
                        Log.d(TAG, "success content=${content.take(120)}")
                        circuitBreaker.recordLLMSuccess(config.provider, config.modelId)
                        parseResponse(content)
                    }
                }
            } catch (e: TimeoutCancellationException) {
                circuitBreaker.recordLLMFailure(config.provider, config.modelId)
                throw e
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "analyze failed: ${e.message}")
                circuitBreaker.recordLLMFailure(config.provider, config.modelId)
                throw e
            }
        }.getOrNull()
    }

    private suspend fun buildSystemPrompt(): String {
        promptRuntime.ensureInitialized()
        Log.w(TAG, "DIAG: buildSystemPrompt entered, initialized=${promptRuntime.isInitialized()}, hasTemplate=${promptRuntime.hasTemplate(PromptRuntime.EMOTION_ANALYSIS)}, stats=${promptRuntime.getStats()}")
        val result = promptRuntime.render(PromptRuntime.EMOTION_ANALYSIS, emptyMap())
        Log.w(TAG, "DIAG: render result success=${result.success}, resultLen=${result.result.length}, errors=${result.errors}")
        return if (result.success) {
            result.result
        } else {
            Log.w(TAG, "prompt render failed: ${result.errors}")
            buildFallbackSystemPrompt()
        }
    }

    private fun buildUserPrompt(text: String, context: String?): String = buildString {
        if (!context.isNullOrBlank()) {
            appendLine("【对话上下文（包含你之前说的话和用户的回复）】")
            appendLine(context)
            appendLine()
            appendLine("重要：如果用户的最新消息是对你之前说话的回应（如确认、否认、附和），请在emotion中使用AFFIRMATION，而不是仅按字面归类。")
            appendLine()
        }
        appendLine("【需要分析情感的最新消息】：$text")
    }

    private fun buildFallbackSystemPrompt(): String {
        return """
你是一个情感分析专家。请结合对话上下文分析用户最新消息的真实情感，只返回 JSON，不要输出解释。

关键原则：
- 不要仅看字面意思，结合上下文判断真实情感
- 默认不是中性：用户主动发消息本身就有表达，除非确实毫无情绪倾向
- 反讽/讽刺很常见：表面上正面的话在负面语境下可能是讽刺
- 短消息也可能有情绪："算了""随便""哦"等在特定语境下有明确情绪

可选情感类型（英文大写）：
正面：JOY, EXCITEMENT, CONTENTMENT, AFFECTION, LOVE, GRATITUDE, HOPE, PRIDE, SERENITY, AMUSEMENT
悲伤：SADNESS, GRIEF, LONELINESS, DISAPPOINTMENT, MELANCHOLY
愤怒：ANGER, FRUSTRATION, ANNOYANCE, RESENTMENT
恐惧/焦虑：FEAR, ANXIETY, WORRY, INSECURITY, OVERWHELMED
其他负面：DISGUST, ENVY, SHAME, GUILT, EMBARRASSMENT, EXHAUSTION
中性/复杂：SURPRISE, CONFUSION, CURIOSITY, NEUTRAL
特殊：IRONY, SARCASM

返回格式：{"emotion":"NEUTRAL","intensity":0.0,"secondary_emotions":{},"cause":null,"confidence":0.0}
intensity 范围 0.0-1.0，confidence 范围 0.0-1.0。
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
