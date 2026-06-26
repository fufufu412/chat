package com.example.chat.core.llm

import android.util.Log
import com.example.chat.core.protocol.APIMessage
import com.example.chat.core.protocol.CacheControlMark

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
 * Anthropic 缓存规则（参考官方文档）：
 * - 最多 4 个 cache_control breakpoint（1 个 system + 最多 3 个非 system）
 * - type 仅支持 "ephemeral"，TTL 由请求粒度控制
 * - breakpoint 之后的内容变化不影响前缀命中
 *
 * 验证可观测性：通过 [LLMCaller.LLMCallResult.cachedTokens] 观察各 provider
 * 的实际命中率,启用本控制器后 Anthropic 路径命中率应显著提升。
 *
 * 实例化方式：通过 [com.example.chat.di.PromptModule] 的 @Provides 注入,
 * 这样可以保持带默认参数的构造函数,便于直接单元测试构造。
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

    /**
     * 根据 provider + strategy 在消息列表上打 cache_control 标记。
     *
     * 打标规则：
     * - OFF 策略：不打标
     * - 非 Anthropic provider：不打标（依赖其自身的自动缓存）
     * - Anthropic provider：在 system 消息 + 最后 N 条非 system 消息上各打 1 个 breakpoint
     *
     * 最多 4 个 breakpoint，符合 Anthropic 协议限制。
     * 若消息中不含 system 消息，仅在最后 N 条非 system 上打标。
     */
    fun markMessages(messages: List<APIMessage>, provider: String): List<APIMessage> {
        if (strategy == PromptCacheStrategy.OFF) return messages
        if (!requiresExplicitMarking(provider)) return messages
        if (messages.isEmpty()) return messages

        val systemIdx = messages.indexOfFirst { it.role == "system" }
        val tailIdxs = messages.withIndex()
            .filter { it.value.role != "system" }
            .map { it.index }
            .takeLast(strategy.nonSystemBreakpoints)

        // 合并 system + 末尾 N 个非 system 索引,去重
        val markIdxs = (listOfNotNull(systemIdx.takeIf { it >= 0 }) + tailIdxs).toSet()

        if (markIdxs.isEmpty()) return messages

        var hitCount = 0
        val result = messages.mapIndexed { idx, msg ->
            if (idx in markIdxs) {
                hitCount++
                msg.copy(cacheControl = CacheControlMark())
            } else {
                msg
            }
        }
        Log.d(TAG, "cache_control.injected provider=$provider breakpoints=$hitCount " +
            "(strategy=$strategy, system=${systemIdx >= 0}, tail=${tailIdxs.size})")
        return result
    }
}
