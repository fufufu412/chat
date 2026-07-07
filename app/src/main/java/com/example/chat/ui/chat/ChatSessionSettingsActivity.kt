package com.example.chat.ui.chat

import android.content.Intent
import android.os.Bundle
import android.view.MenuItem
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import com.example.chat.R
import com.example.chat.core.memory.SlidingWindowMemory
import com.example.chat.core.memory.file.AgentMemoryRepository
import com.example.chat.core.protocol.MCPManager
import com.example.chat.databinding.ActivityChatSessionSettingsBinding
import com.example.chat.infra.cache.ShortTermMemoryStorage
import com.example.chat.infra.storage.ChatDatabase
import com.example.chat.infra.storage.MessageDao
import com.example.chat.infra.storage.SecureStorage
import com.example.chat.infra.storage.PreferencesStorage
import com.example.chat.infra.tts.TTSAudioRecorder
import com.example.chat.infra.cli.security.AuthorizationGrantStore
import com.example.chat.ui.chat.session.SessionDataCleaner
import com.example.chat.ui.common.ToastTop
import com.example.chat.ui.components.ModernDialogHelper
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.launch
import javax.inject.Inject

/**
 * 单个聊天会话的设置页面
 *
 * 从 ChatActivity 右上角设置按钮跳转进入，仅对当前会话（sessionId）生效。
 * 不再像全局 Settings 那样让用户先选角色。
 *
 * 当前承担的功能：
 * 1. 实时语音音色（保留原 ChatActivity 的入口）
 * 2. 清空聊天记录（仅当前 session）
 * 3. 清空 TTS 语音（仅当前 session）
 * 4. 清空短期记忆（仅当前 session）
 * 5. 清空日志（仅当前 session 相关的请求日志）
 */
@AndroidEntryPoint
class ChatSessionSettingsActivity : AppCompatActivity() {

    companion object {
        const val EXTRA_SESSION_ID = "session_id"
        const val EXTRA_ROLE_ID = "role_id"
        const val EXTRA_ROLE_NAME = "role_name"

        // 清理动作标识
        private const val ACTION_CHAT = 0
        private const val ACTION_TTS = 1
        private const val ACTION_STM = 2
        private const val ACTION_LOGS = 3

        // 与原 ChatActivity.showRoleRealtimeVoiceDialog 保持一致
        val REALTIME_VOICES = arrayOf(
            SecureStorage.VOICE_VV to "活泼灵动女声",
            SecureStorage.VOICE_XIAOHE to "甜美活泼台湾口音女声"
        )
    }

    private lateinit var binding: ActivityChatSessionSettingsBinding

    @Inject lateinit var messageDao: MessageDao
    @Inject lateinit var chatDatabase: ChatDatabase
    @Inject lateinit var ttsAudioRecorder: TTSAudioRecorder
    @Inject lateinit var shortTermMemoryStorage: ShortTermMemoryStorage
    @Inject lateinit var slidingWindowMemory: SlidingWindowMemory
    @Inject lateinit var mcpManager: MCPManager
    @Inject lateinit var secureStorage: SecureStorage
    @Inject lateinit var preferencesStorage: PreferencesStorage
    @Inject lateinit var agentMemoryRepository: AgentMemoryRepository
    @Inject lateinit var jsonlEventStorage: com.example.chat.infra.cache.JsonlEventStorage

    private var sessionId: String = ""
    private var roleId: String = ""
    private var roleName: String = ""

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityChatSessionSettingsBinding.inflate(layoutInflater)
        setContentView(binding.root)

        sessionId = intent.getStringExtra(EXTRA_SESSION_ID).orEmpty()
        roleId = intent.getStringExtra(EXTRA_ROLE_ID).orEmpty()
        roleName = intent.getStringExtra(EXTRA_ROLE_NAME).orEmpty().ifBlank { "当前角色" }

        if (sessionId.isBlank() || roleId.isBlank()) {
            ToastTop.show(binding.root, "会话信息缺失")
            finish()
            return
        }

