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
import com.example.chat.ui.settings.skill.SkillsActivity
import com.example.chat.ui.settings.env.EnvConfigActivity
import com.example.chat.ui.components.ModernDialogHelper
import com.example.chat.core.agent.skill.AgentSkillLoader
import com.example.chat.infra.scheduler.trigger.DailyItineraryScheduler
import com.example.chat.ui.common.UiNotifier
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

    @Inject
    lateinit var agentSkillLoader: AgentSkillLoader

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
            textLocalToolCount.text = "${com.example.chat.generated.GeneratedToolRegistry.displayInfo.size}个"
            textSkillCount.text = "${agentSkillLoader.loadAllSkillEntries().size}个"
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
                            UiNotifier.success(this@SettingsActivity.findViewById(android.R.id.content), "已启用每日自动生成行程")
                        } else {
                            DailyItineraryScheduler.cancel(this@SettingsActivity)
                            UiNotifier.info(this@SettingsActivity.findViewById(android.R.id.content), "已禁用每日自动生成行程")
                        }
                    }
                )
            }

            btnConfigImageGen.setOnClickListener {
                modelConfigHelper.showImageGenConfigDialog()
            }

            btnConfigVisionLLM.setOnClickListener {
                modelConfigHelper.showVisionLLMConfigDialog()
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

            btnTermuxTimeout.setOnClickListener {
                settingsHelper.showTermuxTimeoutDialog()
            }

            btnAskUserTimeout.setOnClickListener {
                settingsHelper.showAskUserTimeoutDialog()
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

            btnManageToolFiles.setOnClickListener {
                startActivity(Intent(this@SettingsActivity, com.example.chat.ui.settings.tools.ToolFilesActivity::class.java))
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

            btnViewLocalTools.setOnClickListener {
                showLocalToolsDialog()
            }

            btnViewSkills.setOnClickListener {
                startActivity(Intent(this@SettingsActivity, SkillsActivity::class.java))
            }

            btnEnvConfig.setOnClickListener {
                startActivity(Intent(this@SettingsActivity, EnvConfigActivity::class.java))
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
        // 刷新技能数量（动态 skill 可能变化）
        binding.textSkillCount.text = "${agentSkillLoader.loadAllSkillEntries().size}个"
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

    private fun showLocalToolsDialog() {
        val registry = com.example.chat.generated.GeneratedToolRegistry

        val toolDefs = try {
            val json = org.json.JSONArray(registry.getToolDefinitionsJson())
            val map = mutableMapOf<String, Pair<String, List<String>>>()
            for (i in 0 until json.length()) {
                val func = json.getJSONObject(i).getJSONObject("function")
                val name = func.getString("name")
                val desc = func.optString("description", "")
                val params = func.optJSONObject("parameters")?.optJSONObject("properties")
                val paramList = mutableListOf<String>()
                if (params != null) {
                    val keys = params.keys()
                    while (keys.hasNext()) {
                        val key = keys.next()
                        val prop = params.getJSONObject(key)
                        val type = prop.optString("type", "any")
                        val paramDesc = prop.optString("description", "")
                        paramList.add("$key($type): $paramDesc")
                    }
                }
                map[name] = Pair(desc, paramList)
            }
            map
        } catch (e: Exception) {
            emptyMap()
        }

        data class LocalToolItem(
            val methodName: String,
            val title: String,
            val category: String,
            val description: String,
            val params: List<String>,
            val isFirstInCategory: Boolean
        )

        val grouped = registry.displayInfo.entries.groupBy { it.value.category }
        val items = mutableListOf<LocalToolItem>()
        for ((category, methods) in grouped) {
            methods.forEachIndexed { index, (methodName, displayEntry) ->
                val def = toolDefs[methodName]
                items.add(LocalToolItem(
                    methodName = methodName,
                    title = displayEntry.title,
                    category = category,
                    description = def?.first ?: "",
                    params = def?.second ?: emptyList(),
                    isFirstInCategory = index == 0
                ))
            }
        }

        val dialog = android.app.Dialog(this, R.style.ThemeOverlay_Chat_BottomSheet).apply {
            val view = layoutInflater.inflate(R.layout.dialog_modern_mcp_tools, null)
            setContentView(view)

            val displayMetrics = resources.displayMetrics
            val dialogHeight = (displayMetrics.heightPixels * 0.6).toInt()
            window?.setLayout(
                android.view.ViewGroup.LayoutParams.MATCH_PARENT,
                dialogHeight
            )
            window?.setGravity(android.view.Gravity.BOTTOM)
            window?.setWindowAnimations(R.style.DialogSlideAnimation)

            view.findViewById<android.widget.TextView>(R.id.textTitle).text =
                "本地工具 (${registry.displayInfo.size})"
            view.findViewById<android.widget.ImageView>(R.id.btnClose).setOnClickListener {
                dismiss()
            }

            val recyclerView = view.findViewById<androidx.recyclerview.widget.RecyclerView>(R.id.recyclerTools)
            recyclerView.layoutManager = androidx.recyclerview.widget.LinearLayoutManager(this@SettingsActivity)
            val adapter = object : androidx.recyclerview.widget.RecyclerView.Adapter<androidx.recyclerview.widget.RecyclerView.ViewHolder>() {
                inner class VH(itemView: android.view.View) : androidx.recyclerview.widget.RecyclerView.ViewHolder(itemView) {
                    val textCategory: android.widget.TextView = itemView.findViewById(R.id.textCategory)
                    val textToolName: android.widget.TextView = itemView.findViewById(R.id.textToolName)
                    val textToolDescription: android.widget.TextView = itemView.findViewById(R.id.textToolDescription)
                    val textToolParams: android.widget.TextView = itemView.findViewById(R.id.textToolParams)
                }

                override fun onCreateViewHolder(parent: android.view.ViewGroup, viewType: Int): androidx.recyclerview.widget.RecyclerView.ViewHolder {
                    val v = android.view.LayoutInflater.from(parent.context)
                        .inflate(R.layout.item_local_tool, parent, false)
                    return VH(v)
                }

                override fun onBindViewHolder(holder: androidx.recyclerview.widget.RecyclerView.ViewHolder, position: Int) {
                    val h = holder as VH
                    val item = items[position]
                    if (item.isFirstInCategory) {
                        h.textCategory.text = item.category
                        h.textCategory.visibility = android.view.View.VISIBLE
                    } else {
                        h.textCategory.visibility = android.view.View.GONE
                    }
                    h.textToolName.text = "${item.methodName} — ${item.title}"
                    if (item.description.isNotBlank()) {
                        h.textToolDescription.text = item.description
                        h.textToolDescription.visibility = android.view.View.VISIBLE
                    } else {
                        h.textToolDescription.visibility = android.view.View.GONE
                    }
                    if (item.params.isNotEmpty()) {
                        h.textToolParams.text = item.params.joinToString("\n") { "· $it" }
                        h.textToolParams.visibility = android.view.View.VISIBLE
                    } else {
                        h.textToolParams.visibility = android.view.View.GONE
                    }
                }

                override fun getItemCount() = items.size
            }
            recyclerView.adapter = adapter

            setCanceledOnTouchOutside(true)
            show()
        }
    }
}
