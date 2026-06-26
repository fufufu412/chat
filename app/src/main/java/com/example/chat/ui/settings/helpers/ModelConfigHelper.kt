package com.example.chat.ui.settings.helpers

import android.annotation.SuppressLint
import androidx.appcompat.app.AppCompatActivity
import com.example.chat.databinding.ActivitySettingsBinding
import com.example.chat.infra.llm.LLMProviderFactory
import com.example.chat.infra.llm.ProviderInfo
import com.example.chat.infra.storage.PreferencesStorage
import com.example.chat.infra.storage.SecureStorage
import com.example.chat.ui.components.ModernDialogHelper
import com.example.chat.ui.common.ToastTop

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

    // 视觉模型配置
    private var visionProvider: String = "qwen"
    private var visionBaseUrl: String = ""
    private var visionModelId: String = ""

    /**
     * 加载所有模型配置设置
     */
    fun loadSettings() {
        loadMainModelSettings()
        loadEmotionSettings()
        loadItinerarySettings()
        loadImageGenerationSettings()
        loadVisionSettings()
    }

    /**
     * 显示提供商选择弹窗
     */
    @SuppressLint("SetTextI18n")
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
    @SuppressLint("SetTextI18n")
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
     * 显示图片生成策略选择弹窗（豆包 / OpenAI 兼容）
     * 选择后再进入模型配置弹窗
     */
    fun showImageGenConfigDialog() {
        val imageGenProviders = listOf(
            ProviderInfo(
                id = "doubao",
                name = "豆包 (SeedDream)",
                models = "doubao-seedream-4-5-251128",
                defaultBaseUrl = "https://ark.cn-beijing.volces.com/api/v3"
            ),
            ProviderInfo(
                id = "openai",
                name = "OpenAI 兼容",
                models = "dall-e-3 / gpt-image-1",
                defaultBaseUrl = "https://api.openai.com/v1"
            )
        )

        ModernDialogHelper.showProviderDialog(
            context = activity,
            title = "选择图片生成策略",
            providers = imageGenProviders
        ) { selected ->
            imageGenProvider = selected.id
            // 优先使用已保存的配置
            val savedConfig = secureStorage.getImageGenModelConfig()
            if (savedConfig != null && savedConfig.provider == selected.id) {
                imageGenBaseUrl = savedConfig.baseUrl
                imageGenModelId = savedConfig.modelId
            } else {
                imageGenBaseUrl = selected.defaultBaseUrl
                imageGenModelId = selected.models
            }
            showImageGenModelConfigDialog(selected)
        }
    }

    /**
     * 显示图片生成模型参数配置弹窗
     */
    @SuppressLint("SetTextI18n")
    private fun showImageGenModelConfigDialog(provider: ProviderInfo) {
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

            binding.textImageGenProvider.text = "$newModelId @ ${provider.name}"
            showToast("图片生成模型配置已保存")
        }
    }

    /**
     * 显示视觉模型配置弹窗
     */
    fun showVisionLLMConfigDialog() {
        val providers = LLMProviderFactory.supportedProviders()

        ModernDialogHelper.showProviderDialog(
            context = activity,
            title = "选择视觉模型提供商",
            providers = providers
        ) { selected ->
            visionProvider = selected.id
            val savedConfig = secureStorage.getVisionModelConfig()
            if (savedConfig != null && savedConfig.provider == selected.id) {
                visionBaseUrl = savedConfig.baseUrl
                visionModelId = savedConfig.modelId
            } else {
                visionBaseUrl = selected.defaultBaseUrl
                visionModelId = getDefaultModelId(selected.id)
            }

            showVisionModelConfigDialog()
        }
    }

    // ==================== 私有方法 ====================

    @SuppressLint("SetTextI18n")
    private fun loadMainModelSettings() {
        currentProvider = preferencesStorage.currentProvider
        currentBaseUrl = preferencesStorage.currentBaseUrl ?: getDefaultBaseUrl(currentProvider)
        currentModelId = preferencesStorage.currentModelId ?: getDefaultModelId(currentProvider)

        binding.textCurrentModel.text = "$currentModelId @ ${getProviderDisplayName(currentProvider)}"
    }

    @SuppressLint("SetTextI18n")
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

    @SuppressLint("SetTextI18n")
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

    @SuppressLint("SetTextI18n")
    private fun loadVisionSettings() {
        val config = secureStorage.getVisionModelConfig()
        if (config != null) {
            visionProvider = config.provider
            visionBaseUrl = config.baseUrl
            visionModelId = config.modelId
            binding.textVisionProvider.text = "${config.modelId} @ ${config.provider}"
        } else {
            visionProvider = "qwen"
            visionBaseUrl = getDefaultBaseUrl(visionProvider)
            visionModelId = getDefaultModelId(visionProvider)
            binding.textVisionProvider.text = "未配置"
        }
    }

    @SuppressLint("SetTextI18n")
    private fun loadImageGenerationSettings() {
        val config = secureStorage.getImageGenModelConfig()
        if (config != null) {
            imageGenProvider = config.provider
            imageGenBaseUrl = config.baseUrl
            imageGenModelId = config.modelId
            val providerName = when (config.provider) {
                "doubao", "volcano", "ark" -> "豆包"
                "openai" -> "OpenAI兼容"
                else -> config.provider
            }
            binding.textImageGenProvider.text = "${config.modelId} @ $providerName"
        } else {
            imageGenProvider = "doubao"
            imageGenBaseUrl = "https://ark.cn-beijing.volces.com/api/v3"
            imageGenModelId = "doubao-seedream-4-5-251128"
            binding.textImageGenProvider.text = "$imageGenModelId @ 豆包"
        }
    }

    @SuppressLint("SetTextI18n")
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

    @SuppressLint("SetTextI18n")
    private fun showVisionModelConfigDialog() {
        val existingApiKey = secureStorage.getModelApiKey(visionProvider)
            ?: secureStorage.getApiKey()

        ModernDialogHelper.showModelConfigDialog(
            context = activity,
            title = "视觉模型配置",
            baseUrl = visionBaseUrl,
            modelId = visionModelId,
            apiKey = existingApiKey ?: ""
        ) { newBaseUrl, newModelId, newApiKey ->
            secureStorage.storeVisionModelConfig(visionProvider, newApiKey, newBaseUrl, newModelId)

            visionBaseUrl = newBaseUrl
            visionModelId = newModelId

            binding.textVisionProvider.text = "$newModelId @ $visionProvider"
            showToast("视觉模型配置已保存")
        }
    }

    @SuppressLint("SetTextI18n")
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
        ToastTop.show(activity.findViewById(android.R.id.content), message)
    }
}
