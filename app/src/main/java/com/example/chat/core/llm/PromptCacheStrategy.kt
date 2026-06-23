package com.example.chat.core.llm

/**
 * Prompt caching 策略（Hermes 风格 4 breakpoint）。
 *
 * Anthropic 显式 cache_control 协议：
 * - 在 system 消息末尾打 1 个 ephemeral breakpoint
 * - 在最后 2-3 条 user/assistant/tool 消息末尾打另 3 个 breakpoint
 * - 总计 4 个 breakpoint 是 Anthropic 的硬上限
 *
 * 其他提供商（DeepSeek、OpenAI、智谱、OpenRouter 等）走自动缓存：
 * - 只要 system prompt 在多次调用间字节一致即可命中
 * - 我们的 SystemPromptAssembler 已保证单轮对话 system prompt 稳定
 * - 因此这些提供商**不需要显式标记**
 *
 * 默认策略：`SYSTEM_TOOLS_AND_2`
 * - system prompt 末尾打标记（含工具 schema 上下文）
 * - 最近 2 条非 system 消息末尾各打标记
 * - 共 3 个 breakpoint，留一个余量给未来扩展
 */
enum class PromptCacheStrategy {
    /** 关闭显式 cache_control（仅依赖各提供商自动缓存） */
    OFF,
    /** system prompt 末尾 + 最近 3 条非 system 消息（Hermes 默认） */
    SYSTEM_AND_3,
    /** system prompt 末尾 + 最近 2 条非 system 消息（推荐：含工具 schema 一并缓存） */
    SYSTEM_TOOLS_AND_2;

    /** 该策略需要的 cache breakpoint 数量（不含 system 自动 1 个） */
    val nonSystemBreakpoints: Int
        get() = when (this) {
            OFF -> 0
            SYSTEM_AND_3 -> 3
            SYSTEM_TOOLS_AND_2 -> 2
        }
}
