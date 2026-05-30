package com.example.chat.core.agent.interceptor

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
    val attributes: MutableMap<String, Any> = mutableMapOf()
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
    val success: Boolean
)
