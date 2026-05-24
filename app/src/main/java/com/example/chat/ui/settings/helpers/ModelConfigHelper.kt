package com.example.chat.ui.settings.helpers

import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import com.example.chat.R
import com.example.chat.databinding.ActivitySettingsBinding
import com.example.chat.infra.llm.LLMProviderFactory
import com.example.chat.infra.storage.PreferencesStorage
import com.example.chat.infra.storage.SecureStorage
import com.example.chat.ui.components.ModernDialogHelper

/**
 * 模型配置管理 Helper
 * 负责管理所有 LLM 模型的配置弹窗和状态
 */
class ModelConfigHelper(
    private val activity: AppCompatActivity,
    private val preferencesStorage: PreferencesStorage,
    private val secureStorage: SecureStorage,
    private val binding: ActivitySettingsBinding
) {
    // 主模型配置
    private var currentProvider: String = "openai"
    private var currentBaseUrl: String = ""
    private var currentModelId: String = ""

    // 意图识别模型配置
    private var intentProvider: String = "openai"
    private var intentBaseUrl: String = ""
    private var intentModelId: String = ""

    // 情感识别模型配置
    private var emotionProvider: String = "openai"
    private var emotionBaseUrl: String = ""
    private var emotionModelId: String = ""

    // 行程解析模型配置
    private var itineraryProvider: String = "doubao"
    private var itineraryBaseUrl: String = ""
    private var itineraryModelId: String = ""

    // 图片生成模型配置
    private var imageGenProvider: String = "doubao"
    private var imageGenBaseUrl: String = ""
    private var imageGenModelId: String = ""

    /**
     * 加载所有模型配置设置
     */
    fun loadSettings() {
        loadMainModelSettings()
        loadIntentRecognitionSettings()
        loadEmotionSettings()
        loadItinerarySettings()
        loadImageGenerationSettings()
    }

    /**
     * 显示提供商选择弹窗
     */
    fun showProviderSelectionDialog() {
        val providers = LLMProviderFactory.supportedProviders()

        ModernDialogHelper.showProviderDialog(
            context = activity,
            title = "选择 AI 提供商",
            providers = providers
        ) { selected ->
            currentProvider = selected.id
            // 优先使用已保存的配置，没有才用默认值
            val savedConfig = secureStorage.getModelConfig(selected.id)
            currentBaseUrl = savedConfig?.baseUrl ?: selected.defaultBaseUrl
            currentModelId = savedConfig?.modelId ?: getDefaultModelId(selected.id)

            preferencesStorage.currentProvider = selected.id
            preferencesStorage.currentBaseUrl = currentBaseUrl
            preferencesStorage.currentModelId = currentModelId

            binding.textCurrentModel.text = "$currentModelId @ ${selected.name}"

            // 跳转到模型配置弹窗
            showModelConfigDialog()
        }
    }

    /**
     * 显示主模型配置弹窗
     */
    fun showModelConfigDialog() {
        val existingApiKey = secureStorage.getModelApiKey(currentProvider)
            ?: secureStorage.getApiKey()

        ModernDialogHelper.showModelConfigDialog(
            context = activity,
            title = "模型配置",
            baseUrl = currentBaseUrl,
            modelId = currentModelId,
            apiKey = existingApiKey ?: ""
        ) { newBaseUrl, newModelId, newApiKey ->
            // Save to generic key (for backward compatibility)
            secureStorage.storeApiKey(newApiKey)
            // Save to provider-specific key
            secureStorage.storeModelApiKey(currentProvider, newApiKey)
            // Save full model config
            secureStorage.storeModelConfig(currentProvider, newApiKey, newBaseUrl, newModelId)

            currentBaseUrl = newBaseUrl
            currentModelId = newModelId

            preferencesStorage.currentBaseUrl = newBaseUrl
            preferencesStorage.currentModelId = newModelId

            binding.textCurrentModel.text = "$newModelId @ $newBaseUrl"
            showToast("模型配置已保存")
        }
    }

    /**
     * 显示意图识别模型配置弹窗
     */
    fun showIntentLLMConfigDialog() {
        val providers = LLMProviderFactory.supportedProviders()

        ModernDialogHelper.showProviderDialog(
            context = activity,
            title = "选择意图识别提供商",
            providers = providers
        ) { selected ->
            intentProvider = selected.id
            val savedConfig = secureStorage.getIntentModelConfig()
            if (savedConfig != null && savedConfig.provider == selected.id) {
                intentBaseUrl = savedConfig.baseUrl
                intentModelId = savedConfig.modelId
            } else {
                intentBaseUrl = selected.defaultBaseUrl
                intentModelId = getDefaultModelId(selected.id)
            }

            showIntentModelConfigDialog()
        }
    }

    /**
     * 显示情感识别模型配置弹窗
     */
    fun showEmotionLLMConfigDialog() {
        val providers = LLMProviderFactory.supportedProviders()

        ModernDialogHelper.showProviderDialog(
            context = activity,
            title = "选择情感识别提供商",
            providers = providers
        ) { selected ->
            emotionProvider = selected.id
            val savedConfig = secureStorage.getEmotionModelConfig()
            if (savedConfig != null && savedConfig.provider == selected.id) {
                emotionBaseUrl = savedConfig.baseUrl
                emotionModelId = savedConfig.modelId
            } else {
                emotionBaseUrl = selected.defaultBaseUrl
                emotionModelId = getDefaultModelId(selected.id)
            }

            showEmotionModelConfigDialog()
        }
    }

    /**
     * 显示行程解析模型配置弹窗
     */
    fun showItineraryLLMConfigDialog() {
        val providers = LLMProviderFactory.supportedProviders()

        ModernDialogHelper.showProviderDialog(
            context = activity,
            title = "选择行程解析提供商",
            providers = providers
        ) { selected ->
            itineraryProvider = selected.id
            val savedConfig = secureStorage.getItineraryModelConfig()
            if (savedConfig != null && savedConfig.provider == selected.id) {
                itineraryBaseUrl = savedConfig.baseUrl
                itineraryModelId = savedConfig.modelId
            } else {
                itineraryBaseUrl = selected.defaultBaseUrl
                itineraryModelId = getDefaultModelId(selected.id)
            }

            showItineraryModelConfigDialog()
        }
    }

    /**
     * 显示图片生成模型配置弹窗
     */
    fun showImageGenConfigDialog() {
        val existingApiKey = secureStorage.getModelApiKey(imageGenProvider)
            ?: secureStorage.getApiKey()

        ModernDialogHelper.showModelConfigDialog(
            context = activity,
            title = "图片生成模型配置",
            baseUrl = imageGenBaseUrl,
            modelId = imageGenModelId,
            apiKey = existingApiKey ?: ""
        ) { newBaseUrl, newModelId, newApiKey ->
            secureStorage.storeImageGenModelConfig(imageGenProvider, newApiKey, newBaseUrl, newModelId)

            imageGenBaseUrl = newBaseUrl
            imageGenModelId = newModelId

            binding.textImageGenProvider.text = "$newModelId @ $imageGenProvider"
            showToast("图片生成模型配置已保存")
        }
    }

    // ==================== 私有方法 ====================

    private fun loadMainModelSettings() {
        currentProvider = preferencesStorage.currentProvider
        currentBaseUrl = preferencesStorage.currentBaseUrl ?: getDefaultBaseUrl(currentProvider)
        currentModelId = preferencesStorage.currentModelId ?: getDefaultModelId(currentProvider)

        binding.textCurrentModel.text = "$currentModelId @ ${getProviderDisplayName(currentProvider)}"
    }

    private fun loadIntentRecognitionSettings() {
        val config = secureStorage.getIntentModelConfig()
        if (config != null) {
            intentProvider = config.provider
            intentBaseUrl = config.baseUrl
            intentModelId = config.modelId
            binding.textIntentProvider.text = "${config.modelId} @ ${config.provider}"
        } else {
            intentProvider = "openai"
            intentBaseUrl = getDefaultBaseUrl(intentProvider)
            intentModelId = getDefaultModelId(intentProvider)
            binding.textIntentProvider.text = intentModelId
        }
    }

    private fun loadEmotionSettings() {
        val config = secureStorage.getEmotionModelConfig()
        if (config != null) {
            emotionProvider = config.provider
            emotionBaseUrl = config.baseUrl
            emotionModelId = config.modelId
            binding.textEmotionProvider.text = "${config.modelId} @ ${config.provider}"
        } else {
            emotionProvider = "openai"
            emotionBaseUrl = getDefaultBaseUrl(emotionProvider)
            emotionModelId = getDefaultModelId(emotionProvider)
            binding.textEmotionProvider.text = emotionModelId
        }
    }

    private fun loadItinerarySettings() {
        val config = secureStorage.getItineraryModelConfig()
        if (config != null) {
            itineraryProvider = config.provider
            itineraryBaseUrl = config.baseUrl
            itineraryModelId = config.modelId
            binding.textItineraryProvider.text = "${config.modelId} @ ${config.provider}"
        } else {
            itineraryProvider = "doubao"
            itineraryBaseUrl = "https://ark.cn-beijing.volces.com/api/v3"
            itineraryModelId = getDefaultModelId(itineraryProvider)
            binding.textItineraryProvider.text = "使用全局设置"
        }
    }

    private fun loadImageGenerationSettings() {
        val config = secureStorage.getImageGenModelConfig()
        if (config != null) {
            imageGenProvider = config.provider
            imageGenBaseUrl = config.baseUrl
            imageGenModelId = config.modelId
            binding.textImageGenProvider.text = "${config.modelId} @ ${config.provider}"
        } else {
            imageGenProvider = "doubao"
            imageGenBaseUrl = "https://ark.cn-beijing.volces.com/api/v3"
            imageGenModelId = "doubao-seedream-4-5-251128"
            binding.textImageGenProvider.text = imageGenModelId
        }
    }

    private fun showIntentModelConfigDialog() {
        val existingApiKey = secureStorage.getModelApiKey(intentProvider)
            ?: secureStorage.getApiKey()

        ModernDialogHelper.showModelConfigDialog(
            context = activity,
            title = "意图识别模型配置",
            baseUrl = intentBaseUrl,
            modelId = intentModelId,
            apiKey = existingApiKey ?: ""
        ) { newBaseUrl, newModelId, newApiKey ->
            secureStorage.storeIntentModelConfig(intentProvider, newApiKey, newBaseUrl, newModelId)

            intentBaseUrl = newBaseUrl
            intentModelId = newModelId

            binding.textIntentProvider.text = "$newModelId @ $intentProvider"
            showToast("意图识别模型配置已保存")
        }
    }

    private fun showEmotionModelConfigDialog() {
        val existingApiKey = secureStorage.getModelApiKey(emotionProvider)
            ?: secureStorage.getApiKey()

        ModernDialogHelper.showModelConfigDialog(
            context = activity,
            title = "情感识别模型配置",
            baseUrl = emotionBaseUrl,
            modelId = emotionModelId,
            apiKey = existingApiKey ?: ""
        ) { newBaseUrl, newModelId, newApiKey ->
            secureStorage.storeEmotionModelConfig(emotionProvider, newApiKey, newBaseUrl, newModelId)

            emotionBaseUrl = newBaseUrl
            emotionModelId = newModelId

            binding.textEmotionProvider.text = "$newModelId @ $emotionProvider"
            showToast("情感识别模型配置已保存")
        }
    }

    private fun showItineraryModelConfigDialog() {
        val existingApiKey = secureStorage.getModelApiKey(itineraryProvider)
            ?: secureStorage.getApiKey()

        ModernDialogHelper.showModelConfigDialog(
            context = activity,
            title = "行程解析模型配置",
            baseUrl = itineraryBaseUrl,
            modelId = itineraryModelId,
            apiKey = existingApiKey ?: ""
        ) { newBaseUrl, newModelId, newApiKey ->
            secureStorage.storeItineraryModelConfig(itineraryProvider, newApiKey, newBaseUrl, newModelId)

            itineraryBaseUrl = newBaseUrl
            itineraryModelId = newModelId

            binding.textItineraryProvider.text = "$newModelId @ $itineraryProvider"
            showToast("行程解析模型配置已保存")
        }
    }

    private fun getProviderDisplayName(provider: String): String {
        return LLMProviderFactory.supportedProviders()
            .find { it.id == provider }?.name ?: provider
    }

    private fun getDefaultBaseUrl(provider: String): String {
        return when (provider) {
            "openai" -> com.example.chat.core.role.ModelConfig.Companion.Defaults.OPENAI_BASE_URL
            "doubao" -> com.example.chat.core.role.ModelConfig.Companion.Defaults.DOUBAO_BASE_URL
            "qwen" -> com.example.chat.core.role.ModelConfig.Companion.Defaults.QWEN_BASE_URL
            "deepseek" -> com.example.chat.core.role.ModelConfig.Companion.Defaults.DEEPSEEK_BASE_URL
            "anthropic" -> com.example.chat.core.role.ModelConfig.Companion.Defaults.ANTHROPIC_BASE_URL
            "local" -> com.example.chat.core.role.ModelConfig.Companion.Defaults.LOCAL_BASE_URL
            else -> com.example.chat.core.role.ModelConfig.Companion.Defaults.OPENAI_BASE_URL
        }
    }

    private fun getDefaultModelId(provider: String): String {
        return when (provider) {
            "openai" -> com.example.chat.core.role.ModelConfig.Companion.Defaults.OPENAI_DEFAULT_MODEL
            "doubao" -> com.example.chat.core.role.ModelConfig.Companion.Defaults.DOUBAO_DEFAULT_MODEL
            "qwen" -> com.example.chat.core.role.ModelConfig.Companion.Defaults.QWEN_DEFAULT_MODEL
            "deepseek" -> com.example.chat.core.role.ModelConfig.Companion.Defaults.DEEPSEEK_DEFAULT_MODEL
            "anthropic" -> com.example.chat.core.role.ModelConfig.Companion.Defaults.ANTHROPIC_DEFAULT_MODEL
            "local" -> com.example.chat.core.role.ModelConfig.Companion.Defaults.LOCAL_DEFAULT_MODEL
            else -> com.example.chat.core.role.ModelConfig.Companion.Defaults.OPENAI_DEFAULT_MODEL
        }
    }

    private fun showToast(message: String) {
        android.widget.Toast.makeText(activity, message, android.widget.Toast.LENGTH_SHORT).show()
    }
}
