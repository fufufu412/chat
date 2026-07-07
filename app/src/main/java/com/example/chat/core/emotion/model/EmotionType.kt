package com.example.chat.core.emotion.model

/**
 * 细粒度情感类型枚举 (参考 Ekman, Plutchik 和 Pi AI 的情感模型)
 * 共 29 种细粒度情感，比原始 8 种更能捕捉用户复杂情感状态
 */
enum class EmotionType(
    val category: EmotionCategory,
    val chineseName: String,
    val description: String
) {
    // ========== 正面情感 (Positive) ==========
    JOY(EmotionCategory.POSITIVE, "开心", "开心、快乐、愉悦 - 基础正面情感"),
    EXCITEMENT(EmotionCategory.POSITIVE, "兴奋", "兴奋、激动、热血沸腾"),
    CONTENTMENT(EmotionCategory.POSITIVE, "满足", "满足、满意、安心"),
    AFFECTION(EmotionCategory.POSITIVE, "喜欢", "喜欢、爱慕、温暖"),
    GRATITUDE(EmotionCategory.POSITIVE, "感激", "感激、感谢、感恩"),
    HOPE(EmotionCategory.POSITIVE, "希望", "希望、期待、乐观"),
    PRIDE(EmotionCategory.POSITIVE, "自豪", "自豪、骄傲、有成就感"),
    SERENITY(EmotionCategory.POSITIVE, "平静", "平静、宁静、放松"),
    AMUSEMENT(EmotionCategory.POSITIVE, "有趣", "有趣、好玩、逗乐"),

    // ========== 负面情感 - 悲伤类 ==========
    SADNESS(EmotionCategory.NEGATIVE, "伤心", "伤心、悲伤 - 基础负面情感"),
    GRIEF(EmotionCategory.NEGATIVE, "悲痛", "悲痛、伤心欲绝、哀伤"),
    LONELINESS(EmotionCategory.NEGATIVE, "孤独", "孤独、寂寞、无人陪伴"),
    DISAPPOINTMENT(EmotionCategory.NEGATIVE, "失望", "失望、沮丧、落差感"),
    MELANCHOLY(EmotionCategory.NEGATIVE, "忧郁", "忧郁、淡淡的忧伤"),

    // ========== 负面情感 - 愤怒类 ==========
    ANGER(EmotionCategory.NEGATIVE, "愤怒", "愤怒、生气 - 强烈负面情感"),
    FRUSTRATION(EmotionCategory.NEGATIVE, "挫败", "挫败、受挫、沮丧"),
    ANNOYANCE(EmotionCategory.NEGATIVE, "烦恼", "烦恼、不耐烦、小不满"),
    RESENTMENT(EmotionCategory.NEGATIVE, "怨恨", "怨恨、厌恶、气愤"),

    // ========== 负面情感 - 恐惧类 ==========
    FEAR(EmotionCategory.NEGATIVE, "恐惧", "恐惧、害怕 - 威胁性情感"),
    ANXIETY(EmotionCategory.NEGATIVE, "焦虑", "焦虑、紧张不安"),
    WORRY(EmotionCategory.NEGATIVE, "忧虑", "忧虑、担心、操心"),
    INSECURITY(EmotionCategory.NEGATIVE, "不安", "不安全感、忐忑、慌张"),
    OVERWHELMED(EmotionCategory.NEGATIVE, "无力", "压力过大、无力应对、崩溃边缘"),

    // ========== 负面情感 - 其他 ==========
    DISGUST(EmotionCategory.NEGATIVE, "厌恶", "厌恶、反感、嫌弃"),
    ENVY(EmotionCategory.NEGATIVE, "嫉妒", "嫉妒、羡慕、眼红"),
    SHAME(EmotionCategory.NEGATIVE, "羞耻", "羞耻、惭愧、丢脸"),
    GUILT(EmotionCategory.NEGATIVE, "内疚", "内疚、愧疚、自责"),
    EMBARRASSMENT(EmotionCategory.NEGATIVE, "尴尬", "尴尬、不好意思、窘迫"),
    EXHAUSTION(EmotionCategory.NEGATIVE, "疲惫", "疲惫、累、精疲力尽"),

    // ========== 中性/复杂情感 ==========
    SURPRISE(EmotionCategory.NEUTRAL, "惊讶", "惊讶、意外、震惊"),
    CONFUSION(EmotionCategory.NEUTRAL, "困惑", "困惑、迷茫、不解"),
    CURIOSITY(EmotionCategory.NEUTRAL, "好奇", "好奇、感兴趣、想知道"),
    AFFIRMATION(EmotionCategory.NEUTRAL, "确认", "回应性确认、认同、附和、简单答应"),
    NEUTRAL(EmotionCategory.NEUTRAL, "中性", "中性、平静、无情绪"),

    // ========== 特殊情感（用于特殊场景）==========
    IRONY(EmotionCategory.SPECIAL, "反讽", "反讽、说反话"),
    SARCASM(EmotionCategory.SPECIAL, "讽刺", "讽刺、嘲笑"),
    LOVE(EmotionCategory.POSITIVE, "爱", "爱、深爱、浓烈的喜欢");

    /**
     * 是否是正面情感
     */
    fun isPositive(): Boolean = category == EmotionCategory.POSITIVE

    /**
     * 是否是负面情感
     */
    fun isNegative(): Boolean = category == EmotionCategory.NEGATIVE

    /**
     * 是否需要特殊的情感响应策略
     */
    fun needsSpecialResponse(): Boolean {
        return this in listOf(ANGER, GRIEF, ANXIETY, FEAR, SHAME, GUILT, OVERWHELMED)
    }

    /**
     * 获取情感响应优先级 (数值越高越需要优先处理)
     */
    fun getResponsePriority(): Int {
        return when (this) {
            // 高优先级 - 强烈负面情绪
            GRIEF, ANGER, FEAR, SHAME, GUILT, OVERWHELMED -> 5
            // 中优先级 - 中度负面情绪
            ANXIETY, LONELINESS, RESENTMENT, FRUSTRATION -> 4
            // 普通优先级 - 轻度负面或复杂情绪
            SADNESS, WORRY, DISAPPOINTMENT, EMBARRASSMENT, ENVY -> 3
            // 低优先级 - 正面情绪或中性
            else -> 1
        }
    }

    companion object {
        /**
         * 根据中文名称查找情感类型
         */
        fun fromChineseName(name: String): EmotionType? {
            return entries.find { it.chineseName.contains(name) || name.contains(it.chineseName) }
        }

        /**
         * 获取所有负面情感类型
         */
        fun getNegativeEmotions(): List<EmotionType> {
            return entries.filter { it.category == EmotionCategory.NEGATIVE }
        }

        /**
         * 获取所有正面情感类型
         */
        fun getPositiveEmotions(): List<EmotionType> {
            return entries.filter { it.category == EmotionCategory.POSITIVE }
        }
    }
}

