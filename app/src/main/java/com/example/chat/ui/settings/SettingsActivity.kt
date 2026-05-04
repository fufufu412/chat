package com.example.chat.ui.settings

import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.view.MenuItem
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.RequiresApi
import androidx.appcompat.app.AppCompatActivity
import coil.load
import coil.transform.CircleCropTransformation
import com.example.chat.R
import com.example.chat.databinding.ActivitySettingsBinding
import com.example.chat.infra.llm.LLMProviderFactory
import com.example.chat.infra.storage.ChatDatabase
import com.example.chat.infra.storage.MessageDao
import com.example.chat.infra.storage.PreferencesStorage
import com.example.chat.infra.storage.SecureStorage
import com.example.chat.infra.storage.SessionDao
import com.example.chat.infra.storage.SessionEntity
import com.example.chat.core.role.RoleManager
import com.example.chat.ui.mcp.MCPManagerActivity
import com.example.chat.ui.speaker.SpeakerRegistrationActivity
import com.example.chat.ui.wakeword.WakeWordFloatingManager
import androidx.lifecycle.lifecycleScope
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import java.io.File
import java.io.FileOutputStream
import javax.inject.Inject

@AndroidEntryPoint
class SettingsActivity : AppCompatActivity() {

    private lateinit var binding: ActivitySettingsBinding

    @Inject
    lateinit var preferencesStorage: PreferencesStorage

    @Inject
    lateinit var secureStorage: SecureStorage

    @Inject
    lateinit var chatDatabase: ChatDatabase

    @Inject
    lateinit var messageDao: MessageDao

    @Inject
    lateinit var sessionDao: SessionDao

    @Inject
    lateinit var roleManager: RoleManager

    @Inject
    lateinit var wakeWordFloatingManager: WakeWordFloatingManager

    private var currentProvider: String = "openai"
    private var currentBaseUrl: String = ""
    private var currentModelId: String = ""

    private var intentProvider: String = "openai"
    private var intentBaseUrl: String = ""
    private var intentModelId: String = ""

    private var emotionProvider: String = "openai"
    private var emotionBaseUrl: String = ""
    private var emotionModelId: String = ""

    private var itineraryProvider: String = "doubao"
    private var itineraryBaseUrl: String = ""
    private var itineraryModelId: String = ""

    private var imageGenProvider: String = "doubao"
    private var imageGenBaseUrl: String = ""
    private var imageGenModelId: String = ""

    // Image picker for avatar
    private val avatarPickerLauncher = registerForActivityResult(
        ActivityResultContracts.GetContent()
    ) { uri: Uri? ->
        uri?.let { handleAvatarSelected(it) }
    }

    @RequiresApi(Build.VERSION_CODES.R)
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivitySettingsBinding.inflate(layoutInflater)
        setContentView(binding.root)

