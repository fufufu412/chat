package com.example.chat.ui.settings

import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.view.MenuItem
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.RequiresApi
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.isVisible
import androidx.recyclerview.widget.LinearLayoutManager
import coil.load
import coil.transform.CircleCropTransformation
import com.example.chat.R
import com.example.chat.databinding.ActivitySettingsBinding
import com.example.chat.databinding.DialogProviderSelectionBinding
import com.example.chat.databinding.DialogDoubaoTtsConfigBinding
import com.example.chat.infra.llm.LLMProviderFactory
import com.example.chat.infra.llm.ProviderInfo
import com.example.chat.infra.storage.MessageLogDao
import com.example.chat.infra.storage.MessageDao
import com.example.chat.infra.storage.PreferencesStorage
import com.example.chat.infra.storage.SecureStorage
import com.example.chat.infra.storage.SessionDao
import com.example.chat.infra.storage.SessionEntity
import com.example.chat.core.role.RoleManager
import com.example.chat.ui.mcp.MCPManagerActivity
import com.google.android.material.textfield.TextInputEditText
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.DelicateCoroutinesApi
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
    lateinit var messageLogDao: MessageLogDao

    @Inject
    lateinit var messageDao: MessageDao

    @Inject
    lateinit var sessionDao: SessionDao

    @Inject
    lateinit var roleManager: RoleManager

    private var currentProvider: String = "openai"
    private var currentBaseUrl: String = ""
    private var currentModelId: String = ""

    private var intentProvider: String = "openai"
    private var intentBaseUrl: String = ""
    private var intentModelId: String = ""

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
            textCurrentProvider.text = getProviderDisplayName(currentProvider)
            textCurrentModel.text = "$currentModelId @ $currentBaseUrl"

            // API Key (show provider-specific first, fallback to generic)
            val apiKey = secureStorage.getModelApiKey(currentProvider)
                ?: secureStorage.getApiKey()
            editApiKey.setText(apiKey ?: "")

            // Temperature
            sliderTemperature.value = preferencesStorage.temperature

            // Max tokens
            editMaxTokens.setText(preferencesStorage.maxTokens.toString())

            // Stream
            switchStream.isChecked = preferencesStorage.streamEnabled

            // Intent Recognition Settings
            switchIntentLLM.isChecked = preferencesStorage.intentRecognitionEnabled
            loadIntentRecognitionSettings()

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

            // User Avatar
            loadUserAvatar()
        }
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

    private fun setupListeners() {
        binding.apply {
            // Section expand/collapse
            headerSystem.setOnClickListener {
                val isVisible = contentSystem.isVisible
                contentSystem.isVisible = !isVisible
                iconExpandSystem.rotation = if (isVisible) 0f else 180f
            }

            headerIntent.setOnClickListener {
                val isVisible = contentIntent.isVisible
                contentIntent.isVisible = !isVisible
                iconExpandIntent.rotation = if (isVisible) 0f else 180f
            }

            headerImageGen.setOnClickListener {
                val isVisible = contentImageGen.isVisible
                contentImageGen.isVisible = !isVisible
                iconExpandImageGen.rotation = if (isVisible) 0f else 180f
            }

            headerMCP.setOnClickListener {
                val isVisible = contentMCP.isVisible
                contentMCP.isVisible = !isVisible
                iconExpandMCP.rotation = if (isVisible) 0f else 180f
            }

            headerVoice.setOnClickListener {
                val isVisible = contentVoice.isVisible
                contentVoice.isVisible = !isVisible
                iconExpandVoice.rotation = if (isVisible) 0f else 180f
            }

            headerTTS.setOnClickListener {
                val isVisible = contentTTS.isVisible
                contentTTS.isVisible = !isVisible
                iconExpandTTS.rotation = if (isVisible) 0f else 180f
            }

            headerThinking.setOnClickListener {
                val isVisible = contentThinking.isVisible
                contentThinking.isVisible = !isVisible
                iconExpandThinking.rotation = if (isVisible) 0f else 180f
            }

            btnSelectTTSVoice.setOnClickListener {
                showDoubaoTTSConfigDialog()
            }

            btnSelectMaxRecursions.setOnClickListener {
                showMaxRecursionsDialog()
            }

            // Load max recursions display
            updateMaxRecursionsDisplay()

            // Save API Key (save to both generic and provider-specific)
            btnSaveApiKey.setOnClickListener {
                val apiKey = editApiKey.text.toString()
                // Save to generic key (for backward compatibility)
                secureStorage.storeApiKey(apiKey)
                // Also save to provider-specific key
                secureStorage.storeModelApiKey(currentProvider, apiKey)
                showToast("API Key已保存")
            }

            // Temperature slider
            sliderTemperature.addOnChangeListener { _, value, fromUser ->
                if (fromUser) {
                    textTemperatureValue.text = String.format("%.1f", value)
                    preferencesStorage.temperature = value
                }
            }

            // Max tokens
            btnSaveMaxTokens.setOnClickListener {
                val maxTokens = editMaxTokens.text.toString().toIntOrNull() ?: 1000
                preferencesStorage.maxTokens = maxTokens.coerceIn(100, 8000)
                showToast("Max Tokens已保存")
            }

            // Stream toggle
            switchStream.setOnCheckedChangeListener { _, isChecked ->
                preferencesStorage.streamEnabled = isChecked
            }

            // Provider selection
            btnSelectProvider.setOnClickListener {
                showProviderSelectionDialog()
            }

            // Model configuration
            btnSelectModel.setOnClickListener {
                showModelConfigDialog()
            }

            // Intent LLM toggle
            switchIntentLLM.setOnCheckedChangeListener { _, isChecked ->
                preferencesStorage.intentRecognitionEnabled = isChecked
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

            // Avatar Upload
            btnUploadAvatar.setOnClickListener {
                avatarPickerLauncher.launch("image/*")
            }

            // Smart Emoji - Expand/Collapse
            headerEmoji.setOnClickListener {
                val isVisible = contentEmoji.isVisible
                contentEmoji.isVisible = !isVisible
                iconExpandEmoji.rotation = if (isVisible) 0f else 180f
            }

            // About Device - Expand/Collapse
            headerAboutDevice.setOnClickListener {
                val isVisible = contentAboutDevice.isVisible
                contentAboutDevice.isVisible = !isVisible
                iconExpandAboutDevice.rotation = if (isVisible) 0f else 180f
            }

            // Open Device Info
            btnOpenDeviceInfo.setOnClickListener {
                startActivity(Intent(this@SettingsActivity, DeviceInfoActivity::class.java))
            }

            // Data Management - Expand/Collapse
            headerData.setOnClickListener {
                val isVisible = contentData.isVisible
                contentData.isVisible = !isVisible
                iconExpandData.rotation = if (isVisible) 0f else 180f
            }

            // Clear Logs
            btnClearLogs.setOnClickListener {
                showClearLogsConfirmation()
            }

            // Clear Chat
            btnClearChat.setOnClickListener {
                showClearChatDialog()
            }

            // Open Calendar
            btnOpenCalendar.setOnClickListener {
                startActivity(Intent(this@SettingsActivity, com.example.chat.ui.calendar.CalendarActivity::class.java))
            }

            // Open Task Rule
            btnOpenTaskRule.setOnClickListener {
                startActivity(Intent(this@SettingsActivity, com.example.chat.ui.task.TaskRuleListActivity::class.java))
            }

            // Open Knowledge Graph Viewer
            btnOpenKnowledgeGraph.setOnClickListener {
                startActivity(Intent(this@SettingsActivity, KnowledgeGraphViewerActivity::class.java))
            }

            // Configure ARK API Key
            btnConfigArkApiKey.setOnClickListener {
                showArkApiKeyConfigDialog()
            }
        }
    }

    @OptIn(DelicateCoroutinesApi::class)
    private fun showClearLogsConfirmation() {
        if (isFinishing || isDestroyed) return

        AlertDialog.Builder(this, R.style.PixelDialog)
            .setTitle("清除执行日志")
            .setMessage("确定要清除所有执行日志吗？此操作不可撤销。")
            .setPositiveButton("清除") { _, _ ->
                kotlinx.coroutines.GlobalScope.launch {
                    messageLogDao.deleteAllLogs()
                }
            }
            .setNegativeButton("取消", null)
            .show()
    }

    @OptIn(DelicateCoroutinesApi::class)
    private fun showClearChatDialog() {
        kotlinx.coroutines.GlobalScope.launch {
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

        AlertDialog.Builder(this, R.style.PixelDialog)
            .setTitle("选择要清除的聊天")
            .setItems(items) { _, which ->
                val selected = sessionItems[which]
                showConfirmClearChat(selected)
            }
            .setNegativeButton("取消", null)
            .show()
    }

    private fun showConfirmClearChat(item: SessionItem) {
        if (isFinishing || isDestroyed) return

        AlertDialog.Builder(this, R.style.PixelDialog)
            .setTitle("确认清除")
            .setMessage("确定要清除与「${item.roleName}」的聊天记录吗？此操作不可撤销。")
            .setPositiveButton("清除") { _, _ ->
                kotlinx.coroutines.GlobalScope.launch(Dispatchers.Main) {
                    messageDao.deleteMessagesBySession(item.session.id)
                    showToast("已清除与「${item.roleName}」的聊天记录")
                }
            }
            .setNegativeButton("取消", null)
            .show()
    }

    private data class SessionItem(
        val session: SessionEntity,
        val roleName: String
    )

    private fun showDoubaoTTSConfigDialog() {
        val dialogBinding = com.example.chat.databinding.DialogDoubaoTtsConfigBinding.inflate(layoutInflater)

        // Pre-fill current values
        val currentConfig = secureStorage.getDoubaoTTSConfig()
        if (currentConfig != null) {
            dialogBinding.editAppId.setText(currentConfig.appId)
            dialogBinding.editToken.setText(currentConfig.token)
            // Select the current voice
            when (currentConfig.voice) {
                com.example.chat.infra.storage.SecureStorage.VOICE_GAOLENGYUJIE -> dialogBinding.radioGaolengyujie.isChecked = true
                com.example.chat.infra.storage.SecureStorage.VOICE_LINJIANVHAI -> dialogBinding.radioLinjianvhai.isChecked = true
                com.example.chat.infra.storage.SecureStorage.VOICE_MEILINVYOU -> dialogBinding.radioMeilinvyou.isChecked = true
                else -> dialogBinding.radioGaolengyujie.isChecked = true
            }
        } else {
            // Default to gaolengyujie
            dialogBinding.radioGaolengyujie.isChecked = true
        }

        AlertDialog.Builder(this, R.style.PixelDialog)
            .setTitle("豆包语音合成配置")
            .setView(dialogBinding.root)
            .setPositiveButton("保存") { _, _ ->
                val appId = dialogBinding.editAppId.text.toString().trim()
                val token = dialogBinding.editToken.text.toString().trim()
                val voice = when (dialogBinding.radioGroupVoice.checkedRadioButtonId) {
                    R.id.radioGaolengyujie -> com.example.chat.infra.storage.SecureStorage.VOICE_GAOLENGYUJIE
                    R.id.radioLinjianvhai -> com.example.chat.infra.storage.SecureStorage.VOICE_LINJIANVHAI
                    R.id.radioMeilinvyou -> com.example.chat.infra.storage.SecureStorage.VOICE_MEILINVYOU
                    else -> com.example.chat.infra.storage.SecureStorage.VOICE_GAOLENGYUJIE
                }
                val voiceDisplayName = when (voice) {
                    com.example.chat.infra.storage.SecureStorage.VOICE_GAOLENGYUJIE -> "高冷御姐"
                    com.example.chat.infra.storage.SecureStorage.VOICE_LINJIANVHAI -> "邻家女孩"
                    com.example.chat.infra.storage.SecureStorage.VOICE_MEILINVYOU -> "魅力女友"
                    else -> "高冷御姐"
                }

                if (appId.isNotBlank() && token.isNotBlank()) {
                    secureStorage.storeDoubaoTTSConfig(appId, token, voice)
                    preferencesStorage.ttsVoiceName = voice
                    binding.textCurrentTTSVoice.text = voiceDisplayName
                    showToast("豆包语音合成配置已保存")
                } else {
                    showToast("请填写完整信息")
                }
            }
            .setNegativeButton("取消", null)
            .show()
    }

    private fun showMaxRecursionsDialog() {
        val options = arrayOf("干简单活（2次）", "有点难的东东（5次）", "世纪难题（10次）")
        val currentLevel = preferencesStorage.maxRecursionsLevel

        AlertDialog.Builder(this, R.style.PixelDialog)
            .setTitle("选择工具递归级别")
            .setSingleChoiceItems(options, currentLevel) { dialog, which ->
                preferencesStorage.maxRecursionsLevel = which
                updateMaxRecursionsDisplay()
                dialog.dismiss()
                showToast("工具递归级别已保存")
            }
            .setNegativeButton("取消", null)
            .show()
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
        val dialogBinding = DialogProviderSelectionBinding.inflate(layoutInflater)
        val providers = LLMProviderFactory.supportedProviders()

        val dialog = AlertDialog.Builder(this, R.style.PixelDialog)
            .setView(dialogBinding.root)
            .create()

        dialogBinding.recyclerProviders.apply {
            layoutManager = LinearLayoutManager(this@SettingsActivity)
            adapter = ProviderAdapter(providers) { selected ->
                dialog.dismiss()
                currentProvider = selected.id
                currentBaseUrl = selected.defaultBaseUrl
                currentModelId = getDefaultModelId(selected.id)

                preferencesStorage.currentProvider = selected.id
                preferencesStorage.currentBaseUrl = selected.defaultBaseUrl
                preferencesStorage.currentModelId = currentModelId

                binding.textCurrentProvider.text = selected.name
                binding.textCurrentModel.text = "$currentModelId @ $currentBaseUrl"

                // Load API key for this provider
                val apiKey = secureStorage.getModelApiKey(currentProvider)
                binding.editApiKey.setText(apiKey ?: "")

                showToast("已切换到 ${selected.name}")
            }
        }

        dialog.show()
    }

    private fun showModelConfigDialog() {
        val dialogView = layoutInflater.inflate(R.layout.dialog_model_config, null)
        val editBaseUrl = dialogView.findViewById<TextInputEditText>(R.id.editBaseUrl)
        val editModelId = dialogView.findViewById<TextInputEditText>(R.id.editModelId)
        val editApiKey = dialogView.findViewById<TextInputEditText>(R.id.editApiKey)

        // Pre-fill current values (show provider-specific, fallback to generic)
        editBaseUrl.setText(currentBaseUrl)
        editModelId.setText(currentModelId)
        val existingApiKey = secureStorage.getModelApiKey(currentProvider)
            ?: secureStorage.getApiKey()
        editApiKey.setText(existingApiKey ?: "")

        AlertDialog.Builder(this, R.style.PixelDialog)
            .setTitle("模型配置")
            .setView(dialogView)
            .setPositiveButton("保存") { _, _ ->
                val newBaseUrl = editBaseUrl.text.toString().trim()
                val newModelId = editModelId.text.toString().trim()
                val newApiKey = editApiKey.text.toString().trim()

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
            .setNegativeButton("取消", null)
            .show()
    }

    private fun showIntentLLMConfigDialog() {
        val dialogBinding = DialogProviderSelectionBinding.inflate(layoutInflater)
        val providers = LLMProviderFactory.supportedProviders()

        val dialog = AlertDialog.Builder(this, R.style.PixelDialog)
            .setView(dialogBinding.root)
            .create()

        dialogBinding.recyclerProviders.apply {
            layoutManager = LinearLayoutManager(this@SettingsActivity)
            adapter = ProviderAdapter(providers) { selected ->
                dialog.dismiss()
                intentProvider = selected.id
                intentBaseUrl = selected.defaultBaseUrl
                intentModelId = getDefaultModelId(selected.id)

                showIntentModelConfigDialog()
            }
        }

        dialog.show()
    }

    private fun showIntentModelConfigDialog() {
        val dialogView = layoutInflater.inflate(R.layout.dialog_model_config, null)
        val editBaseUrl = dialogView.findViewById<TextInputEditText>(R.id.editBaseUrl)
        val editModelId = dialogView.findViewById<TextInputEditText>(R.id.editModelId)
        val editApiKey = dialogView.findViewById<TextInputEditText>(R.id.editApiKey)

        // Pre-fill current values
        editBaseUrl.setText(intentBaseUrl)
        editModelId.setText(intentModelId)
        val existingApiKey = secureStorage.getModelApiKey(intentProvider)
            ?: secureStorage.getApiKey()
        editApiKey.setText(existingApiKey ?: "")

        AlertDialog.Builder(this, R.style.PixelDialog)
            .setTitle("意图识别模型配置")
            .setView(dialogView)
            .setPositiveButton("保存") { _, _ ->
                val newBaseUrl = editBaseUrl.text.toString().trim()
                val newModelId = editModelId.text.toString().trim()
                val newApiKey = editApiKey.text.toString().trim()

                secureStorage.storeIntentModelConfig(intentProvider, newApiKey, newBaseUrl, newModelId)

                intentBaseUrl = newBaseUrl
                intentModelId = newModelId

                binding.textIntentProvider.text = "$newModelId @ $intentProvider"
                showToast("意图识别模型配置已保存")
            }
            .setNegativeButton("取消", null)
            .show()
    }

    private fun showImageGenConfigDialog() {
        val dialogView = layoutInflater.inflate(R.layout.dialog_model_config, null)
        val editBaseUrl = dialogView.findViewById<TextInputEditText>(R.id.editBaseUrl)
        val editModelId = dialogView.findViewById<TextInputEditText>(R.id.editModelId)
        val editApiKey = dialogView.findViewById<TextInputEditText>(R.id.editApiKey)

        // Pre-fill current values
        editBaseUrl.setText(imageGenBaseUrl)
        editModelId.setText(imageGenModelId)
        val existingApiKey = secureStorage.getModelApiKey(imageGenProvider)
            ?: secureStorage.getApiKey()
        editApiKey.setText(existingApiKey ?: "")

        AlertDialog.Builder(this, R.style.PixelDialog)
            .setTitle("图片生成模型配置")
            .setView(dialogView)
            .setPositiveButton("保存") { _, _ ->
                val newBaseUrl = editBaseUrl.text.toString().trim()
                val newModelId = editModelId.text.toString().trim()
                val newApiKey = editApiKey.text.toString().trim()

                secureStorage.storeImageGenModelConfig(imageGenProvider, newApiKey, newBaseUrl, newModelId)

                imageGenBaseUrl = newBaseUrl
                imageGenModelId = newModelId

                binding.textImageGenProvider.text = "$newModelId @ $imageGenProvider"
                showToast("图片生成模型配置已保存")
            }
            .setNegativeButton("取消", null)
            .show()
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
            binding.textDoubaoStatus.setTextColor(getColor(R.color.miku_accent))
        } else {
            binding.textDoubaoStatus.text = "未配置"
            binding.textDoubaoStatus.setTextColor(getColor(R.color.miku_text_secondary))
        }

        // Load TTS voice display name
        val ttsConfig = secureStorage.getDoubaoTTSConfig()
        if (ttsConfig != null) {
            binding.textCurrentTTSVoice.text = when (ttsConfig.voice) {
                SecureStorage.VOICE_GAOLENGYUJIE -> "高冷御姐"
                SecureStorage.VOICE_LINJIANVHAI -> "邻家女孩"
                SecureStorage.VOICE_MEILINVYOU -> "魅力女友"
                else -> "高冷御姐"
            }
        } else {
            binding.textCurrentTTSVoice.text = "高冷御姐（默认）"
        }

        // Load ARK API Key status
        val arkApiKey = secureStorage.arkApiKey
        if (!arkApiKey.isNullOrBlank()) {
            binding.textArkApiKeyStatus.text = "已配置"
            binding.textArkApiKeyStatus.setTextColor(getColor(R.color.miku_accent))
        } else {
            binding.textArkApiKeyStatus.text = "未配置"
            binding.textArkApiKeyStatus.setTextColor(getColor(R.color.miku_text_secondary))
        }
    }

    private fun showDoubaoConfigDialog() {
        val dialogBinding = com.example.chat.databinding.DialogDoubaoConfigBinding.inflate(layoutInflater)

        // Pre-fill current values
        val currentConfig = secureStorage.getDoubaoConfig()
        if (currentConfig != null) {
            dialogBinding.editAppId.setText(currentConfig.appId)
            dialogBinding.editToken.setText(currentConfig.token)
        }

        AlertDialog.Builder(this, R.style.PixelDialog)
            .setTitle("豆包语音识别配置")
            .setView(dialogBinding.root)
            .setPositiveButton("保存") { _, _ ->
                val appId = dialogBinding.editAppId.text.toString().trim()
                val token = dialogBinding.editToken.text.toString().trim()

                if (appId.isNotBlank() && token.isNotBlank()) {
                    secureStorage.storeDoubaoConfig(appId, token)
                    binding.textDoubaoStatus.text = "已配置"
                    binding.textDoubaoStatus.setTextColor(getColor(R.color.miku_accent))
                    showToast("豆包语音配置已保存")
                } else {
                    showToast("请填写完整信息")
                }
            }
            .setNegativeButton("取消", null)
            .show()
    }

    private fun showArkApiKeyConfigDialog() {
        val dialogBinding = com.example.chat.databinding.DialogArkApiKeyBinding.inflate(layoutInflater)

        // Pre-fill current value
        val currentKey = secureStorage.arkApiKey
        if (!currentKey.isNullOrBlank()) {
            dialogBinding.editArkApiKey.setText(currentKey)
        }

        AlertDialog.Builder(this, R.style.PixelDialog)
            .setTitle("ARK API Key 配置")
            .setMessage("用于知识图谱向量语义检索。请输入火山引擎 ARK API Key。")
            .setView(dialogBinding.root)
            .setPositiveButton("保存") { _, _ ->
                val apiKey = dialogBinding.editArkApiKey.text.toString().trim()

                if (apiKey.isNotBlank()) {
                    secureStorage.arkApiKey = apiKey
                    binding.textArkApiKeyStatus.text = "已配置"
                    binding.textArkApiKeyStatus.setTextColor(getColor(R.color.miku_accent))
                    showToast("ARK API Key 已保存")
                } else {
                    showToast("请输入 API Key")
                }
            }
            .setNegativeButton("取消", null)
            .show()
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
