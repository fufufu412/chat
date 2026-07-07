package com.example.chat.infra.llm

/**
 * LLM HTTP 失败异常 — 携带 HTTP 状态码、原始错误体与 provider 标识。
 *
 * 由 [DefaultLLMConnector] / [AnthropicProvider] 在 !resp.isSuccessful 分支抛出，
 * 由 [com.example.chat.core.error.ErrorClassifier.classifyHttp] 解析为友好的 AgentError。
 *
 * 设计要点：
 * - 不依赖 [okhttp3.Response]，协程栈构造时已 close，错误体只截前 4KB 即可。
 * - 携带 [provider] 用于 ErrorPresenter 文案精确化（"豆包的 key 失效" vs "OpenAI 的 key 失效"）。
 * - 不在异常中抛出 [Throwable.cause]，避免与父类 cause 混淆。
 */
class LLMHttpException(
    val provider: String,
    val httpCode: Int,
    val errorBody: String,
    override val message: String =
        "LLM HTTP $httpCode from $provider: ${errorBody.take(200)}"
) : RuntimeException(message)
