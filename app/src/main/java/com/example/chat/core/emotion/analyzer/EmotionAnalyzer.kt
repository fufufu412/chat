package com.example.chat.core.emotion.analyzer

import android.util.Log
import com.example.chat.core.emotion.model.EmotionResult
import com.example.chat.core.emotion.model.EmotionTrend
import com.example.chat.core.emotion.model.EmotionType
import com.example.chat.core.emotion.model.EmotionVector
import com.example.chat.core.emotion.model.UserEmotionState
import com.example.chat.core.prompt.PromptRuntime
import com.example.chat.core.protocol.APIMessage
import com.example.chat.core.role.ModelConfig
import com.example.chat.infra.llm.ChatCompletionRequest
import com.example.chat.infra.llm.LLMConnector
import com.example.chat.infra.llm.LLMProviderFactory
import com.example.chat.infra.storage.PreferencesStorage
import com.example.chat.infra.storage.SecureStorage
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import javax.inject.Inject
import javax.inject.Singleton

/**
 * 增强版情感分析器
 * 支持:
 * 1. 细粒度情感分类 (28种情感)
 * 2. 多标签情感检测
 * 3. 情感原因分析
 * 4. 中文语境感知（反讽、委婉表达）
 * 5. 情感调节策略推荐
 *
 * 已迁移到 Prompt Runtime 架构，系统提示从 assets/prompts/emotion_analysis.json 加载
 */
