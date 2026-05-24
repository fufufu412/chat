package com.example.chat.infra.llm

import com.example.chat.core.protocol.ChatCompletionResponse
import com.google.gson.Gson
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
 * 基础 LLM HTTP 调用实现（OpenAI 兼容格式）
 * 被 OpenAICompatibleProvider 及其子类复用
 */
@Singleton
class DefaultLLMConnector @Inject constructor(
    private val gson: Gson
) : LLMConnector {

    private val client = OkHttpClient.Builder()
        .connectTimeout(30, TimeUnit.SECONDS)
        .readTimeout(120, TimeUnit.SECONDS)
        .writeTimeout(30, TimeUnit.SECONDS)
        .build()

    override suspend fun complete(request: ChatCompletionRequest): Result<ChatCompletionResponse> {
        return withContext(Dispatchers.IO) {
            try {
                // Log tools being sent
                if (!request.tools.isNullOrEmpty()) {
                    android.util.Log.d("LLMConnector", "========== Sending ${request.tools.size} Tools to LLM ==========")
                    request.tools.forEachIndexed { index, tool ->
                        android.util.Log.d("LLMConnector", "Tool #$index: ${tool.function.name}")
                        android.util.Log.d("LLMConnector", "  Description: ${tool.function.description}")
                        android.util.Log.d("LLMConnector", "  Parameters: ${tool.function.parameters}")
                    }
                    android.util.Log.d("LLMConnector", "====================================================")
                }

                val json = gson.toJson(request)
                val body = json.toRequestBody("application/json".toMediaTypeOrNull())

                val httpRequest = Request.Builder()
                    .url(request.url)
                    .post(body)
                    .addHeader("Authorization", "Bearer ${request.apiKey}")
                    .addHeader("Content-Type", "application/json")
                    .build()

                val response = client.newCall(httpRequest).execute()

                if (!response.isSuccessful) {
                    return@withContext Result.failure(
                        Exception("HTTP ${response.code}: ${response.message}")
                    )
                }

                val responseBody = response.body?.string()
                    ?: return@withContext Result.failure(Exception("Empty response"))

                val completionResponse = gson.fromJson(responseBody, ChatCompletionResponse::class.java)
                Result.success(completionResponse)
            } catch (e: Exception) {
                Result.failure(e)
            }
        }
    }

    override suspend fun streamComplete(
        request: ChatCompletionRequest,
        callback: (String) -> Unit
    ): Result<Unit> {
        return withContext(Dispatchers.IO) {
            try {
                val streamRequest = mutableMapOf(
                    "model" to request.model,
                    "messages" to request.messages,
                    "stream" to true,
                    "temperature" to request.temperature,
                    "max_tokens" to request.maxTokens
                )

                // Add tools if present
                request.tools?.let { tools ->
                    if (tools.isNotEmpty()) {
                        streamRequest["tools"] = tools
                    }
                }

                val json = gson.toJson(streamRequest)
                val body = json.toRequestBody("application/json".toMediaTypeOrNull())

                val httpRequest = Request.Builder()
                    .url(request.url)
                    .post(body)
                    .addHeader("Authorization", "Bearer ${request.apiKey}")
                    .addHeader("Content-Type", "application/json")
                    .build()

                client.newCall(httpRequest).execute().use { response ->
                    if (!response.isSuccessful) {
                        return@withContext Result.failure(
                            Exception("HTTP ${response.code}: ${response.message}")
                        )
                    }

                    response.body?.let { responseBody ->
                        val source = responseBody.source()
                        val buffer = okio.Buffer()

                        while (!Thread.currentThread().isInterrupted) {
                            val bytesRead = source.read(buffer, 1024)
                            if (bytesRead == -1L) break

                            val line = buffer.readUtf8Line()
                            if (line != null && line.startsWith("data: ")) {
                                val data = line.removePrefix("data: ")
                                if (data != "[DONE]") {
                                    callback(data)
                                }
                            }
                        }
                    }
                }

                Result.success(Unit)
            } catch (e: Exception) {
                Result.failure(e)
            }
        }
    }
}
