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
     * - zhipu: 智谱 GLM models
     * - minimax: MiniMax models
     * - moonshot: Moonshot / Kimi models
     * - yi: 零一万物 Yi models
     * - baichuan: 百川 models
     * - stepfun: 阶跃星辰 Step models
     * - xiaomi: 小米 MiMo models
     * - siliconflow: 硅基流动 (MaaS platform)
     * - local: Local models (Ollama, etc.)
     *
     * 所有非 local 的国产 provider 都走 OpenAI 兼容 API，
     * 由 OpenAICompatibleProvider 统一处理。
     */
    fun create(provider: String, config: ModelConfig): LLMConnector {
        return when (provider.lowercase()) {
            "openai" -> OpenAIProvider(config, connector)
            "doubao", "volcano", "ark" -> DoubaoProvider(config, connector)
            "qwen", "quest", "aliyun" -> QwenProvider(config, connector)
            "deepseek" -> DeepSeekProvider(config, connector)
            "anthropic" -> AnthropicProvider(config)
            // 国产大模型：均兼容 OpenAI API，直接使用 OpenAICompatibleProvider
            "zhipu", "glm" -> OpenAIProvider(config, connector)
            "minimax" -> OpenAIProvider(config, connector)
            "moonshot", "kimi" -> OpenAIProvider(config, connector)
            "yi", "lingyiwanwu" -> OpenAIProvider(config, connector)
            "baichuan" -> OpenAIProvider(config, connector)
            "stepfun", "step" -> OpenAIProvider(config, connector)
            "xiaomi", "mimo" -> OpenAIProvider(config, connector)
            "siliconflow", "sf" -> OpenAIProvider(config, connector)
            "local" -> LocalProvider(config, connector)
            // 未知 provider 也走 OpenAI 兼容，避免抛异常
            else -> OpenAIProvider(config, connector)
        }
    }

    companion object {
        /**
         * Get list of supported providers
         */
        @JvmStatic
        fun supportedProviders(): List<ProviderInfo> = listOf(
            ProviderInfo("openai", "OpenAI", "GPT-4o, GPT-4o-mini, GPT-3.5", "https://api.openai.com/v1"),
            ProviderInfo("doubao", "豆包 (Doubao)", "Doubao-1.5-pro, Doubao-1.5-lite", "https://ark.cn-beijing.volces.com/api/v3"),
            ProviderInfo("qwen", "千问 (Qwen)", "Qwen-Plus, Qwen-Turbo, Qwen-Max", "https://dashscope.aliyuncs.com/compatible-mode/v1"),
            ProviderInfo("deepseek", "DeepSeek", "DeepSeek-V3, DeepSeek-R1", "https://api.deepseek.com/v1"),
            ProviderInfo("anthropic", "Anthropic", "Claude-3.5, Claude-4", "https://api.anthropic.com/v1"),
            ProviderInfo("zhipu", "智谱 (GLM)", "GLM-4-Plus, GLM-4-Flash", "https://open.bigmodel.cn/api/paas/v4"),
            ProviderInfo("minimax", "MiniMax", "MiniMax-M1, abab7", "https://api.minimax.chat/v1"),
            ProviderInfo("moonshot", "Moonshot (Kimi)", "moonshot-v1-8k/32k/128k", "https://api.moonshot.cn/v1"),
            ProviderInfo("yi", "零一万物 (Yi)", "Yi-Lightning, Yi-Large", "https://api.lingyiwanwu.com/v1"),
            ProviderInfo("baichuan", "百川 (Baichuan)", "Baichuan4, Baichuan3", "https://api.baichuan-ai.com/v1"),
            ProviderInfo("stepfun", "阶跃星辰 (Step)", "Step-2, Step-2-mini", "https://api.stepfun.com/v1"),
            ProviderInfo("xiaomi", "小米 (MiMo)", "MiMo-V2-Pro, MiMo-V2-Flash", "https://api.xiaomimimo.com/v1"),
            ProviderInfo("siliconflow", "硅基流动 (SiliconFlow)", "DeepSeek-R1, Qwen-72B 等", "https://api.siliconflow.cn/v1"),
            ProviderInfo("local", "本地 (Local)", "Ollama, vLLM 等", "http://localhost:11434/v1")
        )
    }
}
