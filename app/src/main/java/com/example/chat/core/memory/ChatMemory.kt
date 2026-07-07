package com.example.chat.core.memory

import android.util.Log
import com.example.chat.infra.cache.ShortTermMemoryStorage
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import java.lang.ref.WeakReference
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Chat memory interface for conversation history management
 */
interface ChatMemory {
    fun remember(message: Message)
    fun recall(query: String, limit: Int = 20): List<Message>
    fun forget(sessionId: String)
    fun gc()
    fun markMessageRevoked(sessionId: String, messageId: String)
}

/**
 * Message in conversation
 *
 * P0 扩展：增加 toolCalls / toolCallId 字段,支持 tool_call 历史持久化。
 * 旧字段含义不变,新字段有默认值,向后兼容。
 */
data class Message(
    val id: String,
    val sessionId: String,
    val sender: Sender,
    val type: MessageType,
    val content: String,
    val timestamp: Long = System.currentTimeMillis(),
    val metadata: Map<String, Any> = emptyMap(),
    /** assistant 消息携带的 tool_calls(仅 role=assistant 时有效) */
    val toolCalls: List<com.example.chat.core.protocol.ToolCall> = emptyList(),
    /** tool 响应消息对应的 tool_call id(仅 role=tool 时有效) */
    val toolCallId: String? = null
)

/**
 * P0 扩展：增加 TOOL / SYSTEM 枚举值,支持 tool_call 历史持久化与 system prompt 重建。
 * 旧值含义不变,新值向后兼容。
 */
enum class Sender {
    USER,
    BOT,
    TYPING,
    TOOL,
    SYSTEM
}

enum class MessageType {
    TEXT,
    VOICE,
    IMAGE,
    EMOJI,
    MULTI
}

/**
 * Sliding window memory implementation with LRU eviction
 * Uses ArrayDeque for O(1) add/remove at head
 *
 * 支持持久化存储，应用重启后可恢复短期记忆
 */
