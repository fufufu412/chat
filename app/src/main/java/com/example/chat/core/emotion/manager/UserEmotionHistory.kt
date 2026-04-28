package com.example.chat.core.emotion.manager

import com.example.chat.core.emotion.model.CauseType
import com.example.chat.core.emotion.model.EmotionCause
import com.example.chat.core.emotion.model.EmotionTrend
import com.example.chat.core.emotion.model.EmotionType
import com.example.chat.core.emotion.model.EmotionVector
import com.example.chat.core.emotion.model.UserEmotionState
import javax.inject.Inject
import javax.inject.Singleton

/**
 * 用户情感历史管理器
 * 缓存用户最近的情感状态，分析情感变化趋势
 *
 * 功能：
 * 1. 缓存最近 N 条情感状态
 * 2. 计算情感趋势（升/降/稳定/波动）
 * 3. 检测情感异常（连续负面情感、情感突然变化）
 * 4. 为结构化上下文提供历史分析结果
 */
@Singleton
class UserEmotionHistory @Inject constructor() {

    // 情感历史记录（按时间顺序）
    private val emotionHistory = mutableListOf<EmotionSnapshot>()

    // 最大缓存数量
    private val maxHistorySize = 10

    /**
     * 添加情感快照到历史记录
     */
    fun addEmotion(userEmotionState: UserEmotionState): EmotionSnapshot {
        val snapshot = EmotionSnapshot(
            emotionType = userEmotionState.emotionType,
            intensity = userEmotionState.intensity,
            emotionVector = userEmotionState.emotionVector,
            timestamp = System.currentTimeMillis(),
            cause = userEmotionState.cause
        )

        emotionHistory.add(snapshot)

        // 保持最大数量限制
        while (emotionHistory.size > maxHistorySize) {
            emotionHistory.removeAt(0)
        }

        return snapshot
    }

    /**
     * 获取情感历史
     */
    fun getHistory(): List<EmotionSnapshot> = emotionHistory.toList()

    /**
     * 获取最近的 N 条情感记录
     */
    fun getRecentHistory(count: Int): List<EmotionSnapshot> {
        return if (count >= emotionHistory.size) {
            emotionHistory.toList()
        } else {
            emotionHistory.takeLast(count)
        }
    }

    /**
     * 计算情感趋势
     */
    fun calculateTrend(): EmotionTrendAnalysis {
        if (emotionHistory.size < 2) {
            return EmotionTrendAnalysis(
                trend = EmotionTrend.STABLE,
                description = "数据不足，无法判断趋势",
                consecutiveNegativeCount = if (emotionHistory.lastOrNull()?.isNegative() == true) 1 else 0,
                consecutiveSameEmotionCount = 1,
                intensityChange = 0f,
                isAbnormal = false
            )
        }

        val recent = emotionHistory.takeLast(5)  // 最近5条
        val oldest = recent.first()
        val latest = recent.last()

        // 计算强度变化
        val intensityChange = latest.intensity - oldest.intensity

        // 判断趋势
        val trend = when {
            // 检查是否波动（情感类型频繁变化）
            isFluctuating(recent) -> EmotionTrend.FLUCTUATING

            // 检查是否升温（负面情感强度上升或正面情感强度下降）
            isEscalating(recent) -> EmotionTrend.ESCALATING

            // 检查是否降温（负面情感强度下降或正面情感强度上升）
            isDeescalating(recent) -> EmotionTrend.DEESCALATING

            else -> EmotionTrend.STABLE
        }

        // 连续负面情感计数
        val consecutiveNegativeCount = countConsecutiveNegative()

        // 连续相同情感计数
        val consecutiveSameEmotionCount = countConsecutiveSameEmotion()

        // 检测异常
        val isAbnormal = isAbnormalPattern(consecutiveNegativeCount, trend)

        return EmotionTrendAnalysis(
            trend = trend,
            description = describeTrend(trend, intensityChange, consecutiveNegativeCount),
            consecutiveNegativeCount = consecutiveNegativeCount,
            consecutiveSameEmotionCount = consecutiveSameEmotionCount,
            intensityChange = intensityChange,
            isAbnormal = isAbnormal
        )
    }

    /**
     * 检测情感是否在波动
     */
    private fun isFluctuating(recent: List<EmotionSnapshot>): Boolean {
        if (recent.size < 3) return false

        // 统计情感类型变化次数
        var changes = 0
        for (i in 1 until recent.size) {
            if (recent[i].emotionType != recent[i - 1].emotionType) {
                changes++
            }
        }

        // 超过一半的变化率认为是波动
        return changes >= recent.size / 2
    }