@Singleton
class EmotionAnalyzer @Inject constructor(
    private val secureStorage: SecureStorage,
    private val preferencesStorage: PreferencesStorage,
    private val promptRuntime: PromptRuntime
) {
    companion object {
        private const val TAG = "EmotionAnalyzer"
        private const val LLM_TIMEOUT_MS = 30_000L  // 30 秒超时
    }

    private val json = Json { ignoreUnknownKeys = true }

    /**
     * 分析文本的情感（使用LLM）
     * @param text 待分析文本
     * @param context 上下文信息（可选）
     * @return 情感分析结果
     */
    suspend fun analyze(text: String, context: String? = null): EmotionResult = withContext(Dispatchers.Default) {
        try {
            val llmResult = withTimeout(LLM_TIMEOUT_MS) {
                analyzeWithLLM(text, context)
            }

            if (llmResult != null) {
                llmResult
            } else {
                EmotionResult.Error(errorMessage = "LLM returned null")
            }
        } catch (e: TimeoutCancellationException) {
            Log.w(TAG, "Emotion analysis timeout after ${LLM_TIMEOUT_MS}ms")
            EmotionResult.Timeout(timeoutMs = LLM_TIMEOUT_MS)
        } catch (e: Exception) {
            Log.e(TAG, "Emotion analysis failed: ${e.message}")
            EmotionResult.Error(errorMessage = e.message ?: "Unknown error")
        }
    }

    /**
     * 分析用户输入的情感状态（使用LLM）
     * 用于在发送消息前分析用户情感，引导大模型生成匹配情感的回复
     */
    suspend fun analyzeUserInput(text: String): UserEmotionState {
        val result = analyze(text)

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
            is EmotionResult.Timeout -> UserEmotionState(
                emotionType = EmotionType.NEUTRAL,
                intensity = 0f,
                emotionVector = EmotionVector.neutral(),
                timestamp = System.currentTimeMillis(),
                textPreview = textPreview,
                cause = null,
                recommendedStrategies = emptyList()
            )
            is EmotionResult.Error -> UserEmotionState(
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

    /**
     * 使用LLM进行更精确的情感分析
     */
    private suspend fun analyzeWithLLM(text: String, context: String?): EmotionResult? {
        return try {
            val config = getEmotionModelConfig()
            if (config == null) {
                android.util.Log.d("EmotionAnalyzer", "LLM emotion analysis skipped: no model config available")
                return null
            }

            android.util.Log.d("EmotionAnalyzer", "Using LLM for emotion analysis: provider=${config.provider}, model=${config.modelId}")

            val connector = LLMProviderFactory.create(config.provider, ModelConfig(
                modelId = config.modelId,
                provider = config.provider,
                baseUrl = config.baseUrl,
                apiKey = config.apiKey ?: ""
            ))

            val systemPrompt = buildLLMSystemPrompt()
            val userMessage = buildString {
                appendLine("需要分析的情感文本：$text")
                if (!context.isNullOrBlank()) {
                    appendLine("上下文：$context")
                }
            }

            val messages = listOf(
                APIMessage(role = "system", content = systemPrompt),
                APIMessage(role = "user", content = userMessage)
            )

            val request = ChatCompletionRequest(
                model = config.modelId,
                messages = messages,
                stream = false,
                temperature = 0.1f,
                maxTokens = 500,
                apiKey = config.apiKey ?: "",
                url = config.baseUrl
            )

            val response = connector.complete(request)

            response.getOrNull()?.choices?.firstOrNull()?.message?.content?.let { content ->
                android.util.Log.d("EmotionAnalyzer", "LLM emotion analysis succeeded: ${content.take(100)}")
                parseLLMEmotionResponse(content, text)
            }
        } catch (e: Exception) {
            android.util.Log.e("EmotionAnalyzer", "LLM emotion analysis failed: ${e.message}")
            null
        }
    }

    /**
     * 构建LLM分析的系统提示
     * 从 assets/prompts/emotion_analysis.json 加载模板
     */
    private suspend fun buildLLMSystemPrompt(): String {
        // 确保 PromptRuntime 已初始化
        promptRuntime.ensureInitialized()

        // 使用 PromptRuntime 渲染模板
        val result = promptRuntime.render(PromptRuntime.EMOTION_ANALYSIS, emptyMap())

        return if (result.success) {
            result.result
        } else {
            Log.w(TAG, "Failed to render emotion template: ${result.errors}")
            // 降级：返回简化版本
            buildFallbackSystemPrompt()
        }
    }

    /**
     * 降级方案：当模板加载失败时使用
     */
    private fun buildFallbackSystemPrompt(): String {
        return """
你是一个情感分析专家。请分析用户输入的情感，只返回最主要的情感。

【情感类型】（选择最匹配的一个）:
- JOY(开心): 快乐、愉悦
- SADNESS(伤心): 悲伤、难过
- ANGER(愤怒): 生气、恼火
- ANXIETY(焦虑): 紧张不安、担心
- NEUTRAL(中性): 无明显情绪

请直接返回JSON格式：{"emotion": "情感类型英文大写", "intensity": 0.0-1.0}
        """.trimIndent()
    }

    /**
     * 解析LLM返回的情感分析结果
     */
    private fun parseLLMEmotionResponse(content: String, originalText: String): EmotionResult {
        return try {
            val jsonStr = extractJson(content)
            val parsed = json.decodeFromString<LLMSimpleEmotionResponse>(jsonStr)

            val emotions = mutableMapOf<EmotionType, Float>()
            try {
                val emotionType = EmotionType.valueOf(parsed.emotion.uppercase())
                emotions[emotionType] = parsed.intensity.coerceIn(0f, 1f)
            } catch (e: Exception) {
                Log.w(TAG, "Unknown emotion type: ${parsed.emotion}")
            }

            val emotionVector = if (emotions.isNotEmpty()) {
                EmotionVector(emotions)
            } else {
                EmotionVector.neutral()
            }

            EmotionResult.Success(
                emotionVector = emotionVector,
                trend = EmotionTrend.STABLE,
                cause = null,
                recommendedStrategies = emptyList(),
                rawAnalysis = null
            )
        } catch (e: Exception) {
            Log.e(TAG, "Parse LLM response failed: ${e.message}")
            EmotionResult.Error(errorMessage = e.message ?: "Parse failed")
        }
    }

    /**
     * 提取JSON字符串
     */
    private fun extractJson(content: String): String {
        val startIdx = content.indexOf('{')
        val endIdx = content.lastIndexOf('}')
        return if (startIdx in 0..<endIdx) {
            content.substring(startIdx, endIdx + 1)
        } else {
            content
        }
    }

    /**
     * 获取情感模型配置
     * 优先使用专用的情感模型配置，其次使用当前对话模型
     */
    private fun getEmotionModelConfig(): EmotionModelConfig? {
        // 优先使用专用的情感模型配置
        val emotionConfig = secureStorage.getEmotionModelConfig()
        if (emotionConfig != null) {
            return EmotionModelConfig(
                provider = emotionConfig.provider,
                apiKey = emotionConfig.apiKey,
                baseUrl = emotionConfig.baseUrl,
                modelId = emotionConfig.modelId
            )
        }

        // 回退到当前用户配置的 provider 设置
        val currentProvider = preferencesStorage.currentProvider
        val currentBaseUrl = preferencesStorage.currentBaseUrl ?: getDefaultBaseUrl(currentProvider)
        val currentModelId = preferencesStorage.currentModelId ?: return null

        // 获取 API Key：优先使用当前 provider 的 key，其次使用通用 key
        var apiKey = secureStorage.getModelApiKey(currentProvider)
        if (apiKey.isNullOrBlank()) {
            apiKey = secureStorage.getApiKey()
        }
        if (apiKey.isNullOrBlank()) {
            return null
        }

        return EmotionModelConfig(
            provider = currentProvider,
            apiKey = apiKey,
            baseUrl = currentBaseUrl,
            modelId = currentModelId
        )
    }

    /**
     * 获取 provider 的默认 base URL
     */
    private fun getDefaultBaseUrl(provider: String): String {
        return when (provider) {
            "openai" -> com.example.chat.core.role.ModelConfig.Companion.Defaults.OPENAI_BASE_URL
            "doubao", "volcano", "ark" -> com.example.chat.core.role.ModelConfig.Companion.Defaults.DOUBAO_BASE_URL
            "qwen", "quest", "aliyun" -> com.example.chat.core.role.ModelConfig.Companion.Defaults.QWEN_BASE_URL
            "deepseek" -> com.example.chat.core.role.ModelConfig.Companion.Defaults.DEEPSEEK_BASE_URL
            "anthropic" -> com.example.chat.core.role.ModelConfig.Companion.Defaults.ANTHROPIC_BASE_URL
            "local" -> com.example.chat.core.role.ModelConfig.Companion.Defaults.LOCAL_BASE_URL
            else -> com.example.chat.core.role.ModelConfig.Companion.Defaults.OPENAI_BASE_URL
        }
    }

    // ========== 数据类 ==========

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