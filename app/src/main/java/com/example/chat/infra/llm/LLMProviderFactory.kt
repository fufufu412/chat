package com.example.chat.infra.llm

import com.example.chat.core.role.ModelConfig
import com.example.chat.infra.llm.providers.anthropic.AnthropicProvider
import com.example.chat.infra.llm.providers.deepseek.DeepSeekProvider
import com.example.chat.infra.llm.providers.doubao.DoubaoProvider
import com.example.chat.infra.llm.providers.local.LocalProvider
import com.example.chat.infra.llm.providers.openai.OpenAIProvider
import com.example.chat.infra.llm.providers.qwen.QwenProvider
import javax.inject.Inject
import javax.inject.Singleton

/**
 * LLM Provider factory
 */
@Singleton
class LLMProviderFactory @Inject constructor(
    private val connector: DefaultLLMConnector
) {
    /**
     * Supported providers:
     * - openai: OpenAI GPT models
     * - doubao: ByteDance Doubao (Volcano Engine)
     * - qwen: Alibaba Qwen models
     * - deepseek: DeepSeek models
     * - anthropic: Anthropic Claude models
     * - local: Local models (Ollama, etc.)
     */
    fun create(provider: String, config: ModelConfig): LLMConnector {
        return when (provider.lowercase()) {
            "openai" -> OpenAIProvider(config, connector)
            "doubao", "volcano", "ark" -> DoubaoProvider(config, connector)
            "qwen", "quest", "aliyun" -> QwenProvider(config, connector)
            "deepseek" -> DeepSeekProvider(config, connector)
            "anthropic" -> AnthropicProvider(config)
            "local" -> LocalProvider(config, connector)
            else -> throw IllegalArgumentException("Unknown provider: $provider")
        }
    }

    companion object {
        /**
         * Get list of supported providers
         */
        @JvmStatic
        fun supportedProviders(): List<ProviderInfo> = listOf(
            ProviderInfo("openai", "OpenAI", "GPT-4, GPT-4o, GPT-3.5", "https://api.openai.com/v1"),
            ProviderInfo("doubao", "豆包 (Doubao)", "Doubao-pro, Doubao-lite", "https://ark.cn-beijing.volces.com/api/v3"),
            ProviderInfo("qwen", "千问 (Qwen)", "Qwen-Turbo, Qwen-Plus, Qwen-Max", "https://dashscope.aliyuncs.com/compatible-mode/v1"),
            ProviderInfo("deepseek", "DeepSeek", "DeepSeek-V3, DeepSeek-Coder", "https://api.deepseek.com/v1"),
            ProviderInfo("anthropic", "Anthropic", "Claude-3.5, Claude-3", "https://api.anthropic.com/v1"),
            ProviderInfo("local", "本地 (Local)", "Ollama, vLLM 等", "http://localhost:11434/v1")
        )
    }
}
