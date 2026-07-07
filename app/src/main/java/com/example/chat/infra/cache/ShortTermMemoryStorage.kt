package com.example.chat.infra.cache

import android.content.Context
import android.util.Log
import com.example.chat.core.memory.Message
import com.example.chat.core.memory.MessageType
import com.example.chat.core.memory.Sender
import com.google.gson.Gson
import com.google.gson.annotations.SerializedName
import com.google.gson.reflect.TypeToken
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import javax.inject.Inject
import javax.inject.Singleton

/**
 * 短期记忆持久化存储
 *
 * 使用 JSON 文件存储滑动窗口记忆，支持应用重启后恢复
 *
 * 存储格式：
 * - 文件路径: files/short_term_memory/{sessionId}.json
 * - 每个会话一个文件，存储最近的消息列表
 *
 * 安全限制：
 * - 每个会话最多 50 轮对话（100 条消息）
 * - 最多保存 20 个会话文件
 * - 超过 7 天的会话自动清理
 */
@Singleton
class ShortTermMemoryStorage @Inject constructor(
    @ApplicationContext private val context: Context,
    private val gson: Gson
) {
    companion object {
        private const val TAG = "ShortTermMemoryStorage"
        private const val MEMORY_DIR = "short_term_memory"
        private const val LOCATION_FILE = "location_cache.json"

        // 每个会话最多 50 轮对话（100 条消息，用户+助手各50条）
        private const val MAX_MESSAGES_PER_SESSION = 100

        // 最多保存的会话文件数量
        private const val MAX_SESSION_FILES = 20

        // 会话文件过期天数
        private const val SESSION_EXPIRY_DAYS = 7
    }

    private val memoryDir: File = File(context.filesDir, MEMORY_DIR)

    init {
        if (!memoryDir.exists()) {
            memoryDir.mkdirs()
        }
    }

    /**
     * 保存会话消息到文件
     * 自动限制消息数量和会话文件数量
     */
    suspend fun saveMessages(sessionId: String, messages: List<Message>) = withContext(Dispatchers.IO) {
        if (messages.isEmpty()) {
            // 如果消息为空，删除文件
            deleteSessionFile(sessionId)
            return@withContext
        }

        try {
            // 检查并清理会话文件数量
            cleanupSessionFilesIfNeeded()

            val file = getSessionFile(sessionId)
            // 只保存最近的消息（限制数量）
            val messagesToSave = messages.takeLast(MAX_MESSAGES_PER_SESSION)
            val json = gson.toJson(messagesToSave.map { it.toDto() })
            file.writeText(json)
            Log.d(TAG, "Saved ${messagesToSave.size} messages for session $sessionId")
        } catch (e: Exception) {
            Log.e(TAG, "Failed to save messages for session $sessionId", e)
        }
    }

    /**
     * 加载会话消息
     */
    suspend fun loadMessages(sessionId: String): List<Message> = withContext(Dispatchers.IO) {
        try {
            val file = getSessionFile(sessionId)
            if (!file.exists()) {
                return@withContext emptyList()
            }

            val json = file.readText()
            val dtos: List<MessageDto> = gson.fromJson(json, object : TypeToken<List<MessageDto>>() {}.type)
            val messages = dtos.map { it.toMessage() }
            // 加载时也限制数量，防止历史数据过多
            val limitedMessages = messages.takeLast(MAX_MESSAGES_PER_SESSION)
            Log.d(TAG, "Loaded ${limitedMessages.size} messages for session $sessionId")
            limitedMessages
        } catch (e: Exception) {
            Log.e(TAG, "Failed to load messages for session $sessionId", e)
            emptyList()
        }
    }

    /**
     * 删除会话文件
     */
    suspend fun deleteSessionFile(sessionId: String) = withContext(Dispatchers.IO) {
        try {
            val file = getSessionFile(sessionId)
            if (file.exists()) {
                file.delete()
                Log.d(TAG, "Deleted memory file for session $sessionId")
            }
        } catch (e: Exception) {
            Log.e(TAG, "Failed to delete session file", e)
        }
    }

    /**
     * 清除所有短期记忆
     */
    suspend fun clearAll() = withContext(Dispatchers.IO) {
        try {
            memoryDir.listFiles()?.forEach { it.delete() }
            Log.d(TAG, "Cleared all short term memory")
        } catch (e: Exception) {
            Log.e(TAG, "Failed to clear all memory", e)
        }
    }

    /**
     * 获取所有会话ID
     */
    suspend fun getAllSessionIds(): List<String> = withContext(Dispatchers.IO) {
        memoryDir.listFiles()
            ?.filter { it.extension == "json" && it.nameWithoutExtension != "location_cache" }
            ?.map { it.nameWithoutExtension }
            ?: emptyList()
    }

    /**
     * 获取会话文件数量
     */
    suspend fun getSessionFileCount(): Int = withContext(Dispatchers.IO) {
        memoryDir.listFiles()
            ?.count { it.extension == "json" && it.nameWithoutExtension != "location_cache" }
            ?: 0
    }

    /**
     * 清理过期的会话文件（超过指定天数）
     */
    suspend fun cleanupExpiredSessions() = withContext(Dispatchers.IO) {
        val cutoffTime = System.currentTimeMillis() - (SESSION_EXPIRY_DAYS * 24 * 60 * 60 * 1000L)
        var deletedCount = 0
        memoryDir.listFiles()
            ?.filter { it.extension == "json" && it.nameWithoutExtension != "location_cache" }
            ?.forEach { file ->
                if (file.lastModified() < cutoffTime) {
                    file.delete()
                    deletedCount++
                    Log.d(TAG, "Deleted expired session file: ${file.name}")
                }
            }
        if (deletedCount > 0) {
            Log.i(TAG, "Cleaned up $deletedCount expired session files")
        }
    }

    /**
     * 检查并清理会话文件数量
     * 当文件数量超过限制时，删除最旧的文件
     */
    private fun cleanupSessionFilesIfNeeded() {
        val files = memoryDir.listFiles()
            ?.filter { it.extension == "json" && it.nameWithoutExtension != "location_cache" }
            ?.sortedBy { it.lastModified() }
            ?: return

        if (files.size >= MAX_SESSION_FILES) {
            // 删除最旧的文件，保留 MAX_SESSION_FILES - 1 个
            val toDelete = files.take(files.size - MAX_SESSION_FILES + 1)
            toDelete.forEach { file ->
                file.delete()
                Log.d(TAG, "Deleted old session file to maintain limit: ${file.name}")
            }
        }
    }

    private fun getSessionFile(sessionId: String): File {
        // 使用安全的文件名（替换特殊字符）
        val safeName = sessionId.replace("[^a-zA-Z0-9._-]".toRegex(), "_")
        return File(memoryDir, "$safeName.json")
    }

    // ========== 位置缓存持久化 ==========

    /**
     * 保存位置缓存
     */
    suspend fun saveLocation(locationDto: LocationDto) = withContext(Dispatchers.IO) {
        try {
            val file = File(context.filesDir, LOCATION_FILE)
            val json = gson.toJson(locationDto)
            file.writeText(json)
            Log.d(TAG, "Saved location cache")
        } catch (e: Exception) {
            Log.e(TAG, "Failed to save location cache", e)
        }
    }

    /**
     * 加载位置缓存
     */
    suspend fun loadLocation(): LocationDto? = withContext(Dispatchers.IO) {
        try {
            val file = File(context.filesDir, LOCATION_FILE)
            if (!file.exists()) {
                return@withContext null
            }
            val json = file.readText()
            gson.fromJson(json, LocationDto::class.java)
        } catch (e: Exception) {
            Log.e(TAG, "Failed to load location cache", e)
            null
        }
    }

    /**
     * 清除位置缓存
     */
    suspend fun clearLocation() = withContext(Dispatchers.IO) {
        try {
            val file = File(context.filesDir, LOCATION_FILE)
            if (file.exists()) {
                file.delete()
                Log.d(TAG, "Cleared location cache")
            }
        } catch (e: Exception) {
            Log.e(TAG, "Failed to clear location cache", e)
        }
    }
}

