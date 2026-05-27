package com.example.chat.core.agent.interceptor

/**
 * LLM 调用上下文（对标 Spring HttpServletRequest/Response）
 *
 * preHandle 阶段：请求字段可用（callerTag, model, messageCount 等）
 * postHandle 阶段：响应字段可用（totalTokens, durationMs, success 等）
 */
data class LLMCallContext(
    val callerTag: String,
    val model: String,
    val messageCount: Int,
    val toolCount: Int,
    val maxTokens: Int,
    val startTimeMs: Long = System.currentTimeMillis(),
    // 响应阶段填充
    var promptTokens: Int = 0,
    var completionTokens: Int = 0,
    var totalTokens: Int = 0,
    var durationMs: Long = 0,
    var success: Boolean = false,
    // Spring 风格扩展属性
    val attributes: MutableMap<String, Any> = mutableMapOf()
)
