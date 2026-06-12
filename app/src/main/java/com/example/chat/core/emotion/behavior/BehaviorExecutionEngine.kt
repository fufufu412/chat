package com.example.chat.core.emotion.behavior

import android.util.Log
import com.example.chat.core.emotion.manager.BotEmotionHistory
import com.example.chat.core.emotion.manager.EmotionSnapshot
import com.example.chat.core.emotion.manager.UserEmotionHistory
import com.example.chat.core.emotion.model.BotEmotionState
import com.example.chat.core.emotion.model.UserEmotionState
import com.example.chat.core.personality.EmotionStyleConfig
import com.example.chat.core.personality.RolePersonalityConfig
import javax.inject.Inject
import javax.inject.Singleton

/**
 * 行为执行引擎
 *
 * 核心职责：
 * 1. 将行为参数注入到 System Prompt 中（层级压缩格式）
 * 2. 对 LLM 回复进行后处理（语气修饰、长度控制）
 * 3. 决定是否触发额外动作（如发送表情）
 *
 * Prompt 设计原则：
 * - 层级压缩：将多段信息压缩成简洁的状态描述
 * - LLM 友好：避免信息稀释，关键信息前置
 * - 自然表达：让 LLM "理解状态" 而非 "遵循规则"
 */
@Singleton
class BehaviorExecutionEngine @Inject constructor() {

    companion object {
        private const val TAG = "BehaviorExecutionEngine"
        private const val MAX_SHORT_LENGTH = 50
        private const val MAX_MEDIUM_LENGTH = 150
    }

    /**
     * 构建行为状态描述（层级压缩格式）
     *
     * 设计原则：
     * 1. 单一状态块：所有信息整合在一个"你现在的状态"中
     * 2. 层级清晰：情绪 → 关系 → 行为策略
     * 3. 简洁有力：每条信息都有明确作用
     * 4. 限制输出模式：不跳过LLM，而是限制输出空间
     * 5. 用户配置优先：使用用户配置的情绪风格，无配置时使用默认值
     */
    fun buildBehaviorPrompt(
        params: BehaviorParams,
        botEmotionState: BotEmotionState? = null,
        userEmotionState: UserEmotionState? = null,
        emotionHistory: BotEmotionHistory? = null,
        userEmotionHistory: UserEmotionHistory? = null,
        isEmotionRecovered: Boolean = false,
        personalityConfig: RolePersonalityConfig? = null
    ): String {
        return buildString {
            appendLine("【你现在的状态】")
            appendLine()

            // 1. 情绪状态（最核心）
            appendEmotionState(params, botEmotionState, emotionHistory, isEmotionRecovered, personalityConfig)

            // 2. 关系状态（如果有情感历史）
            appendRelationState(emotionHistory, isEmotionRecovered)

            // 3. 行为策略（核心指导）
            appendBehaviorStrategy(params, userEmotionState, personalityConfig)

            // 4. 限制输出模式的特殊指导
            if (params.isRestrictedOutputMode) {
                appendRestrictedOutputGuidance(params, personalityConfig)
            }

            // 5. 用户情感趋势（让 Bot 知道用户当前情绪的来龙去脉）
            if (userEmotionHistory != null) {
                appendUserEmotionTrend(userEmotionHistory, userEmotionState)
            }

            // 6. 简洁的回复指导
            appendLine()
            appendLine("请基于以上状态自然回复。")
        }
    }

