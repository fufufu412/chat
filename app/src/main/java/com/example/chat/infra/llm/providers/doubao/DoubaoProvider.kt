package com.example.chat.infra.llm.providers.doubao

import com.example.chat.core.protocol.APIMessage
import com.example.chat.core.protocol.ChatCompletionResponse
import com.example.chat.core.protocol.Choice
import com.example.chat.core.protocol.MultimodalAPIMessage
import com.example.chat.core.protocol.ToolCall
import com.example.chat.core.protocol.ToolCallFunction
import com.example.chat.core.protocol.ToolDefinition
import com.example.chat.core.protocol.Usage
import com.example.chat.core.role.ModelConfig
import com.example.chat.infra.llm.ChatCompletionRequest
import com.example.chat.infra.llm.LLMConnector
import com.example.chat.infra.llm.ToolResult
import com.google.gson.Gson
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaTypeOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.util.concurrent.TimeUnit

/**
 * Doubao Provider (ByteDance Volcano Engine / Ark)
 * API: https://www.volcengine.com/docs/82379/1263482
 */
class DoubaoProvider(private val config: ModelConfig) : LLMConnector {

    private val gson = Gson()
    private val tag = "DoubaoProvider"

    // 共享 OkHttpClient：复用连接池 + 自动重试
    private val sharedClient = OkHttpClient.Builder()
        .connectTimeout(30, TimeUnit.SECONDS)
        .readTimeout(120, TimeUnit.SECONDS)
        .writeTimeout(60, TimeUnit.SECONDS)  // 增大 writeTimeout，15MB 请求体需要更长时间
        .retryOnConnectionFailure(true)  // 自动重试连接失败（包括 Software caused connection abort）
        .build()