        setupToolbar()
        loadSettings()
        setupListeners()
    }

    private fun handleAvatarSelected(uri: Uri) {
        try {
            // Copy the image to app's internal storage
            val inputStream = contentResolver.openInputStream(uri)
            val avatarFile = File(filesDir, "user_avatar.jpg")
            FileOutputStream(avatarFile).use { outputStream ->
                inputStream?.copyTo(outputStream)
            }
            inputStream?.close()

            // Save the path to preferences
            preferencesStorage.userAvatarPath = avatarFile.absolutePath

            // Update the ImageView
            binding.imageUserAvatar.load(avatarFile) {
                crossfade(true)
                transformations(CircleCropTransformation())
            }
        } catch (e: Exception) {
            e.printStackTrace()
        }
    }

    private fun setupToolbar() {
        setSupportActionBar(binding.toolbar)
        supportActionBar?.apply {
            setDisplayHomeAsUpEnabled(true)
            setDisplayShowHomeEnabled(true)
            title = "设置"
        }
    }

    private fun loadSettings() {
        binding.apply {
            // Load provider settings
            currentProvider = preferencesStorage.currentProvider
            currentBaseUrl = preferencesStorage.currentBaseUrl ?: getDefaultBaseUrl(currentProvider)
            currentModelId = preferencesStorage.currentModelId ?: getDefaultModelId(currentProvider)

            // Display provider info
            textCurrentModel.text = "$currentModelId @ ${getProviderDisplayName(currentProvider)}"

            // Update params summary
            updateParamsSummary()

            // Intent Recognition Settings
            switchIntentLLM.isChecked = preferencesStorage.intentRecognitionEnabled
            loadIntentRecognitionSettings()

            // Emotion Recognition Settings
            switchEmotionLLM.isChecked = preferencesStorage.emotionRecognitionEnabled
            loadEmotionSettings()

            // Itinerary Parsing Settings
            loadItinerarySettings()

            // Auto Send Emoji Settings
            switchAutoSendEmoji.isChecked = preferencesStorage.autoSendEmojiEnabled

            // Knowledge Graph Settings
            switchKnowledgeGraph.isChecked = preferencesStorage.knowledgeGraphEnabled

            // Device Control Settings
            switchDeviceControl.isChecked = preferencesStorage.deviceControlEnabled

            // Image Generation Settings
            loadImageGenerationSettings()

            // Doubao Voice Settings
            loadDoubaoSettings()

            // Wake Word Settings
            loadWakeWordSettings()

            // Realtime Voice Settings
            loadRealtimeVoiceSettings()

            // Memory API URL Settings
            loadMemoryApiUrlSettings()

            // User Avatar
            loadUserAvatar()
        }
    }

    private fun updateParamsSummary() {
        val temp = preferencesStorage.temperature
        val maxTokens = preferencesStorage.maxTokens
        val stream = if (preferencesStorage.streamEnabled) "开" else "关"
        binding.textParamsSummary.text = "温度 ${String.format("%.1f", temp)} / Token $maxTokens / 流式$stream"
    }

    private fun loadUserAvatar() {
        val avatarPath = preferencesStorage.userAvatarPath
        if (avatarPath != null) {
            val avatarFile = File(avatarPath)
            if (avatarFile.exists()) {
                binding.imageUserAvatar.load(avatarFile) {
                    crossfade(true)
                    transformations(CircleCropTransformation())
                }
            }
        }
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

    private fun loadMemoryApiUrlSettings() {
        val memoryApiUrl = preferencesStorage.memoryApiBaseUrl
        if (!memoryApiUrl.isNullOrBlank()) {
            binding.textMemoryApiUrlStatus.text = memoryApiUrl
            binding.textMemoryApiUrlStatus.setTextColor(getColor(R.color.accent))
        } else {
            binding.textMemoryApiUrlStatus.text = "未配置"
            binding.textMemoryApiUrlStatus.setTextColor(getColor(R.color.text_secondary))
        }
    }

    private fun loadWakeWordSettings() {
        val enabled = secureStorage.wakeWordEnabled
        binding.switchWakeWord.isChecked = enabled
        updateWakeWordStatus(enabled)

        // Check if wake words are configured
        val configs = secureStorage.getWakeWordConfigs()
        if (configs.isEmpty()) {
            binding.textWakeWordStatus.text = "未配置唤醒词"
        }
    }

    private fun updateWakeWordStatus(enabled: Boolean) {
        binding.textWakeWordStatus.text = if (enabled) "已开启" else "关闭"
        binding.textWakeWordStatus.setTextColor(
            if (enabled) getColor(R.color.accent) else getColor(R.color.text_secondary)
        )
    }

    private fun loadRealtimeVoiceSettings() {
        val config = secureStorage.getRealtimeVoiceConfig()
        if (config != null) {
            binding.textRealtimeVoiceStatus.text = "已配置"
            binding.textRealtimeVoiceStatus.setTextColor(getColor(R.color.accent))
        } else {
            binding.textRealtimeVoiceStatus.text = "未配置"
            binding.textRealtimeVoiceStatus.setTextColor(getColor(R.color.text_secondary))
        }
    }

    private fun setupListeners() {
        binding.apply {
            // Load max recursions display
            updateMaxRecursionsDisplay()

            // Model params configuration
            btnConfigParams.setOnClickListener {
                showModelParamsDialog()
            }

            // Provider selection
            btnSelectProvider.setOnClickListener {
                showProviderSelectionDialog()
            }

            // Intent LLM toggle
            switchIntentLLM.setOnCheckedChangeListener { _, isChecked ->
                preferencesStorage.intentRecognitionEnabled = isChecked
            }

            // Emotion LLM toggle
            switchEmotionLLM.setOnCheckedChangeListener { _, isChecked ->
                preferencesStorage.emotionRecognitionEnabled = isChecked
            }

            // Auto Send Emoji toggle
            switchAutoSendEmoji.setOnCheckedChangeListener { _, isChecked ->
                preferencesStorage.autoSendEmojiEnabled = isChecked
            }

            // Knowledge Graph toggle
            switchKnowledgeGraph.setOnCheckedChangeListener { _, isChecked ->
                preferencesStorage.knowledgeGraphEnabled = isChecked
            }

            // Device Control toggle
            switchDeviceControl.setOnCheckedChangeListener { _, isChecked ->
                preferencesStorage.deviceControlEnabled = isChecked
            }

            // Intent LLM configuration
            btnConfigIntentLLM.setOnClickListener {
                showIntentLLMConfigDialog()
            }

            // Emotion LLM configuration
            btnConfigEmotionLLM.setOnClickListener {
                showEmotionLLMConfigDialog()
            }

            // Itinerary LLM configuration
            btnConfigItineraryLLM.setOnClickListener {
                showItineraryLLMConfigDialog()
            }

            // Image Generation configuration
            btnConfigImageGen.setOnClickListener {
                showImageGenConfigDialog()
            }

            // MCP Manager
            btnOpenMCPManager.setOnClickListener {
                startActivity(Intent(this@SettingsActivity, MCPManagerActivity::class.java))
            }

            // Doubao Voice Config
            btnConfigDoubao.setOnClickListener {
                showDoubaoConfigDialog()
            }

            // TTS Voice selection
            btnSelectTTSVoice.setOnClickListener {
                showDoubaoTTSConfigDialog()
            }

            // Realtime Voice Config
            btnConfigRealtimeVoice.setOnClickListener {
                showRealtimeVoiceConfigDialog()
            }

            // Speaker Registration
            btnSpeakerRegistration.setOnClickListener {
                startActivity(Intent(this@SettingsActivity, SpeakerRegistrationActivity::class.java))
            }

            // Wake Word toggle
            switchWakeWord.setOnCheckedChangeListener { _, isChecked ->
                secureStorage.wakeWordEnabled = isChecked
                updateWakeWordStatus(isChecked)

                if (isChecked) {
                    // Check overlay permission
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M && !android.provider.Settings.canDrawOverlays(this@SettingsActivity)) {
                        showToast("请授予悬浮窗权限")
                        val intent = Intent(
                            android.provider.Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                            android.net.Uri.parse("package:$packageName")
                        )
                        startActivity(intent)
                    } else {
                        // Start voice assistant service
                        com.example.chat.infra.service.VoiceAssistantService.start(this@SettingsActivity)
                    }
                } else {
                    com.example.chat.infra.service.VoiceAssistantService.stop(this@SettingsActivity)
                }
            }

            // Manage Wake Words - 使用悬浮窗
            btnManageWakeWords.setOnClickListener {
                wakeWordFloatingManager.show(this@SettingsActivity)
            }

            // Max Recursions selection
            btnSelectMaxRecursions.setOnClickListener {
                showMaxRecursionsDialog()
            }

            // Open Device Info
            btnOpenDeviceInfo.setOnClickListener {
                startActivity(Intent(this@SettingsActivity, DeviceInfoActivity::class.java))
            }

            // Clear Chat
            btnClearChat.setOnClickListener {
                showClearChatDialog()
            }

            // Clear Logs
            btnClearLogs.setOnClickListener {
                showClearLogsDialog()
            }

            // Configure ARK API Key
            btnConfigArkApiKey.setOnClickListener {
                showArkApiKeyConfigDialog()
            }

            // Configure Memory API URL
            btnConfigMemoryApiUrl.setOnClickListener {
                showMemoryApiUrlDialog()
            }
        }
    }

    private fun showClearChatDialog() {
        lifecycleScope.launch {
            val sessions = sessionDao.getAllSessions()
            sessions.collect { sessionList ->
                if (sessionList.isEmpty()) {
                    runOnUiThread {
                        if (!isFinishing && !isDestroyed) {
                            showToast("没有聊天记录可清除")
                        }
                    }
                } else {
                    // Group sessions by role and get role names
                    val sessionItems = sessionList.mapNotNull { session ->
                        val role = roleManager.getRole(session.roleId ?: "default")
                        SessionItem(
                            session = session,
                            roleName = role?.name ?: "未知角色"
                        )
                    }

                    runOnUiThread {
                        if (!isFinishing && !isDestroyed) {
                            showClearChatSelectionDialog(sessionItems)
                        }
                    }
                }
            }
        }
    }

    private fun showClearChatSelectionDialog(sessionItems: List<SessionItem>) {
        if (isFinishing || isDestroyed) return

        if (sessionItems.isEmpty()) {
            showToast("没有聊天记录可清除")
            return
        }

        val items = sessionItems.map { "${it.roleName} (${it.session.title ?: "默认会话"})" }.toTypedArray()

        ModernDialogHelper.showListDialog(
            context = this,
            title = "选择要清除的聊天",
            items = items
        ) { which ->
            val selected = sessionItems[which]
            showConfirmClearChat(selected)
        }
    }

    private fun showConfirmClearChat(item: SessionItem) {
        if (isFinishing || isDestroyed) return

        ModernDialogHelper.showConfirmDialog(
            context = this,
            title = "确认清除",
            message = "确定要清除与「${item.roleName}」的聊天记录吗？此操作不可撤销。",
            confirmText = "清除"
        ) {
            lifecycleScope.launch(Dispatchers.Main) {
                messageDao.deleteMessagesBySession(item.session.id)
                showToast("已清除与「${item.roleName}」的聊天记录")
            }
        }
    }

    private fun showClearLogsDialog() {
        ModernDialogHelper.showConfirmDialog(
            context = this,
            title = "清除日志",
            message = "确定要清除所有 HTTP 请求日志吗？此操作不可撤销。",
            confirmText = "清除"
        ) {
            lifecycleScope.launch(Dispatchers.Main) {
                chatDatabase.messageLogDao().deleteAllLogs()
                showToast("已清除所有日志")
            }
        }
    }

    private data class SessionItem(
        val session: SessionEntity,
        val roleName: String
    )

    private fun showDoubaoTTSConfigDialog() {
        val currentConfig = secureStorage.getDoubaoTTSConfig()
        val voices = arrayOf(
            com.example.chat.infra.storage.SecureStorage.TTS_VOICE_LINJIANNVHAI to "邻家女孩 (通用场景)",
            com.example.chat.infra.storage.SecureStorage.TTS_VOICE_GAOLENGYUJIE to "高冷御姐 (角色扮演)",
            com.example.chat.infra.storage.SecureStorage.TTS_VOICE_MEILINYYOU to "魅力女友 (角色扮演)"
        )

        ModernDialogHelper.showTtsConfigDialog(
            context = this,
            appId = currentConfig?.appId ?: "",
            token = currentConfig?.token ?: "",
            selectedVoice = currentConfig?.voice ?: com.example.chat.infra.storage.SecureStorage.TTS_VOICE_LINJIANNVHAI,
            voices = voices
        ) { appId, token, voice ->
            if (appId.isNotBlank() && token.isNotBlank()) {
                secureStorage.storeDoubaoTTSConfig(appId, token, voice)
                preferencesStorage.ttsVoiceName = voice
                val voiceDisplayName = voices.find { it.first == voice }?.second ?: "邻家女孩 (通用场景)"
                binding.textCurrentTTSVoice.text = voiceDisplayName
                showToast("豆包语音合成配置已保存")
            } else {
                showToast("请填写完整信息")
            }
        }
    }

    private fun showMaxRecursionsDialog() {
        val options = arrayOf("干简单活（2次）", "有点难的东东（5次）", "世纪难题（10次）")
        val currentLevel = preferencesStorage.maxRecursionsLevel

        ModernDialogHelper.showListDialog(
            context = this,
            title = "选择工具递归级别",
            items = options
        ) { which ->
            preferencesStorage.maxRecursionsLevel = which
            updateMaxRecursionsDisplay()
            showToast("工具递归级别已保存")
        }
    }

    private fun showModelParamsDialog() {
        if (isFinishing || isDestroyed) return

        val dialog = android.app.Dialog(this, R.style.ThemeOverlay_Chat_BottomSheet).apply {
            val view = layoutInflater.inflate(R.layout.dialog_model_params, null)
            setContentView(view)

            window?.setLayout(
                android.view.ViewGroup.LayoutParams.MATCH_PARENT,
                android.view.ViewGroup.LayoutParams.WRAP_CONTENT
            )
            window?.setGravity(android.view.Gravity.BOTTOM)
            window?.setWindowAnimations(R.style.DialogSlideAnimation)

            // 初始化控件
            val textTemperatureValue = view.findViewById<android.widget.TextView>(R.id.textTemperatureValue)
            val sliderTemperature = view.findViewById<com.google.android.material.slider.Slider>(R.id.sliderTemperature)
            val editMaxTokens = view.findViewById<com.google.android.material.textfield.TextInputEditText>(R.id.editMaxTokens)
            val switchStream = view.findViewById<com.google.android.material.switchmaterial.SwitchMaterial>(R.id.switchStream)
            val btnClose = view.findViewById<android.widget.ImageView>(R.id.btnClose)
            val btnSave = view.findViewById<android.widget.TextView>(R.id.btnSave)

            // 加载当前值
            sliderTemperature.value = preferencesStorage.temperature
            textTemperatureValue.text = String.format("%.1f", preferencesStorage.temperature)
            editMaxTokens.setText(preferencesStorage.maxTokens.toString())
            switchStream.isChecked = preferencesStorage.streamEnabled

            // 温度滑块监听
            sliderTemperature.addOnChangeListener { _, value, _ ->
                textTemperatureValue.text = String.format("%.1f", value)
            }

            // 关闭按钮
            btnClose.setOnClickListener { dismiss() }

            // 保存按钮
            btnSave.setOnClickListener {
                // 保存温度
                preferencesStorage.temperature = sliderTemperature.value

                // 保存最大Token
                val maxTokens = editMaxTokens.text.toString().toIntOrNull() ?: 1000
                preferencesStorage.maxTokens = maxTokens.coerceIn(100, 8000)

                // 保存流式输出
                preferencesStorage.streamEnabled = switchStream.isChecked

                // 更新摘要显示
                updateParamsSummary()

                android.widget.Toast.makeText(this@SettingsActivity, "参数配置已保存", android.widget.Toast.LENGTH_SHORT).show()
                dismiss()
            }

            setCanceledOnTouchOutside(true)
        }
        dialog.show()
    }

    private fun updateMaxRecursionsDisplay() {
        val level = preferencesStorage.maxRecursionsLevel
        val displayText = when (level) {
            0 -> "干简单活（2次）"
            1 -> "有点难的东东（5次）"
            2 -> "世纪难题（10次）"
            else -> "有点难的东东（5次）"
        }
        binding.textCurrentMaxRecursions.text = displayText
    }

    private fun showProviderSelectionDialog() {
        val providers = LLMProviderFactory.supportedProviders()

        ModernDialogHelper.showProviderDialog(
            context = this,
            title = "选择 AI 提供商",
            providers = providers
        ) { selected ->
            currentProvider = selected.id
            currentBaseUrl = selected.defaultBaseUrl
            currentModelId = getDefaultModelId(selected.id)

            preferencesStorage.currentProvider = selected.id
            preferencesStorage.currentBaseUrl = selected.defaultBaseUrl
            preferencesStorage.currentModelId = currentModelId

            binding.textCurrentModel.text = "$currentModelId @ ${selected.name}"

            // 跳转到模型配置弹窗
            showModelConfigDialog()
        }
    }

    private fun showModelConfigDialog() {
        val existingApiKey = secureStorage.getModelApiKey(currentProvider)
            ?: secureStorage.getApiKey()

        ModernDialogHelper.showModelConfigDialog(
            context = this,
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

    private fun showIntentLLMConfigDialog() {
        val providers = LLMProviderFactory.supportedProviders()

        ModernDialogHelper.showProviderDialog(
            context = this,
            title = "选择意图识别提供商",
            providers = providers
        ) { selected ->
            intentProvider = selected.id
            intentBaseUrl = selected.defaultBaseUrl
            intentModelId = getDefaultModelId(selected.id)

            showIntentModelConfigDialog()
        }
    }

    private fun showIntentModelConfigDialog() {
        val existingApiKey = secureStorage.getModelApiKey(intentProvider)
            ?: secureStorage.getApiKey()

        ModernDialogHelper.showModelConfigDialog(
            context = this,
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

    private fun showEmotionLLMConfigDialog() {
        val providers = LLMProviderFactory.supportedProviders()

        ModernDialogHelper.showProviderDialog(
            context = this,
            title = "选择情感识别提供商",
            providers = providers
        ) { selected ->
            emotionProvider = selected.id
            emotionBaseUrl = selected.defaultBaseUrl
            emotionModelId = getDefaultModelId(selected.id)

            showEmotionModelConfigDialog()
        }
    }

    private fun showEmotionModelConfigDialog() {
        val existingApiKey = secureStorage.getModelApiKey(emotionProvider)
            ?: secureStorage.getApiKey()

        ModernDialogHelper.showModelConfigDialog(
            context = this,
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

    private fun showItineraryLLMConfigDialog() {
        val providers = LLMProviderFactory.supportedProviders()

        ModernDialogHelper.showProviderDialog(
            context = this,
            title = "选择行程解析提供商",
            providers = providers
        ) { selected ->
            itineraryProvider = selected.id
            itineraryBaseUrl = selected.defaultBaseUrl
            itineraryModelId = getDefaultModelId(selected.id)

            showItineraryModelConfigDialog()
        }
    }

    private fun showItineraryModelConfigDialog() {
        val existingApiKey = secureStorage.getModelApiKey(itineraryProvider)
            ?: secureStorage.getApiKey()

        ModernDialogHelper.showModelConfigDialog(
            context = this,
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

    private fun showImageGenConfigDialog() {
        val existingApiKey = secureStorage.getModelApiKey(imageGenProvider)
            ?: secureStorage.getApiKey()

        ModernDialogHelper.showModelConfigDialog(
            context = this,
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
        android.widget.Toast.makeText(this, message, android.widget.Toast.LENGTH_SHORT).show()
    }

    private fun loadDoubaoSettings() {
        val config = secureStorage.getDoubaoConfig()
        if (config != null) {
            binding.textDoubaoStatus.text = "已配置"
            binding.textDoubaoStatus.setTextColor(getColor(R.color.accent))
        } else {
            binding.textDoubaoStatus.text = "未配置"
            binding.textDoubaoStatus.setTextColor(getColor(R.color.text_secondary))
        }

        // Load TTS voice display name
        val ttsConfig = secureStorage.getDoubaoTTSConfig()
        if (ttsConfig != null) {
            binding.textCurrentTTSVoice.text = when (ttsConfig.voice) {
                SecureStorage.TTS_VOICE_LINJIANNVHAI -> "邻家女孩 (通用场景)"
                SecureStorage.TTS_VOICE_GAOLENGYUJIE -> "高冷御姐 (角色扮演)"
                SecureStorage.TTS_VOICE_MEILINYYOU -> "魅力女友 (角色扮演)"
                else -> "邻家女孩 (通用场景)"
            }
        } else {
            binding.textCurrentTTSVoice.text = "邻家女孩 (通用场景，默认)"
        }

        // Load ARK API Key status
        val arkApiKey = secureStorage.arkApiKey
        if (!arkApiKey.isNullOrBlank()) {
            binding.textArkApiKeyStatus.text = "已配置"
            binding.textArkApiKeyStatus.setTextColor(getColor(R.color.accent))
        } else {
            binding.textArkApiKeyStatus.text = "未配置"
            binding.textArkApiKeyStatus.setTextColor(getColor(R.color.text_secondary))
        }
    }

    private fun showDoubaoConfigDialog() {
        val currentConfig = secureStorage.getDoubaoConfig()

        ModernDialogHelper.showDualInputDialog(
            context = this,
            title = "豆包语音识别配置",
            hint1 = "APP ID",
            hint2 = "Token",
            value1 = currentConfig?.appId ?: "",
            value2 = currentConfig?.token ?: "",
            showHint = true,
            hintText = "请在火山引擎控制台获取凭证：\nhttps://console.volcengine.com/"
        ) { appId, token ->
            if (appId.isNotBlank() && token.isNotBlank()) {
                secureStorage.storeDoubaoConfig(appId, token)
                binding.textDoubaoStatus.text = "已配置"
                binding.textDoubaoStatus.setTextColor(getColor(R.color.accent))
                showToast("豆包语音配置已保存")
            } else {
                showToast("请填写完整信息")
            }
        }
    }

    private fun showArkApiKeyConfigDialog() {
        val currentKey = secureStorage.arkApiKey

        ModernDialogHelper.showSingleInputDialog(
            context = this,
            title = "ARK API Key 配置",
            hint = "ARK API Key",
            value = currentKey ?: "",
            showHint = true,
            hintText = "用于知识图谱向量语义检索。请输入火山引擎 ARK API Key。"
        ) { apiKey ->
            if (apiKey.isNotBlank()) {
                secureStorage.arkApiKey = apiKey
                binding.textArkApiKeyStatus.text = "已配置"
                binding.textArkApiKeyStatus.setTextColor(getColor(R.color.accent))
                showToast("ARK API Key 已保存")
            } else {
                showToast("请输入 API Key")
            }
        }
    }

    private fun showMemoryApiUrlDialog() {
        val currentUrl = preferencesStorage.memoryApiBaseUrl ?: ""

        ModernDialogHelper.showSingleInputDialog(
            context = this,
            title = "Memory API URL 配置",
            hint = "http://localhost:8080",
            value = currentUrl,
            showHint = true,
            hintText = "输入记忆服务的 API 地址。留空则使用默认地址。"
        ) { url ->
            if (url.isNotBlank()) {
                val normalizedUrl = if (url.endsWith("/")) url else "$url/"
                preferencesStorage.memoryApiBaseUrl = normalizedUrl
                binding.textMemoryApiUrlStatus.text = normalizedUrl
                binding.textMemoryApiUrlStatus.setTextColor(getColor(R.color.accent))
                showToast("Memory API URL 已保存")
            } else {
                preferencesStorage.memoryApiBaseUrl = null
                binding.textMemoryApiUrlStatus.text = "未配置"
                binding.textMemoryApiUrlStatus.setTextColor(getColor(R.color.text_secondary))
                showToast("Memory API URL 已清除")
            }
        }
    }

    private fun showRealtimeVoiceConfigDialog() {
        val currentConfig = secureStorage.getRealtimeVoiceConfig()

        ModernDialogHelper.showDualInputDialog(
            context = this,
            title = "实时语音大模型配置",
            hint1 = "App ID",
            hint2 = "Token",
            value1 = currentConfig?.appId ?: "",
            value2 = currentConfig?.token ?: "",
            showHint = true,
            hintText = "配置豆包实时语音大模型，用于悬浮窗语音对话。"
        ) { appId, token ->
            if (appId.isNotBlank() && token.isNotBlank()) {
                secureStorage.storeRealtimeVoiceConfig(appId, token)
                binding.textRealtimeVoiceStatus.text = "已配置"
                binding.textRealtimeVoiceStatus.setTextColor(getColor(R.color.accent))
                showToast("实时语音配置已保存")
            } else {
                showToast("请输入完整的配置信息")
            }
        }
    }

    override fun onOptionsItemSelected(item: MenuItem): Boolean {
        return when (item.itemId) {
            android.R.id.home -> {
                finish()
                true
            }
            else -> super.onOptionsItemSelected(item)
        }
    }
}