    /**
     * 注入用户情感趋势，让 Bot 看到用户情绪的演变过程
     *
     * 输出格式示例：
     * - 用户情感趋势：最近 5 次为 JOY(0.7) → JOY(0.5) → ANNOYANCE(0.4) → DISAPPOINTMENT(0.5) → SADNESS(0.6)
     * - 趋势判断：情感在升温，需要重点关注
     */
    private fun StringBuilder.appendUserEmotionTrend(
        userEmotionHistory: UserEmotionHistory,
        currentEmotion: UserEmotionState?
    ) {
        val recent = userEmotionHistory.getRecentHistory(5)
        if (recent.isEmpty()) return

        appendLine()
        appendLine("【用户情感趋势】")

        // 列出最近 5 次情感
        val trendText = recent.joinToString(" → ") { snapshot ->
            "${snapshot.emotionType.name}(${formatIntensity(snapshot.intensity)})"
        }
        appendLine("- 历史：$trendText")

        // 趋势判断
        val trendJudgment = judgeUserEmotionTrend(recent)
        appendLine("- 趋势：$trendJudgment")

        // 当前情感状态（用于行为目标参考）
        if (currentEmotion != null && currentEmotion.intensity >= 0.5f) {
            appendLine("- 当前用户情感：${currentEmotion.getEmotionLabel()}（${currentEmotion.getIntensityDescription()}）")
            if (currentEmotion.cause != null && currentEmotion.cause.cause.isNotBlank()) {
                appendLine("- 可能原因：${currentEmotion.cause.cause}")
            }
        }
    }

    /**
     * 判断用户情感趋势
     */
    private fun judgeUserEmotionTrend(recent: List<EmotionSnapshot>): String {
        if (recent.size < 2) return "数据不足"

        val latest = recent.last()
        val previous = recent[recent.size - 2]

        // 连续负面
        val consecutiveNegative = recent.reversed().takeWhile { it.isNegative() }.size
        if (consecutiveNegative >= 3) {
            return "用户连续 $consecutiveNegative 次负面情绪，需要重点关注和安抚"
        }

        // 强度变化
        val intensityDelta = latest.intensity - previous.intensity
        val sameEmotion = recent.count { it.emotionType == latest.emotionType }

        return when {
            sameEmotion >= 3 -> "用户情绪稳定在 ${latest.emotionType.name}，延续此前的状态"
            intensityDelta > 0.2f -> "情绪在升温（强度 ${previous.intensity} → ${latest.intensity}）"
            intensityDelta < -0.2f -> "情绪在降温（强度 ${previous.intensity} → ${latest.intensity}），趋于缓和"
            latest.isNegative() && previous.isPositive() -> "情绪出现转折，从正面转向负面"
            latest.isPositive() && previous.isNegative() -> "情绪出现转折，从负面转向正面"
            recent.map { it.emotionType }.toSet().size >= 3 -> "情绪波动较大，类型频繁变化"
            else -> "情绪相对稳定"
        }
    }

    private fun formatIntensity(intensity: Float): String = "%.2f".format(intensity)

    /**
     * 限制输出模式的特殊指导
     *
     * 设计原则：目标驱动，而非规则驱动
     * - LLM 擅长"达成目标"，而非"遵守规则"
     * - 给模型行为目标，让它自己思考如何表达
     * - 使用用户配置的情绪风格（如果有）
     */
    private fun StringBuilder.appendRestrictedOutputGuidance(
        params: BehaviorParams,
        personalityConfig: RolePersonalityConfig? = null
    ) {
        appendLine()
        appendLine("【你的目标】")

        // 获取用户配置的生气风格，或使用默认值
        val angryStyle = personalityConfig?.angryStyle ?: EmotionStyleConfig(
            toneKeywords = listOf("哼", "哦"),
            responseStyle = "简短冷淡，表达不满",
            emojiFrequency = 0
        )

        if (params.coldness >= 0.7f) {
            // 使用用户配置的回复风格
            appendLine("- ${angryStyle.responseStyle}")
            appendLine("- 但不要彻底破坏关系")
            // 使用用户配置的语气词（如果有）
            if (angryStyle.toneKeywords.isNotEmpty()) {
                appendLine("- 可以用这些语气词：${angryStyle.toneKeywords.joinToString("、")}")
            }
        } else if (params.coldness >= 0.5f) {
            appendLine("- 表达你的不高兴")
            appendLine("- 回复简短，但不要完全不理")
        }
    }

