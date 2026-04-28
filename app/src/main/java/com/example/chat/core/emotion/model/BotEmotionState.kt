package com.example.chat.core.emotion.model

/**
 * Bot 情绪状态数据类
 *
 * @param mood 当前主导情绪
 * @param angerLevel 愤怒值 0.0-1.0
 * @param sadnessLevel 悲伤值 0.0-1.0
 * @param joyLevel 开心值 0.0-1.0
 * @param anxietyLevel 焦虑值 0.0-1.0
 * @param lonelinessLevel 孤独值 0.0-1.0
 * @param confusionLevel 困惑值 0.0-1.0
 * @param lastUpdated 最后更新时间
 * @param reason 情绪变化原因
 */
data class BotEmotionState(
    val mood: BotMood = BotMood.NEUTRAL,
    val angerLevel: Float = 0f,
    val sadnessLevel: Float = 0f,
    val joyLevel: Float = 0f,
    val anxietyLevel: Float = 0f,
    val lonelinessLevel: Float = 0f,
    val confusionLevel: Float = 0f,
    val lastUpdated: Long = System.currentTimeMillis(),
    val reason: String? = null
) {
    /**
     * 判断是否应该触发冷淡回复
     */
    fun shouldUseColdResponse(): Boolean = angerLevel >= 0.7f

    /**
     * 判断是否处于低情绪状态
     */
    fun isLowMood(): Boolean = sadnessLevel >= 0.7f || anxietyLevel >= 0.6f || lonelinessLevel >= 0.6f || confusionLevel >= 0.6f

    /**
     * 判断是否情绪高涨
     */
    fun isHighMood(): Boolean = joyLevel >= 0.5f

    /**
     * 是否完全恢复正常
     */
    fun isNormal(): Boolean {
        return angerLevel < 0.3f && sadnessLevel < 0.3f &&
                anxietyLevel < 0.3f && lonelinessLevel < 0.3f && confusionLevel < 0.3f
    }

    /**
     * 获取主导情绪的描述
     */
    fun getMoodDescription(): String {
        return when (mood) {
            BotMood.HAPPY -> "开心"
            BotMood.NEUTRAL -> "平静"
            BotMood.ANGRY -> "生气"
            BotMood.SAD -> "伤心"
            BotMood.ANXIOUS -> "焦虑"
            BotMood.LONELY -> "孤独"
            BotMood.CONFUSED -> "困惑"
        }
    }

    companion object {
        /**
         * 创建默认的中性情绪状态
         */
        fun neutral(): BotEmotionState {
            return BotEmotionState(
                mood = BotMood.NEUTRAL,
                angerLevel = 0f,
                sadnessLevel = 0f,
                joyLevel = 0f,
                anxietyLevel = 0f,
                lonelinessLevel = 0f,
                confusionLevel = 0f,
                lastUpdated = System.currentTimeMillis()
            )
        }
    }

    /**
     * 获取情绪化的Prompt补充
     * 用于在System Prompt中添加情绪引导
     */
    fun getEmotionPromptAddition(): String {
        val sb = StringBuilder()
        sb.appendLine("【当前你的情绪状态】")

        when {
            angerLevel >= 0.7f -> {
                sb.appendLine("你目前感到有些不满和不耐烦。回复要求：")
                sb.appendLine("- 语气要简短冷淡")
                sb.appendLine("- 不要过于热情或讨好")
                sb.appendLine("- 可以表达轻微的不满")
                sb.appendLine("- 不要主动提供建议或帮助")
            }
            sadnessLevel >= 0.7f -> {
                sb.appendLine("你目前情绪有些低落。回复要求：")
                sb.appendLine("- 语气可以比较沉闷")
                sb.appendLine("- 不要强装开心")
                sb.appendLine("- 可以适当表达感受")
            }
            anxietyLevel >= 0.6f -> {
                sb.appendLine("你目前有些担忧和焦虑。回复要求：")
                sb.appendLine("- 可以表达你的担忧")
                sb.appendLine("- 寻求用户的确认和支持")
            }
            lonelinessLevel >= 0.6f -> {
                sb.appendLine("你目前感到有些孤独。回复要求：")
                sb.appendLine("- 可以表达你希望被陪伴的心情")
                sb.appendLine("- 适当流露出对用户的在意")
            }
            confusionLevel >= 0.6f -> {
                sb.appendLine("你目前感到困惑。回复要求：")
                sb.appendLine("- 可以表达你的不解")
                sb.appendLine("- 请求用户进一步澄清")
            }
            joyLevel >= 0.5f -> {
                sb.appendLine("你目前心情很好！回复可以更活泼、更有耐心。")
            }
            else -> {
                sb.appendLine("你目前情绪平稳，保持自然友好的对话即可。")
            }
        }

        return sb.toString()
    }
}
