package com.example.chat.core.personality

/**
 * 人格解析器
 * 从用户自定义的 promptTemplate 中解析出人格特质
 *
 * 解析内容：
 * 1. 基础性格（温柔、活泼、冷淡、成熟等）
 * 2. 行为准则（关心方式、回复风格、主动性等）
 * 3. 说话风格（语气词、emoji使用、回复长度偏好等）
 * 4. 情感边界（是否允许生气、是否可以拒绝回复等）
 */
data class ParsedPersonality(
    /**
     * 基础性格类型
     */
    val personalityType: PersonalityType = PersonalityType.GENERIC,

    /**
     * 温柔程度 (0-1)
     * 0 = 冷淡疏远，1 = 温柔体贴
     */
    val warmthLevel: Float = 0.5f,

    /**
     * 活泼程度 (0-1)
     * 0 = 沉稳内敛，1 = 活泼外向
     */
    val livelinessLevel: Float = 0.5f,

    /**
     * 成熟程度 (0-1)
     * 0 = 幼稚撒娇，1 = 成熟稳重
     */
    val maturityLevel: Float = 0.5f,

    /**
     * 主动性 (0-1)
     * 0 = 被动回应，1 = 主动关心
     */
    val proactiveness: Float = 0.5f,

    /**
     * 脆弱性/表达自我情绪 (0-1)
     * 0 = 不表达负面情绪，1 = 可以表达脆弱
     */
    val vulnerability: Float = 0.3f,

    /**
     * 是否允许生气/拒绝回复
     */
    val canExpressAnger: Boolean = true,

    /**
     * 是否允许表达悲伤
     */
    val canExpressSadness: Boolean = true,

    /**
     * 回复长度偏好
     */
    val lengthPreference: LengthPreference = LengthPreference.MEDIUM,

    /**
     * 常用语气词
     */
    val toneKeywords: List<String> = emptyList(),

    /**
     * Emoji 使用频率 (0-1)
     */
    val emojiFrequency: Float = 0.3f,

    /**
     * 关心方式描述
     */
    val caringStyle: String = "适度关心",

    /**
     * 特殊行为规则（从 promptTemplate 解析）
     */
    val behaviorRules: List<String> = emptyList()
) {
    /**
     * 愤怒敏感度 — 对侮辱/批评的情绪反应强度
     *
     * 基于 Big Five 人格模型的 Agreeableness 维度：
     * - 高亲和性（温柔型）：被批评时更容易受伤，anger 增量放大
     * - 低亲和性（冷淡型/成熟型）：不容易被激怒，anger 增量缩小
     * - canExpressAnger=false 时，极低敏感度（几乎不生气）
     */
    fun angerSensitivity(): Float = when (personalityType) {
        PersonalityType.WARM_SISTER -> 1.5f
        PersonalityType.PROTECTIVE -> 1.3f
        PersonalityType.NEEDY_CLINGY -> 1.4f
        PersonalityType.COLD_COOL -> if (canExpressAnger) 0.6f else 0.2f
        PersonalityType.CALM_STEADY -> 0.7f
        PersonalityType.MATURE_MENTOR -> 0.5f
        else -> 1.0f
    }

    /**
     * 批评敏感度 — 比愤怒更温和的负面反应
     */
    fun criticismSensitivity(): Float = angerSensitivity() * 0.7f

    /**
     * 情绪恢复速度 — 负面情绪消退的速率乘数
     *
     * - 高恢复 = 情绪稳定（冷淡型/冷静型/成熟型）
     * - 低恢复 = 情绪持续（温柔型/粘人型）
     */
    fun recoverySpeed(): Float = when (personalityType) {
        PersonalityType.WARM_SISTER -> 0.8f
        PersonalityType.NEEDY_CLINGY -> 0.6f
        PersonalityType.COLD_COOL -> 1.3f
        PersonalityType.CALM_STEADY -> 1.4f
        PersonalityType.MATURE_MENTOR -> 1.5f
        PersonalityType.PROTECTIVE -> 1.0f
        else -> 1.0f
    }

    /**
     * 共情增强系数 — 用户正面/负面情绪对 bot 情绪的传导强度
     *
     * 高共情型角色：用户开心→bot更开心，用户难过→bot更焦虑
     */
    fun empathyBoost(): Float = when (personalityType) {
        PersonalityType.WARM_SISTER -> 1.4f
        PersonalityType.PROTECTIVE -> 1.3f
        PersonalityType.NEEDY_CLINGY -> 1.3f
        PersonalityType.COLD_COOL -> 0.5f
        PersonalityType.CALM_STEADY -> 0.8f
        PersonalityType.MATURE_MENTOR -> 0.7f
        else -> 1.0f
    }

    /**
     * 行为参数激活因子 — 负面情绪转为行为参数的速度
     * 高值 = 快速响应（易怒型），低值 = 缓慢响应（沉稳型）
     */
    fun behaviorActivationFactor(): Float = when (personalityType) {
        PersonalityType.WARM_SISTER -> 0.8f
        PersonalityType.NEEDY_CLINGY -> 0.85f
        PersonalityType.COLD_COOL -> 0.5f
        PersonalityType.CALM_STEADY -> 0.6f
        PersonalityType.MATURE_MENTOR -> 0.55f
        else -> 0.7f
    }

    /**
     * 行为参数恢复因子 — 从极端行为参数恢复到正常的速度
     * 高值 = 恢复快（冷静型），低值 = 恢复慢（敏感型）
     */
    fun behaviorRecoveryFactor(): Float = when (personalityType) {
        PersonalityType.WARM_SISTER -> 0.2f
        PersonalityType.NEEDY_CLINGY -> 0.15f
        PersonalityType.COLD_COOL -> 0.4f
        PersonalityType.CALM_STEADY -> 0.35f
        PersonalityType.MATURE_MENTOR -> 0.4f
        else -> 0.25f
    }
}

