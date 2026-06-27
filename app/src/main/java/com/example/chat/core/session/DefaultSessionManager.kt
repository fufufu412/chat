package com.example.chat.core.session

import android.util.Log
import com.example.chat.core.agent.humanassist.HumanAssistManager
import com.example.chat.core.agent.tool.ToolCircuitBreaker
import com.example.chat.core.memory.ContextManager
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
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.launch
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
    private val toolCircuitBreaker: ToolCircuitBreaker,
    private val gson: Gson
) : SessionManager {

    companion object {
        private const val TAG = "SessionManager"
    }

    /** 用于异步清理过期 MCP_APP 消息的协程作用域 */
    private val cleanupScope = CoroutineScope(Dispatchers.Default + SupervisorJob())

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
                ?: return Result.failure(IllegalArgumentException("Role not found: $roleId"))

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

            Log.d(TAG, "Initialized session ${session.id} for role $roleId")
            Result.success(session.id)
        } catch (e: Exception) {
            Log.e(TAG, "Failed to initialize session for role $roleId", e)
            Result.failure(e)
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

            // 清除全局单例中该 session 的状态
            HumanAssistManager.resetSession(sessionId)
            toolCircuitBreaker.resetSession(sessionId)

            // 清除数据库中的消息
            messageDao.deleteMessagesBySession(sessionId)

            Log.d(TAG, "Cleared session $sessionId")
        } catch (e: Exception) {
            Log.e(TAG, "Failed to clear session $sessionId", e)
        }
    }

    override fun observeMessages(sessionId: String): Flow<List<ChatUiMessage>> {
        return messageDao.getMessagesBySession(sessionId).map { entities ->
            val now = System.currentTimeMillis()
            val expiredIds = mutableListOf<String>()
            val messages = entities.mapNotNull { entity ->
                val metadata = extractMetadataFromJson(entity.metadataJson)
                // MCP App TTL 过期检测：过期的 MCP_APP 消息不加载到 UI，并收集 ID 用于异步删除
                if (entity.type == "MCP_APP") {
                    val ttlExpiresAt = metadata["mcpAppTtlExpiresAt"]?.toLongOrNull() ?: 0L
                    if (ttlExpiresAt > 0 && now > ttlExpiresAt) {
                        expiredIds.add(entity.id)
                        return@mapNotNull null
                    }
                }
                val quotedMessage = extractQuotedMessage(metadata)
                val voiceCallMetadata = extractVoiceCallMetadata(entity.type, metadata)
                val audioFilePath = metadata["audioFilePath"]
                val audioDuration = metadata["audioDuration"]?.toIntOrNull() ?: 0
                val isAudioLoading = metadata["isAudioLoading"] == "true"
                // 读取 MCP App 信息
                val mcpAppUri = metadata["mcpAppUri"]
                val mcpAppServerId = metadata["mcpAppServerId"]
                val mcpAppToolName = metadata["mcpAppToolName"]
                val mcpAppTtlExpiresAt = metadata["mcpAppTtlExpiresAt"]?.toLongOrNull() ?: 0L
                // 读取文件消息信息
                val filePath = metadata["filePath"]
                val fileName = metadata["fileName"]
                val fileType = metadata["fileType"]
                val fileSize = metadata["fileSize"]?.toLongOrNull() ?: 0L
                // 读取撤回状态
                val isRevoked = metadata["isRevoked"] == "true"
                // 读取图片 URI 列表（多图支持）
                val imageUris = try {
                    metadata["imageUris"]?.let { json ->
                        @Suppress("UNCHECKED_CAST")
                        gson.fromJson(json, List::class.java) as List<String>
                    } ?: emptyList()
                } catch (e: Exception) {
                    emptyList()
                }
                ChatUiMessage(
                    id = entity.id,
                    sender = if (entity.sender == "USER") Sender.USER else Sender.BOT,
                    type = entity.type,
                    content = entity.content,
                    timestamp = entity.timestamp,
                    imageUrl = metadata["imageUrl"],
                    localImageUri = metadata["localImageUri"],
                    imageUris = imageUris,  // 加载所有图片 URI
                    hideTextInBubble = metadata["hideTextInBubble"] == "true",
                    quotedMessage = quotedMessage,
                    logMessageId = metadata["logMessageId"],  // 读取 logMessageId 用于日志关联
                    voiceCallMetadata = voiceCallMetadata,
                    audioFilePath = audioFilePath,  // 读取音频文件路径
                    audioDuration = audioDuration,  // 读取音频时长
                    isAudioLoading = isAudioLoading,  // 读取加载状态
                    mcpAppUri = mcpAppUri,  // 读取 MCP App URI
                    mcpAppServerId = mcpAppServerId,  // 读取 MCP App Server ID
                    mcpAppToolName = mcpAppToolName,  // 读取 MCP App Tool Name
                    mcpAppTtlExpiresAt = mcpAppTtlExpiresAt,  // 读取 MCP App TTL 过期时间
                    filePath = filePath,  // 读取文件路径
                    fileName = fileName,  // 读取文件名
                    fileType = fileType,  // 读取文件类型
                    fileSize = fileSize,   // 读取文件大小
                    isRevoked = isRevoked  // 读取撤回状态
                )
            }
            // 异步删除过期的 MCP_APP 消息，避免残留累积
            if (expiredIds.isNotEmpty()) {
                cleanupScope.launch(Dispatchers.IO) {
                    expiredIds.forEach { id -> messageDao.deleteMessageById(id) }
                    Log.d(TAG, "Cleaned up ${expiredIds.size} expired MCP_APP messages")
                }
            }
            messages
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