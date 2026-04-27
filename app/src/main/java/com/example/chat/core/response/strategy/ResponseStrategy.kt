package com.example.chat.core.response.strategy

import com.example.chat.core.intent.IntentType
import com.example.chat.core.response.GenerationRequest
import com.example.chat.core.response.Response

/**
 * 策略执行结果 - 包含响应和完整的日志信息
 */
data class StrategyResult(
    val response: Response,
    val requestBody: String? = null,      // 完整的请求体 JSON
    val responseBody: String? = null,     // 完整的响应体 JSON
    val requestUrl: String? = null,       // 请求 URL
    val tokensUsed: Int = 0,              // 使用的 token 数
    val modelUsed: String? = null         // 使用的模型 ID
)

/**
 * 响应策略接口 - 策略模式
 * 每种意图类型对应一个策略实现
 */
interface ResponseStrategy {
    /**
     * 此策略支持的意图类型
     */
    val supportedIntent: IntentType

    /**
     * 判断是否可以处理该意图
     */
    fun canHandle(intent: IntentType): Boolean = intent == supportedIntent

    /**
     * 生成响应
     * @return StrategyResult 包含响应和完整日志信息
     */
    suspend fun generate(request: GenerationRequest): StrategyResult

    /**
     * 获取此策略使用的工具列表（如果有）
     */
    fun getTools(request: GenerationRequest): List<com.example.chat.core.protocol.ToolDefinition>? = null
}

/**
 * 支持工具执行的策略接口
 */
interface ToolAwareStrategy : ResponseStrategy {
    /**
     * 获取工具过滤后的列表
     */
    override fun getTools(request: GenerationRequest): List<com.example.chat.core.protocol.ToolDefinition>?
}