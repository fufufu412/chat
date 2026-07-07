package com.example.chat.core.llm.interceptor

/**
 * LLM 调用请求上下文（不可变，构造时确定）
 *
 * preHandle 阶段唯一可用的数据，类型系统保证不会误读响应字段。
 */
data class LLMCallRequest(
    val callerTag: String,
    val model: String,
    val messageCount: Int,
    val toolCount: Int,
    val maxTokens: Int,
    val startTimeMs: Long = System.currentTimeMillis(),
    /** 扩展属性，供自定义拦截器在 preHandle 中传递数据到 postHandle */
    val attributes: MutableMap<String, Any> = mutableMapOf(),
    /** 原始请求体（JSON 格式），用于日志记录 */
    val rawRequestBody: String? = null,
    /** 请求 URL */
    val requestUrl: String? = null,
    /** 请求方法 */
    val requestMethod: String = "POST",
    /** 消息 ID，用于关联日志到具体消息 */
    val messageId: String? = null,
    /** 日志轮次序号，用于同一消息内多次 LLM 调用的排序 */
    val logRoundIndex: Int = 0,
    /** provider 名（如 "openai" / "anthropic" / "doubao"），用于按 provider 拆分 cache 命中率 */
    val provider: String = ""
)

/**
 * LLM 调用响应上下文（调用完成后才存在）
 *
 * postHandle / afterCompletion 阶段可用。
 */
data class LLMCallResponse(
    val promptTokens: Int,
    val completionTokens: Int,
    val totalTokens: Int,
    val durationMs: Long,
    val success: Boolean,
    /** 原始响应体（JSON 格式），用于日志记录 */
    val rawResponseBody: String? = null,
    /** HTTP 状态码 */
    val statusCode: Int = 200,
    /** 本次 prompt 中命中服务端缓存的 token 数（已聚合 OpenAI/DeepSeek/Anthropic 三种字段） */
    val cachedTokens: Int = 0,
    /** 本次新写入缓存的 token 数（仅 Anthropic 风格会上报） */
    val cacheCreatedTokens: Int = 0
)
