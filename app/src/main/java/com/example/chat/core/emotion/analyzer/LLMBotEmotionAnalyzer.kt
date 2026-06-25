package com.example.chat.core.emotion.analyzer

import android.util.Log
import com.example.chat.core.emotion.model.BotEmotionAnalysisResult
import com.example.chat.core.emotion.model.BotEmotionState
import com.example.chat.core.emotion.model.EmotionEventType
import com.example.chat.core.emotion.model.UserEmotionState
import com.example.chat.core.error.AgentCircuitBreaker
import com.example.chat.core.error.ErrorContext
import com.example.chat.core.error.RetryExecutor
import com.example.chat.core.llm.LLMCaller
import com.example.chat.core.personality.ParsedPersonality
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
 * LLM驱动的Bot情感推断分析器
 *
 * 根据对话上下文、用户情感和角色人设，推断AI角色应该产生什么情绪变化。
 * 与 LLMBotEmotionAnalyzer 的区别：
 * - LLMBotEmotionAnalyzer 分析用户的情感（用户是高兴还是难过）
 * - 本类分析Bot应该产生什么情绪反应（Bot应该生气、关心、还是保持平静）
 *
 * 核心原则：共情 ≠ 传染。用户难过不代表Bot也要难过，Bot应作为"安慰者"而非"共情者"。
 */
