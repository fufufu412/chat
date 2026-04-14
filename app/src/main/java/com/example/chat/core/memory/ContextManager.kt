package com.example.chat.core.memory

import com.example.chat.infra.storage.PreferencesStorage
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Manages conversation context across sessions
 * 架构原则：
 * 1. 所有消息都存储在 slidingWindowMemory 中
 * 2. activeContexts 只存储上下文元数据（不含消息列表）
 * 3. 获取消息统一从 slidingWindowMemory 读取
 */
@Singleton
class ContextManager @Inject constructor(
    private val slidingWindowMemory: SlidingWindowMemory,
    private val knowledgeGraphMemory: KnowledgeGraphMemory,
    private val preferencesStorage: PreferencesStorage
) {
    // Long-term memory summary per session
    private val longTermSummaries = mutableMapOf<String, String>()

    // 用户昵称 per session（用于向量检索时注入上下文）
    private val sessionUserNames = mutableMapOf<String, String>()

    // 机器人昵称 per session（用于代词替换）
    private val sessionBotNames = mutableMapOf<String, String>()

    // Active contexts - 只存储元数据，不存储消息列表
    // 消息统一从 slidingWindowMemory 获取
    private val activeContexts = mutableMapOf<String, ConversationContext>()
    private val contextMutex = Mutex()

    // 检索结果缓存（避免每次都查数据库）
    private val retrievalCache = mutableMapOf<String, CachedRetrieval>()
    private val cacheMutex = Mutex()

    companion object {
        private const val MAX_CONTEXT_MESSAGES = 20
        private const val SUMMARIZE_THRESHOLD = 10
        private const val CACHE_TTL_MS = 5 * 60 * 1000L  // 缓存5分钟
        private const val CACHE_MSG_THRESHOLD = 3  // 每3条新消息刷新缓存
    }

    /**
     * 缓存的检索结果
     */
    private data class CachedRetrieval(
        val fragments: List<MemoryFragment>,
        val summary: String,
        val cachedAt: Long,
        val messageCount: Int,
        val entityCount: Int,
        val relationCount: Int
    )

    /**
     * Get or create conversation context
     * 消息从 slidingWindowMemory 获取，不再从 activeContexts 获取
     */
    suspend fun getContext(sessionId: String): ConversationContext {
        contextMutex.withLock {
            val existing = activeContexts[sessionId]
            if (existing != null) {
                return existing
            }
            // 从 slidingWindowMemory 获取消息
            val messages = slidingWindowMemory.getRecentMessages(sessionId, MAX_CONTEXT_MESSAGES)
            val context = ConversationContext(
                sessionId = sessionId,
                messages = messages,  // 从 slidingWindowMemory 获取
                longTermSummary = longTermSummaries[sessionId] ?: "",
                metadata = ContextMetadata()
            )
            activeContexts[sessionId] = context
            return context
        }
    }

    /**
     * Update context with new messages
     * 流程：先写入 slidingWindowMemory，再更新 activeContexts 的元数据
     */
    suspend fun updateContext(sessionId: String, messages: List<Message>) {
        contextMutex.withLock {
            // 检查是否需要生成摘要
            val currentMessages = slidingWindowMemory.getRecentMessages(sessionId, MAX_CONTEXT_MESSAGES)
            if (currentMessages.size >= SUMMARIZE_THRESHOLD) {
                val newSummary = generateSummary(currentMessages)
                longTermSummaries[sessionId] = newSummary
            }

            // 更新 activeContexts 的元数据，messages 字段不再使用
            val existingContext = activeContexts[sessionId]
            activeContexts[sessionId] = existingContext?.copy(
                longTermSummary = longTermSummaries[sessionId] ?: existingContext.longTermSummary
            ) ?: ConversationContext(
                sessionId = sessionId,
                messages = emptyList(),  // 不再存储消息
                longTermSummary = longTermSummaries[sessionId] ?: "",
                metadata = ContextMetadata()
            )
        }
    }

    /**
     * Clear session context
     */
    suspend fun clearContext(sessionId: String) {
        contextMutex.withLock {
            activeContexts.remove(sessionId)
            slidingWindowMemory.forget(sessionId)
            longTermSummaries.remove(sessionId)
            cacheMutex.withLock {
                retrievalCache.remove(sessionId)
            }
        }
    }

    /**
     * Generate a summary of conversation
     */
    private fun generateSummary(messages: List<Message>): String {
        if (messages.isEmpty()) return ""
        val firstUserMsg = messages.firstOrNull { it.sender == Sender.USER }?.content ?: ""
        val lastUserMsg = messages.lastOrNull { it.sender == Sender.USER }?.content ?: ""
        return "对话主题: ${firstUserMsg.take(50)}... 最近: ${lastUserMsg.take(50)}"
    }

    /**
     * Get context as prompt-formatted string
     * 消息直接从 slidingWindowMemory 获取
     */
    fun getContextPrompt(sessionId: String): String {
        val builder = StringBuilder()
        val longTermSummary = longTermSummaries[sessionId] ?: ""

        if (longTermSummary.isNotEmpty()) {
            builder.appendLine("[长期记忆] $longTermSummary")
        }

        // 直接从 slidingWindowMemory 获取消息
        val recentMessages = slidingWindowMemory.getRecentMessages(sessionId, 10)
        for (msg in recentMessages) {
            val role = if (msg.sender == Sender.USER) "用户" else "助手"
            builder.appendLine("$role: ${msg.content}")
        }

        return builder.toString()
    }

    /**
     * Get enhanced context with knowledge graph information
     * 直接从 slidingWindowMemory 获取消息，不再依赖 activeContexts
     */
    suspend fun getEnhancedContext(sessionId: String): ConversationContext {
        // 直接从 slidingWindowMemory 获取消息并去重
        val baseMessages = slidingWindowMemory.getRecentMessages(sessionId, MAX_CONTEXT_MESSAGES)
            .distinctBy { it.id }
        val currentMessageCount = baseMessages.size

        // 检查知识图谱是否启用
        if (!preferencesStorage.knowledgeGraphEnabled) {
            return ConversationContext(
                sessionId = sessionId,
                messages = baseMessages,
                longTermSummary = longTermSummaries[sessionId] ?: "",
                metadata = ContextMetadata(),
                memoryFragments = emptyList(),
                entityCount = 0,
                relationCount = 0
            )
        }

        // 检查缓存
        cacheMutex.withLock {
            val cached = retrievalCache[sessionId]
            val now = System.currentTimeMillis()

            val needsRefresh = cached == null ||
                now - cached.cachedAt > CACHE_TTL_MS ||
                currentMessageCount - cached.messageCount >= CACHE_MSG_THRESHOLD

            if (cached != null && !needsRefresh) {
                // 使用缓存
                return ConversationContext(
                    sessionId = sessionId,
                    messages = baseMessages,
                    longTermSummary = longTermSummaries[sessionId] ?: "",
                    metadata = ContextMetadata(),
                    memoryFragments = cached.fragments,
                    entityCount = cached.entityCount,
                    relationCount = cached.relationCount
                )
            }
        }

        // 缓存过期或不存在，重新检索
        val userName = sessionUserNames[sessionId] ?: "用户"
        val botName = sessionBotNames[sessionId] ?: "助手"
        val result = knowledgeGraphMemory.getEnhancedContext(sessionId, baseMessages, userName, botName)

        // 更新缓存
        cacheMutex.withLock {
            retrievalCache[sessionId] = CachedRetrieval(
                fragments = result.memoryFragments,
                summary = result.summary,
                cachedAt = System.currentTimeMillis(),
                messageCount = currentMessageCount,
                entityCount = result.entityCount,
                relationCount = result.relationCount
            )
        }

        // 返回包含记忆碎片的完整上下文
        return ConversationContext(
            sessionId = sessionId,
            messages = baseMessages,
            longTermSummary = longTermSummaries[sessionId] ?: "",
            metadata = ContextMetadata(),
            memoryFragments = result.memoryFragments,
            entityCount = result.entityCount,
            relationCount = result.relationCount
        )
    }

    /**
     * Add a message to the knowledge graph memory
     * 传递最近 N 条消息作为上下文，而非单条消息
     * @param userName 用户昵称
     * @param botName 机器人名称
     */
    suspend fun rememberWithKG(
        sessionId: String,
        message: Message,
        userName: String = "用户",
        botName: String = "助手"
    ) {
        // 存储用户昵称，供后续向量检索使用
        sessionUserNames[sessionId] = userName
        // 存储机器人昵称，供后续代词替换使用
        sessionBotNames[sessionId] = botName

        // 如果知识图谱未启用，则跳过
        if (!preferencesStorage.knowledgeGraphEnabled) {
            return
        }

        // 获取最近的消息作为上下文（用于提取知识）
        val recentMessages = slidingWindowMemory.getRecentMessages(sessionId, MAX_CONTEXT_MESSAGES)
        knowledgeGraphMemory.remember(sessionId, message, recentMessages, userName, botName)
    }

    /**
     * Retrieve related memories from knowledge graph
     */
    suspend fun retrieveMemories(sessionId: String, query: String, limit: Int = 10, botName: String = "助手"): List<MemoryFragment> {
        return knowledgeGraphMemory.retrieve(sessionId, query, limit, botName = botName)
    }
}

/**
 * Conversation context data
 * messages 字段保留，但主要从 slidingWindowMemory 获取
 */
data class ConversationContext(
    val sessionId: String,
    val messages: List<Message>,  // 主要从 slidingWindowMemory 获取
    val longTermSummary: String,
    val metadata: ContextMetadata,
    // 知识图谱记忆相关字段
    val memoryFragments: List<MemoryFragment> = emptyList(),
    val entityCount: Int = 0,
    val relationCount: Int = 0
) {
    /**
     * 获取格式化的记忆内容，用于注入到提示词
     * 去重：避免相同的记忆内容重复出现
     */
    fun getFormattedMemory(): String {
        if (memoryFragments.isEmpty()) return ""
        // 按内容去重
        val distinctFragments = memoryFragments.distinctBy { it.content }
        return buildString {
            appendLine("[相关记忆]")
            distinctFragments.forEach { fragment ->
                appendLine("- ${fragment.content}")
            }
            appendLine()
        }
    }
}

/**
 * Context metadata
 */
data class ContextMetadata(
    val model: String = "",
    val roleId: String = "",
    val language: String = "zh-CN",
    val extra: Map<String, Any> = emptyMap()
)
