package com.example.chat.core.session

import android.util.Log
import com.example.chat.core.memory.ContextManager
import com.example.chat.core.memory.Message
import com.example.chat.core.memory.MessageType
import com.example.chat.core.memory.Sender
import com.example.chat.core.memory.SlidingWindowMemory
import com.example.chat.core.role.BotRole
import com.example.chat.core.role.RoleManager
import com.example.chat.infra.storage.MessageDao
import com.example.chat.infra.storage.SessionDao
import com.example.chat.infra.storage.SessionEntity
import com.example.chat.ui.chat.ChatUiMessage
import com.example.chat.ui.chat.QuotedMessage
import com.example.chat.ui.chat.VoiceCallCaller
import com.example.chat.ui.chat.VoiceCallMetadata
import com.example.chat.ui.chat.VoiceCallStatus
import com.google.gson.Gson
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.map
import javax.inject.Inject
import javax.inject.Singleton

/**
 * 会话管理器默认实现
 */
@Singleton
class DefaultSessionManager @Inject constructor(
    private val sessionDao: SessionDao,
    private val messageDao: MessageDao,
    private val roleManager: RoleManager,
    private val slidingWindowMemory: SlidingWindowMemory,
    private val contextManager: ContextManager,
    private val gson: Gson
) : SessionManager {

    companion object {
        private const val TAG = "SessionManager"
        // 启动时注入的对话轮数（1轮 = 用户+助手 = 2条消息）
        private const val INITIAL_ROUNDS = 3
    }

    private val _currentSessionId = MutableStateFlow("")
    override val currentSessionId: StateFlow<String> = _currentSessionId.asStateFlow()

    private val _currentRole = MutableStateFlow<BotRole?>(null)
    override val currentRole: StateFlow<BotRole?> = _currentRole.asStateFlow()

    init {
        // 初始化时加载当前角色
        _currentRole.value = roleManager.getActiveRole()
    }

    override suspend fun initializeSessionForRole(roleId: String): Result<String> {
        return try {
            val role = roleManager.getRole(roleId)
            if (role == null) {
                return Result.failure(IllegalArgumentException("Role not found: $roleId"))
            }

            // 查找或创建会话
            var session = sessionDao.getSessionByRole(roleId)
            if (session == null) {
                val newSessionId = java.util.UUID.randomUUID().toString()
                session = SessionEntity(
                    id = newSessionId,
                    title = role.name,
                    createdAt = System.currentTimeMillis(),
                    updatedAt = System.currentTimeMillis(),
                    roleId = roleId
                )
                sessionDao.insertSession(session)
                Log.d(TAG, "Created new session $newSessionId for role $roleId")
            }

            _currentSessionId.value = session.id
            _currentRole.value = role

            // 从数据库加载最近 N 轮对话注入初始化上下文（独立于滑动窗口）
            injectRecentMessagesToInitialContext(session.id)

            Log.d(TAG, "Initialized session ${session.id} for role $roleId")
            Result.success(session.id)
        } catch (e: Exception) {
            Log.e(TAG, "Failed to initialize session for role $roleId", e)
            Result.failure(e)
        }
    }

    /**
     * 从数据库加载最近 N 轮对话注入初始化上下文
     * 1轮 = 用户消息 + 助手回复 = 2条消息
     *
     * 注意：注入到 ContextManager 的初始化上下文，独立于滑动窗口
     * 这样历史消息不会占用滑动窗口空间，不会被新消息挤出
     */
    private suspend fun injectRecentMessagesToInitialContext(sessionId: String) {
        try {
            // 获取最近的消息（最多 INITIAL_ROUNDS * 2 条）
            val maxMessages = INITIAL_ROUNDS * 2
            val recentEntities = messageDao.getRecentMessages(sessionId, maxMessages)

            if (recentEntities.isEmpty()) {
                Log.d(TAG, "No recent messages to inject for session $sessionId")
                return
            }

            // 转换为 Message 对象
            val messages = recentEntities.map { entity ->
                Message(
                    id = entity.id,
                    sessionId = entity.sessionId,
                    sender = if (entity.sender == "USER") Sender.USER else Sender.BOT,
                    type = when (entity.type) {
                        "TEXT" -> MessageType.TEXT
                        "VOICE" -> MessageType.VOICE
                        "IMAGE" -> MessageType.IMAGE
                        "EMOJI" -> MessageType.EMOJI
                        else -> MessageType.MULTI
                    },
                    content = entity.content,
                    timestamp = entity.timestamp
                )
            }

            // 注入到 ContextManager 的初始化上下文（独立于滑动窗口）
            contextManager.setInitialContext(sessionId, messages)

            Log.d(TAG, "Injected ${messages.size} messages to initial context for session $sessionId")
        } catch (e: Exception) {
            Log.e(TAG, "Failed to inject recent messages for session $sessionId", e)
        }
    }

    override suspend fun switchRole(roleId: String): Result<String> {
        return try {
            roleManager.setActiveRole(roleId)
            val role = roleManager.getActiveRole()
            _currentRole.value = role

            if (role != null) {
                initializeSessionForRole(roleId)
            } else {
                Result.failure(IllegalArgumentException("Role not found: $roleId"))
            }
        } catch (e: Exception) {
            Log.e(TAG, "Failed to switch role to $roleId", e)
            Result.failure(e)
        }
    }

    override fun getCurrentRole(): BotRole? {
        return _currentRole.value
    }

    override fun refreshRole() {
        _currentRole.value = roleManager.getActiveRole()
    }

    override suspend fun clearSession(sessionId: String) {
        try {
            // 清除记忆
            slidingWindowMemory.forget(sessionId)
            contextManager.clearContext(sessionId)

            // 清除数据库中的消息
            messageDao.deleteMessagesBySession(sessionId)

            Log.d(TAG, "Cleared session $sessionId")
        } catch (e: Exception) {
            Log.e(TAG, "Failed to clear session $sessionId", e)
        }
    }

    override fun observeMessages(sessionId: String): Flow<List<ChatUiMessage>> {
        return messageDao.getMessagesBySession(sessionId).map { entities ->
            entities.map { entity ->
                val metadata = extractMetadataFromJson(entity.metadataJson)
                val quotedMessage = extractQuotedMessage(metadata)
                val voiceCallMetadata = extractVoiceCallMetadata(entity.type, metadata)
                val audioFilePath = metadata["audioFilePath"]
                val audioDuration = metadata["audioDuration"]?.toIntOrNull() ?: 0
                val isAudioLoading = metadata["isAudioLoading"] == "true"
                ChatUiMessage(
                    id = entity.id,
                    sender = if (entity.sender == "USER") Sender.USER else Sender.BOT,
                    type = entity.type,
                    content = entity.content,
                    timestamp = entity.timestamp,
                    imageUrl = metadata["imageUrl"],
                    localImageUri = metadata["localImageUri"],
                    hideTextInBubble = metadata["hideTextInBubble"] == "true",
                    quotedMessage = quotedMessage,
                    logMessageId = metadata["logMessageId"],  // 读取 logMessageId 用于日志关联
                    voiceCallMetadata = voiceCallMetadata,
                    audioFilePath = audioFilePath,  // 读取音频文件路径
                    audioDuration = audioDuration,  // 读取音频时长
                    isAudioLoading = isAudioLoading  // 读取加载状态
                )
            }
        }
    }

    /**
     * 从元数据中提取语音通话元数据
     */
    private fun extractVoiceCallMetadata(type: String, metadata: Map<String, String>): VoiceCallMetadata? {
        if (type != "VOICE_CALL") return null

        val durationSeconds = metadata["voiceCallDuration"]?.toIntOrNull() ?: 0
        val status = metadata["voiceCallStatus"]?.let {
            try { VoiceCallStatus.valueOf(it) } catch (e: Exception) { VoiceCallStatus.COMPLETED }
        } ?: VoiceCallStatus.COMPLETED
        val caller = metadata["voiceCallCaller"]?.let {
            try { VoiceCallCaller.valueOf(it) } catch (e: Exception) { VoiceCallCaller.USER }
        } ?: VoiceCallCaller.USER

        return VoiceCallMetadata(
            durationSeconds = durationSeconds,
            status = status,
            caller = caller
        )
    }

    /**
     * 从元数据中提取引用消息
     */
    private fun extractQuotedMessage(metadata: Map<String, String>): QuotedMessage? {
        val quotedMessageId = metadata["quotedMessageId"] ?: return null
        val quotedSender = metadata["quotedSender"] ?: return null
        val quotedContent = metadata["quotedContent"] ?: return null
        val quotedIsImage = metadata["quotedIsImage"] == "true"
        val quotedImageUrl = metadata["quotedImageUrl"]
        val quotedImageBase64 = metadata["quotedImageBase64"]
        return QuotedMessage(
            messageId = quotedMessageId,
            sender = quotedSender,
            content = quotedContent,
            isImage = quotedIsImage,
            imageUrl = quotedImageUrl,
            imageBase64 = quotedImageBase64
        )
    }

    override fun listRoles(): List<BotRole> {
        return roleManager.listRoles()
    }

    override fun listOfficialAccounts(): List<BotRole> {
        return roleManager.listOfficialAccounts()
    }

    // ==================== 草稿功能 ====================

    override suspend fun saveDraft(sessionId: String, draftText: String) {
        try {
            sessionDao.updateDraft(sessionId, draftText.ifBlank { null })
            Log.d(TAG, "Saved draft for session $sessionId: ${draftText.take(20)}...")
        } catch (e: Exception) {
            Log.e(TAG, "Failed to save draft for session $sessionId", e)
        }
    }

    override suspend fun getDraft(sessionId: String): String? {
        return try {
            sessionDao.getDraft(sessionId)
        } catch (e: Exception) {
            Log.e(TAG, "Failed to get draft for session $sessionId", e)
            null
        }
    }

    override suspend fun getDraftByRole(roleId: String): String? {
        return try {
            val session = sessionDao.getSessionByRole(roleId)
            if (session != null) {
                sessionDao.getDraft(session.id)
            } else {
                null
            }
        } catch (e: Exception) {
            Log.e(TAG, "Failed to get draft for role $roleId", e)
            null
        }
    }

    /**
     * 从 JSON 提取元数据
     */
    private fun extractMetadataFromJson(metadataJson: String?): Map<String, String> {
        if (metadataJson.isNullOrBlank()) return emptyMap()
        return try {
            @Suppress("UNCHECKED_CAST")
            val map = gson.fromJson(metadataJson, Map::class.java) as Map<String, Any>
            map.mapValues { it.value?.toString() ?: "" }
        } catch (e: Exception) {
            emptyMap()
        }
    }
}