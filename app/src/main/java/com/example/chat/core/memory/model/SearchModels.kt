package com.example.chat.core.memory.model

import com.google.gson.annotations.SerializedName

/**
 * V2 API Search Request
 */
data class SearchRequest(
    val query: String,

    @SerializedName("user_id")
    val userId: String,

    val limit: Int = 10,

    @SerializedName("enable_fusion")
    val enableFusion: Boolean = true,

    @SerializedName("time_decay_factor")
    val timeDecayFactor: Float = 0.3f
)

/**
 * V2 API Search Response
 */
data class SearchResponse(
    val success: Boolean,
    val results: List<SearchResultItem>,
    val total: Int,
    val query: String,

    @SerializedName("fusion_enabled")
    val fusionEnabled: Boolean
)

/**
 * V2 API Search Result Item
 */
data class SearchResultItem(
    @SerializedName("memory_id")
    val memoryId: String,

    val text: String,

    val score: Float,

    @SerializedName("semantic_score")
    val semanticScore: Float,

    @SerializedName("recency_score")
    val recencyScore: Float,

    @SerializedName("entity_score")
    val entityScore: Float,

    val entities: List<EntityInfo>,

    @SerializedName("valid_from")
    val validFrom: String?,

    @SerializedName("valid_until")
    val validUntil: String?
)

data class EntityInfo(
    val name: String,
    val type: String
)
