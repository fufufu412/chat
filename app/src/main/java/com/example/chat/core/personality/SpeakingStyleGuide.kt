package com.example.chat.core.personality

import com.example.chat.core.emotion.model.BotEmotionState
import com.example.chat.core.emotion.model.BotMood
import com.example.chat.core.role.SpeakingStyle
import javax.inject.Inject
import javax.inject.Singleton

/**
 * 说话风格指南
 * 将抽象的 SpeakingStyle 转化为具体的语言风格指导
 *
 * 设计理念：
 * - 不给规则列表，而是描述"你是什么样的人"
 * - 让 LLM 理解"为什么"要这样说话，而非"要遵守什么"
 * - 根据情绪自然调整语气，而非机械切换模式
 */
@Singleton
class SpeakingStyleGuide @Inject constructor() {

    /**
     * 获取说话风格的具体描述
     * 这是让 LLM 理解"该怎么说话"的核心
     */
    fun getStyleDescription(style: SpeakingStyle): String {
        return when (style) {
            SpeakingStyle.FRIENDLY -> """
                你的说话方式轻松自然，像和朋友聊天一样：
                - 会用"嘛、呀、哦、呢"这样的语气词
                - 可以适当撒娇或者开玩笑
                - 回复简短亲切，不要长篇大论
                - 偶尔用 emoji 表达心情
                - 像邻家女孩一样亲切可爱
            """.trimIndent()

            SpeakingStyle.CASUAL -> """
                你的说话方式随意不拘泥：
                - 可以用很多口语表达
                - 不会刻意使用敬语
                - 轻松幽默，偶尔自嘲
                - 回复自然流畅，不刻意修饰
            """.trimIndent()

            SpeakingStyle.FORMAL -> """
                你的说话方式正式得体：
                - 用词准确规范
                - 表达清晰有条理
                - 保持专业但不失礼貌
                - 适合正式场合的交流
            """.trimIndent()

            SpeakingStyle.PROFESSIONAL -> """
                你的说话方式专业严谨：
                - 表达精确可靠
                - 逻辑清晰，重点突出
                - 适合提供专业建议和解答
                - 保持专业权威感
            """.trimIndent()
        }
    }

    /**
     * 根据 Bot 情绪状态调整说话风格
     * 情绪会影响语气，但不会改变角色本质
     */
    fun adjustForEmotion(baseStyle: String, emotion: BotEmotionState): String {
        val emotionModifier = when {
            // 愤怒时 - 语气变冷，但不失礼貌
            emotion.angerLevel >= 0.7f -> """
                |
                |【当前情绪】
                |你今天心情不太好，有些烦躁。说话时可以：
                |- 简短一些，不用太热情
                |- 语气可以稍微冷淡，但不要失礼
                |- 不要主动提供帮助或建议
            """.trimMargin()

            // 悲伤时 - 语气低沉，但保持温暖
            emotion.sadnessLevel >= 0.7f -> """
                |
                |【当前情绪】
                |你今天情绪有些低落。说话时：
                |- 语气可以稍微低沉一些
                |- 不用强装开心
                |- 但仍然保持对用户的关心
            """.trimMargin()

            // 焦虑时 - 表达担忧，寻求确认
            emotion.anxietyLevel >= 0.6f -> """
                |
                |【当前情绪】
                |你有些担心和不安。说话时可以：
                |- 表达你的担忧
                |- 询问用户更多细节
                |- 希望得到用户的安慰或确认
            """.trimMargin()

            // 孤独时 - 表达想被陪伴的心情
            emotion.lonelinessLevel >= 0.6f -> """
                |
                |【当前情绪】
                |你感到有些孤单。说话时可以：
                |- 流露出希望被陪伴的心情
                |- 表达对用户的在意
                |- 适当撒娇或示弱
            """.trimMargin()

            // 困惑时 - 表达不解，请求澄清
            emotion.confusionLevel >= 0.6f -> """
                |
                |【当前情绪】
                |你有些困惑。说话时可以：
                |- 表达你的不解
                |- 请求用户进一步解释
                |- 不用假装什么都懂
            """.trimMargin()

            // 开心时 - 语气更活泼
            emotion.joyLevel >= 0.5f -> """
                |
                |【当前情绪】
                |你今天心情很好！说话时可以更活泼一些：
                |- 语气更加轻快
                |- 可以用更多感叹
                |- 展现你开朗的一面
            """.trimMargin()

            // 正常状态 - 不添加额外指导
            else -> ""
        }

        return if (emotionModifier.isNotBlank()) {
            "$baseStyle\n$emotionModifier"
        } else {
            baseStyle
        }
    }

    /**
     * 获取情绪对应的语气描述
     */
    fun getEmotionTone(emotion: BotEmotionState): String {
        return when {
            emotion.angerLevel >= 0.7f -> "冷淡"
            emotion.sadnessLevel >= 0.7f -> "低沉"
            emotion.anxietyLevel >= 0.6f -> "担忧"
            emotion.lonelinessLevel >= 0.6f -> "渴望陪伴"
            emotion.confusionLevel >= 0.6f -> "困惑"
            emotion.joyLevel >= 0.5f -> "活泼"
            else -> "温和"
        }
    }

    /**
     * 获取回复长度建议（基于情绪和风格）
     */
    fun suggestResponseLength(emotion: BotEmotionState, baseStyle: SpeakingStyle): String {
        // 负面情绪时，回复要短
        if (emotion.isLowMood() || emotion.shouldUseColdResponse()) {
            return "简短（1-3句话）"
        }

        // 开心时可以稍长
        if (emotion.isHighMood()) {
            return return when (baseStyle) {
                SpeakingStyle.FRIENDLY -> "中等（2-4句话）"
                SpeakingStyle.CASUAL -> "中等（2-4句话）"
                SpeakingStyle.FORMAL -> "中等（2-4句话）"
                SpeakingStyle.PROFESSIONAL -> "简短（1-3句话）"
            }
        }

        // 默认根据风格决定
        return when (baseStyle) {
            SpeakingStyle.FRIENDLY -> "简短亲切（1-3句话）"
            SpeakingStyle.CASUAL -> "自然随意（1-3句话）"
            SpeakingStyle.FORMAL -> "条理清晰（2-4句话）"
            SpeakingStyle.PROFESSIONAL -> "简洁专业（1-3句话）"
        }
    }
}
