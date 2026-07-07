package com.example.chat.ui.chat.session

import com.example.chat.core.memory.SlidingWindowMemory
import com.example.chat.core.protocol.MCPManager
import com.example.chat.infra.cache.ShortTermMemoryStorage
import com.example.chat.infra.storage.MessageDao
import com.example.chat.infra.storage.MessageLogDao
import com.example.chat.infra.storage.PreferencesStorage
import com.example.chat.infra.tts.TTSAudioRecorder
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * 按 sessionId 清理单个会话的数据
 *
 * 纯逻辑类，不依赖 Activity，Activity 只负责 UI 与二次确认。
 * 调用前需保证 [sessionId] 非空。
 */
class SessionDataCleaner(
    private val sessionId: String,
    private val messageDao: MessageDao,
    private val messageLogDao: MessageLogDao,
    private val ttsAudioRecorder: TTSAudioRecorder,
    private val shortTermMemoryStorage: ShortTermMemoryStorage,
    private val slidingWindowMemory: SlidingWindowMemory?,
    private val mcpManager: MCPManager?,
    private val preferencesStorage: PreferencesStorage? = null
) {

    /**
     * 清空聊天记录：删除 messages 表中该 session 的所有消息 + 持久化短期记忆文件 + MCP Apps UI 缓存
     */
    suspend fun clearChat(): ClearResult = withContext(Dispatchers.IO) {
        messageDao.deleteMessagesBySession(sessionId)
        shortTermMemoryStorage.deleteSessionFile(sessionId)
        // 防止 MCP App UI 缓存滞留到下次会话
        mcpManager?.uiCache?.clear()
        ClearResult(messageCount = 0)
    }

    /**
     * 清空 TTS 语音：按 sessionId 删除 tts_audio 目录下的 wav 文件
     */
    suspend fun clearTtsAudio(): ClearResult = withContext(Dispatchers.IO) {
        val deleted = ttsAudioRecorder.deleteAudioBySessionId(sessionId)
        ClearResult(audioCount = deleted)
    }

    /**
     * 清空短期记忆：内存中 forget + 持久化文件删除
     */
    suspend fun clearShortTermMemory(): ClearResult = withContext(Dispatchers.IO) {
        slidingWindowMemory?.forget(sessionId)
        shortTermMemoryStorage.deleteSessionFile(sessionId)
        // 清除短期记忆时同步清零 token 用量
        preferencesStorage?.orchestratorTokensUsed = 0
        ClearResult()
    }

    /**
     * 清空与该会话相关的请求日志
     * message_logs 表不直接持 sessionId，先取该 session 的所有 messageId 再逐个删除
     */
    suspend fun clearLogs(): ClearResult = withContext(Dispatchers.IO) {
        val messages = messageDao.getRecentMessages(sessionId, limit = Int.MAX_VALUE)
        var deleted = 0
        messages.forEach { msg ->
            messageLogDao.deleteLogsByMessage(msg.id)
            deleted++
        }
        ClearResult(logCount = deleted)
    }

    /**
     * 清理结果摘要（仅用于 toast / 调试，不影响行为）
     */
    data class ClearResult(
        val messageCount: Int = 0,
        val audioCount: Int = 0,
        val logCount: Int = 0
    )
}
