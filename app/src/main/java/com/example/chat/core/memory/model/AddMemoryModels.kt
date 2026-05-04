package com.example.chat.core.memory.model

import com.google.gson.annotations.SerializedName

/**
 * V2 API Memory Item for batch add
 */
data class MemoryItem(
    @SerializedName("user_id")
    val userId: String,

    val content: String,

    val metadata: Map<String, Any>? = null,

    @SerializedName("observation_date")
    val observationDate: String? = null
)

/**
 * V2 API Batch Add Request
 */
data class AddMemoryBatchRequest(
    val memories: List<MemoryItem>
)

/**
 * V2 API Batch Add Response
 */
data class BatchAddMemoryResponse(
    val total: Int,
    @SerializedName("success_count")
    val successCount: Int,
    @SerializedName("failed_count")
    val failedCount: Int,
    @SerializedName("overall_success")
    val overallSuccess: Boolean,
    val results: List<AddMemoryResult>,
    @SerializedName("total_time_seconds")
    val totalTimeSeconds: Double?
)

data class AddMemoryResult(
    val success: Boolean,
    @SerializedName("memory_id")
    val memoryId: String?,
    val event: String,
    val message: String
)
