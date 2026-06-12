package com.example.chat.core.emotion.analyzer

import android.util.Log
import com.example.chat.core.emotion.model.EmotionResult
import com.example.chat.core.emotion.model.EmotionTrend
import com.example.chat.core.emotion.model.EmotionType
import com.example.chat.core.emotion.model.EmotionVector
import com.example.chat.core.llm.LLMCaller
import com.example.chat.core.prompt.PromptRuntime
import com.example.chat.core.protocol.APIMessage
import com.example.chat.core.role.ModelConfig
import com.example.chat.infra.llm.ChatCompletionRequest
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
    private val promptRuntime: PromptRuntime,
    private val llmCaller: LLMCaller
) {
    companion object {
        private const val TAG = "LLMEmotionAnalyzer"

        /**
         * 内置的 v2.0 情感分析 prompt 模板
         *
         * 当 PromptRuntime 加载的 emotion_analysis 模板不可用时使用此兜底版本。
         * 包含历史情感对比、混合情感识别、详细情感类型分类。
         */
        private val BUILTIN_EMOTION_PROMPT_V2 = """
你是一个情感分析专家。请结合对话上下文和用户历史情感，分析用户最新一条消息的真实情感。

## 分析步骤

1. **字面理解**：先理解消息的字面含义
2. **语境推断**：结合上下文判断真实意图（如反讽、隐含情绪、礼貌性回复等）
3. **历史对比**：对比用户历史情感，判断情感走向（升温/降温/波动/延续）
4. **混合识别**：判断是否同时存在多种情感
5. **强度评估**：根据表达力度和上下文评估情感强度

## 关键原则

- **不要仅看字面意思**：单独一条消息可能看起来平淡，但结合上下文可能隐含不满、失望、期待等情绪
- **默认不是中性**：用户主动发送消息本身就是一种表达，除非确实毫无情绪倾向，否则不应归类为 NEUTRAL
- **反讽/讽刺很常见**：表面上正面的话在负面语境下可能是讽刺，如"你可真行"在批评语境下是 SARCASM
- **短消息也可能有情绪**："哦""嗯""算了""随便"等短消息在特定语境下往往有明确情绪

## 情感类型（选择最匹配的一个作为主导情感）

### 正面情感
- JOY(开心): 快乐、愉悦、高兴
- EXCITEMENT(兴奋): 激动、热血沸腾
- CONTENTMENT(满足): 满意、安心
- AFFECTION(喜欢): 温暖、喜欢、爱慕
- LOVE(爱): 深情、依恋、深爱
- GRATITUDE(感激): 感谢、感恩
- HOPE(希望): 期待、乐观
- PRIDE(自豪): 骄傲、有成就感
- SERENITY(平静): 宁静、放松
- AMUSEMENT(有趣): 好玩、逗乐

### 悲伤类
- SADNESS(伤心): 悲伤、难过
- GRIEF(悲痛): 伤心欲绝、哀伤
- LONELINESS(孤独): 寂寞、无人陪伴
- DISAPPOINTMENT(失望): 期望落空、沮丧
- MELANCHOLY(忧郁): 淡淡的忧伤

### 愤怒类
- ANGER(愤怒): 生气、恼火
- FRUSTRATION(挫败): 受挫、无奈
- ANNOYANCE(烦恼): 不耐烦、小不满
- RESENTMENT(怨恨): 厌恶、气愤

### 恐惧/焦虑类
- FEAR(恐惧): 害怕、威胁感
- ANXIETY(焦虑): 紧张不安、担心
- WORRY(忧虑): 担心、操心
- INSECURITY(不安): 忐忑、慌张
- OVERWHELMED(无力): 压力过大、崩溃边缘

### 其他负面
- DISGUST(厌恶): 反感、嫌弃
- ENVY(嫉妒): 羡慕、眼红
- SHAME(羞耻): 惭愧、丢脸
- GUILT(内疚): 愧疚、自责
- EMBARRASSMENT(尴尬): 不好意思、窘迫
- EXHAUSTION(疲惫): 累、精疲力竭

### 中性/复杂
- SURPRISE(惊讶): 意外、震惊
- CONFUSION(困惑): 迷茫、不解
- CURIOSITY(好奇): 想了解、感兴趣
- NEUTRAL(中性): 确实无明显情绪

### 特殊
- IRONY(反讽): 说反话
- SARCASM(讽刺): 嘲笑

## 返回格式

请直接返回JSON，不要有其他内容：
{"emotion":"主导情感类型英文大写","intensity":0.0-1.0,"secondary_emotions":{"情感类型":强度},"cause":"情感原因简述或null","confidence":0.0-1.0}

- emotion: 最强烈的主导情感
- intensity: 主导情感强度，0.0=无，1.0=极强
- secondary_emotions: 次要情感及其强度（可为空对象）
- cause: 情感原因的简短描述，无法判断时为null
- confidence: 分析置信度，0.0=非常不确定，1.0=非常确定
        """.trimIndent()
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
        // 优先使用 PromptRuntime 加载的 emotion_analysis 模板（如果已加载）
        // 失败时使用内置 v2.0 prompt 兜底，不再依赖 assets 模板加载
        return try {
            promptRuntime.ensureInitialized()
            val result = promptRuntime.render(PromptRuntime.EMOTION_ANALYSIS, emptyMap())
            if (result.success) {
                result.result
            } else {
                Log.w(TAG, "prompt render failed: ${result.errors}, using built-in v2.0 prompt")
                BUILTIN_EMOTION_PROMPT_V2
            }
        } catch (e: Exception) {
            Log.w(TAG, "prompt render exception: ${e.message}, using built-in v2.0 prompt")
            BUILTIN_EMOTION_PROMPT_V2
        }
    }

    private fun buildUserPrompt(text: String, context: String?): String = buildString {
        if (!context.isNullOrBlank()) {
            appendLine("【对话上下文】")
            appendLine(context)
            appendLine()
        }
        appendLine("【需要分析情感的最新消息】：$text")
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
