package com.example.chat.core.agent.infra

import android.util.Log
import com.example.chat.core.protocol.APIMessage
import com.example.chat.core.role.ModelConfig
import com.example.chat.core.protocol.ToolCall
import com.example.chat.core.protocol.ToolDefinition
import com.example.chat.infra.llm.ChatCompletionRequest
import com.example.chat.infra.llm.LLMConnector
import com.example.chat.infra.llm.LLMProviderFactory
import com.example.chat.infra.llm.SharedHttpClient
import com.example.chat.core.agent.interceptor.LLMCallRequest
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
        /** 摘要/压缩等辅助调用 */
        const val SUMMARIZER_MAX_TOKENS = 800
        /** 剥离 <think>...</think> 标签的正则 */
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

    // 缓存 provider 实例，避免重复创建
    @Volatile private var cachedConnector: LLMConnector? = null
    @Volatile private var cachedConnectorKey: String? = null
    private val connectorLock = Any()

    private fun getOrCreateConnector(provider: String, modelConfig: ModelConfig): LLMConnector {
        val key = "${provider}|${modelConfig.modelId}|${modelConfig.baseUrl}"
        if (cachedConnectorKey == key) {
            cachedConnector?.let { return it }
        }
        synchronized(connectorLock) {
            if (cachedConnectorKey == key && cachedConnector != null) {
                return cachedConnector!!
            }
            // 切换 provider 时清理旧连接池中的空闲连接
            if (cachedConnectorKey != null && cachedConnectorKey != key) {
                SharedHttpClient.evictAll()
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
     */
    suspend fun call(
        systemPrompt: String,
        userPrompt: String,
        tools: List<ToolDefinition>?,
        maxTokens: Int = DEFAULT_MAX_TOKENS,
        callerTag: String = "unknown"
    ): LLMCallResult? {
        val messages = listOf(
            APIMessage(role = "system", content = systemPrompt),
            APIMessage(role = "user", content = userPrompt)
        )
        return callWithMessages(messages, tools, maxTokens, callerTag)
    }

    /**
     * 多轮消息 LLM 调用
     */
    suspend fun callWithMessages(
        messages: List<Any>,
        tools: List<ToolDefinition>?,
        maxTokens: Int = DEFAULT_MAX_TOKENS,
        callerTag: String = "unknown"
    ): LLMCallResult? {
        val request = LLMCallRequest(
            callerTag = callerTag,
            model = preferencesStorage.currentModelId ?: "",
            messageCount = messages.size,
            toolCount = tools?.size ?: 0,
            maxTokens = maxTokens
        )
        return interceptorChain.execute(request) {
            doCallWithMessages(messages, tools, maxTokens)
        }
    }

    /**
     * 实际 LLM 调用逻辑
     */
    private suspend fun doCallWithMessages(
        messages: List<Any>,
        tools: List<ToolDefinition>?,
        maxTokens: Int
    ): LLMCallResult? {
        return try {
            val currentProvider = preferencesStorage.currentProvider
            val currentModelId = preferencesStorage.currentModelId ?: ""
            val currentBaseUrl = preferencesStorage.currentBaseUrl ?: ""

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

            val httpRequest = ChatCompletionRequest(
                model = modelConfig.modelId,
                messages = messages,
                stream = false,
                temperature = 0.3f,
                maxTokens = maxTokens,
                tools = tools,
                apiKey = modelConfig.apiKey ?: "",
                url = "${modelConfig.baseUrl.trimEnd('/')}/chat/completions"
            )

            val result = connector.complete(httpRequest)
            result.getOrNull()?.let { response ->
                val choice = response.choices.firstOrNull()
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
