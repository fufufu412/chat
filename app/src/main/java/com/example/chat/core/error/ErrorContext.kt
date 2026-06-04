package com.example.chat.core.error

/**
 * 错误分类器语境。调用方在 classify(throwable, context) 时必须提供，
 * 以解决 CancellationException 等需要上下文才能归类的情况。
 */
sealed class ErrorContext {
    object LLM : ErrorContext()
    data class Tool(val toolName: String) : ErrorContext()
    data class SubAgent(val agentIndex: Int) : ErrorContext()
    object Media : ErrorContext()
    object Generic : ErrorContext()
}
