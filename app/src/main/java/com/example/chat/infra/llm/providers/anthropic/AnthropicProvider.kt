package com.example.chat.infra.llm.providers.anthropic

import com.example.chat.core.protocol.ChatCompletionResponse
import com.example.chat.core.role.ModelConfig
import com.example.chat.infra.llm.ChatCompletionRequest
import com.example.chat.infra.llm.LLMConnector

/**
 * Anthropic Provider (placeholder)
 */
class AnthropicProvider(private val config: ModelConfig) : LLMConnector {
    override suspend fun complete(request: ChatCompletionRequest): Result<ChatCompletionResponse> {
        return Result.failure(Exception("Anthropic provider not implemented"))
    }

    override suspend fun streamComplete(
        request: ChatCompletionRequest,
        callback: (String) -> Unit
    ): Result<Unit> {
        return Result.failure(Exception("Anthropic streaming not implemented"))
    }
}
