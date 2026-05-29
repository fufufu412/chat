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
import com.example.chat.core.agent.interceptor.LLMCallContext
import com.example.chat.core.agent.interceptor.LLMCallInterceptorChain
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
    private val secureStorage: SecureStorage,
    private val interceptorChain: LLMCallInterceptorChain
) {
    companion object {
        private const val TAG = "AgentLLMCaller"
        /** 默认最大输出 token 数 */
        const val DEFAULT_MAX_TOKENS = 2000
        /** 编排器规划用：需要输出 thought + 完整 agent spec */
        const val ORCHESTRATOR_MAX_TOKENS = 3500
        /** 简单子代理：通常 1-2 个工具调用 + finish */
        const val SIMPLE_SUBAGENT_MAX_TOKENS = 1200
        /** 摘要/压缩等辅助调用 */
        const val SUMMARIZER_MAX_TOKENS = 800
        /** 剥离 <think>...</think> 标签的正则（部分模型如 DeepSeek 会输出思考标签，浪费 token 并干扰解析） */
        private val THINK_TAG_PATTERN = Regex("<think>[\\s\\S]*?</think>", RegexOption.DOT_MATCHES_ALL)
    }

    data class LLMCallResult(
        val content: String,
        val tokensUsed: Int,
        val promptTokens: Int = 0,
        val completionTokens: Int = 0,
        val toolCalls: List<ToolCall>? = null,
        val finishReason: String? = null
    )

    // 缓存 provider 实例，避免重复创建（同一 provider+model+baseUrl 复用）
    // 并行子代理（SpawnParallel）可能并发调用，需要线程安全保护
    @Volatile private var cachedConnector: LLMConnector? = null
    @Volatile private var cachedConnectorKey: String? = null
    private val connectorLock = Any()

    private fun getOrCreateConnector(provider: String, modelConfig: ModelConfig): LLMConnector {
        val key = "${provider}|${modelConfig.modelId}|${modelConfig.baseUrl}"
        // 快路径：无锁读取（double-check locking）
        if (cachedConnectorKey == key) {
            cachedConnector?.let { return it }
        }
        synchronized(connectorLock) {
            // 二次检查，防止并发创建
            if (cachedConnectorKey == key && cachedConnector != null) {
                return cachedConnector!!
            }
            val connector = LLMProviderFactory.create(provider, modelConfig)
            cachedConnector = connector
            cachedConnectorKey = key
            return connector
        }
    }

    /**
     * 基础调用（无 tools），兼容现有调用方
     */
    suspend fun call(
        systemPrompt: String,
        userPrompt: String,
        maxTokens: Int = DEFAULT_MAX_TOKENS,
        callerTag: String = "unknown"
    ): LLMCallResult? {
        return call(systemPrompt, userPrompt, tools = null, maxTokens = maxTokens, callerTag = callerTag)
    }

    /**
     * 带 tools 参数的 LLM 调用
     *
     * @param tools 工具定义列表，非 null 时 LLM 可能返回 tool_calls
     * @param imageBase64List 用户发送的图片 Base64 列表，非空时构建多模态消息
     * @param maxTokens 最大输出 token 数
     */
    suspend fun call(
        systemPrompt: String,
        userPrompt: String,
        tools: List<ToolDefinition>?,
        imageBase64List: List<String> = emptyList(),
        maxTokens: Int = DEFAULT_MAX_TOKENS,
        callerTag: String = "unknown"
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
        return callWithMessages(messages, tools, maxTokens, callerTag)
    }

    /**
     * 多轮消息 LLM 调用
     *
     * 支持完整的多轮对话，包括 assistant(tool_calls) + tool(result) 消息。
     * 用于 SubAgent 的 tool_call 迭代循环。
     *
     * @param callerTag 调用方标识，用于拦截器链中的分类统计
     * @param maxTokens 最大输出 token 数，不同调用方按角色传入：
     *   编排器 3500、设备操控子代理 2000、简单子代理 1200、摘要生成 800
     */
    suspend fun callWithMessages(
        messages: List<Any>,
        tools: List<ToolDefinition>?,
        maxTokens: Int = DEFAULT_MAX_TOKENS,
        callerTag: String = "unknown"
    ): LLMCallResult? {
        val context = LLMCallContext(
            callerTag = callerTag,
            model = preferencesStorage.currentModelId ?: "",
            messageCount = messages.size,
            toolCount = tools?.size ?: 0,
            maxTokens = maxTokens
        )
        return interceptorChain.execute(context) {
            doCallWithMessages(messages, tools, maxTokens)
        }
    }

    /**
     * 实际 LLM 调用逻辑（从原 callWithMessages 提取）
     */
    private suspend fun doCallWithMessages(
        messages: List<Any>,
        tools: List<ToolDefinition>?,
        maxTokens: Int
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
                maxTokens = maxTokens,
                tools = tools,
                apiKey = modelConfig.apiKey ?: "",
                url = "${modelConfig.baseUrl.trimEnd('/')}/chat/completions"
            )

            val result = connector.complete(request)
            result.getOrNull()?.let { response ->
                val choice = response.choices.firstOrNull()
                // 剥离 <think>...</think> 标签：避免思考内容浪费后续轮次的 prompt token
                val rawContent = choice?.message?.content ?: ""
                val cleanContent = THINK_TAG_PATTERN.replace(rawContent, "").trim()
                LLMCallResult(
                    content = cleanContent,
                    tokensUsed = response.usage.totalTokens,
                    promptTokens = response.usage.promptTokens,
                    completionTokens = response.usage.completionTokens,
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
