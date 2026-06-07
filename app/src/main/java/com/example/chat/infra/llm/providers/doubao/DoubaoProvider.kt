package com.example.chat.infra.llm.providers.doubao

import android.util.Log
import com.example.chat.core.protocol.APIMessage
import com.example.chat.core.protocol.ChatCompletionResponse
import com.example.chat.core.protocol.Choice
import com.example.chat.core.protocol.ContentBlock
import com.example.chat.core.protocol.ImageUrlBlock
import com.example.chat.core.protocol.MultimodalAPIMessage
import com.example.chat.core.protocol.ToolCall
import com.example.chat.core.protocol.ToolCallFunction
import com.example.chat.core.protocol.ToolDefinition
import com.example.chat.core.protocol.Usage
import com.example.chat.core.role.ModelConfig
import com.example.chat.infra.llm.ChatCompletionRequest
import com.example.chat.infra.llm.DefaultLLMConnector
import com.example.chat.infra.llm.LLMConnector
import com.example.chat.infra.llm.SharedHttpClient
import com.example.chat.infra.llm.ToolResult
import com.example.chat.infra.llm.providers.OpenAICompatibleProvider
import com.google.gson.Gson
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaTypeOrNull
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import javax.inject.Inject

/**
 * Doubao Provider (ByteDance Volcano Engine / Ark)
 * API: https://www.volcengine.com/docs/82379/1263482
 */
class DoubaoProvider @Inject constructor(
    config: ModelConfig,
    connector: DefaultLLMConnector
)  : OpenAICompatibleProvider(config, connector) {

    override val tag = "DoubaoProvider"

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
