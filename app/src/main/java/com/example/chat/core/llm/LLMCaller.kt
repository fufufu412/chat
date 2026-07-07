package com.example.chat.core.llm

import android.util.Log
import com.example.chat.core.error.AgentError
import com.example.chat.core.error.ErrorClassifier
import com.example.chat.core.error.ErrorContext
import com.example.chat.core.protocol.APIMessage
import com.example.chat.core.llm.ContextWindowGuard
import com.example.chat.core.role.ModelConfig
import com.example.chat.core.role.ModelContextWindowMap
import com.example.chat.core.protocol.ToolCall
import com.example.chat.core.protocol.ToolDefinition
import com.example.chat.infra.llm.ChatCompletionRequest
import com.example.chat.infra.llm.ContextLengthExceededException
import com.example.chat.infra.llm.LLMConnector
import com.example.chat.infra.llm.LLMProviderFactory
import com.example.chat.infra.llm.SharedHttpClient
import com.example.chat.infra.llm.stream.StreamCallback
import com.example.chat.infra.llm.stream.StreamDelta
import com.example.chat.core.llm.interceptor.LLMCallRequest
import com.example.chat.core.llm.interceptor.LLMCallInterceptorChain
import com.example.chat.infra.storage.PreferencesStorage
import com.google.gson.Gson
import javax.inject.Inject
import javax.inject.Singleton

/**
 * 统一 LLM 调用器
 *
 * 所有 LLM 调用的统一入口，封装 provider/key 读取、请求构建、响应解析和拦截器链。
 * 供所有需要调用 LLM 的组件使用，确保所有调用都经过拦截器（日志、token 统计等）。
 *
 * 模型配置通过 [CurrentModelResolver] 读取，与情感分析、记忆抽取等模块共享同一份
 * 「设置 → 模型配置」的当前模型，避免各调用方各自内联读 PreferencesStorage。
 */
