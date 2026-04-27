package com.example.chat.core.personality.model

/**
 * 语言特征
 *
 * 定义角色的说话习惯、口头禅、语气词等
 * 让角色的语言风格更加独特和一致
 */
data class SpeechPatterns(
    /**
     * 口头禅
     * 例如：["～", "♪", "呢"]
     */
    val catchphrases: List<String> = emptyList(),

    /**
     * 语气词/填充词
     * 例如：["嘛", "呀", "呢", "吧"]
     */
    val fillers: List<String> = emptyList(),

    /**
     * Emoji 使用习惯
     */
    val emojiUsage: EmojiUsage = EmojiUsage.MODERATE,

    /**
     * 标点符号风格
     */
    val punctuationStyle: PunctuationStyle = PunctuationStyle.CASUAL,

    /**
     * 正式程度 (0-1)
     * 0 = 非常随意，1 = 非常正式
     */
    val formalityLevel: Float = 0.3f,

    /**
     * 方言/口音提示
     * 例如：["东北口音", "台湾腔"]
     */
    val dialectHints: List<String> = emptyList()
)

/**
 * Emoji 使用习惯
 */
enum class EmojiUsage {
    NONE,       // 不使用
    MINIMAL,    // 极少使用
    MODERATE,   // 适度使用
    FREQUENT    // 频繁使用
}

/**
 * 标点符号风格
 */
enum class PunctuationStyle {
    FORMAL,      // 正式：规范使用标点
    CASUAL,      // 随意：可能省略标点
    EXPRESSIVE   // 表达型：使用多个标点强调（如！！！）
}