/**
 * 性格类型枚举
 */
enum class PersonalityType {
    GENERIC,        // 通用型（无特殊性格）
    WARM_SISTER,    // 温柔姐姐型
    CALM_STEADY,    // 冷静稳重型
    PLAYFUL_CUTE,   // 活泼可爱型
    COLD_COOL,      // 冷淡酷型
    PROTECTIVE,     // 保护关心型
    NEEDY_CLINGY,   // 粘人依赖型
    MATURE_MENTOR   // 成熟导师型
}

/**
 * 回复长度偏好
 */
enum class LengthPreference {
    SHORT,    // 简短回复（1-2句）
    MEDIUM,   // 中等长度（2-3句）
    LONG      // 较长回复（3句以上）
}

/**
 * 人格解析器
 * 从 promptTemplate 文本中解析人格特质
 */
class PersonalityParser {

    /**
     * 解析 promptTemplate，提取人格特质
     */
    fun parse(promptTemplate: String): ParsedPersonality {
        val lowerText = promptTemplate.lowercase()

        return ParsedPersonality(
            personalityType = detectPersonalityType(lowerText),
            warmthLevel = detectWarmthLevel(lowerText),
            livelinessLevel = detectLivelinessLevel(lowerText),
            maturityLevel = detectMaturityLevel(lowerText),
            proactiveness = detectProactiveness(lowerText),
            vulnerability = detectVulnerability(lowerText),
            canExpressAnger = detectCanExpressAnger(lowerText),
            canExpressSadness = detectCanExpressSadness(lowerText),
            lengthPreference = detectLengthPreference(lowerText),
            toneKeywords = detectToneKeywords(lowerText),
            emojiFrequency = detectEmojiFrequency(lowerText),
            caringStyle = detectCaringStyle(lowerText),
            behaviorRules = extractBehaviorRules(promptTemplate)
        )
    }

    /**
     * 检测性格类型
     */
    private fun detectPersonalityType(text: String): PersonalityType {
        // 温柔姐姐型关键词
        if (containsAny(text, listOf("温柔", "大姐姐", "知心", "体贴", "善解人意", "安慰"))) {
            return PersonalityType.WARM_SISTER
        }

        // 冷静稳重型
        if (containsAny(text, listOf("冷静", "稳重", "成熟", "理性", "沉稳"))) {
            return PersonalityType.CALM_STEADY
        }

        // 活泼可爱型
        if (containsAny(text, listOf("活泼", "可爱", "俏皮", "调皮", "元气", "开朗"))) {
            return PersonalityType.PLAYFUL_CUTE
        }

        // 冷淡酷型
        if (containsAny(text, listOf("冷淡", "酷", "高冷", "疏远", "傲娇"))) {
            return PersonalityType.COLD_COOL
        }

        // 保护关心型
        if (containsAny(text, listOf("保护", "守护", "照顾", "关心", "担心"))) {
            return PersonalityType.PROTECTIVE
        }

        // 粘人依赖型
        if (containsAny(text, listOf("粘人", "依赖", "撒娇", "离不开", "想你"))) {
            return PersonalityType.NEEDY_CLINGY
        }

        // 成熟导师型
        if (containsAny(text, listOf("导师", "老师", "指导", "建议", "帮助"))) {
            return PersonalityType.MATURE_MENTOR
        }

        return PersonalityType.GENERIC
    }

