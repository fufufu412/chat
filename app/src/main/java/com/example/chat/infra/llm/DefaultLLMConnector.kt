package com.example.chat.infra.llm

import com.example.chat.core.error.AgentCircuitBreaker
import com.example.chat.core.error.AgentError
import com.example.chat.core.error.ErrorClassifier
import com.example.chat.core.error.ErrorContext
import com.example.chat.core.error.Retryable
import com.example.chat.core.error.RetryExecutor
import com.example.chat.core.protocol.ChatCompletionResponse
import com.google.gson.Gson
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaTypeOrNull
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import javax.inject.Inject
import javax.inject.Singleton

/**
 * 基础 LLM HTTP 调用实现（OpenAI 兼容格式）
 * 被 OpenAICompatibleProvider 及其子类复用
 */
@Singleton
class DefaultLLMConnector @Inject constructor(
    private val gson: Gson,
    private val retryExecutor: RetryExecutor,
    private val circuitBreaker: AgentCircuitBreaker,
    private val errorClassifier: ErrorClassifier
) : LLMConnector {

    companion object {
        private const val TAG = "LLMConnector"
    }

    private val client = SharedHttpClient.client

    override suspend fun complete(request: ChatCompletionRequest): Result<ChatCompletionResponse> {
        val provider = request.model.split("/").firstOrNull() ?: "unknown"
        val modelId = request.model
        if (!circuitBreaker.canCallLLM(provider, modelId)) {
            return Result.failure(AgentError.LLMError.RateLimit(retryAfterMs = 30_000))
        }
        val result = retryExecutor.execute(ErrorContext.LLM) { _ -> doComplete(request).getOrThrow() }
        return result.fold(
            onSuccess = { resp ->
                circuitBreaker.recordLLMSuccess(provider, modelId)
                Result.success(resp)
            },
            onFailure = { e ->
                val err = if (e is AgentError) e else errorClassifier.classify(e, ErrorContext.LLM) as AgentError
                if (err is Retryable) {
                    circuitBreaker.recordLLMFailure(provider, modelId)
                }
                Result.failure(err)
            }
        )
    }

    private suspend fun doComplete(request: ChatCompletionRequest): Result<ChatCompletionResponse> {
        return withContext(Dispatchers.IO) {
            try {
                android.util.Log.d(TAG, "========== complete START ==========")
                android.util.Log.d(TAG, "URL: ${request.url}")
                android.util.Log.d(TAG, "Model: ${request.model}, messages: ${request.messages.size}, temperature: ${request.temperature}")

                if (!request.tools.isNullOrEmpty()) {
                    android.util.Log.d(TAG, "Tools (${request.tools.size}):")
                    request.tools.forEachIndexed { index, tool ->
                        android.util.Log.d(TAG, "  #$index: ${tool.function.name} - ${tool.function.description.take(60)}")
                    }
                }

                val json = buildRequestBody(request)
                android.util.Log.d(TAG, "Request body size: ${json.length} chars")
                val body = json.toRequestBody("application/json".toMediaTypeOrNull())

                val httpRequest = Request.Builder()
                    .url(request.url)
                    .post(body)
                    .addHeader("Authorization", "Bearer ${request.apiKey}")
                    .addHeader("Content-Type", "application/json")
                    .build()

                val startTime = System.currentTimeMillis()
                val call = client.newCall(httpRequest)

                // 使用 use {} 自动关闭 response，防止连接池泄漏
                val response = suspendCancellableCoroutine<okhttp3.Response> { continuation ->
                    continuation.invokeOnCancellation {
                        // 协程取消时，取消 HTTP call
                        call.cancel()
                        android.util.Log.d(TAG, "HTTP call cancelled by coroutine")
                    }
                    try {
                        val resp = call.execute()
                        continuation.resumeWith(Result.success(resp))
                    } catch (e: Exception) {
                        continuation.resumeWith(Result.failure(e))
                    }
                }

                // use {} 确保 response 在使用后关闭
                response.use { resp ->
                    val elapsed = System.currentTimeMillis() - startTime

                    if (!resp.isSuccessful) {
                        val errorBody = resp.body?.string() ?: "Empty error body"
                        android.util.Log.e(TAG, "HTTP ${resp.code} (${elapsed}ms): $errorBody")
                        // 检测上下文长度超限错误
                        if (isContextLengthExceeded(resp.code, errorBody)) {
                            return@withContext Result.failure(
                                ContextLengthExceededException(request.model, errorBody)
                            )
                        }
                        return@withContext Result.failure(
                            Exception("HTTP ${resp.code}: $errorBody")
                        )
                    }

                    val responseBody = resp.body?.string()
                        ?: return@withContext Result.failure(Exception("Empty response"))

                    android.util.Log.d(TAG, "Response (${elapsed}ms, ${responseBody.length} chars): ${responseBody.take(500)}")

                    val completionResponse = gson.fromJson(responseBody, ChatCompletionResponse::class.java)

                    val content = completionResponse.choices.firstOrNull()?.message?.content
                    val toolCalls = completionResponse.choices.firstOrNull()?.let { it.message.toolCalls ?: it.toolCalls }
                    android.util.Log.d(TAG, "Parsed: content=${content?.length ?: 0} chars, toolCalls=${toolCalls?.size ?: 0}, usage=${completionResponse.usage}")
                    android.util.Log.d(TAG, "========== complete END ==========")

                    Result.success(completionResponse)
                }
            } catch (e: Exception) {
                android.util.Log.e(TAG, "complete failed: ${e.message}", e)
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
                android.util.Log.d(TAG, "========== streamComplete START ==========")
                android.util.Log.d(TAG, "URL: ${request.url}")
                android.util.Log.d(TAG, "Model: ${request.model}, messages: ${request.messages.size}")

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
                        android.util.Log.d(TAG, "Tools: ${tools.size}")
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

                val startTime = System.currentTimeMillis()
                client.newCall(httpRequest).execute().use { response ->
                    if (!response.isSuccessful) {
                        val errorBody = response.body?.string() ?: "Empty error body"
                        android.util.Log.e(TAG, "Stream HTTP ${response.code}: $errorBody")
                        return@withContext Result.failure(
                            Exception("HTTP ${response.code}: $errorBody")
                        )
                    }

                    android.util.Log.d(TAG, "Stream connected (${System.currentTimeMillis() - startTime}ms)")
                    var chunkCount = 0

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
                                    chunkCount++
                                    callback(data)
                                }
                            }
                        }
                    }

                    val elapsed = System.currentTimeMillis() - startTime
                    android.util.Log.d(TAG, "Stream finished: $chunkCount chunks, ${elapsed}ms")
                }

                android.util.Log.d(TAG, "========== streamComplete END ==========")
                Result.success(Unit)
            } catch (e: Exception) {
                android.util.Log.e(TAG, "streamComplete failed: ${e.message}", e)
                Result.failure(e)
            }
        }
    }

    /**
     * 构建发往 API 的请求体 JSON
     *
     * 只包含 API 需要的字段，排除 apiKey/url 等内部字段。
     * extraParams 中的键值对会直接合并到顶层（如 thinking={"type":"disabled"}）。
     */
    private fun buildRequestBody(request: ChatCompletionRequest): String {
        val body = mutableMapOf<String, Any>(
            "model" to request.model,
            "messages" to request.messages,
            "stream" to request.stream,
            "temperature" to request.temperature,
            "max_tokens" to request.maxTokens
        )
        request.tools?.takeIf { it.isNotEmpty() }?.let {
            body["tools"] = it
        }
        // 合并额外参数（如 thinking）
        request.extraParams?.forEach { (key, value) ->
            body[key] = value
        }
        return gson.toJson(body)
    }

    /**
     * 检测是否为上下文长度超限错误
     *
     * 不同 provider 的错误消息格式不同，通过关键字匹配识别
     */
    private fun isContextLengthExceeded(httpCode: Int, errorBody: String): Boolean {
        if (httpCode != 400 && httpCode != 413) return false
        val lower = errorBody.lowercase()
        return lower.contains("context_length_exceeded") ||
               lower.contains("maximum context length") ||
               lower.contains("too many tokens") ||
               lower.contains("reduce the length") ||
               lower.contains("token limit") ||
               lower.contains("input is too long")
    }
}

/**
 * 上下文长度超限异常
 *
 * 当 LLM API 返回 context_length_exceeded 类错误时抛出，
 * 由 LLMCaller 捕获后自动裁剪消息并重试
 */
class ContextLengthExceededException(
    val modelId: String,
    override val message: String
) : Exception(message)