        setupToolbar()
        bindRealtimeVoiceDesc()
        setupListeners()
        observeAuthGrants()
    }

    override fun onResume() {
        super.onResume()
        refreshMemoryDesc()
        refreshToolStats()
    }

    private fun setupToolbar() {
        setSupportActionBar(binding.toolbar)
        supportActionBar?.apply {
            setDisplayHomeAsUpEnabled(true)
            setDisplayShowHomeEnabled(true)
            title = "「$roleName」聊天设置"
        }
    }

    /**
     * 显示当前角色实时语音音色描述
     */
    private fun bindRealtimeVoiceDesc() {
        val voices = REALTIME_VOICES
        val currentVoice = secureStorage.getRoleRealtimeVoice(roleId)
        val matched = voices.firstOrNull { it.first == currentVoice }
        binding.textRealtimeVoiceDesc.text = "当前：${matched?.second ?: voices.first().second}"
    }

    private fun setupListeners() {
        binding.rowRealtimeVoice.setOnClickListener { showRealtimeVoiceDialog() }
        binding.rowAuthorizedTools.setOnClickListener { openAuthorizedTools() }
        binding.rowChatFiles.setOnClickListener { openChatFiles() }
        binding.rowMemory.setOnClickListener { openMemoryViewer() }
        binding.rowToolHistory.setOnClickListener { openToolHistory() }
        binding.rowToolArtifacts.setOnClickListener { openToolArtifacts() }
        binding.rowClearChat.setOnClickListener { confirmClearChat() }
        binding.rowClearTtsAudio.setOnClickListener { confirmClearTtsAudio() }
        binding.rowClearShortTermMemory.setOnClickListener { confirmClearShortTermMemory() }
        binding.rowClearLogs.setOnClickListener { confirmClearLogs() }
    }

    /**
     * 跳转到长期记忆查看器
     */
    private fun openMemoryViewer() {
        val intent = Intent(
            this,
            com.example.chat.ui.memory.MemoryViewerActivity::class.java
        ).apply {
            putExtra(com.example.chat.ui.memory.MemoryViewerActivity.EXTRA_ROLE_ID, roleId)
            putExtra(com.example.chat.ui.memory.MemoryViewerActivity.EXTRA_ROLE_NAME, roleName)
        }
        startActivity(intent)
    }

    /**
     * 刷新「长期记忆」副标题，展示当前段落数和最后更新时间
     */
    private fun refreshMemoryDesc() {
        lifecycleScope.launch {
            val file = agentMemoryRepository.load(roleId)
            val desc = if (file.sections.isEmpty()) {
                "暂无记忆，agent 在对话中会自动记录"
            } else {
                val time = if (file.lastUpdated > 0) {
                    val sdf = java.text.SimpleDateFormat("yyyy-MM-dd HH:mm", java.util.Locale.getDefault())
                    sdf.format(java.util.Date(file.lastUpdated))
                } else {
                    "未知"
                }
                "共 ${file.sections.size} 个段落 · 更新于 $time"
            }
            binding.textMemoryDesc.text = desc
        }
    }

    /**
     * 刷新「工具执行历史」副标题，展示当前会话的调用/结果/失败计数
     */
    private fun refreshToolStats() {
        if (sessionId.isBlank()) return
        lifecycleScope.launch {
            val stats = jsonlEventStorage.getToolCallStats(sessionId)
            binding.textToolHistoryDesc.text = if (stats.totalEvents == 0) {
                "本会话暂无工具调用"
            } else {
                buildString {
                    append("调用 ${stats.toolCallCount} 次")
                    append(" · 结果 ${stats.toolResultCount} 次")
                    if (stats.errorCount > 0) {
                        append(" · 失败 ${stats.errorCount} 次")
                    }
                    append(" · 点击查看")
                }
            }
        }
    }

    // ==================== 聊天文件 ====================

    /**
     * 跳转到已授权工具管理页（绑定当前角色）
     */
    private fun openAuthorizedTools() {
        val intent = Intent(
            this,
            com.example.chat.ui.chat.AuthorizationManageActivity::class.java
        ).apply {
            putExtra(AuthorizationManageActivity.EXTRA_ROLE_ID, roleId)
            putExtra(EXTRA_ROLE_NAME, roleName)
        }
        startActivity(intent)
    }

    /**
     * 实时刷新"已授权工具"副标题（数量提示）
     */
    private fun observeAuthGrants() {
        lifecycleScope.launch {
            AuthorizationGrantStore.observe(roleId).collect { grants ->
                val count = grants.size
                binding.textAuthorizedToolsDesc.text = when (count) {
                    0 -> "今日暂无授权记录"
                    1 -> "今日 1 项授权 · 点击管理"
                    else -> "今日 $count 项授权 · 点击管理"
                }
            }
        }
    }

    private fun openChatFiles() {
        val intent = Intent(this, com.example.chat.ui.chat.files.ChatFilesActivity::class.java).apply {
            putExtra(com.example.chat.ui.chat.files.ChatFilesActivity.EXTRA_ROLE_ID, roleId)
            putExtra(com.example.chat.ui.chat.files.ChatFilesActivity.EXTRA_ROLE_NAME, roleName)
        }
        startActivity(intent)
    }

    /**
     * 跳转工具执行历史查看器（仅当前 session）
     */
    private fun openToolHistory() {
        val intent = Intent(this, ToolHistoryActivity::class.java).apply {
            putExtra(ToolHistoryActivity.EXTRA_SESSION_ID, sessionId)
            putExtra(ToolHistoryActivity.EXTRA_ROLE_NAME, roleName)
        }
        startActivity(intent)
    }

    /**
     * 跳转工具执行产物管理器（全局 scripts-output 目录）
     */
    private fun openToolArtifacts() {
        val intent = Intent(this, ToolArtifactManagerActivity::class.java)
        startActivity(intent)
    }

    // ==================== 实时语音音色 ====================

    private fun showRealtimeVoiceDialog() {
        val voices = REALTIME_VOICES
        val currentVoice = secureStorage.getRoleRealtimeVoice(roleId)
        val currentIndex = voices.indexOfFirst { it.first == currentVoice }.coerceAtLeast(0)

        ModernDialogHelper.showListDialog(
            context = this,
            title = "「$roleName」的语音音色",
            items = voices.map { it.second }.toTypedArray(),
            selectedIndex = currentIndex
        ) { which ->
            val selected = voices[which]
            secureStorage.storeRoleRealtimeVoice(roleId, selected.first)
            binding.textRealtimeVoiceDesc.text = "当前：${selected.second}"
            ToastTop.show(binding.root, "已设置「$roleName」的语音音色为 ${selected.second}")
        }
    }

    // ==================== 清空各项 ====================

    private fun confirmClearChat() {
        ModernDialogHelper.showConfirmDialog(
            context = this,
            title = "清空聊天记录",
            message = "确定要清空与「$roleName」的聊天记录吗？\n此操作不可撤销。",
            confirmText = "清空"
        ) { runClear(ACTION_CHAT, "已清空与「$roleName」的聊天记录", setResultOk = true) }
    }

    private fun confirmClearTtsAudio() {
        ModernDialogHelper.showConfirmDialog(
            context = this,
            title = "清空 TTS 语音",
            message = "确定要删除当前会话的 TTS 音频缓存吗？\n此操作不可撤销。",
            confirmText = "清空"
        ) { runClear(ACTION_TTS, "已清空当前会话的 TTS 语音") }
    }

    private fun confirmClearShortTermMemory() {
        ModernDialogHelper.showConfirmDialog(
            context = this,
            title = "清空短期记忆",
            message = "确定要清除与「$roleName」的短期记忆吗？\n将清除内存中的对话记录和持久化文件。此操作不可撤销。",
            confirmText = "清空"
        ) { runClear(ACTION_STM, "已清除与「$roleName」的短期记忆") }
    }

    private fun confirmClearLogs() {
        ModernDialogHelper.showConfirmDialog(
            context = this,
            title = "清空日志",
            message = "确定要清空当前会话相关的请求日志吗？\n此操作不可撤销。",
            confirmText = "清空"
        ) { runClear(ACTION_LOGS, "已清空当前会话的日志") }
    }

    private fun runClear(action: Int, successMsg: String, setResultOk: Boolean = false) {
        val cleaner = SessionDataCleaner(
            sessionId = sessionId,
            messageDao = messageDao,
            messageLogDao = chatDatabase.messageLogDao(),
            ttsAudioRecorder = ttsAudioRecorder,
            shortTermMemoryStorage = shortTermMemoryStorage,
            slidingWindowMemory = slidingWindowMemory,
            mcpManager = mcpManager,
            preferencesStorage = preferencesStorage
        )
        lifecycleScope.launch {
            try {
                when (action) {
                    ACTION_CHAT -> cleaner.clearChat()
                    ACTION_TTS -> cleaner.clearTtsAudio()
                    ACTION_STM -> cleaner.clearShortTermMemory()
                    ACTION_LOGS -> cleaner.clearLogs()
                }
                ToastTop.show(binding.root, successMsg)
                if (setResultOk) {
                    setResult(RESULT_OK, Intent().putExtra(EXTRA_SESSION_ID, sessionId))
                    finish()
                }
            } catch (e: Exception) {
                ToastTop.show(binding.root, "操作失败：${e.message ?: e::class.java.simpleName}")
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
