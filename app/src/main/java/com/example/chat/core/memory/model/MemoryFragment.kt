package com.example.chat.core.memory.model

/**
 * Source type for memory fragments
 */
enum class SourceType {
    KG_FACT,      // Knowledge graph fact
    KG_EVENT,     // Knowledge graph event
    KG_ENTITY,    // Knowledge graph entity
    LOCAL,        // Local short-term memory
    V2_API        // V2 API retrieved memory
}

/**
 * Memory fragment from knowledge graph or V2 API
 */
data class MemoryFragment(
    val content: String,
    val sourceType: SourceType = SourceType.LOCAL,
    val relevanceScore: Float = 0f,
    val metadata: Map<String, Any> = emptyMap()
)