package com.example.chat.ui.settings.helpers

import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import com.example.chat.R
import com.example.chat.core.memory.SlidingWindowMemory
import com.example.chat.core.protocol.MCPManager
import com.example.chat.core.role.RoleManager
import com.example.chat.infra.cache.ShortTermMemoryStorage
import com.example.chat.infra.storage.ChatDatabase
import com.example.chat.infra.storage.MessageDao
import com.example.chat.infra.storage.SessionDao
import com.example.chat.infra.storage.SessionEntity
import com.example.chat.infra.tts.TTSAudioRecorder
import com.example.chat.ui.components.ModernDialogHelper
import com.example.chat.ui.common.UiNotifier
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

/**
 * 数据管理 Helper
 * 负责管理数据清除操作
 */
class DataManagementHelper(
    private val activity: AppCompatActivity,
    private val chatDatabase: ChatDatabase,
    private val messageDao: MessageDao,
    private val sessionDao: SessionDao,
    private val roleManager: RoleManager,
    private val ttsAudioRecorder: TTSAudioRecorder? = null,
    private val shortTermMemoryStorage: ShortTermMemoryStorage? = null,
    private val slidingWindowMemory: SlidingWindowMemory? = null,
    private val mcpManager: MCPManager? = null
) {
    /**
     * 显示清除聊天记录弹窗
     */
    fun showClearChatDialog() {
        activity.lifecycleScope.launch {
            val sessions = sessionDao.getAllSessions()
            sessions.collect { sessionList ->
                if (sessionList.isEmpty()) {
                    activity.runOnUiThread {
                        if (!activity.isFinishing && !activity.isDestroyed) {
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

                    activity.runOnUiThread {
                        if (!activity.isFinishing && !activity.isDestroyed) {
                            showClearChatSelectionDialog(sessionItems)
                        }
                    }
                }
            }
        }
    }

    /**
     * 显示清除日志弹窗
     */
    fun showClearLogsDialog() {
        ModernDialogHelper.showConfirmDialog(
            context = activity,
            title = "清除日志",
            message = "确定要清除所有 HTTP 请求日志吗？此操作不可撤销。",
            confirmText = "清除"
        ) {
            activity.lifecycleScope.launch(Dispatchers.Main) {
                chatDatabase.messageLogDao().deleteAllLogs()
                showToast("已清除所有日志")
            }
        }
    }

    /**
     * 显示 TTS 音频管理弹窗
     */
    fun showTTSAudioManagementDialog() {
        val fileCount = ttsAudioRecorder?.getAudioFileCount() ?: 0
        val totalSize = ttsAudioRecorder?.getAudioFilesTotalSize() ?: 0L
        val sizeInMB = String.format("%.2f", totalSize / (1024.0 * 1024.0))

        ModernDialogHelper.showListDialog(
            context = activity,
            title = "TTS 音频管理 (当前 $fileCount 条，${sizeInMB}MB)",
            items = arrayOf("立即清理所有音频")
        ) { which ->
            when (which) {
                0 -> showConfirmClearAllTTSAudio()
            }
        }
    }

    /**
     * 显示清除短期记忆弹窗
     */
    fun showClearShortTermMemoryDialog() {
        activity.lifecycleScope.launch {
            val sessions = sessionDao.getAllSessions()
            sessions.collect { sessionList ->
                if (sessionList.isEmpty()) {
                    activity.runOnUiThread {
                        if (!activity.isFinishing && !activity.isDestroyed) {
                            showToast("没有短期记忆可清除")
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

                    activity.runOnUiThread {
                        if (!activity.isFinishing && !activity.isDestroyed) {
                            showClearShortTermMemorySelectionDialog(sessionItems)
                        }
                    }
                }
            }
        }
    }

    // ==================== 私有方法 ====================

    private fun showClearChatSelectionDialog(sessionItems: List<SessionItem>) {
        if (activity.isFinishing || activity.isDestroyed) return

        if (sessionItems.isEmpty()) {
            showToast("没有聊天记录可清除")
            return
        }

        val items = sessionItems.map { "${it.roleName} (${it.session.title ?: "默认会话"})" }.toTypedArray()

        ModernDialogHelper.showListDialog(
            context = activity,
            title = "选择要清除的聊天",
            items = items
        ) { which ->
            val selected = sessionItems[which]
            showConfirmClearChat(selected)
        }
    }

    private fun showConfirmClearChat(item: SessionItem) {
        if (activity.isFinishing || activity.isDestroyed) return

        ModernDialogHelper.showConfirmDialog(
            context = activity,
            title = "确认清除",
            message = "确定要清除与「${item.roleName}」的聊天记录吗？此操作不可撤销。",
            confirmText = "清除"
        ) {
            activity.lifecycleScope.launch(Dispatchers.Main) {
                val sessionId = item.session.id
                // 删除数据库中的消息
                messageDao.deleteMessagesBySession(sessionId)
                // 删除短期记忆文件
                shortTermMemoryStorage?.deleteSessionFile(sessionId)
                // 清除 MCP Apps UI 缓存（清空所有缓存，防止缓存滞留）
                mcpManager?.uiCache?.clear()
                showToast("已清除与「${item.roleName}」的聊天记录")
            }
        }
    }

    private fun showConfirmClearAllTTSAudio() {
        if (activity.isFinishing || activity.isDestroyed) return

        ModernDialogHelper.showConfirmDialog(
            context = activity,
            title = "确认清理",
            message = "确定要清理所有 TTS 音频文件吗？此操作不可撤销。",
            confirmText = "清理"
        ) {
            ttsAudioRecorder?.clearAllFiles()
            showToast("已清理所有 TTS 音频文件")
        }
    }

    private fun showClearShortTermMemorySelectionDialog(sessionItems: List<SessionItem>) {
        if (activity.isFinishing || activity.isDestroyed) return

        if (sessionItems.isEmpty()) {
            showToast("没有短期记忆可清除")
            return
        }

        val items = sessionItems.map { "${it.roleName} (${it.session.title ?: "默认会话"})" }.toTypedArray()

        ModernDialogHelper.showListDialog(
            context = activity,
            title = "选择要清除短期记忆的角色",
            items = items
        ) { which ->
            val selected = sessionItems[which]
            showConfirmClearShortTermMemory(selected)
        }
    }

    private fun showConfirmClearShortTermMemory(item: SessionItem) {
        if (activity.isFinishing || activity.isDestroyed) return

        ModernDialogHelper.showConfirmDialog(
            context = activity,
            title = "确认清除",
            message = "确定要清除与「${item.roleName}」的短期记忆吗？\n将清除内存中的对话记录和持久化文件。此操作不可撤销。",
            confirmText = "清除"
        ) {
            activity.lifecycleScope.launch(Dispatchers.Main) {
                val sessionId = item.session.id
                // 清除内存中的短期记忆
                slidingWindowMemory?.forget(sessionId)
                // 删除持久化文件
                shortTermMemoryStorage?.deleteSessionFile(sessionId)
                showToast("已清除与「${item.roleName}」的短期记忆")
            }
        }
    }

    private fun showToast(message: String) {
        UiNotifier.info(activity.findViewById(android.R.id.content), message)
    }

    /**
     * 会话项数据类
     */
    private data class SessionItem(
        val session: SessionEntity,
        val roleName: String
    )
}