@Singleton
class SlidingWindowMemory @Inject constructor(
    private val storage: ShortTermMemoryStorage
) : ChatMemory {

    companion object {
        private const val TAG = "SlidingWindowMemory"
    }

    private val maxWindowSize: Int = 30
    private val maxTotalSize: Int = 1500

    // Session ID -> Messages (using ArrayDeque-like LinkedList)
    private val sessionMessages = ConcurrentHashMap<String, ArrayList<Message>>()

    // LRU cache for recent access (WeakReference to allow GC)
    private val recentAccess = ConcurrentHashMap<String, WeakReference<List<Message>>>()

    // Memory statistics
    private val totalMessages = AtomicLong(0)

    // 已加载的会话集合
    private val loadedSessions = ConcurrentHashMap.newKeySet<String>()

    // 协程作用域用于后台保存
    private val ioScope = CoroutineScope(Dispatchers.IO)

    /**
     * 从持久化存储加载会话消息
     * 通常在进入聊天页面时调用
     */
    suspend fun loadSession(sessionId: String): List<Message> {
        if (loadedSessions.contains(sessionId)) {
            return getRecentMessages(sessionId)
        }

        val messages = storage.loadMessages(sessionId)
        if (messages.isNotEmpty()) {
            val list = sessionMessages.computeIfAbsent(sessionId) {
                ArrayList(maxWindowSize)
            }
            synchronized(list) {
                list.clear()
                list.addAll(messages)
            }
            loadedSessions.add(sessionId)
            Log.d(TAG, "Loaded ${messages.size} messages from storage for session $sessionId")
        }

        return messages
    }

    /**
     * 保存会话消息到持久化存储
     */
    suspend fun saveSession(sessionId: String) {
        val messages = sessionMessages[sessionId] ?: return
        val messagesCopy: List<Message>
        synchronized(messages) {
            messagesCopy = messages.toList()
        }
        storage.saveMessages(sessionId, messagesCopy)
    }

    /**
     * 保存所有会话到持久化存储
     */
    suspend fun saveAll() {
        sessionMessages.forEach { (sessionId, messages) ->
            val messagesCopy: List<Message>
            synchronized(messages) {
                messagesCopy = messages.toList()
            }
            storage.saveMessages(sessionId, messagesCopy)
        }
        Log.d(TAG, "Saved all ${sessionMessages.size} sessions to storage")
    }

    override fun remember(message: Message) {
        val messages = sessionMessages.computeIfAbsent(message.sessionId) {
            ArrayList(maxWindowSize)
        }

        synchronized(messages) {
            messages.add(message)

            // Evict old messages if over window size
            while (messages.size > maxWindowSize) {
                messages.removeAt(0)
            }

            // Global eviction if over max size
            if (totalMessages.incrementAndGet() > maxTotalSize.toLong()) {
                evictOldSessions()
            }
        }

        // Clear related cache
        recentAccess.remove(message.sessionId)

        // 异步保存到持久化存储
        ioScope.launch {
            storage.saveMessages(message.sessionId, messages.toList())
        }
    }

    override fun recall(query: String, limit: Int): List<Message> {
        // Find session with this query (simple implementation)
        for ((sessionId, messages) in sessionMessages) {
            if (messages.any { it.content.contains(query, ignoreCase = true) }) {
                return getRecentMessages(sessionId, limit)
            }
        }
        return emptyList()
    }

    fun getRecentMessages(sessionId: String, limit: Int = 20): List<Message> {
        // Check cache first
        recentAccess[sessionId]?.get()?.let { cached ->
            val result = cached.take(limit)
            // Deduplicate by message id
            return result.distinctBy { it.id }
        }

        val messages = sessionMessages[sessionId] ?: return emptyList()
        synchronized(messages) {
            val result = messages.takeLast(limit).distinctBy { it.id }.toList()
            // Cache with weak reference
            recentAccess[sessionId] = WeakReference(result)
            return result
        }
    }

    fun getOrCreateSession(sessionId: String): List<Message> {
        return sessionMessages.computeIfAbsent(sessionId) {
            ArrayList(maxWindowSize)
        }
    }

    /**
     * 获取最老的 N 条消息（用于长期记忆提取）
     */
    fun getOldestMessages(sessionId: String, limit: Int = 5): List<Message> {
        val messages = sessionMessages[sessionId] ?: return emptyList()
        synchronized(messages) {
            return messages.take(limit).toList()
        }
    }

    /**
     * 获取当前窗口大小
     */
    fun getWindowSize(sessionId: String): Int {
        val messages = sessionMessages[sessionId] ?: return 0
        synchronized(messages) {
            return messages.size
        }
    }

    /**
     * 判断窗口是否即将溢出（达到阈值）
     */
    fun isWindowNearlyFull(sessionId: String, threshold: Int = 45): Boolean {
        return getWindowSize(sessionId) >= threshold
    }

    override fun forget(sessionId: String) {
        sessionMessages.remove(sessionId)
        recentAccess.remove(sessionId)
        loadedSessions.remove(sessionId)

        // 删除持久化文件
        ioScope.launch {
            storage.deleteSessionFile(sessionId)
        }
    }

    /**
     * 标记消息为已撤回（从 LLM 上下文中排除）
     */
    override fun markMessageRevoked(sessionId: String, messageId: String) {
        val messages = sessionMessages[sessionId] ?: return
        synchronized(messages) {
            val index = messages.indexOfFirst { it.id == messageId }
            if (index >= 0) {
                val existing = messages[index]
                messages[index] = existing.copy(
                    content = "你撤回了一条消息",
                    metadata = existing.metadata + ("isRevoked" to true)
                )
                recentAccess.remove(sessionId)
            }
        }
    }

    override fun gc() {
        // Clear weak references
        recentAccess.entries.removeIf { (_, ref) ->
            ref.get() == null
        }
    }

    private fun evictOldSessions() {
        // Sort by oldest message timestamp
        val sessionsByAge = sessionMessages.entries
            .sortedBy { (_, messages) ->
                messages.firstOrNull()?.timestamp ?: Long.MAX_VALUE
            }

        // Remove oldest sessions until under limit
        var removed = 0
        val targetRemoval = maxTotalSize / 10 // Remove 10% at a time
        val sessionsToRemove = mutableListOf<String>()

        for ((sessionId, messages) in sessionsByAge) {
            if (removed >= targetRemoval) break
            val count = messages.size
            sessionMessages.remove(sessionId)
            recentAccess.remove(sessionId)
            loadedSessions.remove(sessionId)
            sessionsToRemove.add(sessionId)
            removed += count
        }

        // 异步删除持久化文件
        if (sessionsToRemove.isNotEmpty()) {
            ioScope.launch {
                sessionsToRemove.forEach { storage.deleteSessionFile(it) }
            }
        }
    }

    fun getStatistics(): MemoryStats {
        return MemoryStats(
            totalSessions = sessionMessages.size,
            totalMessages = totalMessages.get(),
            cachedSessions = recentAccess.size
        )
    }

    data class MemoryStats(
        val totalSessions: Int,
        val totalMessages: Long,
        val cachedSessions: Int
    )
}