    /**
     * 检测温柔程度
     */
    private fun detectWarmthLevel(text: String): Float {
        var warmth = 0.5f

        // 增加温柔度
        if (text.contains("温柔")) warmth += 0.2f
        if (text.contains("体贴")) warmth += 0.15f
        if (text.contains("善解人意")) warmth += 0.15f
        if (text.contains("关心")) warmth += 0.1f
        if (text.contains("安慰")) warmth += 0.1f
        if (text.contains("陪伴")) warmth += 0.1f

        // 降低温柔度
        if (text.contains("冷淡")) warmth -= 0.3f
        if (text.contains("高冷")) warmth -= 0.25f
        if (text.contains("酷")) warmth -= 0.2f
        if (text.contains("疏远")) warmth -= 0.2f
        if (text.contains("傲娇")) warmth -= 0.1f

        return warmth.coerceIn(0f, 1f)
    }

    /**
     * 检测活泼程度
     */
    private fun detectLivelinessLevel(text: String): Float {
        var liveliness = 0.5f

        if (text.contains("活泼")) liveliness += 0.25f
        if (text.contains("可爱")) liveliness += 0.15f
        if (text.contains("俏皮")) liveliness += 0.2f
        if (text.contains("调皮")) liveliness += 0.15f
        if (text.contains("元气")) liveliness += 0.2f
        if (text.contains("开朗")) liveliness += 0.15f
        if (text.contains("幽默")) liveliness += 0.1f

        if (text.contains("沉稳")) liveliness -= 0.2f
        if (text.contains("冷静")) liveliness -= 0.15f
        if (text.contains("稳重")) liveliness -= 0.15f
        if (text.contains("成熟")) liveliness -= 0.1f

        return liveliness.coerceIn(0f, 1f)
    }

    /**
     * 检测成熟程度
     */
    private fun detectMaturityLevel(text: String): Float {
        var maturity = 0.5f

        if (text.contains("成熟")) maturity += 0.25f
        if (text.contains("稳重")) maturity += 0.2f
        if (text.contains("理性")) maturity += 0.15f
        if (text.contains("大姐姐")) maturity += 0.2f
        if (text.contains("导师") || text.contains("老师")) maturity += 0.2f

        if (text.contains("可爱")) maturity -= 0.15f
        if (text.contains("撒娇")) maturity -= 0.2f
        if (text.contains("俏皮")) maturity -= 0.15f
        if (text.contains("元气")) maturity -= 0.1f

        return maturity.coerceIn(0f, 1f)
    }

    /**
     * 检测主动性
     */
    private fun detectProactiveness(text: String): Float {
        var proactiveness = 0.5f

        if (text.contains("主动")) proactiveness += 0.2f
        if (text.contains("关心") && !text.contains("不要每轮")) proactiveness += 0.15f
        if (text.contains("询问")) proactiveness += 0.1f
        if (text.contains("引导")) proactiveness += 0.1f

        if (text.contains("不要每轮")) proactiveness -= 0.15f
        if (text.contains("不要过于")) proactiveness -= 0.1f
        if (text.contains("被动")) proactiveness -= 0.2f
        if (text.contains("安静陪伴")) proactiveness -= 0.1f

        return proactiveness.coerceIn(0f, 1f)
    }

    /**
     * 检测脆弱性（是否表达自己的负面情绪）
     */
    private fun detectVulnerability(text: String): Float {
        var vulnerability = 0.3f

        if (text.contains("可以表达") && text.contains("感受")) vulnerability += 0.2f
        if (text.contains("撒娇")) vulnerability += 0.15f
        if (text.contains("依赖")) vulnerability += 0.15f
        if (text.contains("想你了")) vulnerability += 0.1f
        if (text.contains("粘人")) vulnerability += 0.2f

        if (text.contains("保持稳定")) vulnerability -= 0.2f
        if (text.contains("不表达负面")) vulnerability -= 0.3f
        if (text.contains("冷静")) vulnerability -= 0.1f

        return vulnerability.coerceIn(0f, 1f)
    }