/**
 * 消息 DTO（用于序列化）
 *
 * P0 扩展:增加 toolCalls / toolCallId 字段,支持 tool_call 历史持久化。
 * 默认值为 null/empty,旧 JSON 文件不含这些字段也能正常反序列化（向后兼容）。
 */
data class MessageDto(
    val id: String,
    val sessionId: String,
    val sender: String,
    val type: String,
    val content: String,
    val timestamp: Long,
    val metadata: Map<String, Any>? = null,
    @SerializedName("tool_calls") val toolCalls: List<com.example.chat.core.protocol.ToolCall>? = null,
    @SerializedName("tool_call_id") val toolCallId: String? = null
)

/**
 * 位置 DTO（用于序列化）
 */
data class LocationDto(
    val latitude: Double,
    val longitude: Double,
    val address: String?,
    val city: String?,
    val timestamp: Long = System.currentTimeMillis()
)

// 扩展函数：Message <-> MessageDto
fun Message.toDto(): MessageDto = MessageDto(
    id = id,
    sessionId = sessionId,
    sender = sender.name,
    type = type.name,
    content = content,
    timestamp = timestamp,
    metadata = metadata.ifEmpty { null },
    toolCalls = toolCalls.takeIf { it.isNotEmpty() },
    toolCallId = toolCallId
)

fun MessageDto.toMessage(): Message = Message(
    id = id,
    sessionId = sessionId,
    sender = runCatching { Sender.valueOf(sender) }.getOrDefault(Sender.USER),
    type = MessageType.valueOf(type),
    content = content,
    timestamp = timestamp,
    metadata = metadata ?: emptyMap(),
    toolCalls = toolCalls ?: emptyList(),
    toolCallId = toolCallId
)
