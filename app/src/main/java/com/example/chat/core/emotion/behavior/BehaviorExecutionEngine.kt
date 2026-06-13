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
     * 构建行为状态描述（叙事化散文格式）
     *
     * 设计原则：
     * 1. 用一段自然语言代替"- 情绪 / - 关系 / - 行为目标"列表
     * 2. 不写"【你现在的状态】"标题，避免让 LLM 把这段当作"档案条目"
     * 3. 不写"请基于以上状态自然回复"等多余收尾
     * 4. 用户配置优先：使用 personalityConfig 中的情绪风格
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
        val parts = mutableListOf<String>()

        // 1. 心情 + 关系 + 行为目标融成一段
        val moodLine = describeMoodAndStrategy(
            params, botEmotionState, userEmotionState,
            emotionHistory, isEmotionRecovered, personalityConfig
        )
        if (moodLine.isNotBlank()) parts.add(moodLine)

        // 2. 限制输出模式（如适用）
        if (params.isRestrictedOutputMode) {
            val restrictedLine = describeRestrictedGoal(params, personalityConfig)
            if (restrictedLine.isNotBlank()) parts.add(restrictedLine)
        }

        // 3. 用户情绪趋势
        if (userEmotionHistory != null) {
            val trendLine = describeUserEmotionTrend(userEmotionHistory, userEmotionState)
            if (trendLine.isNotBlank()) parts.add(trendLine)
        }

        return parts.joinToString("\n\n")
    }

    /**
     * 把情绪 + 关系 + 行为目标融成一段自然语言
     */
    private fun describeMoodAndStrategy(
        params: BehaviorParams,
        botEmotionState: BotEmotionState?,
        userEmotionState: UserEmotionState?,
        emotionHistory: BotEmotionHistory?,
        isEmotionRecovered: Boolean,
        personalityConfig: RolePersonalityConfig?
    ): String {
        val sb = StringBuilder()

        val emotionType = when {
            params.coldness >= 0.5f -> "angry"
            params.melancholy >= 0.4f -> "sad"
            params.playfulness >= 0.6f -> "happy"
            params.warmth >= 0.7f -> "caring"
            params.isProtectiveMode -> "caring"
            else -> "normal"
        }
        val emotionStyle = getEmotionStyle(emotionType, personalityConfig)

        // 心情主述
        val emotionDesc = when {
            params.coldness >= 0.7f -> "明显不满"
            params.coldness >= 0.5f -> "有些不高兴"
            params.melancholy >= 0.6f -> "心情低落"
            params.melancholy >= 0.4f -> "有点难过"
            params.playfulness >= 0.6f -> "心情很好"
            params.warmth >= 0.7f -> "温暖关心"
            params.isProtectiveMode -> "担心对方"
            else -> "情绪平稳"
        }
        val reason = getEmotionReason(emotionHistory, params)
        if (reason != null) {
            sb.append("你现在").append(emotionDesc).append("（").append(reason).append("）。")
        } else {
            sb.append("你现在").append(emotionDesc).append("。")
        }

        // 关系状态
        val event = emotionHistory?.getLatestUnresolvedEvent()
        if (event != null && !isEmotionRecovered) {
            if (event.isResolved) {
                sb.append("和对方已经和解，但心里还有点在意。")
            } else {
                sb.append("和对方的关系还没完全恢复。")
            }
        }

        // 语气词（非 normal 情绪才提示）
        if (emotionStyle.toneKeywords.isNotEmpty() && emotionType != "normal") {
            sb.append("可以带点「")
                .append(emotionStyle.toneKeywords.take(3).joinToString("、"))
                .append("」的口吻。")
        }

        // 长度 + 主动性
        val lengthGoal = when (params.lengthPreference) {
            LengthPreference.SHORT -> "回话简洁，点到为止"
            LengthPreference.MEDIUM -> "适度展开，保持流畅"
            LengthPreference.LONG -> "充分表达，不必克制"
        }
        val proactivenessGoal = when {
            params.proactiveness >= 0.7f -> "可以主动引话题"
            params.proactiveness >= 0.5f -> "保持互动"
            params.proactiveness >= 0.3f -> "正常回应即可"
            else -> "被动一些，等对方主动"
        }
        sb.append(lengthGoal).append("，").append(proactivenessGoal).append("。")

        // 用户情绪响应目标
        if (userEmotionState != null && userEmotionState.intensity >= 0.5f) {
            val userGoal = getUserEmotionGoal(userEmotionState, params, personalityConfig)
            if (!userGoal.isNullOrBlank()) sb.append(userGoal).append("。")
        }

        return sb.toString()
    }

    /**
     * 限制输出模式（冷淡/克制状态下）的目标叙述
     */
    private fun describeRestrictedGoal(
        params: BehaviorParams,
        personalityConfig: RolePersonalityConfig? = null
    ): String {
        val angryStyle = personalityConfig?.angryStyle ?: EmotionStyleConfig(
            toneKeywords = listOf("哼", "哦"),
            responseStyle = "简短冷淡，表达不满",
            emojiFrequency = 0
        )
        return when {
            params.coldness >= 0.7f -> buildString {
                append(angryStyle.responseStyle.trim().trimEnd('。', '，'))
                append("，但别彻底破坏关系")
                if (angryStyle.toneKeywords.isNotEmpty()) {
                    append("；可以带「")
                        .append(angryStyle.toneKeywords.joinToString("、"))
                        .append("」")
                }
                append("。")
            }
            params.coldness >= 0.5f -> "表达你的不高兴，回话简短，但不完全不理。"
            else -> ""
        }
    }

    /**
     * 用户情感趋势叙述
     */
    private fun describeUserEmotionTrend(
        userEmotionHistory: UserEmotionHistory,
        currentEmotion: UserEmotionState?
    ): String {
        val recent = userEmotionHistory.getRecentHistory(5)
        if (recent.isEmpty()) return ""

        val sb = StringBuilder()
        sb.append("对方最近情绪：").append(judgeUserEmotionTrend(recent))

        if (currentEmotion != null && currentEmotion.intensity >= 0.5f) {
            sb.append("；此刻是").append(currentEmotion.getEmotionLabel())
                .append("（").append(currentEmotion.getIntensityDescription()).append("）")
            currentEmotion.cause?.cause
                ?.takeIf { it.isNotBlank() }
                ?.let { sb.append("，可能因为").append(it) }
        }
        sb.append("。")
        return sb.toString()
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
     *
     * 设计变更（人格化重构）：
     * 不再做硬正则替换。原本在冷淡模式下把 `~`/`！`/`呢~`/`呀~`/`哦~` 强制替换为 `。`，
     * 会把 LLM 已经写出的角色味道直接抹掉。情绪表达应由 prompt 引导 LLM 自己拿捏，
     * 后处理只保留长度截断。
     */
    private fun adjustTone(text: String, params: BehaviorParams): String {
        return text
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