@Singleton
class LLMCaller @Inject constructor(
    private val preferencesStorage: PreferencesStorage,
    private val currentModelResolver: CurrentModelResolver,
    private val interceptorChain: LLMCallInterceptorChain,
    private val gson: Gson,
    private val llmProviderFactory: LLMProviderFactory,
    private val thinkingStreamBus: ThinkingStreamBus,
    /**
     * Prompt cache 控制器,负责在 Anthropic 路径下为 messages 打 cache_control breakpoint。
     * 注入到此处是为了保证所有 LLM 出口都经过 cache 标记注入。
     */
    private val promptCacheController: PromptCacheController,
    /**
     * 迭代 2:全局 cache 命中率统计埋点,供 logcat 与 UI 调试使用
     */
    private val cacheMetrics: CacheMetrics
) {
    companion object {
        private const val TAG = "LLMCaller"
        /** 默认最大输出 token 数 */
        const val DEFAULT_MAX_TOKENS = 5000
        /** ReAct 单循环用：每轮要输出 thought + 工具调用，需要充足 token 预算 */
        const val REACT_MAX_TOKENS = 8000
        /** 摘要/压缩等辅助调用（含工具调用场景，需足够空间生成完整 tool_calls） */
        const val SUMMARIZER_MAX_TOKENS = 2000
        /** 上下文超限自动重试次数 */
        private const val MAX_CONTEXT_LENGTH_RETRY = 2
        /** 推理模型 thinking token 补偿系数：发送给 API 的 max_tokens 乘以此系数，为 thinking 预留空间 */
        const val THINKING_MODEL_TOKEN_MULTIPLIER = 3
        /** 剥离 <think>...</think> 标签的正则 */
        private val THINK_TAG_PATTERN = Regex("<think>[\\s\\S]*?</think>", RegexOption.DOT_MATCHES_ALL)

        /**
         * MiniMax 模型输出标记清理
         *
         * MiniMax 在 content 中可能输出自有的协议标记：
         * -  ]<]minimax[>[  内部 token 边界/流式分隔符（以及变体）
         * -  <invoke ...>...</invoke>  工具调用标签（剥标签，保留内容）
         * -  <answer>...</answer>  答案包裹标签（剥标签，保留内容）
         *
         * 这些标记不应暴露给用户，需在 content 清理时统一剥离。
         * invoke 和 answer 标签都只剥标签、保留内部内容，因为 invoke 内部可能嵌套 answer。
         *
         * 分隔符 ]<]minimax[>[ 的字符分解：] < ] m i n i m a x [ > [
         * 首尾的方括号可能有变体（缺失或重复），用可选量词覆盖。
         */
        private val MINIMAX_SEPARATOR_PATTERN = Regex("""\]?<\]?minimax\[?>\[?""")
        /** invoke 标签（仅剥标签，保留内容） */
        private val MINIMAX_INVOKE_TAG_PATTERN = Regex("""</?invoke[^>]*>""")
        /** answer 标签（仅剥标签，保留内容） */
        private val MINIMAX_ANSWER_TAG_PATTERN = Regex("""</?answer>""")

        /**
         * 清理 LLM 原始输出中的协议标记
         *
         * 按顺序清理：
         * 1. <think>...</think> — 推理模型的思考过程
         * 2. MiniMax 内部分隔符 — ]<]minimax[>[ 等变体
         * 3. MiniMax <invoke> 标签 — 剥标签，保留内容（invoke 内可能嵌套 answer）
         * 4. MiniMax <answer> 标签 — 剥标签，保留内容（answer 中是实际回复）
         */
        fun cleanRawContent(rawContent: String): String {
            var text = THINK_TAG_PATTERN.replace(rawContent, "")
            text = MINIMAX_SEPARATOR_PATTERN.replace(text, "")
            text = MINIMAX_INVOKE_TAG_PATTERN.replace(text, "")
            text = MINIMAX_ANSWER_TAG_PATTERN.replace(text, "")
            return text.trim()
        }
    }

    data class LLMCallResult(
        val content: String,
        val tokensUsed: Int,
        val promptTokens: Int = 0,
        val completionTokens: Int = 0,
        val toolCalls: List<ToolCall>? = null,
        val finishReason: String? = null,
        /** 原始响应体（用于日志记录） */
        val rawResponseBody: String? = null,
        /** 推理模型的思考 token 数（DeepSeek/Qwen 等 API 通过 completion_tokens_details 返回） */
        val reasoningTokens: Int = 0,
        /** 本次 prompt 中命中缓存的 token 数（聚合 Anthropic/DeepSeek/OpenAI 三种风格） */
        val cachedTokens: Int = 0,
        /** 本次新写入缓存的 token 数（仅 Anthropic 风格） */
        val cacheCreatedTokens: Int = 0
    ) {
        /** 缓存命中率（0.0~1.0），promptTokens 为 0 时返回 0 */
        val cacheHitRate: Float
            get() = if (promptTokens > 0) cachedTokens.toFloat() / promptTokens else 0f
    }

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
            val connector = llmProviderFactory.create(provider, modelConfig)
            cachedConnector = connector
            cachedConnectorKey = key
            return connector
        }
    }

    /**
     * 为消息列表打 cache_control breakpoint（仅 Anthropic 路径）。
     *
     * 仅当 messages 全为 APIMessage 时打标；含 MultimodalAPIMessage 或其它类型时跳过。
     * 输入 List<Any> 的混合形态在 cache 场景下本就难处理,跳过是最稳妥的选择。
     */
    private fun markCacheControlIfNeeded(messages: List<Any>, provider: String): List<Any> {
        if (messages.isEmpty()) return messages
        if (messages.none { it is APIMessage }) return messages
        if (messages.any { it !is APIMessage }) {
            // 混合形态：拆分 APIMessage 段打标后再拼回,避免打断非 APIMessage 节点
            return messages.map { item ->
                if (item is APIMessage) item else item
            }
        }
        @Suppress("UNCHECKED_CAST")
        val apiMessages = messages as List<APIMessage>
        return promptCacheController.markMessages(apiMessages, provider)
    }

    /**
     * 基础调用（无 tools），兼容现有调用方
     */
    suspend fun call(
        systemPrompt: String,
        userPrompt: String,
        maxTokens: Int = DEFAULT_MAX_TOKENS,
        callerTag: String = "unknown",
        messageId: String? = null
    ): LLMCallResult? {
        return call(systemPrompt, userPrompt, tools = null, maxTokens = maxTokens, callerTag = callerTag, messageId = messageId)
    }

    /**
     * 带 tools 参数的 LLM 调用
     */
    suspend fun call(
        systemPrompt: String,
        userPrompt: String,
        tools: List<ToolDefinition>?,
        maxTokens: Int = DEFAULT_MAX_TOKENS,
        callerTag: String = "unknown",
        messageId: String? = null
    ): LLMCallResult? {
        val messages = listOf(
            APIMessage(role = "system", content = systemPrompt),
            APIMessage(role = "user", content = userPrompt)
        )
        return callWithMessages(messages, tools, maxTokens, callerTag, messageId)
    }

    /**
     * 多轮消息 LLM 调用
     */
    suspend fun callWithMessages(
        messages: List<Any>,
        tools: List<ToolDefinition>?,
        maxTokens: Int = DEFAULT_MAX_TOKENS,
        callerTag: String = "unknown",
        messageId: String? = null,
        logRoundIndex: Int = 0,
        /** 工具选择策略，透传为请求体顶层 tool_choice（如 "required" 强制必须调用工具）；仅在携带 tools 时生效 */
        toolChoice: String? = null
    ): LLMCallResult? {
        // 通过统一入口读取当前模型配置
        val resolved = currentModelResolver.resolve()
        if (resolved == null) {
            Log.e(TAG, "No current model/api key configured")
            return null
        }
        val currentProvider = resolved.provider
        val currentModelId = resolved.modelId
        val requestUrl = "${resolved.baseUrl.trimEnd('/')}/chat/completions"

        // 仅当指定 toolChoice 且本次携带工具时，通过 extraParams 注入 tool_choice，
        // 在 API 协议层强制模型必须返回 tool_call（如 OrchestratorPlanner 使用的 "required"）
        val toolChoiceParams = if (toolChoice != null && !tools.isNullOrEmpty()) {
            mapOf("tool_choice" to toolChoice)
        } else null

        // 构建请求体用于日志
        val httpRequest = ChatCompletionRequest(
            model = currentModelId,
            messages = messages,
            stream = false,
            temperature = preferencesStorage.temperature,
            maxTokens = maxTokens,
            tools = tools,
            apiKey = "***",  // 不记录真实 key
            url = requestUrl,
            extraParams = toolChoiceParams,
            provider = currentProvider
        )
        val requestBodyJson = gson.toJson(httpRequest)

        val request = LLMCallRequest(
            callerTag = callerTag,
            model = currentModelId,
            messageCount = messages.size,
            toolCount = tools?.size ?: 0,
            maxTokens = maxTokens,
            rawRequestBody = requestBodyJson,
            requestUrl = requestUrl,
            requestMethod = "POST",
            messageId = messageId,
            logRoundIndex = logRoundIndex,
            provider = currentProvider
        )
        return interceptorChain.execute(request) {
            doCallWithMessages(messages, tools, maxTokens, toolChoice, callerTag, messageId, resolved)
        }
    }

    /**
     * 实际 LLM 调用逻辑（含上下文超限自动重试）
     */
    private suspend fun doCallWithMessages(
        messages: List<Any>,
        tools: List<ToolDefinition>?,
        maxTokens: Int,
        toolChoice: String? = null,
        callerTag: String = "unknown",
        messageId: String? = null,
        resolved: CurrentModelResolver.CurrentModelConfig? = null
    ): LLMCallResult? {
        // 优先使用调用方传入的 resolved 配置（callWithMessages 已经解析过），
        // 否则自己再解析一次（直接调用 doCallWithMessages 的场景）
        val cfg = resolved ?: currentModelResolver.resolve()
        if (cfg == null) {
            Log.e(TAG, "No current model/api key configured")
            return null
        }
        val currentProvider = cfg.provider
        val currentModelId = cfg.modelId
        val currentBaseUrl = cfg.baseUrl
        val apiKey = cfg.apiKey

        var attempt = 0
        var currentMessages = messages

        while (attempt < MAX_CONTEXT_LENGTH_RETRY + 1) {
            attempt++
            try {
                val modelConfig = ModelConfig.create(
                    provider = currentProvider,
                    modelId = currentModelId,
                    apiKey = apiKey,
                    baseUrl = currentBaseUrl
                )
                val connector = getOrCreateConnector(currentProvider, modelConfig)

                if (tools != null) {
                    Log.d(TAG, "携带 ${tools.size} 个工具定义，${currentMessages.size} 条消息调用 LLM")
                }

                // 推理模型 maxTokens 补偿：thinking token 计入 max_tokens，
                // 需放大请求的 maxTokens 为用户期望值的 THINKING_MODEL_TOKEN_MULTIPLIER 倍，
                // 确保内容部分有足够空间。上限不超过模型上下文窗口剩余空间。
                val isThinkingModel = ModelContextWindowMap.isThinkingModel(currentModelId, currentProvider)
                val effectiveMaxTokens = if (isThinkingModel) {
                    val contextWindow = ModelContextWindowMap.getContextWindow(currentModelId, currentProvider)
                    val expandedMaxTokens = maxTokens * THINKING_MODEL_TOKEN_MULTIPLIER
                    val cappedMaxTokens = minOf(expandedMaxTokens, contextWindow)
                    if (cappedMaxTokens != maxTokens) {
                        Log.d(TAG, "推理模型 maxTokens 补偿: $maxTokens → $cappedMaxTokens " +
                            "(model=$currentModelId, multiplier=$THINKING_MODEL_TOKEN_MULTIPLIER, contextWindow=$contextWindow)")
                    }
                    cappedMaxTokens
                } else {
                    maxTokens
                }

                val toolChoiceParams = if (toolChoice != null && !tools.isNullOrEmpty()) {
                    mapOf("tool_choice" to toolChoice)
                } else null

                // 在构建请求前为消息打 cache_control breakpoint（仅 Anthropic 路径）
                val markedMessages = markCacheControlIfNeeded(currentMessages, currentProvider)

                val httpRequest = ChatCompletionRequest(
                    model = modelConfig.modelId,
                    messages = markedMessages,
                    stream = false,
                    temperature = preferencesStorage.temperature,
                    maxTokens = effectiveMaxTokens,
                    tools = tools,
                    apiKey = modelConfig.apiKey ?: "",
                    url = "${modelConfig.baseUrl.trimEnd('/')}/chat/completions",
                    extraParams = toolChoiceParams,
                    provider = currentProvider
                )

                val result = if (shouldStream(callerTag, currentProvider)) {
                    val streamCb = object : StreamCallback {
                        override fun onDelta(delta: StreamDelta) {
                            thinkingStreamBus.emitDelta(messageId, delta)
                        }
                        override fun onError(e: Throwable) {
                            thinkingStreamBus.emitError(messageId, e.message ?: "stream parse error")
                        }
                    }
                    connector.streamComplete(httpRequest.copy(stream = true), streamCb)
                } else {
                    connector.complete(httpRequest)
                }
                // 关键：失败时 result.getOrNull() 静默返回 null，会让 LLMError 永远到不了 UI。
                // 这里主动抛 cause，让下方 catch 走 ErrorClassifier → AgentError 链路，
                // 最终由 ErrorPresenter 渲染成可爱风提示。
                result.exceptionOrNull()?.let { throw it }
                return result.getOrNull()?.let { response ->
                    val choice = response.choices.firstOrNull()
                    val rawContent = choice?.message?.content ?: ""
                    val cleanContent = cleanRawContent(rawContent)

                    // 推理模型截断检测：排除 reasoningTokens，只看内容 token 是否触及用户设置的原始 maxTokens
                    val reasoningTokens = response.usage.completionTokensDetails?.reasoningTokens ?: 0
                    val effectiveCompletionTokens = if (isThinkingModel && reasoningTokens > 0) {
                        response.usage.completionTokens - reasoningTokens
                    } else {
                        response.usage.completionTokens
                    }

                    // 修正 finishReason：部分 API（如 MiniMax）在输出触及 maxTokens 时
                    // 仍报告 finishReason=tool_calls 而非 length，导致调用方无法检测截断。
                    // 推理模型用 effectiveCompletionTokens（排除 thinking token）与原始 maxTokens 比较。
                    val effectiveFinishReason = if (
                        effectiveCompletionTokens >= maxTokens
                        && choice?.finishReason != "length"
                    ) {
                        Log.w(TAG, "修正 finishReason: ${choice?.finishReason} → length " +
                            "(effectiveCompletionTokens=$effectiveCompletionTokens >= maxTokens=$maxTokens" +
                            ", completionTokens=${response.usage.completionTokens}, reasoningTokens=$reasoningTokens)")
                        "length"
                    } else {
                        choice?.finishReason
                    }

                    val responseBodyJson = gson.toJson(response)

                    // 聚合各提供商风格的 cache 命中字段
                    val cachedTokens = response.usage.promptTokensDetails?.cachedTokens ?: 0
                    val cachedFromDeepSeek = response.usage.promptCacheHitTokens
                    val cachedFromAnthropic = response.usage.cacheReadInputTokens
                    val effectiveCachedTokens = maxOf(cachedTokens, cachedFromDeepSeek, cachedFromAnthropic)
                    val cacheCreated = response.usage.cacheCreationInputTokens

                    if (effectiveCachedTokens > 0 || cacheCreated > 0) {
                        val hitPercent = if (response.usage.promptTokens > 0)
                            (effectiveCachedTokens * 100 / response.usage.promptTokens) else 0
                        Log.i(TAG, "LLM cache: prompt=${response.usage.promptTokens} cached=$effectiveCachedTokens " +
                            "(${hitPercent}%) created=$cacheCreated completion=${response.usage.completionTokens}")
                    }

                    // 迭代 2:上报 cache 命中率统计
                    cacheMetrics.recordCall(
                        provider = currentProvider,
                        promptTokens = response.usage.promptTokens,
                        cachedTokens = effectiveCachedTokens,
                        cacheCreatedTokens = cacheCreated
                    )

                    LLMCallResult(
                        content = cleanContent,
                        tokensUsed = response.usage.totalTokens,
                        promptTokens = response.usage.promptTokens,
                        completionTokens = response.usage.completionTokens,
                        toolCalls = choice?.let { it.message.toolCalls ?: it.toolCalls },
                        finishReason = effectiveFinishReason,
                        rawResponseBody = responseBodyJson,
                        reasoningTokens = reasoningTokens,
                        cachedTokens = effectiveCachedTokens,
                        cacheCreatedTokens = cacheCreated
                    )
                }
            } catch (e: ContextLengthExceededException) {
                if (attempt > MAX_CONTEXT_LENGTH_RETRY || currentMessages.size <= 2) {
                    Log.e(TAG, "上下文长度超限，重试用尽，直接失败")
                    val contextWindow = ModelContextWindowMap.getContextWindow(
                        preferencesStorage.currentModelId ?: "",
                        preferencesStorage.currentProvider
                    )
                    throw AgentError.LLMError.ContextLengthExceeded(
                        modelId = e.modelId,
                        contextWindow = contextWindow,
                        cause = e
                    )
                }
                // 裁剪最早的消息（保留 system + 最近的消息），去掉约 25%
                val trimCount = maxOf(1, (currentMessages.size - 1) / 4)
                currentMessages = currentMessages.drop(trimCount)
                Log.w(TAG, "上下文长度超限，裁剪 $trimCount 条消息后重试 (attempt $attempt)")
                continue
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.e(TAG, "LLM 调用失败: ${e.message}", e)
                val classified = ErrorClassifier().classify(e, ErrorContext.LLM)
                if (classified is AgentError) throw classified
                throw AgentError.Unknown(e)
            }
        }
        return null
    }

    /**
     * 是否启用流式调用
     *
     * 仅 ReAct 主循环走流式（thinking / content / tool_calls 都需要实时 push 给 UI 终端）；
     * 其它调用（摘要、规划、辅助）维持非流式，避免推爆 UI、避免拦截器在流式语义下的差异。
     *
     * Anthropic provider 的 SSE 协议未适配，无论 callerTag 一律走非流式。
     */
    private fun shouldStream(callerTag: String, provider: String): Boolean {
        if (provider.equals("anthropic", ignoreCase = true)) return false
        return callerTag == "react"
    }

    /**
     * 带工具调用循环的 LLM 调用
     *
     * 通用模式：调用 LLM → 检查 toolCalls → 执行工具 → 将结果追加到 messages → 循环。
     * 调用方只需提供 toolExecutor lambda 来执行具体工具。
     *
     * @param messages 初始消息列表（会被追加 assistant/tool 消息，调用方可传 MutableList）
     * @param tools 工具定义列表，null 表示不使用工具
     * @param maxTokens 最大输出 token
     * @param callerTag 日志标签
     * @param maxRounds 最大工具调用轮数
     * @param messageId 消息 ID
     * @param toolExecutor 工具执行函数：(toolName, arguments) → resultText
     * @return ToolLoopResult 包含最终文本、工具调用记录、总 token 消耗
     */
    suspend fun callWithToolLoop(
        messages: MutableList<APIMessage>,
        tools: List<ToolDefinition>?,
        maxTokens: Int = DEFAULT_MAX_TOKENS,
        callerTag: String = "tool_loop",
        maxRounds: Int = 5,
        messageId: String? = null,
        toolExecutor: suspend (toolName: String, arguments: String) -> String
    ): ToolLoopResult {
        val allToolCalls = mutableListOf<ToolCall>()
        var totalTokens = 0
        var rounds = 0

        while (rounds < maxRounds) {
            rounds++
            val llmResult = callWithMessages(messages, tools, maxTokens, callerTag, messageId)
            if (llmResult == null) {
                Log.w(TAG, "Tool loop: LLM call failed at round $rounds")
                break
            }
            totalTokens += llmResult.tokensUsed

            // 无工具调用 → 返回文本结果
            val toolCalls = llmResult.toolCalls
            if (toolCalls.isNullOrEmpty()) {
                // 截断检测：finishReason=length 说明输出被截断，内容可能不完整
                val truncated = llmResult.finishReason == "length"
                if (truncated) {
                    Log.w(TAG, "Tool loop: LLM output truncated (finishReason=length) at round $rounds, content length=${llmResult.content.length}")
                }
                return ToolLoopResult(
                    content = llmResult.content,
                    toolCalls = allToolCalls,
                    totalTokens = totalTokens,
                    truncated = truncated
                )
            }

            // 有工具调用 → 追加 assistant 消息（含 tool_calls）
            allToolCalls.addAll(toolCalls)
            messages.add(APIMessage(
                role = "assistant",
                content = llmResult.content,
                toolCalls = toolCalls
            ))

            // 执行每个工具调用，追加 tool 结果消息
            for (toolCall in toolCalls) {
                val resultText = try {
                    toolExecutor(toolCall.function.name, toolCall.function.arguments)
                } catch (e: Exception) {
                    Log.w(TAG, "Tool ${toolCall.function.name} execution failed: ${e.message}")
                    "工具执行失败：${e.message}"
                }
                messages.add(APIMessage(
                    role = "tool",
                    content = resultText,
                    toolCallId = toolCall.id
                ))
            }
        }

        // 超过最大轮数，返回最后一轮 assistant 内容或空
        Log.w(TAG, "Tool loop exceeded max rounds ($maxRounds)")
        val lastAssistantContent = messages.lastOrNull { it.role == "assistant" }?.content ?: ""
        return ToolLoopResult(
            content = lastAssistantContent,
            toolCalls = allToolCalls,
            totalTokens = totalTokens,
            truncated = true  // 超过轮数限制也视为截断
        )
    }

    data class ToolLoopResult(
        val content: String,
        val toolCalls: List<ToolCall>,
        val totalTokens: Int,
        /** LLM 输出是否被截断（finishReason=length） */
        val truncated: Boolean = false
    )

    /**
     * 通用 LLM 调用方法（供其他组件使用）
     *
     * 接受自定义的 ChatCompletionRequest，适用于需要完全控制请求参数的场景。
     * 例如：情感分析、图片处理、行程生成等特殊用途的 LLM 调用。
     */
    suspend fun callWithCustomRequest(
        request: ChatCompletionRequest,
        callerTag: String = "custom",
        messageId: String? = null,
        logRoundIndex: Int = 0
    ): LLMCallResult? {
        // 提前读 provider：拦截器上下文需要，传给 token 统计
        // 统一走 CurrentModelResolver，与 ReAct / Emotion / Memory 保持一致
        val currentProvider = currentModelResolver.resolve()?.provider ?: preferencesStorage.currentProvider
        // 构建拦截器请求上下文
        val interceptorRequest = LLMCallRequest(
            callerTag = callerTag,
            model = request.model,
            messageCount = request.messages.size,
            toolCount = request.tools?.size ?: 0,
            maxTokens = request.maxTokens,
            rawRequestBody = gson.toJson(request),
            requestUrl = request.url,
            requestMethod = "POST",
            messageId = messageId,
            logRoundIndex = logRoundIndex,
            provider = currentProvider
        )

        return interceptorChain.execute(interceptorRequest) {
            try {
                val modelConfig = ModelConfig.create(
                    provider = currentProvider,
                    modelId = request.model,
                    apiKey = request.apiKey,
                    baseUrl = request.url.substringBeforeLast("/chat/completions")
                )
                val connector = getOrCreateConnector(currentProvider, modelConfig)

                // 推理模型 maxTokens 补偿
                val isThinkingModel = ModelContextWindowMap.isThinkingModel(request.model, currentProvider)
                val effectiveRequest = if (isThinkingModel) {
                    val contextWindow = ModelContextWindowMap.getContextWindow(request.model, currentProvider)
                    val expandedMaxTokens = request.maxTokens * THINKING_MODEL_TOKEN_MULTIPLIER
                    val cappedMaxTokens = minOf(expandedMaxTokens, contextWindow)
                    if (cappedMaxTokens != request.maxTokens) {
                        Log.d(TAG, "推理模型 maxTokens 补偿(custom): ${request.maxTokens} → $cappedMaxTokens " +
                            "(model=${request.model})")
                    }
                    request.copy(maxTokens = cappedMaxTokens)
                } else {
                    request
                }

                // 为自定义请求打 cache_control breakpoint（若 provider 透传）
                val markedRequest = effectiveRequest.provider
                    ?.let { effectiveRequest.copy(messages = markCacheControlIfNeeded(effectiveRequest.messages, it)) }
                    ?: effectiveRequest

                val result = connector.complete(markedRequest)
                result.exceptionOrNull()?.let { throw it }
                result.getOrNull()?.let { response ->
                    val choice = response.choices.firstOrNull()
                    val rawContent = choice?.message?.content ?: ""
                    val cleanContent = cleanRawContent(rawContent)

                    // 推理模型截断检测：排除 reasoningTokens
                    val reasoningTokens = response.usage.completionTokensDetails?.reasoningTokens ?: 0
                    val effectiveCompletionTokens = if (isThinkingModel && reasoningTokens > 0) {
                        response.usage.completionTokens - reasoningTokens
                    } else {
                        response.usage.completionTokens
                    }

                    // 修正 finishReason：用原始 maxTokens（用户期望值）与 effectiveCompletionTokens 比较
                    val effectiveFinishReason = if (
                        effectiveCompletionTokens >= request.maxTokens
                        && choice?.finishReason != "length"
                    ) {
                        Log.w(TAG, "修正 finishReason: ${choice?.finishReason} → length " +
                            "(effectiveCompletionTokens=$effectiveCompletionTokens >= maxTokens=${request.maxTokens}" +
                            ", completionTokens=${response.usage.completionTokens}, reasoningTokens=$reasoningTokens)")
                        "length"
                    } else {
                        choice?.finishReason
                    }

                    val responseBodyJson = gson.toJson(response)

                    // 聚合各提供商风格的 cache 命中字段（参见 doCallWithMessages 注释）
                    val cachedTokens = response.usage.promptTokensDetails?.cachedTokens ?: 0
                    val cachedFromDeepSeek = response.usage.promptCacheHitTokens
                    val cachedFromAnthropic = response.usage.cacheReadInputTokens
                    val effectiveCachedTokens = maxOf(cachedTokens, cachedFromDeepSeek, cachedFromAnthropic)
                    val cacheCreated = response.usage.cacheCreationInputTokens

                    // 迭代 2:上报 cache 命中率统计
                    cacheMetrics.recordCall(
                        provider = currentProvider,
                        promptTokens = response.usage.promptTokens,
                        cachedTokens = effectiveCachedTokens,
                        cacheCreatedTokens = cacheCreated
                    )

                    LLMCallResult(
                        content = cleanContent,
                        tokensUsed = response.usage.totalTokens,
                        promptTokens = response.usage.promptTokens,
                        completionTokens = response.usage.completionTokens,
                        toolCalls = choice?.let { it.message.toolCalls ?: it.toolCalls },
                        finishReason = effectiveFinishReason,
                        rawResponseBody = responseBodyJson,
                        reasoningTokens = reasoningTokens,
                        cachedTokens = effectiveCachedTokens,
                        cacheCreatedTokens = cacheCreated
                    )
                }
            } catch (e: Exception) {
                Log.e(TAG, "自定义 LLM 调用失败: ${e.message}", e)
                null
            }
        }
    }
}
