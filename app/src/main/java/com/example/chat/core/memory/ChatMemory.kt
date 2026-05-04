package com.example.chat.core.memory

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
}

/**
 * Message in conversation
 */
data class Message(
    val id: String,
    val sessionId: String,
    val sender: Sender,
    val type: MessageType,
    val content: String,
    val timestamp: Long = System.currentTimeMillis(),
    val metadata: Map<String, Any> = emptyMap()
)

enum class Sender {
    USER,
    BOT,
    TYPING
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
 */
@Singleton
class SlidingWindowMemory @Inject constructor() : ChatMemory {

    private val maxWindowSize: Int = 10
    private val maxTotalSize: Int = 500

    // Session ID -> Messages (using ArrayDeque-like LinkedList)
    private val sessionMessages = ConcurrentHashMap<String, ArrayList<Message>>()

    // LRU cache for recent access (WeakReference to allow GC)
    private val recentAccess = ConcurrentHashMap<String, WeakReference<List<Message>>>()

    // Memory statistics
    private val totalMessages = AtomicLong(0)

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

        for ((sessionId, messages) in sessionsByAge) {
            if (removed >= targetRemoval) break
            val count = messages.size
            sessionMessages.remove(sessionId)
            recentAccess.remove(sessionId)
            removed += count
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
