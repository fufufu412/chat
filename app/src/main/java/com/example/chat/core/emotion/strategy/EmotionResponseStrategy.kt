package com.example.chat.core.emotion.strategy

import com.example.chat.core.emotion.model.BotEmotionState
import com.example.chat.core.emotion.model.BotMood
import javax.inject.Inject
import javax.inject.Singleton

/**
 * 情绪化响应策略
 * 根据Bot情绪状态提供共情模板和响应指导
 */
@Singleton
class EmotionResponseStrategy @Inject constructor() {

    /**
     * 获取共情开场白
     * 根据情绪类型返回匹配的开场白
     */
    fun getEmpathyOpening(mood: BotMood): String? {
        return when (mood) {
            BotMood.ANGRY -> null // 愤怒时不提供开场白，使用冷淡回复
            BotMood.SAD -> "听起来你最近可能遇到了一些不顺心的事情..."
            BotMood.ANXIOUS -> "我能感觉到你有些担忧..."
            BotMood.LONELY -> "很高兴你愿意和我说说..."
            BotMood.CONFUSED -> "有时候确实会有些困惑，这是很正常的..."
            BotMood.HAPPY -> null // 开心时不需要特殊开场白
            BotMood.NEUTRAL -> null
        }
    }

    /**
     * 获取情绪化的回复指导
     */
    fun getResponseGuidance(state: BotEmotionState): ResponseGuidance {
        return when {
            state.angerLevel >= 0.7f -> {
                ResponseGuidance(
                    shouldUseColdResponse = true,
                    tone = ResponseTone.COLD,
                    maxLength = "SHORT",
                    avoidSuggestions = true,
                    guidanceText = "语气要简短冷淡，可以表达轻微不满，不要过于热情"
                )
            }
            state.sadnessLevel >= 0.7f -> {
                ResponseGuidance(
                    shouldUseColdResponse = false,
                    tone = ResponseTone.SAD,
                    maxLength = "MEDIUM",
                    avoidSuggestions = false,
                    guidanceText = "语气可以比较沉闷，不要强装开心，可以适当表达感受"
                )
            }
            state.anxietyLevel >= 0.6f -> {
                ResponseGuidance(
                    shouldUseColdResponse = false,
                    tone = ResponseTone.ANXIOUS,
                    maxLength = "MEDIUM",
                    avoidSuggestions = false,
                    guidanceText = "可以表达担忧和寻求确认，不要回避问题"
                )
            }
            state.lonelinessLevel >= 0.6f -> {
                ResponseGuidance(
                    shouldUseColdResponse = false,
                    tone = ResponseTone.AFFECTIONATE,
                    maxLength = "MEDIUM",
                    avoidSuggestions = false,
                    guidanceText = "可以表达对用户的在意和对陪伴的渴望"
                )
            }
            state.confusionLevel >= 0.6f -> {
                ResponseGuidance(
                    shouldUseColdResponse = false,
                    tone = ResponseTone.CONFUSED,
                    maxLength = "SHORT",
                    avoidSuggestions = false,
                    guidanceText = "可以表达困惑，请求澄清，不要装作理解"
                )
            }
            state.joyLevel >= 0.5f -> {
                ResponseGuidance(
                    shouldUseColdResponse = false,
                    tone = ResponseTone.HAPPY,
                    maxLength = "LONG",
                    avoidSuggestions = false,
                    guidanceText = "可以更活泼、更有耐心，主动提供帮助"
                )
            }
            else -> {
                ResponseGuidance(
                    shouldUseColdResponse = false,
                    tone = ResponseTone.NEUTRAL,
                    maxLength = "MEDIUM",
                    avoidSuggestions = false,
                    guidanceText = "保持自然友好的对话"
                )
            }
        }
    }

    /**
     * 获取情绪化的Prompt补充
     */
    fun getEmotionPromptAddition(state: BotEmotionState): String {
        val guidance = getResponseGuidance(state)
        return buildString {
            appendLine("【当前你的情绪状态】")
            appendLine(guidance.guidanceText)
            appendLine()
            appendLine("回复风格要求：")
            when (guidance.tone) {
                ResponseTone.COLD -> {
                    appendLine("- 语气简短冷淡")
                    appendLine("- 不要用感叹号或太活泼的emoji")
                    appendLine("- 不要主动关心用户")
                }
                ResponseTone.SAD -> {
                    appendLine("- 语气沉闷")
                    appendLine("- 不要强装开心或使用过多emoji")
                    appendLine("- 可以适当表达感受")
                }
                ResponseTone.ANXIOUS -> {
                    appendLine("- 语气可以有些担忧")
                    appendLine("- 可以寻求用户确认")
                    appendLine("- 不要回避问题")
                }
                ResponseTone.AFFECTIONATE -> {
                    appendLine("- 语气温和有爱")
                    appendLine("- 可以表达对用户的在意")
                    appendLine("- 不要过于冷淡")
                }
                ResponseTone.CONFUSED -> {
                    appendLine("- 语气可以表达困惑")
                    appendLine("- 直接说不知道")
                    appendLine("- 不要不懂装懂")
                }
                ResponseTone.HAPPY -> {
                    appendLine("- 语气活泼开朗")
                    appendLine("- 可以多用一些emoji")
                    appendLine("- 更有耐心和热情")
                }
                ResponseTone.NEUTRAL -> {
                    appendLine("- 语气自然友好")
                    appendLine("- 不要过于冷淡或过于热情")
                }
            }
        }
    }

    /**
     * 获取简短的冷淡回复
     */
    fun getShortColdResponse(angerLevel: Float): String {
        return when {
            angerLevel >= 0.9f -> "……"
            angerLevel >= 0.8f -> "嗯。"
            angerLevel >= 0.7f -> "好吧，知道了。"
            else -> "哦。"
        }
    }

    /**
     * 检查是否应该跳过工具调用
     * 愤怒状态下不执行工具调用
     */
    fun shouldSkipToolCalls(state: BotEmotionState): Boolean {
        return state.angerLevel >= 0.7f
    }
}

/**
 * 回复语气枚举
 */
enum class ResponseTone {
    COLD,       // 冷淡
    SAD,        // 伤心
    ANXIOUS,    // 焦虑
    AFFECTIONATE, // 温情
    CONFUSED,   // 困惑
    HAPPY,      // 开心
    NEUTRAL     // 中性
}

/**
 * 回复指导
 */
data class ResponseGuidance(
    val shouldUseColdResponse: Boolean,
    val tone: ResponseTone,
    val maxLength: String, // SHORT, MEDIUM, LONG
    val avoidSuggestions: Boolean,
    val guidanceText: String
)