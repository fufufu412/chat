package com.example.chat.infra.llm.providers

import com.example.chat.core.protocol.ChatCompletionResponse
import com.example.chat.core.role.ModelConfig
import com.example.chat.infra.llm.ChatCompletionRequest
import com.example.chat.infra.llm.DefaultLLMConnector
import com.example.chat.infra.llm.LLMConnector
import com.google.gson.Gson

/**
 * OpenAI 兼容 API 的抽象基类
 * OpenAI、Qwen、DeepSeek、Local 等使用 OpenAI 兼容格式的 Provider 继承此类
 * 未来各 Provider 差异化时，只需 override 对应方法即可
 */
abstract class OpenAICompatibleProvider(
    protected val config: ModelConfig
) : LLMConnector {

    protected open val endpointPath: String = "/chat/completions"

    protected val baseUrl: String
        get() = config.baseUrl.trimEnd('/') + endpointPath

    protected val connector = DefaultLLMConnector(Gson())

    override suspend fun complete(request: ChatCompletionRequest): Result<ChatCompletionResponse> {
        val extRequest = request.copy(
            apiKey = config.apiKey ?: "",
            url = baseUrl
        )
        return connector.complete(extRequest)
    }

    override suspend fun streamComplete(
        request: ChatCompletionRequest,
        callback: (String) -> Unit
    ): Result<Unit> {
        val extRequest = request.copy(
            apiKey = config.apiKey ?: "",
            url = baseUrl,
            stream = true
        )
        return connector.streamComplete(extRequest, callback)
    }
}
