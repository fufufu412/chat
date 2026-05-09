package com.example.chat.core.memory

import android.util.Log
import com.example.chat.core.intent.IntentType
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import com.example.chat.core.memory.model.MemoryItem
import com.example.chat.core.memory.model.MemoryFragment
import com.example.chat.core.memory.model.SourceType
import com.example.chat.infra.storage.PreferencesStorage
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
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
 * 4. 记忆提取使用 V2 API (add-batch / search)
 */
@Singleton
class ContextManager @Inject constructor(
    private val slidingWindowMemory: SlidingWindowMemory,
    private val preferencesStorage: PreferencesStorage,
    private val memoryApiClient: MemoryApiClient
) {
    companion object {
        private const val TAG = "ContextManager"
        private const val MAX_CONTEXT_MESSAGES = 20
        private const val SUMMARIZE_THRESHOLD = 10
        private const val CACHE_TTL_MS = 5 * 60 * 1000L  // 缓存5分钟
        private const val CACHE_MSG_THRESHOLD = 3  // 每3条新消息刷新缓存
        private const val BATCH_SIZE = 6  // 3对对话，满6条消息时触发批量添加
    }

    // 初始化上下文（历史消息，独立于滑动窗口）
    // 用于存储启动时加载的历史对话，不占用滑动窗口空间
    private val initialContexts = mutableMapOf<String, List<Message>>()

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

    // 待批量发送的记忆（积累到 BATCH_SIZE 条后发送）
    private val pendingMemories = mutableMapOf<String, MutableList<MemoryItem>>()
    private val pendingMutex = Mutex()

    // 协程作用域用于后台发送
    private val ioScope = CoroutineScope(Dispatchers.IO)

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
     * 设置初始化上下文（历史消息）
     * 这些消息独立于滑动窗口存储，不会被新消息挤出
     */
    fun setInitialContext(sessionId: String, messages: List<Message>) {
        initialContexts[sessionId] = messages
    }

    /**
     * 获取初始化上下文
     */
    fun getInitialContext(sessionId: String): List<Message> {
        return initialContexts[sessionId] ?: emptyList()
    }

    /**
     * 清除初始化上下文
     */
    fun clearInitialContext(sessionId: String) {
        initialContexts.remove(sessionId)
    }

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
     * 使用单一锁避免死锁风险
     */
    suspend fun clearContext(sessionId: String) {
        contextMutex.withLock {
            activeContexts.remove(sessionId)
            slidingWindowMemory.forget(sessionId)
            longTermSummaries.remove(sessionId)
            initialContexts.remove(sessionId)  // 清除初始化上下文
        }
        pendingMutex.withLock {
            pendingMemories.remove(sessionId)
        }
        cacheMutex.withLock {
            retrievalCache.remove(sessionId)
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
     * 初始化上下文（历史消息）独立显示，不占用滑动窗口空间
     */
    fun getContextPrompt(sessionId: String): String {
        val builder = StringBuilder()

        // 注入当前时间信息
        val now = LocalDateTime.now()
        val currentTimeStr = now.format(DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss"))
        val weekdayStr = now.dayOfWeek.getDisplayName(java.time.format.TextStyle.FULL, java.util.Locale.CHINA)
        builder.appendLine("[系统时间] $currentTimeStr ($weekdayStr)")

        val longTermSummary = longTermSummaries[sessionId] ?: ""

        if (longTermSummary.isNotEmpty()) {
            builder.appendLine("[长期记忆] $longTermSummary")
        }

        // 注入初始化上下文（历史消息），独立于滑动窗口
        val initialMessages = initialContexts[sessionId]
        if (!initialMessages.isNullOrEmpty()) {
            builder.appendLine("[历史对话]")
            for (msg in initialMessages) {
                val role = if (msg.sender == Sender.USER) "用户" else "助手"
                builder.appendLine("$role: ${msg.content}")
            }
            builder.appendLine()
        }

        // 直接从 slidingWindowMemory 获取当前会话消息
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

        // 缓存过期或不存在，使用 V2 API 搜索
        val userName = sessionUserNames[sessionId] ?: "用户"
        val lastMessage = baseMessages.lastOrNull()
        val query = lastMessage?.content ?: ""

        val memoryFragments = if (query.isNotEmpty()) {
            searchMemoriesFromApi(sessionId, query)
        } else {
            emptyList()
        }

        // 更新缓存
        cacheMutex.withLock {
            retrievalCache[sessionId] = CachedRetrieval(
                fragments = memoryFragments,
                summary = "",
                cachedAt = System.currentTimeMillis(),
                messageCount = currentMessageCount,
                entityCount = 0,
                relationCount = 0
            )
        }

        // 返回包含记忆碎片的完整上下文
        return ConversationContext(
            sessionId = sessionId,
            messages = baseMessages,
            longTermSummary = longTermSummaries[sessionId] ?: "",
            metadata = ContextMetadata(),
            memoryFragments = memoryFragments,
            entityCount = memoryFragments.size,
            relationCount = 0
        )
    }

    /**
     * 从 V2 API 搜索记忆
     */
    private suspend fun searchMemoriesFromApi(sessionId: String, query: String): List<MemoryFragment> {
        return try {
            val userId = sessionUserNames[sessionId] ?: sessionId
            val result = memoryApiClient.searchMemories(query, userId, limit = 10)
            result.getOrNull()?.results?.map { item ->
                MemoryFragment(
                    content = item.text,
                    sourceType = SourceType.KG_FACT,
                    relevanceScore = item.score,
                    metadata = mapOf(
                        "memory_id" to item.memoryId,
                        "semantic_score" to item.semanticScore
                    )
                )
            } ?: emptyList()
        } catch (e: Exception) {
            Log.e(TAG, "Search memories failed: ${e.message}", e)
            emptyList()
        }
    }

    /**
     * Add a message to the knowledge graph memory
     * 仅当 IntentType 为 CHAT 时才提取记忆
     * 传递最近 N 条消息作为上下文，而非单条消息
     *
     * @param sessionId 会话ID
     * @param message 新消息
     * @param intent 意图类型，仅 CHAT 时提取记忆
     * @param userName 用户昵称
     * @param botName 机器人名称
     */
    suspend fun rememberWithKG(
        sessionId: String,
        message: Message,
        intent: IntentType,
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

        // 仅当 IntentType 为 CHAT 时才提取记忆
        if (intent != IntentType.CHAT) {
            Log.d(TAG, "Intent is $intent, skipping memory extraction")
            return
        }

        // 将消息格式化为记忆项，加入待发送队列
        val memoryItem = MemoryItem(
            userId = sessionUserNames[sessionId] ?: userName,
            content = message.content,
            metadata = mapOf(
                "sender" to message.sender.name,
                "type" to message.type.name,
                "timestamp" to message.timestamp
            ),
            observationDate = null
        )

        // 加入待发送队列
        pendingMutex.withLock {
            val sessionPending = pendingMemories.getOrPut(sessionId) { mutableListOf() }
            sessionPending.add(memoryItem)
            Log.d(TAG, "Added memory to batch, pending count: ${sessionPending.size}")

            // 检查是否达到批量大小或窗口溢出
            val windowSize = slidingWindowMemory.getWindowSize(sessionId)
            val shouldFlush = sessionPending.size >= BATCH_SIZE || windowSize >= 10

            if (shouldFlush && sessionPending.isNotEmpty()) {
                // 复制并清空队列
                val memoriesToSend = sessionPending.toList()
                sessionPending.clear()

                // 后台发送
                ioScope.launch {
                    sendMemoryBatch(sessionId, memoriesToSend)
                }
            }
        }
    }

    /**
     * 发送批量记忆到 V2 API
     */
    private suspend fun sendMemoryBatch(sessionId: String, memories: List<MemoryItem>) {
        if (memories.isEmpty()) return

        Log.d(TAG, "Sending batch of ${memories.size} memories for session $sessionId")
        val result = memoryApiClient.addMemoryBatch(memories)
        result.onSuccess { response ->
            Log.d(TAG, "Batch add success: ${response.successCount}/${response.total}")
        }.onFailure { e ->
            Log.e(TAG, "Batch add failed: ${e.message}", e)
            // 失败时重新加入队列
            pendingMutex.withLock {
                val sessionPending = pendingMemories.getOrPut(sessionId) { mutableListOf() }
                sessionPending.addAll(memories)
            }
        }
    }

    /**
     * 强制发送待处理的记忆批次
     */
    suspend fun flushPendingMemories(sessionId: String) {
        pendingMutex.withLock {
            val sessionPending = pendingMemories[sessionId]
            if (sessionPending.isNullOrEmpty()) return@withLock

            val memoriesToSend = sessionPending.toList()
            sessionPending.clear()

            ioScope.launch {
                sendMemoryBatch(sessionId, memoriesToSend)
            }
        }
    }

    /**
     * Retrieve related memories from knowledge graph
     */
    suspend fun retrieveMemories(sessionId: String, query: String, limit: Int = 10, botName: String = "助手"): List<MemoryFragment> {
        return searchMemoriesFromApi(sessionId, query)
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
    val extra: Map<String, Any> = emptyMap(),
    // 当前时间信息 - 每次创建 ContextMetadata 时自动注入
    val currentTime: String = LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss")),
    val currentTimestamp: Long = System.currentTimeMillis()
)
