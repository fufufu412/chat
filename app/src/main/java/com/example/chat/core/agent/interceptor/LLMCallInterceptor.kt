package com.example.chat.core.agent.interceptor

/**
 * LLM 调用拦截器（对标 Spring HandlerInterceptor）
 *
 * 生命周期：
 * - preHandle: 请求前。返回 false 中断调用链。仅可访问 LLMCallRequest。
 * - postHandle: 调用成功后。可访问 Request + Response。
 * - afterCompletion: 无论成功失败都执行。用于资源清理、异常记录。
 */
interface LLMCallInterceptor {
    /** 请求前拦截。返回 false 则中断调用链，不执行实际 LLM 调用。 */
    suspend fun preHandle(request: LLMCallRequest): Boolean = true

    /** LLM 调用成功后处理（仅成功时调用） */
    suspend fun postHandle(request: LLMCallRequest, response: LLMCallResponse) {}

    /** 无论成功失败都执行（类似 Spring afterCompletion） */
    suspend fun afterCompletion(request: LLMCallRequest, response: LLMCallResponse?, exception: Throwable?) {}

    /** 拦截器排序，值越小越先执行（Spring @Order 语义） */
    fun getOrder(): Int = 0
}
