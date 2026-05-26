package com.example.chat.core.agent.infra

import android.util.Log
import com.example.chat.core.protocol.APIMessage
import com.example.chat.core.protocol.ContentBlock
import com.example.chat.core.protocol.ImageUrlBlock
import com.example.chat.core.protocol.MultimodalAPIMessage
import com.example.chat.core.role.ModelConfig
import com.example.chat.core.protocol.ToolCall
import com.example.chat.core.protocol.ToolDefinition
import com.example.chat.infra.llm.ChatCompletionRequest
import com.example.chat.infra.llm.LLMConnector
import com.example.chat.infra.llm.LLMProviderFactory
import com.example.chat.infra.storage.PreferencesStorage
import com.example.chat.infra.storage.SecureStorage
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Agent 公共 LLM 调用器
 *
 * 封装 provider/key 读取、请求构建、响应解析。
 * 供 Orchestrator、SubAgent、Summarizer、ContextCompressor 共享使用。
 */
@Singleton
class AgentLLMCaller @Inject constructor(
    private val preferencesStorage: PreferencesStorage,
    private val secureStorage: SecureStorage
) {
    companion object {
        private const val TAG = "AgentLLMCaller"
    }

    data class LLMCallResult(
        val content: String,
        val tokensUsed: Int,
        val toolCalls: List<ToolCall>? = null,
        val finishReason: String? = null
    )

    // 缓存 provider 实例，避免重复创建（同一 provider+model+baseUrl 复用）
    private var cachedConnector: LLMConnector? = null
    private var cachedConnectorKey: String? = null

    private fun getOrCreateConnector(provider: String, modelConfig: ModelConfig): LLMConnector {
        val key = "${provider}|${modelConfig.modelId}|${modelConfig.baseUrl}"
        if (cachedConnectorKey == key && cachedConnector != null) {
            return cachedConnector!!
        }
        val connector = LLMProviderFactory.create(provider, modelConfig)
        cachedConnector = connector
        cachedConnectorKey = key
        return connector
    }

    /**
     * 基础调用（无 tools），兼容现有调用方
     */
    suspend fun call(systemPrompt: String, userPrompt: String): LLMCallResult? {
        return call(systemPrompt, userPrompt, tools = null)
    }

    /**
     * 带 tools 参数的 LLM 调用
     *
     * @param tools 工具定义列表，非 null 时 LLM 可能返回 tool_calls
     * @param imageBase64List 用户发送的图片 Base64 列表，非空时构建多模态消息
     */
    suspend fun call(
        systemPrompt: String,
        userPrompt: String,
        tools: List<ToolDefinition>?,
        imageBase64List: List<String> = emptyList()
    ): LLMCallResult? {
        val messages: List<Any> = if (imageBase64List.isNotEmpty()) {
            Log.d(TAG, "构建多模态消息，图片数量: ${imageBase64List.size}")
            val contentBlocks = mutableListOf<ContentBlock>()
            for (base64 in imageBase64List) {
                contentBlocks.add(ContentBlock(
                    type = "image_url",
                    imageUrl = ImageUrlBlock(
                        url = "data:image/png;base64,$base64",
                        detail = "low"
                    )
                ))
            }
            contentBlocks.add(ContentBlock(type = "text", text = userPrompt))
            listOf(
                APIMessage(role = "system", content = systemPrompt),
                MultimodalAPIMessage(role = "user", content = contentBlocks)
            )
        } else {
            listOf(
                APIMessage(role = "system", content = systemPrompt),
                APIMessage(role = "user", content = userPrompt)
            )
        }
        return callWithMessages(messages, tools)
    }

    /**
     * 多轮消息 LLM 调用
     *
     * 支持完整的多轮对话，包括 assistant(tool_calls) + tool(result) 消息。
     * 用于 SubAgent 的 tool_call 迭代循环。
     */
    suspend fun callWithMessages(
        messages: List<Any>,
        tools: List<ToolDefinition>?
    ): LLMCallResult? {
        return try {
            val currentProvider = preferencesStorage.currentProvider
            val currentModelId = preferencesStorage.currentModelId ?: ""
            val currentBaseUrl = preferencesStorage.currentBaseUrl

            var apiKey = secureStorage.getModelApiKey(currentProvider)
            if (apiKey.isNullOrBlank()) {
                apiKey = secureStorage.getApiKey()
            }
            if (apiKey.isNullOrBlank()) {
                Log.e(TAG, "No API key configured")
                return null
            }

            val modelConfig = ModelConfig.create(
                provider = currentProvider,
                modelId = currentModelId,
                apiKey = apiKey,
                baseUrl = currentBaseUrl
            )
            val connector = getOrCreateConnector(currentProvider, modelConfig)

            if (tools != null) {
                Log.d(TAG, "携带 ${tools.size} 个工具定义，${messages.size} 条消息调用 LLM")
            }

            val request = ChatCompletionRequest(
                model = modelConfig.modelId,
                messages = messages,
                stream = false,
                temperature = 0.3f,
                maxTokens = 2000,
                tools = tools,
                apiKey = modelConfig.apiKey ?: "",
                url = "${modelConfig.baseUrl.trimEnd('/')}/chat/completions"
            )

            val result = connector.complete(request)
            result.getOrNull()?.let { response ->
                val choice = response.choices.firstOrNull()
                LLMCallResult(
                    content = choice?.message?.content ?: "",
                    tokensUsed = response.usage.totalTokens,
                    toolCalls = choice?.let { it.message.toolCalls ?: it.toolCalls },
                    finishReason = choice?.finishReason
                )
            }
        } catch (e: Exception) {
            Log.e(TAG, "LLM 调用失败: ${e.message}", e)
            null
        }
    }
}
