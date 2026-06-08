package com.example.chat.core.agent.sub.statemachine

/**
 * Token 估算校准器
 *
 * 利用 LLM API 返回的真实 token 使用量自动修正估算系数。
 * 维护一个滑动窗口的校准比率，使估算值逐步逼近真实值。
 *
 * 原理：
 * - 每次 LLM 调用后，将 API 返回的 tokensUsed 与我们的估算值对比
 * - 计算 ratio = realTokens / estimatedTokens
 * - 维护最近 N 次的 ratio 滑动窗口，取平均值作为校准系数
 * - 后续估算时乘以校准系数
 *
 * 收敛特性：
 * - 初始 calibrationFactor = 1.0（不调整）
 * - 经过 3-5 次调用后开始稳定
 * - 如果模型/内容类型变化，窗口会自动适应
 */
class TokenCalibrator(
    /** 校准窗口大小（最近 N 次调用） */
    private val windowSize: Int = DEFAULT_WINDOW_SIZE
) {
    companion object {
        /** 默认窗口大小 */
        private const val DEFAULT_WINDOW_SIZE = 10

        /** 校准系数的有效范围（防止极端值） */
        private const val MIN_FACTOR = 0.3f
        private const val MAX_FACTOR = 3.0f
    }

    /** 校准比率历史：realTokens / estimatedTokens */
    private val ratios = ArrayDeque<Float>()

    /** 全局校准系数（初始值 1.0 = 不调整） */
    @Volatile
    var calibrationFactor: Float = 1.0f
        private set

    /** 累计估算 token 数（用于与 LLM 返回的真实值配对） */
    @Volatile
    var cumulativeEstimated: Int = 0
        private set

    /**
     * 记录一次真实的 token 使用量
     *
     * @param estimatedTokens 本次 LLM 调用期间累积的估算 token 增量
     * @param realTokens LLM API 返回的真实 token 数
     */
    fun record(estimatedTokens: Int, realTokens: Int) {
        if (estimatedTokens <= 0 || realTokens <= 0) return
        val ratio = realTokens.toFloat() / estimatedTokens
        ratios.addLast(ratio)
        if (ratios.size > windowSize) ratios.removeFirst()
        val rawFactor = ratios.average().toFloat()
        calibrationFactor = rawFactor.coerceIn(MIN_FACTOR, MAX_FACTOR)
    }

    /**
     * 校准后的 token 估算
     */
    fun calibratedEstimate(rawEstimate: Int): Int {
        return (rawEstimate * calibrationFactor).toInt()
    }

    /**
     * 更新累计估算值
     */
    fun addEstimated(tokens: Int) {
        cumulativeEstimated += tokens
    }

    /**
     * 获取并重置累计估算值（用于与 LLM 返回的真实值配对）
     */
    fun consumeEstimated(): Int {
        val value = cumulativeEstimated
        cumulativeEstimated = 0
        return value
    }

    /**
     * 获取当前校准统计信息（用于日志/调试）
     */
    fun getStats(): CalibratorStats {
        return CalibratorStats(
            calibrationFactor = calibrationFactor,
            sampleCount = ratios.size,
            windowSize = windowSize,
            cumulativeEstimated = cumulativeEstimated
        )
    }
}

/**
 * 校准器统计信息
 */
data class CalibratorStats(
    val calibrationFactor: Float,
    val sampleCount: Int,
    val windowSize: Int,
    val cumulativeEstimated: Int
)
