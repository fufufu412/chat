package com.example.chat.infra.llm.providers.anthropic

import com.example.chat.core.protocol.ChatCompletionResponse
import com.example.chat.core.role.ModelConfig
import com.example.chat.infra.llm.ChatCompletionRequest
import com.example.chat.infra.llm.LLMConnector
import com.example.chat.infra.llm.stream.StreamCallback

/**
 * Anthropic Provider (placeholder)
 *
 * Anthropic 的 SSE 协议（event: content_block_delta）与 OpenAI 风格不同，
 * 本次未做适配；流式调用直接 fallback 到失败，由 LLMCaller 路由层在需要时
 * 退化到 [complete]（当前 complete 也尚未实现，调用方应避免选择此 provider）。
 */
class AnthropicProvider(private val config: ModelConfig) : LLMConnector {
    override suspend fun complete(request: ChatCompletionRequest): Result<ChatCompletionResponse> {
        return Result.failure(Exception("Anthropic provider not implemented"))
    }

    override suspend fun streamComplete(
        request: ChatCompletionRequest,
        callback: StreamCallback
    ): Result<ChatCompletionResponse> {
        return Result.failure(Exception("Anthropic streaming not implemented"))
    }
}
