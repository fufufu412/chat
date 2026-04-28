package com.example.chat.core.emotion.strategy

import com.example.chat.core.emotion.model.EmotionType

/**
 * 情感调节策略
 * 根据情感类型推荐合适的响应策略
 */
enum class RegulationStrategy(
    val chineseName: String,
    val description: String
) {
    // 负面情绪调节策略
    VALIDATE_FEELINGS("情感验证", "先认可用户感受，不要否定或轻视"),
    ACTIVE_LISTENING("积极倾听", "表现出理解和关心，让用户感到被听到"),
    OFFER_COMFORT("提供安慰", "用温暖的话语安慰用户"),
    GENTLE_CHALLENGE("温和质疑", "用柔和的方式帮助用户换个角度思考"),
    PROVIDE_REASSURANCE("提供保证", "让用户感到安全和被保护"),
    PRACTICAL_HELP("实际帮助", "提供具体的建议或解决方案"),
    GIVE_SPACE("给予空间", "不过度打扰，让用户自己消化情绪"),

    // 正面情绪调节策略
    SHARE_JOY("分享快乐", "与用户一起感受正面情绪"),
    AMPLIFY_POSITIVE("放大正面", "强化用户的正面体验"),
    BUILD_ON_HOPE("建立希望", "鼓励用户保持希望和动力"),

    // 中性/复杂情绪策略
    CLARIFY("澄清确认", "帮助用户理清想法和感受"),
    EXPLORE_CURIOSITY("探索好奇", "引导用户深入探索感兴趣的话题"),
    GENTLE_HUMOR("温和幽默", "用轻松的方式缓解气氛"),

    // 特殊场景策略
    DEESCALATE("降级处理", "当用户愤怒时，先平息情绪而非讲道理"),
    SET_BOUNDARIES("设定边界", "当用户提出不合理要求时，温和但坚定地拒绝"),
    APOLOGIZE("道歉", "当Bot有错时，真诚道歉");

    companion object {
        /**
         * 根据情感类型获取推荐的调节策略
         */
        fun getRecommendedStrategies(emotion: EmotionType): List<RegulationStrategy> {
            return when (emotion) {
                // 强烈负面情绪
                EmotionType.GRIEF -> listOf(VALIDATE_FEELINGS, ACTIVE_LISTENING, OFFER_COMFORT, GIVE_SPACE)
                EmotionType.ANGER -> listOf(DEESCALATE, VALIDATE_FEELINGS, ACTIVE_LISTENING, GIVE_SPACE)
                EmotionType.FEAR, EmotionType.ANXIETY -> listOf(PROVIDE_REASSURANCE, VALIDATE_FEELINGS, PRACTICAL_HELP)
                EmotionType.SHAME, EmotionType.GUILT -> listOf(VALIDATE_FEELINGS, GENTLE_CHALLENGE, OFFER_COMFORT)

                // 中度负面情绪
                EmotionType.FRUSTRATION, EmotionType.ANNOYANCE -> listOf(VALIDATE_FEELINGS, ACTIVE_LISTENING, GENTLE_CHALLENGE)
                EmotionType.LONELINESS -> listOf(VALIDATE_FEELINGS, OFFER_COMFORT, ACTIVE_LISTENING)
                EmotionType.WORRY, EmotionType.INSECURITY -> listOf(PROVIDE_REASSURANCE, VALIDATE_FEELINGS, CLARIFY)
                EmotionType.RESENTMENT -> listOf(VALIDATE_FEELINGS, ACTIVE_LISTENING, GENTLE_CHALLENGE)
                EmotionType.OVERWHELMED -> listOf(PRACTICAL_HELP, GIVE_SPACE, PROVIDE_REASSURANCE)

                // 轻度负面情绪
                EmotionType.SADNESS, EmotionType.MELANCHOLY -> listOf(VALIDATE_FEELINGS, OFFER_COMFORT, ACTIVE_LISTENING)
                EmotionType.DISAPPOINTMENT -> listOf(VALIDATE_FEELINGS, GENTLE_CHALLENGE, BUILD_ON_HOPE)
                EmotionType.EMBARRASSMENT -> listOf(VALIDATE_FEELINGS, GENTLE_HUMOR, OFFER_COMFORT)
                EmotionType.ENVY -> listOf(VALIDATE_FEELINGS, GENTLE_CHALLENGE)
                EmotionType.EXHAUSTION -> listOf(VALIDATE_FEELINGS, GIVE_SPACE, PRACTICAL_HELP)
                EmotionType.DISGUST -> listOf(VALIDATE_FEELINGS, ACTIVE_LISTENING)

                // 正面情绪
                EmotionType.JOY, EmotionType.CONTENTMENT -> listOf(SHARE_JOY, AMPLIFY_POSITIVE)
                EmotionType.EXCITEMENT -> listOf(SHARE_JOY, AMPLIFY_POSITIVE)
                EmotionType.AFFECTION, EmotionType.LOVE -> listOf(SHARE_JOY, AMPLIFY_POSITIVE, OFFER_COMFORT)
                EmotionType.GRATITUDE -> listOf(SHARE_JOY, AMPLIFY_POSITIVE)
                EmotionType.HOPE, EmotionType.PRIDE -> listOf(BUILD_ON_HOPE, AMPLIFY_POSITIVE)
                EmotionType.SERENITY -> listOf(SHARE_JOY, AMPLIFY_POSITIVE)
                EmotionType.AMUSEMENT -> listOf(SHARE_JOY, GENTLE_HUMOR)

                // 中性/复杂情感
                EmotionType.SURPRISE -> listOf(CLARIFY, ACTIVE_LISTENING)
                EmotionType.CONFUSION -> listOf(CLARIFY, PRACTICAL_HELP, EXPLORE_CURIOSITY)
                EmotionType.CURIOSITY -> listOf(EXPLORE_CURIOSITY, ACTIVE_LISTENING)

                // 特殊情感
                EmotionType.IRONY, EmotionType.SARCASM -> listOf(GENTLE_HUMOR, CLARIFY, ACTIVE_LISTENING)

                EmotionType.NEUTRAL -> emptyList()

                // 兜底
                else -> listOf(ACTIVE_LISTENING)
            }
        }
    }
}