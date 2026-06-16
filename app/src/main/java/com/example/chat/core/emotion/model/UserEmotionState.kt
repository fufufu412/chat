package com.example.chat.core.emotion.model

import com.example.chat.core.emotion.strategy.RegulationStrategy

/**
 * 增强版用户情感状态
 * 在用户输入时分析，用于引导大模型生成匹配情感的回复
 */
data class UserEmotionState(
    val emotionType: EmotionType,              // 主要情感类型
    val intensity: Float,                       // 强度值 0.0-1.0
    val emotionVector: EmotionVector,           // 完整情感向量（多标签）
    val timestamp: Long = System.currentTimeMillis(),
    val textPreview: String = "",              // 用户输入的文本预览
    val cause: EmotionCause? = null,           // 情感原因分析
    val recommendedStrategies: List<RegulationStrategy> = emptyList(),  // 推荐的调节策略
    val trend: EmotionTrend = EmotionTrend.STABLE,  // 情感趋势
    val conversationContext: Map<String, Any> = emptyMap()  // 对话上下文
) {
    /**
     * 获取情感标签
     */
    fun getEmotionLabel(): String {
        return emotionType.chineseName
    }

    /**
     * 获取情感强度描述
     */
    fun getIntensityDescription(): String {
        return when {
            intensity < 0.2f -> "非常轻微"
            intensity < 0.4f -> "轻微"
            intensity < 0.6f -> "中等"
            intensity < 0.8f -> "较强烈"
            else -> "非常强烈"
        }
    }

    /**
     * 是否需要特别的情感响应
     */
    fun needsEmotionalResponse(): Boolean {
        return intensity >= 0.5f && emotionType != EmotionType.NEUTRAL
    }

    /**
     * 是否是正面情感主导
     */
    fun isPositive(): Boolean {
        return emotionVector.isPositiveDominant()
    }

    /**
     * 是否是负面情感主导
     */
    fun isNegative(): Boolean {
        return emotionVector.isNegativeDominant()
    }

    /**
     * 获取完整的情感描述
     */
    fun getFullDescription(): String {
        return buildString {
            append("用户情感: ${getEmotionLabel()}（${getIntensityDescription()}）")
            if (emotionVector.emotions.size > 1) {
                append(" | 混合: ${emotionVector.getMixedEmotionDescription()}")
            }
            cause?.let {
                append(" | 原因: ${it.cause}")
            }
            if (recommendedStrategies.isNotEmpty()) {
                append(" | 策略: ${recommendedStrategies.joinToString { it.chineseName }}")
            }
        }
    }

    /**
     * 构建情感化的回复引导
     * 用于注入到Prompt中引导大模型生成合适的回复
     */
    fun buildResponseGuidance(): String {
        return buildString {
            appendLine("【用户情感状态】")
            appendLine("情感: ${getEmotionLabel()}（${getIntensityDescription()}）")

            // 如果有混合情感，显示所有主要情感
            if (emotionVector.emotions.size > 1) {
                appendLine("情感构成: ${emotionVector.getMixedEmotionDescription()}")
            }

            // 原因
            cause?.let {
                appendLine("用户当前状态可能与${it.cause}有关")
            }

            // 情感趋势
            if (trend != EmotionTrend.STABLE) {
                appendLine("情感趋势: ${when (trend) {
                    EmotionTrend.ESCALATING -> "正在升温/恶化"
                    EmotionTrend.DEESCALATING -> "正在平复/好转"
                    EmotionTrend.FLUCTUATING -> "波动不定"
                    else -> ""
                }}")
            }

            appendLine()
            appendLine("【回复指导】")

            // 根据情感类型提供具体的回复指导
            when (emotionType) {
                // 悲伤类
                EmotionType.SADNESS, EmotionType.GRIEF -> {
                    appendLine("- 用户情绪低落，请用温暖安慰的语气回应")
                    appendLine("- 展现理解和同理心，表达关心和支持")
                    appendLine("- 不要轻视或忽视用户的感受")
                    appendLine("- 可以适度倾听，不要急于给建议")
                }
                EmotionType.LONELINESS -> {
                    appendLine("- 用户感到孤独渴望陪伴")
                    appendLine("- 用温暖的话语表达关心和在乎")
                    appendLine("- 可以主动询问用户发生了什么")
                    appendLine("- 表达愿意陪伴的态度")
                }
                EmotionType.DISAPPOINTMENT, EmotionType.MELANCHOLY -> {
                    appendLine("- 用户有些失落和忧郁")
                    appendLine("- 用温和的语气安慰")
                    appendLine("- 可以尝试引导用户谈论积极的话题")
                }

                // 愤怒类
                EmotionType.ANGER, EmotionType.RESENTMENT -> {
                    appendLine("- 用户感到愤怒，请冷静耐心地回应")
                    appendLine("- 先认可用户的感受，不要争辩或反驳")
                    appendLine("- 等用户情绪稳定后再沟通")
                    appendLine("- 避免火上浇油，不要讲道理")
                }
                EmotionType.FRUSTRATION, EmotionType.ANNOYANCE -> {
                    appendLine("- 用户感到挫败和烦躁")
                    appendLine("- 表示理解和耐心")
                    appendLine("- 可以提供安慰和鼓励")
                }

                // 恐惧/焦虑类
                EmotionType.FEAR, EmotionType.ANXIETY -> {
                    appendLine("- 用户感到害怕或焦虑")
                    appendLine("- 用稳定和安心的语气回应")
                    appendLine("- 提供安全感和支持")
                    appendLine("- 可以询问用户担心什么，表达愿意帮助")
                }
                EmotionType.WORRY, EmotionType.INSECURITY -> {
                    appendLine("- 用户有些担心和不安")
                    appendLine("- 提供安慰和保证")
                    appendLine("- 耐心倾听用户的顾虑")
                }
                EmotionType.OVERWHELMED -> {
                    appendLine("- 用户感到压力过大，快要崩溃")
                    appendLine("- 首要任务是让用户冷静下来")
                    appendLine("- 不要给太多信息或建议，减轻负担")
                    appendLine("- 表达理解和支持，给予安慰")
                }

                // 羞耻/内疚类
                EmotionType.SHAME, EmotionType.GUILT -> {
                    appendLine("- 用户可能感到羞耻或内疚")
                    appendLine("- 不要批评或指责")
                    appendLine("- 温和地安慰，帮助用户放下")
                    appendLine("- 可以表达「没关系」、「不用太自责」")
                }
                EmotionType.EMBARRASSMENT -> {
                    appendLine("- 用户感到尴尬")
                    appendLine("- 用温和的方式缓解尴尬")
                    appendLine("- 不要过度提及让用户更尴尬的事")
                }

                // 其他负面
                EmotionType.DISGUST -> {
                    appendLine("- 用户表达厌恶")
                    appendLine("- 尊重用户的感受")
                    appendLine("- 避免为用户不喜欢的事物辩护")
                }
                EmotionType.ENVY -> {
                    appendLine("- 用户可能有些嫉妒或羡慕")
                    appendLine("- 不要轻视或嘲讽")
                    appendLine("- 可以温和地引导")
                }
                EmotionType.EXHAUSTION -> {
                    appendLine("- 用户感到疲惫")
                    appendLine("- 关心用户的身体状况")
                    appendLine("- 避免继续给用户增加负担")
                }

                // 正面情感
                EmotionType.JOY, EmotionType.EXCITEMENT -> {
                    appendLine("- 用户心情很好！用轻松愉快的语气回应")
                    appendLine("- 可以与用户一起分享快乐")
                    appendLine("- 展现活泼和热情的一面")
                }
                EmotionType.CONTENTMENT, EmotionType.SERENITY -> {
                    appendLine("- 用户感到满足和平静")
                    appendLine("- 用温和舒适的语气回应")
                    appendLine("- 可以延续这种轻松的氛围")
                }
                EmotionType.AFFECTION, EmotionType.LOVE -> {
                    appendLine("- 用户表达喜欢或爱意")
                    appendLine("- 真诚友善地回应这份感情")
                    appendLine("- 可以表达温暖和关心")
                }
                EmotionType.GRATITUDE -> {
                    appendLine("- 用户表达感谢")
                    appendLine("- 礼貌地回应感谢")
                    appendLine("- 表达「不客气」、「应该的」")
                }
                EmotionType.HOPE, EmotionType.PRIDE -> {
                    appendLine("- 用户充满希望或自豪")
                    appendLine("- 给予鼓励和肯定")
                    appendLine("- 支持用户的积极状态")
                }
                EmotionType.AMUSEMENT -> {
                    appendLine("- 用户觉得有趣")
                    appendLine("- 用幽默的方式回应")
                    appendLine("- 可以一起笑")
                }

                // 中性/复杂
                EmotionType.SURPRISE -> {
                    appendLine("- 用户感到惊讶")
                    appendLine("- 适当表达共鸣")
                    appendLine("- 保持好奇和开放式对话")
                }
                EmotionType.CONFUSION -> {
                    appendLine("- 用户感到困惑")
                    appendLine("- 帮助用户理清思路")
                    appendLine("- 耐心解释和回答")
                }
                EmotionType.CURIOSITY -> {
                    appendLine("- 用户充满好奇")
                    appendLine("- 满足用户的好奇心")
                    appendLine("- 可以一起探索有趣的话题")
                }
                EmotionType.NEUTRAL -> {
                    appendLine("- 用户情绪平稳")
                    appendLine("- 保持自然友好的对话")
                }

                // 回应性确认
                EmotionType.AFFIRMATION -> {
                    appendLine("- 用户在确认或认同你之前说的话")
                    appendLine("- 顺着话题继续，不要当没听过一样另起话题")
                    appendLine("- 不要追问对方已经确认的事")
                }

                // 特殊
                EmotionType.IRONY, EmotionType.SARCASM -> {
                    appendLine("- 用户可能在反讽或讽刺")
                    appendLine("- 注意不要误解用户的真实情感")
                    appendLine("- 可能需要温和地确认用户的真实想法")
                }
            }
        }
    }

    companion object {
        /**
         * 创建一个默认的中性情感状态
         */
        fun neutral(): UserEmotionState {
            return UserEmotionState(
                emotionType = EmotionType.NEUTRAL,
                intensity = 0f,
                emotionVector = EmotionVector.neutral()
            )
        }
    }
}