    override suspend fun complete(request: ChatCompletionRequest): Result<ChatCompletionResponse> {
        return withContext(Dispatchers.IO) {
            try {
                // Build Doubao API request format (with image upload if needed)
                val doubaoRequest = buildDoubaoRequestWithUpload(request)
                val json = gson.toJson(doubaoRequest)
                android.util.Log.d(tag, "Request: $json")
                val body = json.toRequestBody("application/json".toMediaTypeOrNull())

                // Use /responses endpoint (not /chat/completions)
                val url = config.baseUrl.trimEnd('/') + "/responses"

                val httpRequest = Request.Builder()
                    .url(url)
                    .post(body)
                    .addHeader("Authorization", "Bearer ${config.apiKey ?: ""}")
                    .addHeader("Content-Type", "application/json")
                    .build()

                val response = sharedClient.newCall(httpRequest).execute()

                if (!response.isSuccessful) {
                    val errorBody = response.body?.string() ?: "Empty response"
                    android.util.Log.e(tag, "Error Response: $errorBody")
                    return@withContext Result.failure(
                        Exception("HTTP ${response.code}: $errorBody")
                    )
                }

                val responseBody = response.body?.string()
                    ?: return@withContext Result.failure(Exception("Empty response"))

                android.util.Log.d(tag, "Raw Response: $responseBody")

                // Parse Doubao response and convert to standard format
                val doubaoResponse = gson.fromJson(responseBody, DoubaoResponse::class.java)
                android.util.Log.d(tag, "Parsed DoubaoResponse: $doubaoResponse")
                val completionResponse = convertToChatCompletionResponse(doubaoResponse, request.model)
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
                val doubaoRequest = buildDoubaoRequest(request)
                val json = gson.toJson(doubaoRequest)
                val body = json.toRequestBody("application/json".toMediaTypeOrNull())

                val url = config.baseUrl.trimEnd('/') + "/responses"

                val httpRequest = Request.Builder()
                    .url(url)
                    .post(body)
                    .addHeader("Authorization", "Bearer ${config.apiKey ?: ""}")
                    .addHeader("Content-Type", "application/json")
                    .addHeader("Accept", "text/event-stream")
                    .build()

                sharedClient.newCall(httpRequest).execute().use { response ->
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

    /**
     * Build Doubao API request format
     */
    private fun buildDoubaoRequest(request: ChatCompletionRequest): DoubaoRequest {
        val inputContent = mutableListOf<DoubaoContent>()

        for (msg in request.messages) {
            when (msg) {
                is APIMessage -> {
                    when (msg.role) {
                        "system" -> {
                            inputContent.add(DoubaoContent(type = "input_text", text = msg.content))
                        }
                        "user" -> {
                            inputContent.add(DoubaoContent(type = "input_text", text = msg.content))
                        }
                        "assistant" -> {
                            inputContent.add(DoubaoContent(type = "input_text", text = "[助理]: ${msg.content}"))
                        }
                    }
                }
                is MultimodalAPIMessage -> {
                    var hasImage = false
                    for (block in msg.content) {
                        when (block.type) {
                            "text" -> {
                                if (!block.text.isNullOrBlank()) {
                                    inputContent.add(DoubaoContent(type = "input_text", text = block.text))
                                }
                            }
                            "image_url" -> {
                                hasImage = true
                            }
                        }
                    }
                    if (hasImage) {
                        inputContent.add(DoubaoContent(
                            type = "input_text",
                            text = "[用户发送了一张图片]"
                        ))
                    }
                }
            }
        }

        val input = listOf(
            DoubaoInput(
                role = "user",
                content = inputContent
            )
        )

        val doubaoTools = convertToolsToDoubao(request.tools)
        android.util.Log.d("DoubaoProvider", "Tools converted: ${doubaoTools?.size ?: 0}")

        return DoubaoRequest(
            model = request.model,
            input = input,
            stream = request.stream,
            tools = doubaoTools
        )
    }

    /**
     * Convert OpenAI-style tools to Doubao format
     */
    private fun convertToolsToDoubao(tools: List<ToolDefinition>?): List<DoubaoTool>? {
        if (tools.isNullOrEmpty()) {
            android.util.Log.d("DoubaoProvider", "convertToolsToDoubao: tools is null or empty")
            return null
        }

        return tools.mapNotNull { tool ->
            try {
                DoubaoTool(
                    type = "function",
                    name = tool.function.name,
                    description = tool.function.description,
                    parameters = convertParametersToDoubao(tool.function.parameters)
                )
            } catch (e: Exception) {
                android.util.Log.e("DoubaoProvider", "Error converting tool ${tool.function.name}: ${e.message}")
                null
            }
        }
    }

    /**
     * Convert OpenAI-style parameters to Doubao format
     */
    private fun convertParametersToDoubao(parameters: Map<String, Any>): DoubaoParameters {
        val properties = mutableMapOf<String, DoubaoProperty>()

        @Suppress("UNCHECKED_CAST")
        val propsMap = parameters["properties"] as? Map<String, Map<String, Any>>
        propsMap?.forEach { (name, prop) ->
            val type = prop["type"] as? String ?: "string"
            val description = prop["description"] as? String
            properties[name] = DoubaoProperty(type = type, description = description)
        }

        return DoubaoParameters(
            type = "object",
            properties = properties
        )
    }

    /**
     * Build Doubao API request with image upload support
     */
    private suspend fun buildDoubaoRequestWithUpload(request: ChatCompletionRequest): DoubaoRequest {
        val inputContent = mutableListOf<DoubaoContent>()

        for (msg in request.messages) {
            when (msg) {
                is APIMessage -> {
                    when (msg.role) {
                        "system" -> {
                            inputContent.add(DoubaoContent(type = "input_text", text = msg.content))
                        }
                        "user" -> {
                            inputContent.add(DoubaoContent(type = "input_text", text = msg.content))
                        }
                        "assistant" -> {
                            inputContent.add(DoubaoContent(type = "input_text", text = "[助理]: ${msg.content}"))
                        }
                    }
                }
                is MultimodalAPIMessage -> {
                    for (block in msg.content) {
                        when (block.type) {
                            "text" -> {
                                if (!block.text.isNullOrBlank()) {
                                    inputContent.add(DoubaoContent(type = "input_text", text = block.text))
                                }
                            }
                            "image_url" -> {
                                block.imageUrl?.url?.let { url ->
                                    android.util.Log.d(tag, "Processing image_url: ${url.take(100)}...")
                                    if (url.startsWith("data:image")) {
                                        android.util.Log.d(tag, "Using base64 data URL directly for vision")
                                        inputContent.add(DoubaoContent(
                                            type = "input_image",
                                            text = null,
                                            imageUrl = url
                                        ))
                                    } else {
                                        android.util.Log.d(tag, "Using URL directly: $url")
                                        inputContent.add(DoubaoContent(
                                            type = "input_image",
                                            text = null,
                                            imageUrl = url
                                        ))
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }

        val input = listOf(
            DoubaoInput(
                role = "user",
                content = inputContent
            )
        )

        return DoubaoRequest(
            model = request.model,
            input = input,
            stream = request.stream,
            tools = convertToolsToDoubao(request.tools)
        )
    }

    /**
     * Convert Doubao response to standard ChatCompletionResponse
     */
    private fun convertToChatCompletionResponse(doubaoResponse: DoubaoResponse, model: String): ChatCompletionResponse {
        android.util.Log.d(tag, "Converting response. Output count: ${doubaoResponse.output?.size}")

        doubaoResponse.output?.forEachIndexed { index, output ->
            android.util.Log.d(tag, "Output[$index]: type=${output.type}, hasContent=${output.content != null}, hasSummary=${output.summary != null}, name=${output.name}, args=${output.arguments?.take(50)}")
        }

        val messageItem = doubaoResponse.output?.filter { it.type == "message" && it.content != null }?.firstOrNull()
        android.util.Log.d(tag, "Found message item: ${messageItem != null}")

        var outputText = ""
        if (messageItem?.content != null && messageItem.content.isNotEmpty()) {
            val textContent = messageItem.content.filter { it.type == "output_text" }.firstOrNull()
            outputText = textContent?.text ?: ""
        }

        android.util.Log.d(tag, "Extracted outputText length: ${outputText.length}")

        val functionCalls = doubaoResponse.output?.filter { it.type == "function_call" && it.name != null }
        android.util.Log.d(tag, "Found function calls: ${functionCalls?.size ?: 0}")

        val toolCalls = functionCalls?.map { fc ->
            ToolCall(
                id = fc.callId ?: fc.id ?: "",
                type = "function",
                function = ToolCallFunction(
                    name = fc.name ?: "",
                    arguments = fc.arguments ?: "{}"
                )
            )
        }

        val finishReason = if (toolCalls?.isNotEmpty() == true) "tool_calls" else "stop"

        return ChatCompletionResponse(
            id = doubaoResponse.id ?: "doubao-${System.currentTimeMillis()}",
            `object` = "chat.completion",
            created = System.currentTimeMillis() / 1000,
            model = model,
            choices = listOf(
                Choice(
                    index = 0,
                    message = APIMessage(role = "assistant", content = outputText),
                    finishReason = finishReason,
                    toolCalls = toolCalls
                )
            ),
            usage = Usage(
                promptTokens = doubaoResponse.usage?.inputTokens ?: 0,
                completionTokens = doubaoResponse.usage?.outputTokens ?: 0,
                totalTokens = (doubaoResponse.usage?.inputTokens ?: 0) + (doubaoResponse.usage?.outputTokens ?: 0)
            )
        )
    }

    override suspend fun completeWithImage(
        imageBase64: String,
        prompt: String,
        model: String,
        tools: List<ToolDefinition>?
    ): Result<ChatCompletionResponse> {
        return withContext(Dispatchers.IO) {
            try {
                android.util.Log.d(tag, "========== Sending Image to Doubao LLM ==========")
                android.util.Log.d(tag, "Image Base64 length: ${imageBase64.length}")
                android.util.Log.d(tag, "Prompt: $prompt")

                val inputContent = listOf(
                    DoubaoContent(
                        type = "input_image",
                        imageUrl = "data:image/png;base64,$imageBase64"
                    ),
                    DoubaoContent(
                        type = "input_text",
                        text = prompt
                    )
                )

                val input = listOf(
                    DoubaoInput(
                        role = "user",
                        content = inputContent
                    )
                )

                val doubaoTools = if (tools.isNullOrEmpty()) null else convertToolsToDoubao(tools)

                val doubaoRequest = DoubaoRequest(
                    model = model,
                    input = input,
                    stream = false,
                    tools = doubaoTools
                )

                val json = gson.toJson(doubaoRequest)
                android.util.Log.d(tag, "Image Request: model=$model, hasTools=${doubaoTools != null}")
                val body = json.toRequestBody("application/json".toMediaTypeOrNull())

                val url = config.baseUrl.trimEnd('/') + "/responses"

                val httpRequest = Request.Builder()
                    .url(url)
                    .post(body)
                    .addHeader("Authorization", "Bearer ${config.apiKey ?: ""}")
                    .addHeader("Content-Type", "application/json")
                    .build()

                val response = sharedClient.newCall(httpRequest).execute()

                if (!response.isSuccessful) {
                    val errorBody = response.body?.string() ?: "Empty response"
                    android.util.Log.e(tag, "Error Response: $errorBody")
                    return@withContext Result.failure(
                        Exception("HTTP ${response.code}: $errorBody")
                    )
                }

                val responseBody = response.body?.string()
                    ?: return@withContext Result.failure(Exception("Empty response"))

                android.util.Log.d(tag, "Raw Response: $responseBody")

                val doubaoResponse = gson.fromJson(responseBody, DoubaoResponse::class.java)
                val completionResponse = convertToChatCompletionResponse(doubaoResponse, model)
                Result.success(completionResponse)
            } catch (e: Exception) {
                android.util.Log.e(tag, "completeWithImage failed: ${e.message}", e)
                Result.failure(e)
            }
        }
    }

    override suspend fun completeWithToolResults(
        previousResponseId: String,
        toolResults: List<ToolResult>,
        model: String,
        tools: List<ToolDefinition>?
    ): Result<ChatCompletionResponse> {
        return withContext(Dispatchers.IO) {
            try {
                android.util.Log.d(tag, "========== Sending Tool Results to Doubao LLM ==========")
                android.util.Log.d(tag, "Previous Response ID: $previousResponseId")
                toolResults.forEachIndexed { index, result ->
                    val outputPreview = if (result.imageBase64 != null) {
                        "[图片 Base64: ${result.imageBase64.length} 字符]"
                    } else {
                        result.output.take(100) + if (result.output.length > 100) "..." else ""
                    }
                    android.util.Log.d(tag, "Tool Result #$index: callId=${result.callId}, output=$outputPreview")
                }
                if (!tools.isNullOrEmpty()) {
                    android.util.Log.d(tag, "Tools being sent: ${tools.size}")
                    tools.forEachIndexed { index, tool ->
                        android.util.Log.d(tag, "  Tool #$index: ${tool.function.name} - ${tool.function.description}")
                    }
                }
                android.util.Log.d(tag, "============================================================")

                val toolInputs = mutableListOf<DoubaoToolResultInput>()

                for (result in toolResults) {
                    if (result.imageBase64 != null) {
                        toolInputs.add(DoubaoToolResultInput(
                            type = "input_text",
                            text = result.output
                        ))
                        toolInputs.add(DoubaoToolResultInput(
                            type = "input_image",
                            imageUrl = "data:image/jpeg;base64,${result.imageBase64}"
                        ))
                    } else {
                        toolInputs.add(DoubaoToolResultInput(
                            type = "function_call_output",
                            callId = result.callId,
                            output = result.output
                        ))
                    }
                }

                val finalInput = if (toolInputs.isEmpty()) {
                    listOf(DoubaoToolResultInput(
                        type = "function_call_output",
                        callId = "placeholder",
                        output = " "
                    ))
                } else {
                    toolInputs
                }

                val doubaoTools = if (tools.isNullOrEmpty()) {
                    null
                } else {
                    convertToolsToDoubao(tools)
                }

                val toolResultRequest = DoubaoToolResultRequest(
                    model = model,
                    previousResponseId = previousResponseId,
                    input = finalInput,
                    tools = doubaoTools
                )

                val json = gson.toJson(toolResultRequest)
                android.util.Log.d(tag, "Tool Result Request: $json")
                val body = json.toRequestBody("application/json".toMediaTypeOrNull())

                val url = config.baseUrl.trimEnd('/') + "/responses"

                val httpRequest = Request.Builder()
                    .url(url)
                    .post(body)
                    .addHeader("Authorization", "Bearer ${config.apiKey ?: ""}")
                    .addHeader("Content-Type", "application/json")
                    .build()

                val response = sharedClient.newCall(httpRequest).execute()

                if (!response.isSuccessful) {
                    val errorBody = response.body?.string() ?: "Empty response"
                    android.util.Log.e(tag, "Error Response: $errorBody")
                    return@withContext Result.failure(
                        Exception("HTTP ${response.code}: $errorBody")
                    )
                }

                val responseBody = response.body?.string()
                    ?: return@withContext Result.failure(Exception("Empty response"))

                android.util.Log.d(tag, "Raw Response: $responseBody")

                val doubaoResponse = gson.fromJson(responseBody, DoubaoResponse::class.java)
                android.util.Log.d(tag, "Parsed DoubaoResponse: $doubaoResponse")
                val completionResponse = convertToChatCompletionResponse(doubaoResponse, model)
                Result.success(completionResponse)
            } catch (e: Exception) {
                android.util.Log.e(tag, "completeWithToolResults failed: ${e.message}", e)
                Result.failure(e)
            }
        }
    }
}
