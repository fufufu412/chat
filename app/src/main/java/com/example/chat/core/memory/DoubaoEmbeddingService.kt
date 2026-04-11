package com.example.chat.core.memory

import android.util.Log
import com.google.gson.Gson
import com.google.gson.annotations.SerializedName
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaTypeOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Doubao/Ark 嵌入服务实现
 * 使用火山引擎 ARK API 进行文本向量化
 * API: https://ark.cn-beijing.volces.com/api/v3/embeddings/multimodal
 */
@Singleton
class DoubaoEmbeddingService @Inject constructor(
    private val secureStorage: com.example.chat.infra.storage.SecureStorage
) : EmbeddingService {

    private val gson = Gson()
    private val client = OkHttpClient.Builder()
        .connectTimeout(30, TimeUnit.SECONDS)
        .readTimeout(60, TimeUnit.SECONDS)
        .writeTimeout(30, TimeUnit.SECONDS)
        .build()

    companion object {
        private const val TAG = "DoubaoEmbeddingService"
        private const val ARK_API_URL = "https://ark.cn-beijing.volces.com/api/v3/embeddings/multimodal"
        private const val MODEL_NAME = "doubao-embedding-vision-251215"
    }

    override suspend fun getEmbedding(text: String): List<Float> = withContext(Dispatchers.IO) {
        try {
            val apiKey = secureStorage.arkApiKey
                ?: throw IllegalStateException("ARK API Key not configured. Please set it in Settings.")

            Log.d(TAG, "Getting embedding for text: ${text.take(50)}...")

            val requestBody = DoubaoEmbeddingRequest(
                model = MODEL_NAME,
                input = listOf(
                    DoubaoEmbeddingInput(
                        type = "text",
                        text = text
                    )
                )
            )

            val json = gson.toJson(requestBody)
            Log.d(TAG, "Request JSON: $json")

            val request = Request.Builder()
                .url(ARK_API_URL)
                .post(json.toRequestBody("application/json".toMediaTypeOrNull()))
                .addHeader("Authorization", "Bearer $apiKey")
                .addHeader("Content-Type", "application/json")
                .build()

            val response = client.newCall(request).execute()

            if (!response.isSuccessful) {
                val errorBody = response.body?.string() ?: "Empty response"
                Log.e(TAG, "Error Response: $errorBody")
                throw Exception("HTTP ${response.code}: $errorBody")
            }

            val responseBody = response.body?.string()
                ?: throw Exception("Empty response from ARK API")

            Log.d(TAG, "Response: ${responseBody.take(200)}...")

            val embeddingResponse = gson.fromJson(responseBody, DoubaoEmbeddingResponse::class.java)

            if (embeddingResponse.data == null || embeddingResponse.data.embedding.isNullOrEmpty()) {
                throw Exception("No embedding data in response")
            }

            val embedding = embeddingResponse.data.embedding
            Log.d(TAG, "Got embedding with ${embedding.size} dimensions")

            embedding
        } catch (e: Exception) {
            Log.e(TAG, "Failed to get embedding: ${e.message}", e)
            throw e
        }
    }

    override suspend fun getBatchEmbeddings(texts: List<String>): List<List<Float>> = withContext(Dispatchers.IO) {
        try {
            val apiKey = secureStorage.arkApiKey
                ?: throw IllegalStateException("ARK API Key not configured. Please set it in Settings.")

            Log.d(TAG, "Getting batch embeddings for ${texts.size} texts")

            val inputs = texts.map { text ->
                DoubaoEmbeddingInput(type = "text", text = text)
            }

            val requestBody = DoubaoEmbeddingRequest(
                model = MODEL_NAME,
                input = inputs
            )

            val json = gson.toJson(requestBody)
            val request = Request.Builder()
                .url(ARK_API_URL)
                .post(json.toRequestBody("application/json".toMediaTypeOrNull()))
                .addHeader("Authorization", "Bearer $apiKey")
                .addHeader("Content-Type", "application/json")
                .build()

            val response = client.newCall(request).execute()

            if (!response.isSuccessful) {
                val errorBody = response.body?.string() ?: "Empty response"
                Log.e(TAG, "Error Response: $errorBody")
                throw Exception("HTTP ${response.code}: $errorBody")
            }

            val responseBody = response.body?.string()
                ?: throw Exception("Empty response from ARK API")

            val embeddingResponse = gson.fromJson(responseBody, DoubaoEmbeddingResponse::class.java)

            // 处理批量响应：data 是数组还是单个对象
            val embeddingData = embeddingResponse.data
            if (embeddingData != null && embeddingData.embedding != null) {
                listOf(embeddingData.embedding)
            } else {
                emptyList()
            }
        } catch (e: Exception) {
            Log.e(TAG, "Failed to get batch embeddings: ${e.message}", e)
            throw e
        }
    }
}

/**
 * Doubao Embedding API Request
 */
data class DoubaoEmbeddingRequest(
    val model: String,
    val input: List<DoubaoEmbeddingInput>
)

/**
 * Doubao Embedding Input
 */
data class DoubaoEmbeddingInput(
    val type: String,
    val text: String? = null,
    @SerializedName("image_url")
    val imageUrl: DoubaoImageUrl? = null
)

/**
 * Doubao Image URL for multimodal input
 */
data class DoubaoImageUrl(
    val url: String
)

/**
 * Doubao Embedding API Response
 */
data class DoubaoEmbeddingResponse(
    val id: String?,
    val model: String?,
    val data: DoubaoEmbeddingData?,
    val usage: DoubaoEmbeddingUsage?
)

/**
 * Doubao Embedding Data (single object, not array)
 */
data class DoubaoEmbeddingData(
    val type: String?,
    val index: Int?,
    val embedding: List<Float>?,
    @SerializedName("embedding_type")
    val embeddingType: String?
)

/**
 * Doubao Embedding Usage
 */
data class DoubaoEmbeddingUsage(
    @SerializedName("input_tokens")
    val inputTokens: Int?,
    @SerializedName("output_tokens")
    val outputTokens: Int?
)