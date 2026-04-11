package com.example.chat.core.memory

import javax.inject.Inject
import javax.inject.Singleton

/**
 * Manages conversation context across sessions
 * Integrates sliding window memory and knowledge graph memory
 */
@Singleton
class ContextManager @Inject constructor(
    private val slidingWindowMemory: SlidingWindowMemory,
    private val knowledgeGraphMemory: KnowledgeGraphMemory
) {
    // Long-term memory summary per session
    private val longTermSummaries = mutableMapOf<String, String>()

    // Active contexts
    private val activeContexts = mutableMapOf<String, ConversationContext>()

    companion object {
        private const val MAX_CONTEXT_MESSAGES = 20
        private const val SUMMARIZE_THRESHOLD = 10
    }

    /**
     * Get or create conversation context
     */
    fun getContext(sessionId: String): ConversationContext {
        return activeContexts.computeIfAbsent(sessionId) {
            ConversationContext(
                sessionId = sessionId,
                messages = slidingWindowMemory.getOrCreateSession(sessionId),
                longTermSummary = longTermSummaries[sessionId] ?: "",
                metadata = ContextMetadata()
            )
        }
    }

    /**
     * Update context with new messages
     */
    fun updateContext(sessionId: String, messages: List<Message>) {
        val context = getContext(sessionId)
        val updatedMessages = context.messages + messages

        // Check if we need to summarize
        if (updatedMessages.size > SUMMARIZE_THRESHOLD) {
            val newSummary = generateSummary(updatedMessages)
            longTermSummaries[sessionId] = newSummary
        }

        activeContexts[sessionId] = context.copy(
            messages = updatedMessages.takeLast(MAX_CONTEXT_MESSAGES),
            longTermSummary = longTermSummaries[sessionId] ?: context.longTermSummary
        )
    }

    /**
     * Clear session context
     */
    fun clearContext(sessionId: String) {
        activeContexts.remove(sessionId)
        slidingWindowMemory.forget(sessionId)
        longTermSummaries.remove(sessionId)
    }

    /**
     * Generate a summary of conversation (simplified version)
     */
    private fun generateSummary(messages: List<Message>): String {
        // Simple summarization: take first and last message topics
        val firstUserMsg = messages.firstOrNull { it.sender == Sender.USER }?.content ?: ""
        val lastUserMsg = messages.lastOrNull { it.sender == Sender.USER }?.content ?: ""

        return "对话主题: ${firstUserMsg.take(50)}... 最近: ${lastUserMsg.take(50)}"
    }

    /**
     * Get context as prompt-formatted string
     */
    fun getContextPrompt(sessionId: String): String {
        val context = getContext(sessionId)
        val builder = StringBuilder()

        if (context.longTermSummary.isNotEmpty()) {
            builder.appendLine("[长期记忆] ${context.longTermSummary}")
        }

        val recentMessages = context.messages.takeLast(10)
        for (msg in recentMessages) {
            val role = if (msg.sender == Sender.USER) "用户" else "助手"
            builder.appendLine("$role: ${msg.content}")
        }

        return builder.toString()
    }

    /**
     * Get enhanced context with knowledge graph information
     * This provides richer context for LLM by including related memories
     */
    suspend fun getEnhancedContext(sessionId: String): EnhancedContext {
        val baseMessages = slidingWindowMemory.getRecentMessages(sessionId, MAX_CONTEXT_MESSAGES)
        return knowledgeGraphMemory.getEnhancedContext(sessionId, baseMessages)
    }

    /**
     * Add a message to the knowledge graph memory
     */
    suspend fun rememberWithKG(sessionId: String, message: Message) {
        knowledgeGraphMemory.remember(sessionId, message)
    }

    /**
     * Retrieve related memories from knowledge graph
     */
    suspend fun retrieveMemories(sessionId: String, query: String, limit: Int = 10): List<MemoryFragment> {
        return knowledgeGraphMemory.retrieve(sessionId, query, limit)
    }
}

/**
 * Conversation context data
 */
data class ConversationContext(
    val sessionId: String,
    val messages: List<Message>,
    val longTermSummary: String,
    val metadata: ContextMetadata
)

/**
 * Context metadata
 */
data class ContextMetadata(
    val model: String = "",
    val roleId: String = "",
    val language: String = "zh-CN",
    val extra: Map<String, Any> = emptyMap()
)
