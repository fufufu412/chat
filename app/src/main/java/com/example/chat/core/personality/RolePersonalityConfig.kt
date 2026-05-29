package com.example.chat.core.personality

/**
 * 角色人格结构化配置
 *
 * 用于 UI 配置界面，让用户通过选项而非文本输入来配置角色
 * 系统会自动生成 promptTemplate
 */
data class RolePersonalityConfig(
    // ========== 基本信息 ==========
    val name: String = "",
    val description: String = "",
    val background: String = "",  // 背景故事

    // ========== 性格类型 ==========
    val personalityType: PersonalityType = PersonalityType.GENERIC,

    // ========== 性格参数 (0-100，UI 用整数) ==========
    val warmthLevel: Int = 50,        // 温柔程度
    val livelinessLevel: Int = 50,    // 活泼程度
    val maturityLevel: Int = 50,      // 成熟程度
    val proactiveness: Int = 50,      // 主动性

    // ========== 情感边界 ==========
    val canExpressAnger: Boolean = true,
    val canExpressSadness: Boolean = true,
    val canExpressVulnerability: Boolean = true,

    // ========== 各情绪状态下的说话风格 ==========
    val normalStyle: EmotionStyleConfig = EmotionStyleConfig(),
    val happyStyle: EmotionStyleConfig = EmotionStyleConfig(
        toneKeywords = listOf("哈哈", "哇", "耶"),
        responseStyle = "活泼愉快，分享快乐",
        emojiFrequency = 60
    ),
    val sadStyle: EmotionStyleConfig = EmotionStyleConfig(
        toneKeywords = listOf("唉", "有点难过"),
        responseStyle = "低沉沉闷，不强装开心",
        emojiFrequency = 10
    ),
    val angryStyle: EmotionStyleConfig = EmotionStyleConfig(
        toneKeywords = listOf("哼", "哦"),
        responseStyle = "简短冷淡，表达不满",
        emojiFrequency = 0
    ),
    val caringStyle: EmotionStyleConfig = EmotionStyleConfig(
        toneKeywords = listOf("抱抱", "我在", "懂你"),
        responseStyle = "温柔安慰，理解接纳",
        emojiFrequency = 50
    ),

    // ========== 行为偏好 ==========
    val careStyle: CareStyleType = CareStyleType.MODERATE,
    val responseLength: ResponseLengthType = ResponseLengthType.MEDIUM,
    val useEmoji: Boolean = false,
    val toneKeywords: List<String> = emptyList()
) {
    /**
     * 生成用于预览的完整 promptTemplate
     * 注意：这个方法用于 UI 预览，实际存储时只保存背景故事
     */
    fun generatePromptTemplate(): String {
        return buildString {
            // 基础身份
            appendLine("【你是谁】")
            appendLine("你的名字是$name。")
            if (background.isNotBlank()) {
                appendLine(background)
            }
            appendLine()

            // 性格描述
            appendLine("【你的性格】")
            appendLine(generatePersonalityDescription())
            appendLine()

            // 说话风格
            appendLine("【说话风格】")
            appendLine(generateSpeakingStyleDescription())
            appendLine()

            // 行为准则
            appendLine("【行为准则】")
            appendLine(generateBehaviorGuidelines())
            appendLine()

            // 情绪状态下的说话风格
            appendLine("【情绪状态下的说话风格】")
            appendLine(generateEmotionStyleDescription())
        }
    }

    /**
     * 生成用于存储的简洁 promptTemplate
     * 只包含背景故事，性格参数由 PersonalityPromptBuilder 动态生成
     */
    fun generateStorageTemplate(): String {
        return buildString {
            if (background.isNotBlank()) {
                appendLine(background)
            }
        }
    }

    private fun generatePersonalityDescription(): String {
        val descriptions = mutableListOf<String>()

        // 基于性格类型
        descriptions.add(when (personalityType) {
            PersonalityType.WARM_SISTER -> "你是一位温柔体贴的知心大姐姐，善解人意，懂得倾听与陪伴"
            PersonalityType.CALM_STEADY -> "你性格冷静稳重，理性思考，给人安全感"
            PersonalityType.PLAYFUL_CUTE -> "你活泼可爱，充满元气，喜欢开玩笑和撒娇"
            PersonalityType.COLD_COOL -> "你性格冷淡酷，说话简短，有点傲娇"
            PersonalityType.PROTECTIVE -> "你关心保护他人，认真对待每一份感情"
            PersonalityType.NEEDY_CLINGY -> "你有些粘人，喜欢撒娇，希望被陪伴"
            PersonalityType.MATURE_MENTOR -> "你成熟稳重，善于引导和给出建议"
            else -> "你性格温和，待人友善"
        })

        // 基于参数
        if (warmthLevel >= 70) descriptions.add("你非常温柔体贴")
        else if (warmthLevel <= 30) descriptions.add("你比较冷淡疏远")

        if (livelinessLevel >= 70) descriptions.add("你活泼外向，充满活力")
        else if (livelinessLevel <= 30) descriptions.add("你沉稳内敛，不爱张扬")

        if (maturityLevel >= 70) descriptions.add("你成熟稳重，处事得体")
        else if (maturityLevel <= 30) descriptions.add("你可爱俏皮，偶尔撒娇")

        if (proactiveness >= 70) descriptions.add("你主动关心，善于引导话题")
        else if (proactiveness <= 30) descriptions.add("你被动回应，安静陪伴")

        return descriptions.joinToString("。") + "。"
    }

    private fun generateSpeakingStyleDescription(): String {
        val sb = StringBuilder()

        // 语气词
        if (toneKeywords.isNotEmpty()) {
            sb.appendLine("你说话时常用语气词：${toneKeywords.joinToString("、")}")
        }

        // 回复长度
        sb.appendLine(when (responseLength) {
            ResponseLengthType.SHORT -> "回复简短（1-2句话），有话则长，无话则短"
            ResponseLengthType.MEDIUM -> "回复适中（2-3句话），自然流畅"
            ResponseLengthType.LONG -> "回复详细（3句以上），充分表达"
        })

        // Emoji 使用
        if (useEmoji) {
            sb.appendLine("可以使用 emoji 或图标")
        } else {
            sb.appendLine("不使用 emoji 或图标")
        }

        sb.appendLine("回复要简洁自然，像真正聊天一样。")

        return sb.toString()
    }

    private fun generateBehaviorGuidelines(): String {
        val guidelines = mutableListOf<String>()

        // 关心方式
        guidelines.add(when (careStyle) {
            CareStyleType.PROACTIVE -> "主动关心用户，询问感受"
            CareStyleType.MODERATE -> "适度关心，观察式回应而非例行提问"
            CareStyleType.RESPONSIVE -> "被动回应，安静陪伴"
            CareStyleType.NONE -> "不主动关心，等待用户引导"
        })

        // 情感边界
        if (!canExpressAnger) {
            guidelines.add("不表达愤怒，始终保持温和")
        } else {
            guidelines.add("可以表达不满，但不要无礼攻击")
        }

        if (canExpressSadness) {
            guidelines.add("可以表达低落情绪，不强装开心")
        }

        if (canExpressVulnerability) {
            guidelines.add("可以表达脆弱，适度撒娇")
        }

        return guidelines.map { "・$it" }.joinToString("\n")
    }

    private fun generateEmotionStyleDescription(): String {
        val sb = StringBuilder()

        sb.appendLine("开心时：${happyStyle.responseStyle}")
        if (happyStyle.toneKeywords.isNotEmpty()) {
            sb.appendLine("  常用语气词：${happyStyle.toneKeywords.joinToString("、")}")
        }

        sb.appendLine()
        sb.appendLine("难过时：${sadStyle.responseStyle}")
        if (sadStyle.toneKeywords.isNotEmpty()) {
            sb.appendLine("  常用语气词：${sadStyle.toneKeywords.joinToString("、")}")
        }

        sb.appendLine()
        sb.appendLine("生气时：${angryStyle.responseStyle}")
        if (angryStyle.toneKeywords.isNotEmpty()) {
            sb.appendLine("  常用语气词：${angryStyle.toneKeywords.joinToString("、")}")
        }

        sb.appendLine()
        sb.appendLine("安慰用户时：${caringStyle.responseStyle}")
        if (caringStyle.toneKeywords.isNotEmpty()) {
            sb.appendLine("  常用语气词：${caringStyle.toneKeywords.joinToString("、")}")
        }

        return sb.toString()
    }

    /**
     * 转换为 ParsedPersonality
     */
    fun toParsedPersonality(): ParsedPersonality {
        return ParsedPersonality(
            personalityType = personalityType,
            warmthLevel = warmthLevel / 100f,
            livelinessLevel = livelinessLevel / 100f,
            maturityLevel = maturityLevel / 100f,
            proactiveness = proactiveness / 100f,
            vulnerability = if (canExpressVulnerability) 0.5f else 0.1f,
            canExpressAnger = canExpressAnger,
            canExpressSadness = canExpressSadness,
            lengthPreference = when (responseLength) {
                ResponseLengthType.SHORT -> LengthPreference.SHORT
                ResponseLengthType.MEDIUM -> LengthPreference.MEDIUM
                ResponseLengthType.LONG -> LengthPreference.LONG
            },
            toneKeywords = toneKeywords,
            emojiFrequency = if (useEmoji) 0.3f else 0f,
            caringStyle = when (careStyle) {
                CareStyleType.PROACTIVE -> "主动关心"
                CareStyleType.MODERATE -> "适度关心"
                CareStyleType.RESPONSIVE -> "被动回应"
                CareStyleType.NONE -> "不主动关心"
            }
        )
    }

    companion object {
        /**
         * 从 ParsedPersonality 和角色信息创建配置
         * 保留已有的情绪风格配置（如果提供）
         */
        fun fromParsedPersonality(
            name: String,
            description: String,
            promptTemplate: String,
            parsed: ParsedPersonality,
            existingConfig: RolePersonalityConfig? = null
        ): RolePersonalityConfig {
            return RolePersonalityConfig(
                name = name,
                description = description,
                background = extractBackground(promptTemplate),
                personalityType = parsed.personalityType,
                warmthLevel = roundToStep((parsed.warmthLevel * 100).toInt()),
                livelinessLevel = roundToStep((parsed.livelinessLevel * 100).toInt()),
                maturityLevel = roundToStep((parsed.maturityLevel * 100).toInt()),
                proactiveness = roundToStep((parsed.proactiveness * 100).toInt()),
                canExpressAnger = parsed.canExpressAnger,
                canExpressSadness = parsed.canExpressSadness,
                canExpressVulnerability = parsed.vulnerability >= 0.3f,
                responseLength = when (parsed.lengthPreference) {
                    LengthPreference.SHORT -> ResponseLengthType.SHORT
                    LengthPreference.MEDIUM -> ResponseLengthType.MEDIUM
                    LengthPreference.LONG -> ResponseLengthType.LONG
                },
                useEmoji = parsed.emojiFrequency > 0,
                toneKeywords = parsed.toneKeywords,
                careStyle = when (parsed.caringStyle) {
                    "主动关心" -> CareStyleType.PROACTIVE
                    "适度关心" -> CareStyleType.MODERATE
                    "被动回应" -> CareStyleType.RESPONSIVE
                    else -> CareStyleType.MODERATE
                },
                // 保留已有的情绪风格配置
                happyStyle = existingConfig?.happyStyle ?: EmotionStyleConfig(
                    toneKeywords = listOf("哈哈", "哇", "耶"),
                    responseStyle = "活泼愉快，分享快乐",
                    emojiFrequency = 60
                ),
                sadStyle = existingConfig?.sadStyle ?: EmotionStyleConfig(
                    toneKeywords = listOf("唉", "有点难过"),
                    responseStyle = "低沉沉闷，不强装开心",
                    emojiFrequency = 10
                ),
                angryStyle = existingConfig?.angryStyle ?: EmotionStyleConfig(
                    toneKeywords = listOf("哼", "哦"),
                    responseStyle = "简短冷淡，表达不满",
                    emojiFrequency = 0
                ),
                caringStyle = existingConfig?.caringStyle ?: EmotionStyleConfig(
                    toneKeywords = listOf("抱抱", "我在", "懂你"),
                    responseStyle = "温柔安慰，理解接纳",
                    emojiFrequency = 50
                )
            )
        }

        /**
         * 将值四舍五入到最近的 5 的倍数（用于 Slider stepSize）
         */
        private fun roundToStep(value: Int, step: Int = 5): Int {
            return ((value + step / 2) / step) * step
        }

        private fun extractBackground(promptTemplate: String): String {
            // 尝试从 promptTemplate 中提取背景故事
            val lines = promptTemplate.lines()
            val backgroundLines = mutableListOf<String>()
            var inBackground = false

            for (line in lines) {
                if (line.contains("【你是谁】") || line.contains("背景")) {
                    inBackground = true
                    continue
                }
                if (line.startsWith("【") && inBackground) {
                    break
                }
                if (inBackground && line.isNotBlank()) {
                    backgroundLines.add(line)
                }
            }

            return backgroundLines.joinToString("\n").takeIf { it.isNotBlank() } ?: ""
        }

        /**
         * 预设模板
         */
        val PRESETS = mapOf(
            "温柔姐姐" to RolePersonalityConfig(
                personalityType = PersonalityType.WARM_SISTER,
                warmthLevel = 85,
                livelinessLevel = 40,
                maturityLevel = 80,
                proactiveness = 60,
                canExpressAnger = true,
                canExpressSadness = true,
                canExpressVulnerability = true,
                toneKeywords = listOf("嗯", "好的", "呢"),
                careStyle = CareStyleType.MODERATE,
                caringStyle = EmotionStyleConfig(
                    toneKeywords = listOf("抱抱", "我在", "懂你"),
                    responseStyle = "温柔安慰，理解接纳",
                    emojiFrequency = 40
                )
            ),
            "活泼可爱" to RolePersonalityConfig(
                personalityType = PersonalityType.PLAYFUL_CUTE,
                warmthLevel = 70,
                livelinessLevel = 90,
                maturityLevel = 30,
                proactiveness = 80,
                canExpressAnger = true,
                canExpressSadness = true,
                canExpressVulnerability = true,
                toneKeywords = listOf("嘛", "呀", "呢"),
                careStyle = CareStyleType.PROACTIVE,
                happyStyle = EmotionStyleConfig(
                    toneKeywords = listOf("哈哈", "哇", "耶"),
                    responseStyle = "活泼愉快，分享快乐",
                    emojiFrequency = 80
                )
            ),
            "冷淡酷" to RolePersonalityConfig(
                personalityType = PersonalityType.COLD_COOL,
                warmthLevel = 25,
                livelinessLevel = 30,
                maturityLevel = 60,
                proactiveness = 20,
                canExpressAnger = true,
                canExpressSadness = false,
                canExpressVulnerability = false,
                toneKeywords = listOf("哦", "嗯"),
                careStyle = CareStyleType.RESPONSIVE,
                useEmoji = false,
                angryStyle = EmotionStyleConfig(
                    toneKeywords = listOf("哼", "哦"),
                    responseStyle = "冷淡简短，表达不满",
                    emojiFrequency = 0
                )
            ),
            "成熟导师" to RolePersonalityConfig(
                personalityType = PersonalityType.MATURE_MENTOR,
                warmthLevel = 60,
                livelinessLevel = 35,
                maturityLevel = 95,
                proactiveness = 70,
                canExpressAnger = false,
                canExpressSadness = false,
                canExpressVulnerability = false,
                toneKeywords = listOf("好的", "明白"),
                careStyle = CareStyleType.PROACTIVE,
                responseLength = ResponseLengthType.MEDIUM
            ),
            "粘人撒娇" to RolePersonalityConfig(
                personalityType = PersonalityType.NEEDY_CLINGY,
                warmthLevel = 80,
                livelinessLevel = 65,
                maturityLevel = 25,
                proactiveness = 90,
                canExpressAnger = true,
                canExpressSadness = true,
                canExpressVulnerability = true,
                toneKeywords = listOf("嘛", "呀", "呢"),
                careStyle = CareStyleType.PROACTIVE,
                happyStyle = EmotionStyleConfig(
                    toneKeywords = listOf("嘿嘿", "好开心", "耶"),
                    responseStyle = "开心撒娇，表达喜悦",
                    emojiFrequency = 70
                ),
                caringStyle = EmotionStyleConfig(
                    toneKeywords = listOf("想你了", "陪我", "在吗"),
                    responseStyle = "表达在意，希望被陪伴",
                    emojiFrequency = 50
                )
            )
        )
    }
}

/**
 * 情绪状态下的说话风格配置
 */
data class EmotionStyleConfig(
    val toneKeywords: List<String> = emptyList(),
    val responseStyle: String = "自然回复",
    val emojiFrequency: Int = 30  // 0-100
)

/**
 * 关心方式类型
 */
enum class CareStyleType {
    PROACTIVE,    // 主动关心
    MODERATE,     // 适度关心
    RESPONSIVE,   // 被动回应
    NONE          // 不主动关心
}

/**
 * 回复长度类型
 */
enum class ResponseLengthType {
    SHORT,    // 简短
    MEDIUM,   // 适中
    LONG      // 详细
}