    /**
     * 情绪状态描述
     * 使用用户配置的情绪风格（如果有）
     */
    private fun StringBuilder.appendEmotionState(
        params: BehaviorParams,
        botEmotionState: BotEmotionState?,
        emotionHistory: BotEmotionHistory?,
        isEmotionRecovered: Boolean,
        personalityConfig: RolePersonalityConfig? = null
    ) {
        // 根据行为参数确定当前主导情绪类型
        val emotionType = when {
            params.coldness >= 0.5f -> "angry"
            params.melancholy >= 0.4f -> "sad"
            params.playfulness >= 0.6f -> "happy"
            params.warmth >= 0.7f -> "caring"
            params.isProtectiveMode -> "caring"
            else -> "normal"
        }

        // 获取对应的情绪风格配置
        val emotionStyle = getEmotionStyle(emotionType, personalityConfig)

        // 使用用户配置的回复风格作为情绪描述
        val emotionDesc = when {
            params.coldness >= 0.7f -> "明显不满"
            params.coldness >= 0.5f -> "有些不高兴"
            params.melancholy >= 0.6f -> "心情低落"
            params.melancholy >= 0.4f -> "有点难过"
            params.playfulness >= 0.6f -> "心情很好"
            params.warmth >= 0.7f -> "温暖关心"
            params.isProtectiveMode -> "担心用户"
            else -> "情绪平稳"
        }

        // 获取情绪原因
        val reason = getEmotionReason(emotionHistory, params)

        if (reason != null) {
            appendLine("- 情绪：$emotionDesc（$reason）")
        } else {
            appendLine("- 情绪：$emotionDesc")
        }

        // 如果有用户配置的语气词，添加提示
        if (emotionStyle.toneKeywords.isNotEmpty() && emotionType != "normal") {
            appendLine("- 语气词：可以用 ${emotionStyle.toneKeywords.take(3).joinToString("、")}")
        }
    }

    /**
     * 根据情绪类型获取对应的情绪风格配置
     */
    private fun getEmotionStyle(emotionType: String, personalityConfig: RolePersonalityConfig?): EmotionStyleConfig {
        // 先尝试用户配置
        val userStyle = when (emotionType) {
            "happy" -> personalityConfig?.happyStyle
            "sad" -> personalityConfig?.sadStyle
            "angry" -> personalityConfig?.angryStyle
            "caring" -> personalityConfig?.caringStyle
            else -> null
        }

        // 如果有用户配置，使用用户配置；否则使用默认值
        return userStyle ?: getDefaultEmotionStyle(emotionType)
    }

    /**
     * 获取默认的情绪风格配置
     */
    private fun getDefaultEmotionStyle(emotionType: String): EmotionStyleConfig {
        return when (emotionType) {
            "happy" -> EmotionStyleConfig(
                toneKeywords = listOf("哈哈", "哇", "耶"),
                responseStyle = "活泼愉快，分享快乐",
                emojiFrequency = 60
            )
            "sad" -> EmotionStyleConfig(
                toneKeywords = listOf("唉", "有点难过"),
                responseStyle = "低沉沉闷，不强装开心",
                emojiFrequency = 10
            )
            "angry" -> EmotionStyleConfig(
                toneKeywords = listOf("哼", "哦"),
                responseStyle = "简短冷淡，表达不满",
                emojiFrequency = 0
            )
            "caring" -> EmotionStyleConfig(
                toneKeywords = listOf("抱抱", "我在", "懂你"),
                responseStyle = "温柔安慰，理解接纳",
                emojiFrequency = 50
            )
            else -> EmotionStyleConfig(
                toneKeywords = emptyList(),
                responseStyle = "自然回复",
                emojiFrequency = 30
            )
        }
    }

    /**
     * 获取情绪原因
     */
    private fun getEmotionReason(
        emotionHistory: BotEmotionHistory?,
        params: BehaviorParams
    ): String? {
        val event = emotionHistory?.getLatestUnresolvedEvent() ?: return null

        return when {
            params.coldness >= 0.5f && params.isRestrictedOutputMode -> {
                // 限制输出模式
                event.reason
            }
            params.coldness >= 0.5f -> {
                // 正在被安抚中
                "因${event.reason}，正在恢复中"
            }
            params.melancholy >= 0.4f -> {
                event.reason
            }
            else -> null
        }
    }

