package com.example.chat.core.emotion

import com.example.chat.core.protocol.APIMessage
import com.example.chat.core.role.ModelConfig
import com.example.chat.infra.llm.ChatCompletionRequest
import com.example.chat.infra.llm.LLMConnector
import com.example.chat.infra.llm.LLMProviderFactory
import com.example.chat.infra.storage.PreferencesStorage
import com.example.chat.infra.storage.SecureStorage
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import javax.inject.Inject
import javax.inject.Singleton

/**
 * AI 回复文本情感分析器
 * 在 ResponseGenerator 生成 AI 文本回复后调用
 */
@Singleton
class EmotionAnalyzer @Inject constructor(
    private val secureStorage: SecureStorage,
    private val preferencesStorage: PreferencesStorage
) {
    private val json = Json { ignoreUnknownKeys = true }

    /**
     * 分析文本的情感
     * @param text AI 回复文本
     * @return 情感分析结果
     */
    suspend fun analyze(text: String): EmotionResult = withContext(Dispatchers.Default) {
        try {
            val config = getEmotionModelConfig() ?: return@withContext createDefaultResult(text)

            val connector = LLMProviderFactory.create(config.provider, ModelConfig(
                modelId = config.modelId,
                provider = config.provider,
                baseUrl = config.baseUrl,
                apiKey = config.apiKey ?: ""
            ))

            val systemPrompt = buildSystemPrompt()
            val messages = listOf(
                APIMessage(role = "system", content = systemPrompt),
                APIMessage(role = "user", content = "需要分析的情感文本：$text")
            )

            val request = ChatCompletionRequest(
                model = config.modelId,
                messages = messages,
                stream = false,
                temperature = 0.1f,  // 低温度保证稳定性
                maxTokens = 300,
                apiKey = config.apiKey ?: "",
                url = config.baseUrl
            )

            val response = connector.complete(request)

            response.getOrNull()?.choices?.firstOrNull()?.message?.content?.let { content ->
                parseLLMResponse(content, text)
            } ?: createDefaultResult(text)
        } catch (e: Exception) {
            android.util.Log.e("EmotionAnalyzer", "Emotion analysis failed: ${e.message}")
            createDefaultResult(text)
        }
    }

    private fun buildSystemPrompt(): String {
        return """
你是一个情感分析专家。请分析给定文本的情感倾向。

情感类型（共8种）：
- JOY: 开心、快乐、愉悦、兴奋、高兴
- SADNESS: 伤心、悲伤、难过、沮丧、失落
- ANGER: 生气、愤怒、恼火、烦躁
- SURPRISE: 惊讶、震惊、意外、吃惊
- FEAR: 害怕、恐惧、担忧、焦虑
- DISGUST: 厌恶、嫌弃、不喜欢、反感
- LOVE: 爱、喜欢、喜欢、爱慕
- NEUTRAL: 中性、平静、无情绪

请以JSON格式返回分析结果：
{
    "emotion": "情感类型（大写）",
    "intensity": 0.0-1.0之间的强度值,
    "reasoning": "简短的分析理由"
}

注意：
- intensity 表示情感的强烈程度，1.0最强，0.0最弱
- 只返回JSON，不要有其他内容
        """.trimIndent()
    }

    private fun parseLLMResponse(content: String, originalText: String): EmotionResult {
        return try {
            val jsonStr = extractJson(content)
            val parsed = json.decodeFromString<EmotionClassification>(jsonStr)

            val emotionType = try {
                EmotionType.valueOf(parsed.emotion.uppercase())
            } catch (e: Exception) {
                EmotionType.NEUTRAL
            }

            val intensity = parsed.intensity.coerceIn(0f, 1f)

            val emotionVector = EmotionVector(
                emotions = mapOf(emotionType to intensity)
            )

            EmotionResult(
                emotionType = emotionType,
                intensity = intensity,
                emotionVector = emotionVector,
                reasoning = parsed.reasoning
            )
        } catch (e: Exception) {
            android.util.Log.e("EmotionAnalyzer", "Parse failed: ${e.message}, content: $content")
            createDefaultResult(originalText)
        }
    }

    private fun extractJson(content: String): String {
        val startIdx = content.indexOf('{')
        val endIdx = content.lastIndexOf('}')
        return if (startIdx in 0..<endIdx) {
            content.substring(startIdx, endIdx + 1)
        } else {
            content
        }
    }

    private fun createDefaultResult(text: String): EmotionResult {
        // 简单的基于关键词的情感判断作为后备
        val emotionType = detectEmotionFromKeywords(text)
        val intensity = estimateIntensityFromKeywords(text)

        return EmotionResult(
            emotionType = emotionType,
            intensity = intensity,
            emotionVector = EmotionVector(mapOf(emotionType to intensity)),
            reasoning = "基于关键词的简单判断"
        )
    }

    /**
     * 简单的关键词情感检测（后备方案）
     */
    private fun detectEmotionFromKeywords(text: String): EmotionType {
        val lowerText = text.lowercase()
        return when {
            lowerText.contains("开心") || lowerText.contains("高兴") || lowerText.contains("快乐") ||
            lowerText.contains("哈哈") || lowerText.contains("笑") -> EmotionType.JOY
            lowerText.contains("伤心") || lowerText.contains("难过") || lowerText.contains("悲伤") ||
            lowerText.contains("哭") || lowerText.contains("委屈") -> EmotionType.SADNESS
            lowerText.contains("生气") || lowerText.contains("愤怒") || lowerText.contains("恼火") -> EmotionType.ANGER
            lowerText.contains("惊讶") || lowerText.contains("震惊") || lowerText.contains("哇") ||
            lowerText.contains("!" ) || lowerText.contains("?") -> EmotionType.SURPRISE
            lowerText.contains("害怕") || lowerText.contains("担心") || lowerText.contains("焦虑") -> EmotionType.FEAR
            lowerText.contains("讨厌") || lowerText.contains("恶心") || lowerText.contains("厌恶") -> EmotionType.DISGUST
            lowerText.contains("爱") || lowerText.contains("喜欢") || lowerText.contains("心") -> EmotionType.LOVE
            else -> EmotionType.NEUTRAL
        }
    }

    /**
     * 简单估算情感强度
     */
    private fun estimateIntensityFromKeywords(text: String): Float {
        val exclamationCount = text.count { it == '!' || it == '？' || it == '?' }
        val emojiCount = text.count { it in "😀😃😄😁😆😅🤣😂😢😔😞😠😡😱😨" }
        return (0.5f + (exclamationCount * 0.1f) + (emojiCount * 0.15f)).coerceAtMost(1f)
    }

    private fun getEmotionModelConfig(): EmotionModelConfig? {
        val config = secureStorage.getIntentModelConfig() ?: return null
        return EmotionModelConfig(
            provider = config.provider,
            apiKey = config.apiKey,
            baseUrl = config.baseUrl,
            modelId = config.modelId
        )
    }

    @Serializable
    private data class EmotionClassification(
        val emotion: String,
        val intensity: Float,
        val reasoning: String
    )

    private data class EmotionModelConfig(
        val provider: String,
        val apiKey: String?,
        val baseUrl: String,
        val modelId: String
    )
}
