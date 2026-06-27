package com.example.chat.infra.llm

import com.example.chat.core.error.AgentCircuitBreaker
import com.example.chat.core.error.AgentError
import com.example.chat.core.error.ErrorClassifier
import com.example.chat.core.error.ErrorContext
import com.example.chat.core.error.Retryable
import com.example.chat.core.error.RetryExecutor
import com.example.chat.core.protocol.ChatCompletionResponse
import com.example.chat.infra.llm.stream.StreamAggregator
import com.example.chat.infra.llm.stream.StreamCallback
import com.example.chat.infra.llm.stream.StreamChunkParser
import com.example.chat.infra.llm.stream.StreamDelta
import com.google.gson.Gson
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaTypeOrNull
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.coroutines.coroutineContext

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
    private val streamParser = StreamChunkParser(gson)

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
        val provider = request.model.split("/").firstOrNull() ?: "unknown"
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
                        // 上下文超限需要走特殊裁剪重试路径，保留 ContextLengthExceededException
                        if (isContextLengthExceeded(resp.code, errorBody)) {
                            return@withContext Result.failure(
                                ContextLengthExceededException(request.model, errorBody)
                            )
                        }
                        // 其它 HTTP 失败抛 LLMHttpException，由 ErrorClassifier 解析 provider 错误码
                        // 后转换为 AgentError，ErrorPresenter 再生成可爱风提示
                        return@withContext Result.failure(
                            LLMHttpException(
                                provider = provider,
                                httpCode = resp.code,
                                errorBody = errorBody
                            )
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
        callback: StreamCallback
    ): Result<ChatCompletionResponse> {
        val provider = request.model.split("/").firstOrNull() ?: "unknown"
        return withContext(Dispatchers.IO) {
            try {
                android.util.Log.d(TAG, "========== streamComplete START ==========")
                android.util.Log.d(TAG, "URL: ${request.url}")
                android.util.Log.d(TAG, "Model: ${request.model}, messages: ${request.messages.size}")

                // 复用 complete 的请求体构建（含 extraParams），并强制 stream=true
                val streamRequest = request.copy(stream = true)
                val json = buildRequestBody(streamRequest)
                val body = json.toRequestBody("application/json".toMediaTypeOrNull())

                val httpRequest = Request.Builder()
                    .url(streamRequest.url)
                    .post(body)
                    .addHeader("Authorization", "Bearer ${streamRequest.apiKey}")
                    .addHeader("Content-Type", "application/json")
                    .addHeader("Accept", "text/event-stream")
                    .build()

                val startTime = System.currentTimeMillis()
                val call = client.newCall(httpRequest)
                val aggregator = StreamAggregator()
                var chunkCount = 0
                var deltaCount = 0

                // 用 suspendCancellableCoroutine 包一层，协程取消时 cancel HTTP call
                val response = suspendCancellableCoroutine<okhttp3.Response> { continuation ->
                    continuation.invokeOnCancellation {
                        call.cancel()
                        android.util.Log.d(TAG, "Stream HTTP call cancelled by coroutine")
                    }
                    try {
                        val resp = call.execute()
                        continuation.resumeWith(Result.success(resp))
                    } catch (e: Exception) {
                        continuation.resumeWith(Result.failure(e))
                    }
                }

                response.use { resp ->
                    if (!resp.isSuccessful) {
                        val errorBody = resp.body?.string() ?: "Empty error body"
                        android.util.Log.e(TAG, "Stream HTTP ${resp.code}: $errorBody")
                        if (isContextLengthExceeded(resp.code, errorBody)) {
                            return@withContext Result.failure(
                                ContextLengthExceededException(streamRequest.model, errorBody)
                            )
                        }
                        return@withContext Result.failure(
                            LLMHttpException(
                                provider = provider,
                                httpCode = resp.code,
                                errorBody = errorBody
                            )
                        )
                    }

                    val source = resp.body?.source()
                        ?: return@withContext Result.failure(Exception("Empty stream body"))

                    // SSE 行循环：okio.readUtf8Line 读到 EOF（null）即结束
                    //
                    // 关键修复：循环里必须插入协程取消协作点（ensureActive），否则父协程 cancel
                    // 时只能依赖 OkHttp 关闭 socket 后 readUtf8Line 抛 IOException，循环才能退出——
                    // 且原实现把"取消导致的 IOException"当作"网络中断"，break 后返回 Result.success，
                    // 上游 ReactRunner 拿到部分结果继续下一轮 LLM 调用，造成"停止按钮无效 /
                    // 下次消息复用上次的流式"的混乱。
                    // 此处显式检查 isActive，让取消信号能立即中断 SSE 循环 + 抛 CancellationException，
                    // 让调用方（ReactRunner/LLMCaller）的协程链路按取消语义干净退出。
                    while (currentCoroutineContext().isActive) {
                        val line = try {
                            source.readUtf8Line() ?: break
                        } catch (e: java.io.IOException) {
                            // 区分"父协程主动取消"与"远端真实断流"：
                            // - 取消：上游调用了 currentGenerationJob.cancel() →
                            //   invokeOnCancellation 触发 call.cancel() → readUtf8Line 抛 IOException。
                            //   此时必须抛 CancellationException 让上层协程链退出，
                            //   绝不能"返回部分成功"（那是真实网络断流的语义）。
                            // - 远端断流：coroutine 仍 isActive，把已聚合内容作为部分结果返回。
                            if (!currentCoroutineContext().isActive) {
                                android.util.Log.d(TAG, "Stream read interrupted by coroutine cancellation; propagating CancellationException")
                                throw CancellationException("streamComplete cancelled by coroutine")
                            }
                            android.util.Log.w(TAG, "Stream read interrupted: ${e.message}; emitting partial result")
                            break
                        }
                        if (line.isEmpty()) continue
                        if (!line.startsWith("data:")) continue

                        val payload = line.removePrefix("data:").trim()
                        if (payload == "[DONE]") break
                        chunkCount++
                        val deltas = try {
                            streamParser.parse(payload)
                        } catch (e: Exception) {
                            callback.onError(e)
                            emptyList()
                        }
                        for (d in deltas) {
                            deltaCount++
                            aggregator.apply(d)
                            try {
                                callback.onDelta(d)
                            } catch (cbErr: Exception) {
                                // UI 回调失败不影响主流，记录后继续
                                android.util.Log.w(TAG, "Stream callback failure: ${cbErr.message}")
                            }
                        }
                    }
                    // 循环退出后再做一次协作点检查：如果是因为取消退出，抛 CancellationException
                    // 而非返回 Result.success。ensureActive() 在已取消的协程中会立即抛异常。
                    coroutineContext.ensureActive()
                }

                val elapsed = System.currentTimeMillis() - startTime
                val finalResp = aggregator.finalize(streamRequest.model)
                val finalContentLen = finalResp.choices.firstOrNull()?.message?.content?.length ?: 0
                val finalToolCount = finalResp.choices.firstOrNull()?.let { it.message.toolCalls ?: it.toolCalls }?.size ?: 0
                val usageInfo = finalResp.usage
                android.util.Log.d(TAG, "Stream finished: chunks=$chunkCount deltas=$deltaCount " +
                    "contentLen=$finalContentLen toolCalls=$finalToolCount ${elapsed}ms " +
                    "usage(p=${usageInfo.promptTokens},c=${usageInfo.completionTokens},t=${usageInfo.totalTokens})")
                android.util.Log.d(TAG, "========== streamComplete END ==========")
                Result.success(finalResp)
            } catch (e: kotlinx.coroutines.CancellationException) {
                // 父协程取消：不要当成错误吞掉，让取消语义透传上去
                android.util.Log.d(TAG, "streamComplete cancelled: ${e.message}")
                throw e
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
     *
     * 流式调用时注入 `stream_options.include_usage=true`，要求服务端在最后一帧
     * 返回 usage 字段（OpenAI 兼容标准）。否则 `StreamAggregator` 收不到 usage，
     * 上层 `LLMCallResult.tokensUsed=0`，`TokenTrackingInterceptor` 会写入全 0 记录，
     * 导致 `TokenUsageActivity` 看不到 reactRunner 等流式调用方的 token 消耗。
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
        // 流式：要求服务端在最后一帧返回 usage（OpenAI/DeepSeek/Qwen/Doubao 等兼容）
        if (request.stream) {
            body["stream_options"] = mapOf("include_usage" to true)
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
