package com.example.chat.core.llm

import android.util.Log

/**
 * Prompt cache 控制器：根据 provider 决定是否注入显式 cache_control 标记。
 *
 * 设计原则：
 * 1. **对绝大多数模型透明**：DeepSeek / OpenAI / 智谱 / OpenRouter 走自动缓存，
 *    保证 system prompt 字节稳定即可。
 * 2. **仅对 Anthropic 显式打 breakpoint**：Anthropic 要求开发者通过 cache_control 字段
 *    告诉服务器哪些 prefix 可以复用缓存。
 * 3. **不可重入失败**：如果某些 provider 拒绝 cache_control 字段，应静默忽略，
 *    不能让请求 4xx。
 *
 * 阶段 K+L 骨架版：
 * - 定义接口与默认实现
 * - 实际注入逻辑因 ChatCompletionRequest 不可修改（@SerializedName 已固定）暂留 TODO
 * - 后续阶段引入 provider-specific request 扩展字段后再启用
 *
 * 验证可观测性：通过 [LLMCaller.LLMCallResult.cachedTokens] 观察各 provider
 * 的实际命中率，**不需要等 cache_control 字段就绪也能看效果**。
 */
class PromptCacheController(
    val strategy: PromptCacheStrategy = PromptCacheStrategy.SYSTEM_TOOLS_AND_2,
    val cacheTtlMinutes: Int = 5
) {
    companion object {
        private const val TAG = "PromptCacheCtrl"

        /** Anthropic provider 名（用于检测是否启用显式 cache_control） */
        private val ANTHROPIC_PROVIDERS = setOf("anthropic", "claude")
    }

    /**
     * 判定当前 provider 是否需要显式注入 cache_control。
     */
    fun requiresExplicitMarking(provider: String): Boolean {
        return provider.lowercase() in ANTHROPIC_PROVIDERS
    }

    /**
     * 记录缓存配置（用于调试日志）。
     */
    fun logConfig(provider: String) {
        if (strategy == PromptCacheStrategy.OFF) return
        Log.d(TAG, "cache.strategy=$strategy provider=$provider " +
            "explicit=${requiresExplicitMarking(provider)} ttl=${cacheTtlMinutes}m")
    }
}
