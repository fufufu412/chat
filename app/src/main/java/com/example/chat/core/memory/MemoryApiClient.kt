package com.example.chat.core.memory

import android.util.Log
import com.example.chat.core.memory.model.*
import com.google.gson.Gson
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.logging.HttpLoggingInterceptor
import retrofit2.Retrofit
import retrofit2.converter.gson.GsonConverterFactory
import retrofit2.http.Body
import retrofit2.http.POST
import java.util.concurrent.TimeUnit
import com.example.chat.infra.storage.PreferencesStorage
import javax.inject.Inject
import javax.inject.Singleton

private const val TAG = "MemoryApiClient"

/**
 * Retrofit service interface for V2 Memory API
 */
interface MemoryApiService {
    @POST("api/v2/memory/add-batch")
    suspend fun addMemoryBatch(@Body request: AddMemoryBatchRequest): BatchAddMemoryResponse

    @POST("api/v2/memory/search")
    suspend fun searchMemories(@Body request: SearchRequest): SearchResponse
}

/**
 * V2 Memory API Client
 *
 * 使用 memory-service V2 API 进行记忆管理：
 * - 批量添加：POST /api/v2/memory/add-batch
 * - 搜索：POST /api/v2/memory/search
 */
@Singleton
class MemoryApiClient @Inject constructor(
    private val gson: Gson,
    private val preferencesStorage: PreferencesStorage
) {
    private val BASE_URL: String
        get() = preferencesStorage.memoryApiBaseUrl ?: "https://api.example.com/memory/"

    private val service: MemoryApiService by lazy {
        val loggingInterceptor = HttpLoggingInterceptor { message ->
            Log.d(TAG, "OkHttp: $message")
        }.apply {
            level = HttpLoggingInterceptor.Level.BODY
        }

        val client = OkHttpClient.Builder()
            .addInterceptor(loggingInterceptor)
            .connectTimeout(60, TimeUnit.SECONDS)
            .readTimeout(120, TimeUnit.SECONDS)
            .writeTimeout(120, TimeUnit.SECONDS)
            .build()

        Log.d(TAG, "Creating Retrofit with BASE_URL: $BASE_URL")

        val retrofit = Retrofit.Builder()
            .baseUrl(BASE_URL)
            .client(client)
            .addConverterFactory(GsonConverterFactory.create(gson))
            .build()
        retrofit.create(MemoryApiService::class.java)
    }

    /**
     * 批量添加记忆 (V2 API)
     * 每次调用会发送一组记忆到后端
     *
     * @param memories 记忆列表，每条包含 user_id 和 content
     * @return 批量添加结果
     */
    suspend fun addMemoryBatch(memories: List<MemoryItem>): Result<BatchAddMemoryResponse> {
        return withContext(Dispatchers.IO) {
            try {
                Log.d(TAG, "Adding batch of ${memories.size} memories")
                val response = service.addMemoryBatch(AddMemoryBatchRequest(memories))
                if (response.overallSuccess) {
                    Log.d(TAG, "Batch add successful: ${response.successCount}/${response.total}")
                    Result.success(response)
                } else {
                    Log.w(TAG, "Batch add partial success: ${response.successCount}/${response.total}")
                    Result.success(response)
                }
            } catch (e: Exception) {
                Log.e(TAG, "Batch add failed: ${e.message}", e)
                Result.failure(e)
            }
        }
    }

    /**
     * 搜索记忆 (V2 API)
     *
     * @param query 搜索查询
     * @param userId 用户 ID
     * @param limit 返回数量限制
     * @return 搜索结果
     */
    suspend fun searchMemories(query: String, userId: String, limit: Int = 10): Result<SearchResponse> {
        return withContext(Dispatchers.IO) {
            try {
                Log.d(TAG, "Searching memories for user $userId with query: $query")
                val response = service.searchMemories(SearchRequest(
                    query = query,
                    userId = userId,
                    limit = limit
                ))
                if (response.success) {
                    Log.d(TAG, "Search successful: ${response.total} results")
                    Result.success(response)
                } else {
                    Log.w(TAG, "Search failed")
                    Result.failure(Exception("Search failed"))
                }
            } catch (e: Exception) {
                Log.e(TAG, "Search failed: ${e.message}", e)
                Result.failure(e)
            }
        }
    }
}
