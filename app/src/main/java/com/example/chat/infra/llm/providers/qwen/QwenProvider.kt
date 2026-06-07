package com.example.chat.infra.llm.providers.qwen

import android.util.Log
import com.example.chat.core.protocol.ChatCompletionResponse
import com.example.chat.core.protocol.ContentBlock
import com.example.chat.core.protocol.ImageUrlBlock
import com.example.chat.core.protocol.MultimodalAPIMessage
import com.example.chat.core.protocol.ToolDefinition
import com.example.chat.core.role.ModelConfig
import com.example.chat.infra.llm.ChatCompletionRequest
import com.example.chat.infra.llm.DefaultLLMConnector
import com.example.chat.infra.llm.providers.OpenAICompatibleProvider
import javax.inject.Inject

/**
 * Qwen Provider (Alibaba Cloud / DashScope)
 * API: https://help.aliyun.com/zh/dashscope/
 * 兼容 OpenAI 格式，支持视觉模型（qwen-vl-plus、qwen-vl-max 等）
 */
class QwenProvider @Inject constructor(
    config: ModelConfig,
    connector: DefaultLLMConnector
) : OpenAICompatibleProvider(config, connector) {

    override val tag: String = "QwenProvider"

    override suspend fun completeWithImage(
        imageBase64: String,
        prompt: String,
        model: String,
        tools: List<ToolDefinition>?
    ): Result<ChatCompletionResponse> {
        Log.d(tag, "========== completeWithImage START ==========")
        Log.d(tag, "Model: $model, prompt: ${prompt.take(100)}, image base64 size: ${imageBase64.length}")
        Log.d(tag, "URL: $baseUrl, tools: ${tools?.size ?: 0}")

        val message = MultimodalAPIMessage(
            role = "user",
            content = listOf(
                ContentBlock(
                    type = "image_url",
                    imageUrl = ImageUrlBlock(
                        url = "data:image/png;base64,$imageBase64",
                        detail = "auto"
                    )
                ),
                ContentBlock(
                    type = "text",
                    text = prompt
                )
            )
        )

        val request = ChatCompletionRequest(
            model = model,
            messages = listOf(message),
            tools = tools,
            apiKey = config.apiKey ?: "",
            url = baseUrl
        )

        val result = connector.complete(request)

        result.fold(
            onSuccess = { response ->
                val content = response.choices.firstOrNull()?.message?.content
                Log.d(tag, "Success: content=${content?.length ?: 0} chars, usage=${response.usage}")
            },
            onFailure = { e ->
                Log.e(tag, "Failed: ${e.message}")
            }
        )

        Log.d(tag, "========== completeWithImage END ==========")
        return result
    }
}