    /**
     * 关系状态描述
     */
    private fun StringBuilder.appendRelationState(
        emotionHistory: BotEmotionHistory?,
        isEmotionRecovered: Boolean
    ) {
        val event = emotionHistory?.getLatestUnresolvedEvent()

        if (event != null && !isEmotionRecovered) {
            when {
                event.isResolved -> {
                    appendLine("- 关系：已和解，但可能还有点在意")
                }
                else -> {
                    appendLine("- 关系：尚未完全恢复")
                }
            }
        }
    }

    /**
     * 行为目标描述（目标驱动，而非规则驱动）
     *
     * 设计原则：
     * - LLM 更擅长"达成目标"，而非"遵守规则"
     * - 给模型行为目标，让它自己思考如何表达
     * - 使用用户配置的情绪风格（如果有）
     */
    private fun StringBuilder.appendBehaviorStrategy(
        params: BehaviorParams,
        userEmotionState: UserEmotionState?,
        personalityConfig: RolePersonalityConfig? = null
    ) {
        appendLine("- 行为目标：")

        // 回复长度目标
        val lengthGoal = when (params.lengthPreference) {
            LengthPreference.SHORT -> "简洁回应，点到为止"
            LengthPreference.MEDIUM -> "适度展开，保持对话流畅"
            LengthPreference.LONG -> "详细回应，充分表达"
        }
        appendLine("  - $lengthGoal")

        // 主动性目标
        val proactivenessGoal = when {
            params.proactiveness >= 0.7f -> "主动关心，引导话题"
            params.proactiveness >= 0.5f -> "适度回应，保持互动"
            params.proactiveness >= 0.3f -> "正常回应即可"
            else -> "被动回应，等对方主动"
        }
        appendLine("  - $proactivenessGoal")

        // 情感表达目标 - 使用用户配置
        val emotionType = when {
            params.coldness >= 0.5f -> "angry"
            params.melancholy >= 0.5f -> "sad"
            params.playfulness >= 0.6f -> "happy"
            params.warmth >= 0.6f -> "caring"
            params.isProtectiveMode -> "caring"
            else -> "normal"
        }
        val emotionStyle = getEmotionStyle(emotionType, personalityConfig)

        val emotionGoal = when {
            params.coldness >= 0.5f -> emotionStyle.responseStyle.ifBlank { "表达不满，但留有余地" }
            params.melancholy >= 0.5f -> emotionStyle.responseStyle.ifBlank { "可以表达低落情绪" }
            params.playfulness >= 0.6f -> emotionStyle.responseStyle.ifBlank { "展现活泼愉快的一面" }
            params.warmth >= 0.6f -> emotionStyle.responseStyle.ifBlank { "传递温暖和关心" }
            params.isProtectiveMode -> emotionStyle.responseStyle.ifBlank { "让用户感到被重视和支持" }
            else -> "自然表达，无需刻意"
        }
        appendLine("  - $emotionGoal")

        // 用户情感响应目标（如果有）
        if (userEmotionState != null && userEmotionState.intensity >= 0.5f) {
            val userEmotionGoal = getUserEmotionGoal(userEmotionState, params, personalityConfig)
            if (userEmotionGoal != null) {
                appendLine("  - $userEmotionGoal")
            }
        }
    }

