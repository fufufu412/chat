package com.example.chat.core.llm

import android.util.Log
import com.example.chat.core.role.ModelConfig
import com.example.chat.infra.storage.PreferencesStorage
import com.example.chat.infra.storage.SecureStorage
import javax.inject.Inject
import javax.inject.Singleton

/**
 * 当前模型统一读取入口
 *
 * 统一封装「设置 → 模型配置」页填的当前模型信息，所有 LLM 调用方（ReAct 主循环、
 * 情感分析、记忆抽取等）都通过本类读取，避免各调用方各自内联读 PreferencesStorage
 * 出现分歧。
 *
 * 字段来源：
 * - provider / modelId / baseUrl: PreferencesStorage（用户在设置页选择）
 * - apiKey: SecureStorage，优先按 provider 取专属 key，缺失回退到通用 key
 *
 * 之前 LLMEmotionAnalyzer / LLMBotEmotionAnalyzer 曾允许通过 secureStorage 的
 * emotion_model_* 单独配置情感分析模型。本次统一后，所有调用方走同一份配置，
 * 用户只需在设置页配一次即可。
 */
@Singleton
class CurrentModelResolver @Inject constructor(
    private val preferencesStorage: PreferencesStorage,
    private val secureStorage: SecureStorage
) {
    companion object {
        private const val TAG = "CurrentModelResolver"
    }

    /**
     * 当前模型配置快照。
     *
     * @param provider provider id（"openai" / "doubao" / "qwen" 等）
     * @param modelId 模型 ID
     * @param baseUrl API 根 URL
     * @param apiKey 解密后的 API key（可能为空字符串表示未配置）
     */
    data class CurrentModelConfig(
        val provider: String,
        val modelId: String,
        val baseUrl: String,
        val apiKey: String
    )

    /**
     * 解析当前模型配置。任何字段缺失（modelId 为空、apiKey 为空）返回 null，
     * 调用方应据此跳过对应 LLM 调用并走降级逻辑。
     */
    fun resolve(): CurrentModelConfig? {
        val provider = preferencesStorage.currentProvider
        val modelId = preferencesStorage.currentModelId
        if (modelId.isNullOrBlank()) {
            Log.d(TAG, "no current model configured (provider=$provider, modelId=$modelId)")
            return null
        }

        val baseUrl = preferencesStorage.currentBaseUrl?.takeIf { it.isNotBlank() }
            ?: getDefaultBaseUrl(provider)

        // API key：优先按 provider 取专属 key，没有则用通用 key
        val apiKey = secureStorage.getModelApiKey(provider)?.takeIf { it.isNotBlank() }
            ?: secureStorage.getApiKey().orEmpty()

        if (apiKey.isBlank()) {
            Log.d(TAG, "no api key for provider=$provider, modelId=$modelId")
            return null
        }

        return CurrentModelConfig(
            provider = provider,
            modelId = modelId,
            baseUrl = baseUrl,
            apiKey = apiKey
        )
    }

    /**
     * provider 默认 base URL（与 ModelConfigHelper 保持一致）。
     * 之前两个 Emotion Analyzer 都各自写了一份相同的 when 块，现集中到此处。
     */
    private fun getDefaultBaseUrl(provider: String): String = when (provider) {
        "openai" -> ModelConfig.Companion.Defaults.OPENAI_BASE_URL
        "doubao", "volcano", "ark" -> ModelConfig.Companion.Defaults.DOUBAO_BASE_URL
        "qwen", "quest", "aliyun" -> ModelConfig.Companion.Defaults.QWEN_BASE_URL
        "deepseek" -> ModelConfig.Companion.Defaults.DEEPSEEK_BASE_URL
        "anthropic" -> ModelConfig.Companion.Defaults.ANTHROPIC_BASE_URL
        "local" -> ModelConfig.Companion.Defaults.LOCAL_BASE_URL
        else -> ModelConfig.Companion.Defaults.OPENAI_BASE_URL
    }
}