/**
 * 情感类别
 */
enum class EmotionCategory {
    POSITIVE,   // 正面情感
    NEGATIVE,  // 负面情感
    NEUTRAL,   // 中性情感
    SPECIAL    // 特殊情感（反讽、讽刺等）
}

/**
 * 情感向量 - 支持多标签情感检测
 * 同时记录多个情感的强度
 */
data class EmotionVector(
    val emotions: Map<EmotionType, Float>  // 情感类型 -> 强度值 (0.0-1.0)
) {
    /**
     * 获取最高强度的情感类型
     */
    fun getDominantEmotion(): EmotionType {
        return emotions.maxByOrNull { it.value }?.key ?: EmotionType.NEUTRAL
    }

    /**
     * 获取最高强度的情感值
     */
    fun getDominantIntensity(): Float {
        return emotions.values.maxOrNull() ?: 0f
    }

    /**
     * 获取主要情感标签（用于日志和调试）
     */
    fun getPrimaryEmotionLabel(): String {
        val dominant = getDominantEmotion()
        return "${dominant.chineseName}(${String.format("%.1f", getDominantIntensity())})"
    }

    /**
     * 获取所有情感标签
     */
    fun getAllEmotionLabels(): String {
        return emotions
            .filter { it.value >= 0.2f }  // 只显示强度 >= 0.2 的情感
            .entries
            .sortedByDescending { it.value }
            .joinToString(", ") { "${it.key.chineseName}(${String.format("%.1f", it.value)})" }
    }

    /**
     * 是否达到触发阈值
     */
    fun shouldTrigger(threshold: Float = 0.6f): Boolean {
        return getDominantIntensity() >= threshold
    }

    /**
     * 是否是正面情感占主导
     */
    fun isPositiveDominant(): Boolean {
        return getDominantEmotion().isPositive()
    }

    /**
     * 是否是负面情感占主导
     */
    fun isNegativeDominant(): Boolean {
        return getDominantEmotion().isNegative()
    }

    /**
     * 获取情感混合描述
     * 例如: "开心(0.8) + 惊讶(0.3)"
     */
    fun getMixedEmotionDescription(): String {
        val sorted = emotions.filter { it.value >= 0.15f }.entries.sortedByDescending { it.value }
        return sorted.joinToString(" + ") { "${it.key.chineseName}(${String.format("%.1f", it.value)})" }
    }

    companion object {
        /**
         * 创建一个空的中性情感向量
         */
        fun neutral(): EmotionVector = EmotionVector(emptyMap())

        /**
         * 从单一情感创建向量
         */
        fun fromSingle(emotion: EmotionType, intensity: Float): EmotionVector {
            return EmotionVector(mapOf(emotion to intensity.coerceIn(0f, 1f)))
        }

        /**
         * 合并多个情感向量
         */
        fun merge(vectors: List<EmotionVector>): EmotionVector {
            val merged = mutableMapOf<EmotionType, Float>()
            for (vector in vectors) {
                for ((emotion, intensity) in vector.emotions) {
                    merged[emotion] = maxOf(merged[emotion] ?: 0f, intensity)
                }
            }
            return EmotionVector(merged)
        }
    }
}

/**
 * 情感变化趋势
 */
enum class EmotionTrend {
    ESCALATING,   // 情感强度正在上升
    STABLE,       // 情感强度稳定
    DEESCALATING, // 情感强度正在下降
    FLUCTUATING   // 情感强度波动
}

/**
 * 情感原因分析结果
 */
data class EmotionCause(
    val cause: String,           // 原因描述
    val causeType: CauseType,     // 原因类型
    val target: String? = null,   // 相关对象（如果是针对特定目标的情感）
    val isBotRelated: Boolean = false  // 是否与Bot相关
)

/**
 * 情感原因类型
 */
enum class CauseType {
    WORK,          // 工作相关
    RELATIONSHIP,  // 人际关系
    LIFE,          // 生活琐事
    HEALTH,        // 健康问题
    FINANCE,       // 财务问题
    EMOTIONAL,     // 情感问题（爱情、亲情、友情）
    SELF_ESTEEM,   // 自我认知/自尊
    BOT_BEHAVIOR,  // Bot行为相关
    USER_EXPRESSION, // 用户自我表达
    UNKNOWN         // 未知原因
}