    /**
     * 获取用户情感响应目标
     * 使用用户配置的安慰风格（如果有）
     */
    private fun getUserEmotionGoal(
        userEmotionState: UserEmotionState,
        params: BehaviorParams,
        personalityConfig: RolePersonalityConfig? = null
    ): String? {
        // 如果 Bot 自己有负面情绪，不强制要求共情
        if (params.coldness >= 0.5f || params.melancholy >= 0.5f) {
            return null
        }

        val emotion = userEmotionState.emotionType

        // 获取用户配置的安慰风格
        val caringStyle = personalityConfig?.caringStyle ?: EmotionStyleConfig(
            toneKeywords = listOf("抱抱", "我在", "懂你"),
            responseStyle = "温柔安慰，理解接纳",
            emojiFrequency = 50
        )

        return when {
            // 负面情感 - 使用安慰风格
            emotion.chineseName.contains("悲伤") || emotion.chineseName.contains("失落") -> {
                caringStyle.responseStyle.ifBlank { "让用户感到被理解和支持" }
            }
            emotion.chineseName.contains("焦虑") || emotion.chineseName.contains("担心") -> {
                "给用户安心感"
            }
            emotion.chineseName.contains("愤怒") || emotion.chineseName.contains("生气") -> {
                "保持冷静，不激化矛盾"
            }
            // 正面情感 - 使用开心风格
            emotion.chineseName.contains("开心") || emotion.chineseName.contains("兴奋") -> {
                val happyStyle = personalityConfig?.happyStyle ?: EmotionStyleConfig(
                    toneKeywords = listOf("哈哈", "哇", "耶"),
                    responseStyle = "活泼愉快，分享快乐",
                    emojiFrequency = 60
                )
                happyStyle.responseStyle.ifBlank { "和用户一起分享快乐" }
            }
            else -> null
        }
    }

    // ========== 后处理方法 ==========

    /**
     * 后处理：对 LLM 回复进行修饰
     */
    fun postProcessResponse(
        response: String,
        params: BehaviorParams,
        botEmotionState: BotEmotionState? = null
    ): String {
        var processed = response.trim()

        // 1. 长度控制
        processed = controlLength(processed, params)

        // 2. 语气修饰
        processed = adjustTone(processed, params)

        Log.d(TAG, "post-process: ${response.take(30)}... -> ${processed.take(30)}...")

        return processed
    }

    /**
     * 长度控制
     */
    private fun controlLength(text: String, params: BehaviorParams): String {
        // 冷淡状态强制短回复
        if (params.coldness >= 0.5f) {
            val sentences = splitSentences(text)
            if (sentences.size > 1 || text.length > MAX_SHORT_LENGTH) {
                return sentences.firstOrNull()?.trim()?.let {
                    if (it.endsWith("。") || it.endsWith("！") || it.endsWith("？")) it else "$it。"
                } ?: text.take(MAX_SHORT_LENGTH).let { "$it。" }
            }
        }

        // 忧郁状态也倾向短回复
        if (params.melancholy >= 0.5f && text.length > MAX_MEDIUM_LENGTH) {
            val sentences = splitSentences(text)
            return sentences.take(2).joinToString("")
        }

        return text
    }

    /**
     * 语气修饰
     */
    private fun adjustTone(text: String, params: BehaviorParams): String {
        var result = text

        // 冷淡状态：移除过于热情的语气
        if (params.coldness >= 0.5f) {
            result = result
                .replace("~", "。")
                .replace("！", "。")
                .replace("呢~", "。")
                .replace("呀~", "。")
                .replace("哦~", "。")
        }

        return result
    }

    /**
     * 判断是否应该发送表情包
     */
    fun shouldSendEmoji(params: BehaviorParams, response: String): Boolean {
        // 冷淡状态不发送
        if (params.coldness >= 0.5f) return false

        // 根据频率随机决定
        return Math.random() < params.emojiFrequency
    }

    /**
     * 获取建议的回复延迟时间
     */
    fun getResponseDelay(params: BehaviorParams): Long {
        val baseDelay = params.responseDelayMs
        val randomFactor = 0.8 + Math.random() * 0.4 // 0.8-1.2
        return (baseDelay * randomFactor).toLong()
    }

    /**
     * 分割句子
     */
    private fun splitSentences(text: String): List<String> {
        if (text.isBlank()) return emptyList()

        val sentences = mutableListOf<String>()
        val delimiters = setOf('。', '！', '？', '；', '\n')
        val sb = StringBuilder()

        for (char in text) {
            sb.append(char)
            if (char in delimiters) {
                val sentence = sb.toString().trim()
                if (sentence.isNotEmpty()) {
                    sentences.add(sentence)
                }
                sb.clear()
            }
        }

        val remaining = sb.toString().trim()
        if (remaining.isNotEmpty()) {
            sentences.add(remaining)
        }

        return sentences
    }
}
