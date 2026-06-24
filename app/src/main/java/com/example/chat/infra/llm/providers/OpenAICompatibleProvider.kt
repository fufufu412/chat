package com.example.chat.infra.llm.providers

import com.example.chat.core.protocol.ChatCompletionResponse
import com.example.chat.core.role.ModelConfig
import com.example.chat.infra.llm.ChatCompletionRequest
import com.example.chat.infra.llm.DefaultLLMConnector
import com.example.chat.infra.llm.LLMConnector
import com.example.chat.infra.llm.stream.StreamCallback

/**
 * OpenAI 兼容 API 的抽象基类
 * OpenAI、Qwen、DeepSeek、Local 等使用 OpenAI 兼容格式的 Provider 继承此类
 * 未来各 Provider 差异化时，只需 override 对应方法即可
 */
abstract class OpenAICompatibleProvider(
    protected val config: ModelConfig,
    protected val connector: DefaultLLMConnector
) : LLMConnector {

    protected open val tag: String = "OpenAIProvider"

    protected open val endpointPath: String = "/chat/completions"

    protected val baseUrl: String
        get() = config.baseUrl.trimEnd('/') + endpointPath

    override suspend fun complete(request: ChatCompletionRequest): Result<ChatCompletionResponse> {
        android.util.Log.d(tag, "complete: provider=${config.provider}, model=${config.modelId}, url=$baseUrl")
        val extRequest = request.copy(
            apiKey = config.apiKey ?: "",
            url = baseUrl
        )
        val result = connector.complete(extRequest)
        result.onSuccess { response ->
            val content = response.choices.firstOrNull()?.message?.content ?: ""
            val toolCalls = response.choices.firstOrNull()?.let { it.message.toolCalls ?: it.toolCalls }
            val finishReason = response.choices.firstOrNull()?.finishReason
            android.util.Log.d(tag, "========== LLM Response ==========")
            android.util.Log.d(tag, "finishReason=$finishReason, toolCalls=${toolCalls?.size ?: 0}")
            android.util.Log.d(tag, "content:\n$content")
            // tool_calls 详细日志
            toolCalls?.forEachIndexed { i, tc ->
                android.util.Log.d(tag, "tool_call[$i]: id=${tc.id}, function=${tc.function.name}, args=${tc.function.arguments.take(500)}")
            }
            android.util.Log.d(tag, "==================================")
        }.onFailure { e ->
            android.util.Log.e(tag, "complete failed: ${e.message}")
        }
        return result
    }

    override suspend fun streamComplete(
        request: ChatCompletionRequest,
        callback: StreamCallback
    ): Result<ChatCompletionResponse> {
        android.util.Log.d(tag, "streamComplete: provider=${config.provider}, model=${config.modelId}, url=$baseUrl")
        val extRequest = request.copy(
            apiKey = config.apiKey ?: "",
            url = baseUrl,
            stream = true
        )
        return connector.streamComplete(extRequest, callback)
    }
}
