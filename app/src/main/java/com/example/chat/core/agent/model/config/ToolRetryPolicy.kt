package com.example.chat.core.agent.model.config

import kotlin.math.pow

/**
 * v4: 工具错误分类
 *
 * 区分 TRANSIENT（可重试）和 PERMANENT（不可重试）错误，
 * 用于工具重试策略的判断依据。
 *
 * TRANSIENT: 网络超时、5xx、RateLimit 等临时性错误
 * PERMANENT: Auth、参数错误、工具不存在等永久性错误
 */
enum class ToolErrorClass {
    /** 可重试的临时错误 */
    TRANSIENT,
    /** 不可重试的永久错误 */
    PERMANENT
}

/**
 * v4: 工具重试策略
 *
 * 为 SubAgent 中的工具调用提供细粒度的失败重试控制，
 * 区分 TRANSIENT（可重试）和 PERMANENT（不可重试）错误。
 *
 * 设计原则：
 * - 仅对 TRANSIENT 错误重试（网络超时、5xx、RateLimit）
 * - PERMANENT 错误直接返回，避免无效重试浪费步数
 * - 重试间隔采用指数退避 + 随机抖动
 * - 与 RetryExecutor 的全局策略解耦，工具重试在 SubAgent 内循环中处理
 */
data class ToolRetryPolicy(
    /** TRANSIENT 类错误最大重试次数 */
    val maxRetries: Int = DEFAULT_MAX_RETRIES,
    /** 初始退避间隔（毫秒） */
    val initialBackoffMs: Long = DEFAULT_INITIAL_BACKOFF_MS,
    /** 退避倍数（指数退避） */
    val backoffMultiplier: Float = DEFAULT_BACKOFF_MULTIPLIER,
    /** 最大退避间隔（毫秒），防止退避时间无限增长 */
    val maxBackoffMs: Long = DEFAULT_MAX_BACKOFF_MS,
    /**
     * 退避随机抖动因子 [0, 1)
     * 实际退避 = base * (1 + jitter * random)
     * 避免多个重试请求同时发出（雷群效应）
     */
    val jitterFactor: Float = DEFAULT_JITTER_FACTOR,
    /**
     * 连续工具失败上限（含重试）
     * 超过此数量不再重试当前工具，直接返回错误让 LLM 换策略
     */
    val consecutiveFailureLimit: Int = DEFAULT_CONSECUTIVE_FAILURE_LIMIT
) {
    companion object {
        const val DEFAULT_MAX_RETRIES = 2
        const val DEFAULT_INITIAL_BACKOFF_MS = 1_000L  // 1秒
        const val DEFAULT_BACKOFF_MULTIPLIER = 2.0f
        const val DEFAULT_MAX_BACKOFF_MS = 15_000L  // 15秒
        const val DEFAULT_JITTER_FACTOR = 0.3f
        const val DEFAULT_CONSECUTIVE_FAILURE_LIMIT = 3

        /** 默认策略 */
        val DEFAULT = ToolRetryPolicy()
    }

    /**
     * 计算第 attempt 次重试的退避时间（毫秒）
     */
    fun backoffMs(attempt: Int): Long {
        val base = (initialBackoffMs * backoffMultiplier.toDouble().pow(attempt.toDouble())).toLong()
        val clamped = base.coerceAtMost(maxBackoffMs)
        val jitter = if (jitterFactor > 0f) {
            (clamped * jitterFactor * kotlin.random.Random.nextDouble()).toLong()
        } else 0L
        return clamped + jitter
    }
}