@Singleton
class LLMBotEmotionAnalyzer @Inject constructor(
    private val secureStorage: SecureStorage,
    private val preferencesStorage: PreferencesStorage,
    private val promptRuntime: PromptRuntime,
    private val llmCaller: LLMCaller,
    private val retryExecutor: RetryExecutor,
    private val circuitBreaker: AgentCircuitBreaker
) {
    companion object {
        private const val TAG = "LLMBotEmotionAnalyzer"
        private const val MAX_DELTA = 0.3f
        private const val MIN_DELTA = -0.3f

        /** Bot 情绪分析单次 LLM 调用超时（毫秒） */
        private const val LLM_TIMEOUT_MS = 15_000L
    }

    private val json = Json { ignoreUnknownKeys = true }

    /**
     * 分析Bot应该产生什么情绪变化
     *
     * @param userMessage 用户最新消息
     * @param userEmotion 用户情感分析结果（已由LLMEmotionAnalyzer完成）
     * @param botCurrentState Bot当前情绪状态
     * @param personality 角色人格特质
     * @param recentContext 最近对话上下文
     * @param botEmotionBrief Bot情感记忆摘要
     * @return Bot情绪变化分析结果，失败时返回null（调用方应降级到规则推断）
     */
    suspend fun analyze(
        userMessage: String,
        userEmotion: UserEmotionState?,
        botCurrentState: BotEmotionState,
        personality: ParsedPersonality,
        recentContext: String? = null,
        botEmotionBrief: String? = null
    ): BotEmotionAnalysisResult? {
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
                            APIMessage(role = "system", content = buildSystemPrompt(botCurrentState, personality)),
                            APIMessage(role = "user", content = buildUserPrompt(userMessage, userEmotion, recentContext, botEmotionBrief))
                        ),
                        stream = false,
                        temperature = 0.1f,
                        maxTokens = 800,
                        apiKey = config.apiKey.orEmpty(),
                        url = config.baseUrl,
                        extraParams = mapOf("thinking" to mapOf("type" to "disabled"))
                    )

                    val result = llmCaller.callWithCustomRequest(request, callerTag = "bot_emotion_analyzer")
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
                throw e  // 结构化并发：取消透传
            } catch (e: Exception) {
                Log.w(TAG, "analyze failed: ${e.message}")
                circuitBreaker.recordLLMFailure(config.provider, config.modelId)
                throw e
            }
        }.getOrNull()
    }

    /**
     * 构建系统Prompt
     * 从模板文件加载，注入角色当前情绪和性格参数
     */
    private suspend fun buildSystemPrompt(botCurrentState: BotEmotionState, personality: ParsedPersonality): String {
        promptRuntime.ensureInitialized()

        val variables = mapOf(
            "anger_level" to String.format("%.2f", botCurrentState.angerLevel),
            "sadness_level" to String.format("%.2f", botCurrentState.sadnessLevel),
            "joy_level" to String.format("%.2f", botCurrentState.joyLevel),
            "anxiety_level" to String.format("%.2f", botCurrentState.anxietyLevel),
            "loneliness_level" to String.format("%.2f", botCurrentState.lonelinessLevel),
            "confusion_level" to String.format("%.2f", botCurrentState.confusionLevel),
            "personality_type" to personality.personalityType,
            "warmth_level" to String.format("%.2f", personality.warmthLevel),
            "anger_sensitivity" to String.format("%.2f", personality.angerSensitivity()),
            "empathy_boost" to String.format("%.2f", personality.empathyBoost()),
            "can_express_anger" to personality.canExpressAnger.toString(),
            "can_express_sadness" to personality.canExpressSadness.toString()
        )

        val result = promptRuntime.render(PromptRuntime.BOT_EMOTION_ANALYSIS, variables)
        return if (result.success) {
            result.result
        } else {
            Log.w(TAG, "prompt render failed: ${result.errors}")
            buildFallbackSystemPrompt(botCurrentState, personality)
        }
    }

    /**
     * 降级系统Prompt（模板加载失败时使用）
     */
    private fun buildFallbackSystemPrompt(botCurrentState: BotEmotionState, personality: ParsedPersonality): String {
        return """
你是一个角色情感推断专家。你需要根据对话上下文和用户情感，推断AI角色应该产生什么情绪变化。

核心原则：
1. 共情不等于传染：用户难过不代表角色也要难过，角色应关心而非模仿
2. 区分用户情绪与对角色的态度：「我好烦」是表达困扰，「你真烦」是对角色不满
3. 情绪变化应渐进（delta绝对值不超过0.3）
4. 无新负面行为时deltas应倾向于0或微负

角色当前情绪：愤怒${String.format("%.2f", botCurrentState.angerLevel)} 悲伤${String.format("%.2f", botCurrentState.sadnessLevel)} 开心${String.format("%.2f", botCurrentState.joyLevel)} 焦虑${String.format("%.2f", botCurrentState.anxietyLevel)}
角色性格：温柔度${String.format("%.2f", personality.warmthLevel)} 愤怒敏感度${String.format("%.2f", personality.angerSensitivity())} 共情系数${String.format("%.2f", personality.empathyBoost())}

返回JSON：{"anger_delta":0.0,"sadness_delta":0.0,"joy_delta":0.0,"anxiety_delta":0.0,"loneliness_delta":0.0,"confusion_delta":0.0,"reason":"原因","event_type":null,"should_resolve_previous":false,"confidence":0.8}
event_type可选：OFFENDED, Criticized, HURT, WORRIED, SAD_FOR_USER, HAPPY_FOR_USER, LONELY, MISSING_USER, RECONCILED, null
        """.trimIndent()
    }

    /**
     * 构建用户Prompt
     */
    private fun buildUserPrompt(
        userMessage: String,
        userEmotion: UserEmotionState?,
        recentContext: String?,
        botEmotionBrief: String?
    ): String = buildString {
        if (!recentContext.isNullOrBlank()) {
            appendLine("【对话上下文】")
            appendLine(recentContext)
            appendLine()
        }

        if (!botEmotionBrief.isNullOrBlank()) {
            appendLine("【角色情感记忆】")
            appendLine(botEmotionBrief)
            appendLine()
        }

        if (userEmotion != null) {
            appendLine("【用户最新情感分析】")
            appendLine("主导情感: ${userEmotion.emotionType.name}(${userEmotion.emotionType.chineseName})")
            appendLine("强度: ${String.format("%.2f", userEmotion.intensity)}")
            userEmotion.cause?.cause?.let { appendLine("原因: $it") }
            appendLine()
        }

        appendLine("【用户最新消息】")
        appendLine(userMessage)
    }

    /**
     * 解析LLM返回的JSON
     */
    private fun parseResponse(content: String): BotEmotionAnalysisResult? {
        return try {
            val parsed = json.decodeFromString<LLMBotEmotionResponse>(extractJson(content))

            val eventType = parsed.event_type?.let { typeStr ->
                runCatching { EmotionEventType.valueOf(typeStr) }
                    .getOrElse {
                        Log.w(TAG, "unknown event_type: $typeStr")
                        null
                    }
            }

            BotEmotionAnalysisResult(
                angerDelta = parsed.anger_delta.coerceIn(MIN_DELTA, MAX_DELTA),
                sadnessDelta = parsed.sadness_delta.coerceIn(MIN_DELTA, MAX_DELTA),
                joyDelta = parsed.joy_delta.coerceIn(MIN_DELTA, MAX_DELTA),
                anxietyDelta = parsed.anxiety_delta.coerceIn(MIN_DELTA, MAX_DELTA),
                lonelinessDelta = parsed.loneliness_delta.coerceIn(MIN_DELTA, MAX_DELTA),
                confusionDelta = parsed.confusion_delta.coerceIn(MIN_DELTA, MAX_DELTA),
                reason = parsed.reason ?: "",
                eventType = eventType,
                shouldResolvePrevious = parsed.should_resolve_previous ?: false,
                confidence = (parsed.confidence ?: 0.5f).coerceIn(0f, 1f)
            )
        } catch (e: Exception) {
            Log.e(TAG, "parse failed: ${e.message}")
            null
        }
    }

    /**
     * 从LLM返回中提取JSON
     */
    private fun extractJson(content: String): String {
        val startIndex = content.indexOf('{')
        val endIndex = content.lastIndexOf('}')
        return if (startIndex >= 0 && endIndex > startIndex) {
            content.substring(startIndex, endIndex + 1)
        } else {
            content
        }
    }

    /**
     * 获取情感模型配置（复用用户情感分析的模型配置）
     */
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
    private data class LLMBotEmotionResponse(
        val anger_delta: Float = 0f,
        val sadness_delta: Float = 0f,
        val joy_delta: Float = 0f,
        val anxiety_delta: Float = 0f,
        val loneliness_delta: Float = 0f,
        val confusion_delta: Float = 0f,
        val reason: String? = null,
        val event_type: String? = null,
        val should_resolve_previous: Boolean? = null,
        val confidence: Float? = null
    )

    private data class EmotionModelConfig(
        val provider: String,
        val apiKey: String?,
        val baseUrl: String,
        val modelId: String
    )
}