    /**
     * 检测情感是否在升温（恶化）
     */
    private fun isEscalating(recent: List<EmotionSnapshot>): Boolean {
        if (recent.size < 2) return false

        // 统计负面情感上升或正面情感下降的次数
        var escalation = 0
        for (i in 1 until recent.size) {
            val prev = recent[i - 1]
            val curr = recent[i]

            when {
                // 负面情感增强
                prev.isNegative() && curr.isNegative() && curr.intensity > prev.intensity -> escalation++
                // 正面情感减弱
                prev.isPositive() && curr.isPositive() && curr.intensity < prev.intensity -> escalation++
                // 正面转负面
                prev.isPositive() && curr.isNegative() -> escalation += 2
                // 负面转中性
                prev.isNegative() && !curr.isNegative() && !curr.isPositive() -> escalation++
            }
        }

        return escalation >= recent.size / 2
    }

    /**
     * 检测情感是否在降温（好转）
     */
    private fun isDeescalating(recent: List<EmotionSnapshot>): Boolean {
        if (recent.size < 2) return false

        var deescalation = 0
        for (i in 1 until recent.size) {
            val prev = recent[i - 1]
            val curr = recent[i]

            when {
                // 负面情感减弱
                prev.isNegative() && curr.isNegative() && curr.intensity < prev.intensity -> deescalation++
                // 正面情感增强
                prev.isPositive() && curr.isPositive() && curr.intensity > prev.intensity -> deescalation++
                // 负面转正面
                prev.isNegative() && curr.isPositive() -> deescalation += 2
                // 正面转中性
                prev.isPositive() && !curr.isNegative() && !curr.isPositive() -> deescalation++
            }
        }

        return deescalation >= recent.size / 2
    }

    /**
     * 计算连续负面情感数量
     */
    private fun countConsecutiveNegative(): Int {
        var count = 0
        for (snapshot in emotionHistory.reversed()) {
            if (snapshot.isNegative()) {
                count++
            } else {
                break
            }
        }
        return count
    }

    /**
     * 计算连续相同情感数量
     */
    private fun countConsecutiveSameEmotion(): Int {
        if (emotionHistory.isEmpty()) return 0

        var count = 1
        val lastEmotion = emotionHistory.last().emotionType

        for (i in emotionHistory.size - 2 downTo 0) {
            if (emotionHistory[i].emotionType == lastEmotion) {
                count++
            } else {
                break
            }
        }
        return count
    }

    /**
     * 检测异常模式
     */
    private fun isAbnormalPattern(consecutiveNegative: Int, trend: EmotionTrend): Boolean {
        // 连续3条以上负面情感
        if (consecutiveNegative >= 3) return true

        // 情感在波动且强度很高
        if (trend == EmotionTrend.FLUCTUATING && emotionHistory.lastOrNull()?.intensity?.let { it >= 0.8f } == true) {
            return true
        }

        return false
    }

    /**
     * 生成趋势描述
     */
    private fun describeTrend(trend: EmotionTrend, intensityChange: Float, consecutiveNegative: Int): String {
        return when (trend) {
            EmotionTrend.ESCALATING -> {
                if (consecutiveNegative >= 3) {
                    "情感状态令人担忧，连续${consecutiveNegative}条消息都是负面情感，需要重点关注"
                } else {
                    "情感正在升温，负面情绪有所上升"
                }
            }
            EmotionTrend.DEESCALATING -> {
                "情感正在好转，状态趋于平静"
            }
            EmotionTrend.FLUCTUATING -> {
                "情感波动较大，可能需要更多倾听和理解"
            }
            EmotionTrend.STABLE -> {
                "情感状态稳定"
            }
        }
    }

    /**
     * 获取历史中最后一个快照
     */
    fun getLastSnapshot(): EmotionSnapshot? = emotionHistory.lastOrNull()

    /**
     * 获取连续负面情感数量（公开方法）
     */
    fun getConsecutiveNegativeCount(): Int = countConsecutiveNegative()

    /**
     * 清除历史
     */
    fun clear() {
        emotionHistory.clear()
    }

    /**
     * 获取会话开始以来的平均情感强度
     */
    fun getAverageIntensity(): Float {
        if (emotionHistory.isEmpty()) return 0f
        return emotionHistory.map { it.intensity }.average().toFloat()
    }

    /**
     * 获取主导情感类型
     */
    fun getDominantEmotionType(): EmotionType? {
        if (emotionHistory.isEmpty()) return null
        return emotionHistory.groupBy { it.emotionType }
            .maxByOrNull { it.value.size }
            ?.key
    }
}

/**
 * 情感快照
 */
data class EmotionSnapshot(
    val emotionType: EmotionType,
    val intensity: Float,
    val emotionVector: EmotionVector,
    val timestamp: Long,
    val cause: EmotionCause?
) {
    fun isNegative(): Boolean = emotionType.isNegative() || emotionVector.isNegativeDominant()
    fun isPositive(): Boolean = emotionType.isPositive() || emotionVector.isPositiveDominant()
}

/**
 * 情感趋势分析结果
 */
data class EmotionTrendAnalysis(
    val trend: EmotionTrend,              // 趋势方向
    val description: String,             // 趋势描述
    val consecutiveNegativeCount: Int,     // 连续负面情感数量
    val consecutiveSameEmotionCount: Int, // 连续相同情感数量
    val intensityChange: Float,          // 强度变化
    val isAbnormal: Boolean              // 是否异常
)