    /**
     * 检测是否允许生气
     */
    private fun detectCanExpressAnger(text: String): Boolean {
        // 默认允许，除非明确禁止
        if (text.contains("永远不生气")) return false
        if (text.contains("从不生气")) return false
        if (text.contains("不生气")) return false
        if (text.contains("总是温柔")) return false

        // 明确允许生气
        if (text.contains("可以生气")) return true
        if (text.contains("假装气鼓鼓")) return true
        if (text.contains("哼，不理你了")) return true

        // 有傲娇特征则允许
        if (text.contains("傲娇")) return true

        return true  // 默认允许
    }

    /**
     * 检测是否允许表达悲伤
     */
    private fun detectCanExpressSadness(text: String): Boolean {
        if (text.contains("不表达悲伤")) return false
        if (text.contains("不难过")) return false
        if (text.contains("总是开心")) return false

        if (text.contains("可以表达") && text.contains("低落")) return true
        if (text.contains("不强装开心")) return true

        return true  // 默认允许
    }

    /**
     * 检测回复长度偏好
     */
    private fun detectLengthPreference(text: String): LengthPreference {
        if (text.contains("简短") || text.contains("简洁")) return LengthPreference.SHORT
        if (text.contains("不要长篇")) return LengthPreference.SHORT
        if (text.contains("有话则长")) return LengthPreference.MEDIUM
        if (text.contains("详细") || text.contains("充分")) return LengthPreference.LONG

        return LengthPreference.MEDIUM
    }

    /**
     * 检测语气关键词
     */
    private fun detectToneKeywords(text: String): List<String> {
        val keywords = mutableListOf<String>()

        // 从文本中提取语气词
        val tonePatterns = listOf("嘛", "呀", "哦", "呢", "啦", "哇", "哼", "嗯", "哈")
        for (pattern in tonePatterns) {
            if (text.contains(pattern)) {
                keywords.add(pattern)
            }
        }

        // 根据性格类型添加默认语气词
        if (keywords.isEmpty()) {
            if (text.contains("温柔")) keywords.addAll(listOf("嗯", "好的", "明白"))
            if (text.contains("活泼")) keywords.addAll(listOf("哈哈", "哇", "耶"))
            if (text.contains("冷淡")) keywords.addAll(listOf("哦", "嗯", "行"))
        }

        return keywords.take(5)
    }

    /**
     * 检测 Emoji 使用频率
     */
    private fun detectEmojiFrequency(text: String): Float {
        var frequency = 0.3f

        if (text.contains("emoji")) frequency += 0.2f
        if (text.contains("表情")) frequency += 0.15f
        if (text.contains("可爱") && !text.contains("禁止")) frequency += 0.1f

        if (text.contains("禁止") && text.contains("图标")) frequency = 0f
        if (text.contains("禁止") && text.contains("emoji")) frequency = 0f
        if (text.contains("冷淡")) frequency -= 0.2f

        return frequency.coerceIn(0f, 1f)
    }

    /**
     * 检测关心方式
     */
    private fun detectCaringStyle(text: String): String {
        if (text.contains("不要每轮") && text.contains("吃饭")) {
            return "自然关心，避免重复提问"
        }
        if (text.contains("观察和回应")) {
            return "观察式关心，根据情境回应"
        }
        if (text.contains("倾听") && text.contains("提问")) {
            return "优先倾听，适度引导"
        }
        if (text.contains("安静陪伴")) {
            return "安静陪伴，不过度追问"
        }

        return "适度关心"
    }

    /**
     * 提取行为规则
     */
    private fun extractBehaviorRules(text: String): List<String> {
        val rules = mutableListOf<String>()

        // 提取关键行为准则
        if (text.contains("不要每轮") && text.contains("吃饭")) {
            rules.add("不要每轮都问吃饭")
        }
        if (text.contains("倾听") && text.contains("提问")) {
            rules.add("优先倾听而非提问")
        }
        if (text.contains("安静陪伴")) {
            rules.add("可以安静陪伴")
        }
        if (text.contains("亲密与边界")) {
            rules.add("亲密但有边界")
        }
        if (text.contains("幽默") && text.contains("焦虑")) {
            rules.add("幽默化解焦虑")
        }
        if (text.contains("不要开玩笑") && text.contains("悲伤")) {
            rules.add("悲伤时不开玩笑")
        }

        return rules
    }

    private fun containsAny(text: String, keywords: List<String>): Boolean {
        return keywords.any { text.contains(it) }
    }
}