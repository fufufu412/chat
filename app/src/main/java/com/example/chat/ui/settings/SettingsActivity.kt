package com.example.chat.ui.settings

import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.view.MenuItem
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.RequiresApi
import androidx.appcompat.app.AppCompatActivity
import com.example.chat.R
import com.example.chat.databinding.ActivitySettingsBinding
import com.example.chat.infra.storage.ChatDatabase
import com.example.chat.infra.storage.MessageDao
import com.example.chat.infra.storage.PreferencesStorage
import com.example.chat.infra.storage.SecureStorage
import com.example.chat.infra.storage.SessionDao
import com.example.chat.infra.tts.TTSAudioRecorder
import com.example.chat.infra.cache.ShortTermMemoryStorage
import com.example.chat.core.memory.SlidingWindowMemory
import com.example.chat.core.protocol.MCPManager
import com.example.chat.core.role.RoleManager
import com.example.chat.ui.mcp.MCPManagerActivity
import com.example.chat.ui.speaker.SpeakerRegistrationActivity
import com.example.chat.ui.wakeword.WakeWordFloatingManager
import com.example.chat.ui.settings.helpers.DataManagementHelper
import com.example.chat.ui.settings.helpers.ModelConfigHelper
import com.example.chat.ui.settings.helpers.SettingsHelper
import com.example.chat.ui.settings.helpers.VoiceConfigHelper
import com.example.chat.ui.settings.device.DeviceInfoActivity
import com.example.chat.ui.settings.device.UITreeBlacklistActivity
import com.example.chat.ui.components.ModernDialogHelper
import com.example.chat.infra.scheduler.trigger.DailyItineraryScheduler
import android.widget.Toast
import dagger.hilt.android.AndroidEntryPoint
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

    @Inject
    lateinit var ttsAudioRecorder: TTSAudioRecorder

    @Inject
    lateinit var shortTermMemoryStorage: ShortTermMemoryStorage

    @Inject
    lateinit var slidingWindowMemory: SlidingWindowMemory

    @Inject
    lateinit var mcpManager: MCPManager

    // Helpers
    private lateinit var modelConfigHelper: ModelConfigHelper
    private lateinit var voiceConfigHelper: VoiceConfigHelper
    private lateinit var dataManagementHelper: DataManagementHelper
    private lateinit var settingsHelper: SettingsHelper

    // Image picker for avatar
    private val avatarPickerLauncher = registerForActivityResult(
        ActivityResultContracts.GetContent()
    ) { uri: Uri? ->
        uri?.let { settingsHelper.handleAvatarSelected(it) }
    }

    @RequiresApi(Build.VERSION_CODES.R)
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivitySettingsBinding.inflate(layoutInflater)
        setContentView(binding.root)

        initHelpers()
        setupToolbar()
        loadAllSettings()
        setupListeners()
    }

    private fun initHelpers() {
        modelConfigHelper = ModelConfigHelper(this, preferencesStorage, secureStorage, binding)
        voiceConfigHelper = VoiceConfigHelper(this, preferencesStorage, secureStorage, wakeWordFloatingManager, binding)
        dataManagementHelper = DataManagementHelper(this, chatDatabase, messageDao, sessionDao, roleManager, ttsAudioRecorder, shortTermMemoryStorage, slidingWindowMemory, mcpManager)
        settingsHelper = SettingsHelper(this, preferencesStorage, secureStorage, binding)
    }

    private fun setupToolbar() {
        setSupportActionBar(binding.toolbar)
        supportActionBar?.apply {
            setDisplayHomeAsUpEnabled(true)
            setDisplayShowHomeEnabled(true)
            title = "设置"
        }
    }

    private fun loadAllSettings() {
        modelConfigHelper.loadSettings()
        voiceConfigHelper.loadSettings()
        settingsHelper.loadSettings()

        // Load switch states and update status text
        binding.apply {
            textEmotionLLMStatus.text = if (preferencesStorage.emotionRecognitionEnabled) "已开启" else "已关闭"
            textAutoSendEmojiStatus.text = if (preferencesStorage.autoSendEmojiEnabled) "已开启" else "已关闭"
            textKnowledgeGraphStatus.text = if (preferencesStorage.knowledgeGraphEnabled) "已开启" else "已关闭"
            textDeviceControlStatus.text = if (preferencesStorage.localToolEnabled) "已开启" else "已关闭"
            textTokenOverflowAskStatus.text = if (preferencesStorage.tokenOverflowAskEnabled) "已开启" else "已关闭"
            updateUITreeBlacklistCount()
            textWakeWordStatus.text = if (secureStorage.wakeWordEnabled) "已开启" else "已关闭"
            textAIDailyItineraryStatus.text = if (preferencesStorage.aiDailyItineraryEnabled) "已开启" else "已关闭"
            textFloatingAutoWakeStatus.text = if (preferencesStorage.floatingAutoWakeEnabled) "已开启" else "已关闭"
        }
    }

    private fun setupListeners() {
        binding.apply {
            // ==================== 模型配置 ====================
            btnConfigParams.setOnClickListener {
                settingsHelper.showModelParamsDialog()
            }

            btnSelectProvider.setOnClickListener {
                modelConfigHelper.showProviderSelectionDialog()
            }

            btnConfigEmotionLLM.setOnClickListener {
                modelConfigHelper.showEmotionLLMConfigDialog()
            }

            btnConfigItineraryLLM.setOnClickListener {
                modelConfigHelper.showItineraryLLMConfigDialog()
            }

            btnAIDailyItinerary.setOnClickListener {
                showToggleDialog(
                    title = "每日自动生成行程",
                    currentEnabled = preferencesStorage.aiDailyItineraryEnabled,
                    onToggle = { enabled ->
                        preferencesStorage.aiDailyItineraryEnabled = enabled
                        textAIDailyItineraryStatus.text = if (enabled) "已开启" else "已关闭"
                        if (enabled) {
                            DailyItineraryScheduler.schedule(this@SettingsActivity)
                            Toast.makeText(this@SettingsActivity, "已启用每日自动生成行程", Toast.LENGTH_SHORT).show()
                        } else {
                            DailyItineraryScheduler.cancel(this@SettingsActivity)
                            Toast.makeText(this@SettingsActivity, "已禁用每日自动生成行程", Toast.LENGTH_SHORT).show()
                        }
                    }
                )
            }

            btnConfigImageGen.setOnClickListener {
                modelConfigHelper.showImageGenConfigDialog()
            }

            // ==================== 开关设置（改为底部弹窗） ====================
            btnEmotionLLM.setOnClickListener {
                showToggleDialog(
                    title = "情感识别",
                    currentEnabled = preferencesStorage.emotionRecognitionEnabled,
                    onToggle = { enabled ->
                        preferencesStorage.emotionRecognitionEnabled = enabled
                        textEmotionLLMStatus.text = if (enabled) "已开启" else "已关闭"
                    }
                )
            }

            btnAutoSendEmoji.setOnClickListener {
                showToggleDialog(
                    title = "自动发送表情包",
                    currentEnabled = preferencesStorage.autoSendEmojiEnabled,
                    onToggle = { enabled ->
                        preferencesStorage.autoSendEmojiEnabled = enabled
                        textAutoSendEmojiStatus.text = if (enabled) "已开启" else "已关闭"
                    }
                )
            }

            btnKnowledgeGraph.setOnClickListener {
                showToggleDialog(
                    title = "知识图谱",
                    currentEnabled = preferencesStorage.knowledgeGraphEnabled,
                    onToggle = { enabled ->
                        preferencesStorage.knowledgeGraphEnabled = enabled
                        textKnowledgeGraphStatus.text = if (enabled) "已开启" else "已关闭"
                    }
                )
            }

            btnDeviceControl.setOnClickListener {
                showToggleDialog(
                    title = "设备控制授权",
                    currentEnabled = preferencesStorage.localToolEnabled,
                    onToggle = { enabled ->
                        preferencesStorage.localToolEnabled = enabled
                        textDeviceControlStatus.text = if (enabled) "已开启" else "已关闭"
                    }
                )
            }

            // ==================== 语音配置 ====================
            btnConfigDoubao.setOnClickListener {
                voiceConfigHelper.showDoubaoConfigDialog()
            }

            btnSelectTTSVoice.setOnClickListener {
                voiceConfigHelper.showDoubaoTTSConfigDialog()
            }

            btnConfigRealtimeVoice.setOnClickListener {
                voiceConfigHelper.showRealtimeVoiceConfigDialog()
            }

            btnSpeakerRegistration.setOnClickListener {
                startActivity(Intent(this@SettingsActivity, SpeakerRegistrationActivity::class.java))
            }

            btnWakeWord.setOnClickListener {
                showToggleDialog(
                    title = "语音唤醒",
                    currentEnabled = secureStorage.wakeWordEnabled,
                    onToggle = { enabled ->
                        secureStorage.wakeWordEnabled = enabled
                        textWakeWordStatus.text = if (enabled) "已开启" else "已关闭"
                        voiceConfigHelper.onWakeWordToggleChanged(enabled)
                    }
                )
            }

            btnManageWakeWords.setOnClickListener {
                voiceConfigHelper.showWakeWordFloatingManager()
            }

            btnFloatingAutoWake.setOnClickListener {
                showToggleDialog(
                    title = "后台自动唤醒悬浮窗",
                    currentEnabled = preferencesStorage.floatingAutoWakeEnabled,
                    onToggle = { enabled ->
                        preferencesStorage.floatingAutoWakeEnabled = enabled
                        textFloatingAutoWakeStatus.text = if (enabled) "已开启" else "已关闭"
                    }
                )
            }

            // ==================== 其他设置 ====================
            btnSelectMaxRecursions.setOnClickListener {
                settingsHelper.showMaxRecursionsDialog()
            }

            btnConfigArkApiKey.setOnClickListener {
                settingsHelper.showArkApiKeyConfigDialog()
            }

            btnConfigMemoryApiUrl.setOnClickListener {
                settingsHelper.showMemoryApiUrlDialog()
            }

            // ==================== 数据管理 ====================
            btnTokenUsage.setOnClickListener {
                startActivity(Intent(this@SettingsActivity, TokenUsageActivity::class.java))
            }
            btnClearChat.setOnClickListener {
                dataManagementHelper.showClearChatDialog()
            }

            btnClearLogs.setOnClickListener {
                dataManagementHelper.showClearLogsDialog()
            }

            btnClearTTSAudio.setOnClickListener {
                dataManagementHelper.showTTSAudioManagementDialog()
            }

            btnClearShortTermMemory.setOnClickListener {
                dataManagementHelper.showClearShortTermMemoryDialog()
            }

            // ==================== 导航 ====================
            btnOpenMCPManager.setOnClickListener {
                startActivity(Intent(this@SettingsActivity, MCPManagerActivity::class.java))
            }

            btnOpenDeviceInfo.setOnClickListener {
                startActivity(Intent(this@SettingsActivity, DeviceInfoActivity::class.java))
            }

            btnUITreeBlacklist.setOnClickListener {
                startActivity(Intent(this@SettingsActivity, UITreeBlacklistActivity::class.java))
            }

            btnTokenOverflowAsk.setOnClickListener {
                showToggleDialog(
                    title = "Token消耗过高询问",
                    currentEnabled = preferencesStorage.tokenOverflowAskEnabled,
                    onToggle = { enabled ->
                        preferencesStorage.tokenOverflowAskEnabled = enabled
                        textTokenOverflowAskStatus.text = if (enabled) "已开启" else "已关闭"
                    }
                )
            }

            // ==================== 用户头像 ====================
            imageUserAvatar.setOnClickListener {
                avatarPickerLauncher.launch("image/*")
            }
        }
    }

    override fun onResume() {
        super.onResume()
        updateUITreeBlacklistCount()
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

    /**
     * 显示开关切换弹窗
     */
    private fun showToggleDialog(
        title: String,
        currentEnabled: Boolean,
        onToggle: (Boolean) -> Unit
    ) {
        ModernDialogHelper.showToggleDialog(
            context = this,
            title = title,
            currentEnabled = currentEnabled,
            onToggle = onToggle
        )
    }

    private fun updateUITreeBlacklistCount() {
        val builtInCount = com.example.chat.infra.cli.security.UITreeSecurityFilter.getBuiltInApps().size
        val userCount = preferencesStorage.uiTreeBlacklistApps.size
        binding.textUITreeBlacklistCount.text = "${builtInCount + userCount}个"
    }
}
