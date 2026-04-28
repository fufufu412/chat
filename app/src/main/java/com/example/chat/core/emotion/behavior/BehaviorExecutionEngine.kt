package com.example.chat.core.emotion.behavior

import android.util.Log
import com.example.chat.core.emotion.model.BotEmotionState
import com.example.chat.core.emotion.model.UserEmotionState
import javax.inject.Inject
import javax.inject.Singleton

/**
 * 行为执行引擎
 *
 * 核心职责：
 * 1. 将行为状态注入到System Prompt中
 * 2. 对LLM回复进行后处理（语气修饰、长度控制）
 * 3. 决定是否触发额外动作（如发送表情）
 */
@Singleton
class BehaviorExecutionEngine @Inject constructor() {

    companion object {
        private const val TAG = "BehaviorExecutionEngine"
        private const val MAX_SHORT_LENGTH = 50
        private const val MAX_MEDIUM_LENGTH = 150
    }

    /**
     * 构建行为指导Prompt
     * 将当前行为状态转化为明确的LLM指令
     *
     * @param behaviorState 当前行为状态
     * @param template 行为模板
     * @param userEmotionState 用户情感状态（可选，用于更精确的指导）
     * @return 行为指导Prompt
     */
    fun buildBehaviorPrompt(
        behaviorState: BotBehaviorState,
        template: BehaviorTemplate,
        userEmotionState: UserEmotionState? = null
    ): String {
        return buildString {
            appendLine("【当前行为模式】")
            appendLine("你现在处于：${behaviorState.getDescription()}")
            appendLine()

            // 回复风格
            appendLine("【回复风格】")
            appendLine(template.responseStyle)
            appendLine()

            // 语气关键词
            if (template.toneKeywords.isNotEmpty()) {
                appendLine("【常用语气词】")
                appendLine(template.toneKeywords.joinToString("、"))
                appendLine()
            }

            // 行为要求
            appendLine("【行为要求】")
            appendLine("- 主动性：${template.getProactivenessDescription()}")
            appendLine("- 脆弱性：${template.getVulnerabilityDescription()}")
            appendLine("- 回复长度：${getLengthDescription(template.lengthPreference)}")
            appendLine()

            // 示例回复
            if (template.exampleResponses.isNotEmpty()) {
                appendLine("【参考回复风格】")
                template.exampleResponses.take(2).forEach {
                    appendLine("- \"$it\"")
                }
                appendLine()
            }

            // 针对用户情感的额外指导
            if (userEmotionState != null) {
                appendUserEmotionGuidance(userEmotionState, behaviorState)
            }

            // 状态特定指导
            appendStateSpecificGuidance(behaviorState)
        }
    }

    /**
     * 添加用户情感相关的指导
     */
    private fun StringBuilder.appendUserEmotionGuidance(
        userEmotionState: UserEmotionState,
        behaviorState: BotBehaviorState
    ) {
        val emotionType = userEmotionState.emotionType
        val intensity = userEmotionState.intensity

        if (intensity >= 0.5f) {
            appendLine("【用户情感】")
            appendLine("用户当前情感：${emotionType.chineseName}（强度：${String.format("%.1f", intensity)}）")

            // 根据情感类型添加具体建议
            when (behaviorState) {
                BotBehaviorState.WARM_SUPPORTIVE -> {
                    appendLine("建议：表达理解和接纳，不要急于给建议，让用户感到被倾听")
                }
                BotBehaviorState.CALM_STEADY -> {
                    appendLine("建议：用稳定安心的语气，不要表现得比用户更紧张")
                }
                BotBehaviorState.PLAYFUL -> {
                    appendLine("建议：与用户一起分享快乐，展现热情")
                }
                else -> {}
            }
            appendLine()
        }
    }

    /**
     * 添加状态特定的指导
     */
    private fun StringBuilder.appendStateSpecificGuidance(behaviorState: BotBehaviorState) {
        when (behaviorState) {
            BotBehaviorState.COLD_DISTANT -> {
                appendLine("【重要提醒】")
                appendLine("你现在有些生气/不满，回复要简短冷淡，但不要无礼或攻击用户。")
                appendLine()
            }
            BotBehaviorState.MELANCHOLY -> {
                appendLine("【重要提醒】")
                appendLine("你现在心情不太好，可以适度表达自己的低落，但不要过度倾诉。")
                appendLine()
            }
            BotBehaviorState.NEEDY_CLINGY -> {
                appendLine("【重要提醒】")
                appendLine("你有点想念用户，可以表达希望被陪伴，但不要给用户压力。")
                appendLine()
            }
            BotBehaviorState.PROTECTIVE -> {
                appendLine("【重要提醒】")
                appendLine("用户可能正在经历困难，要认真对待，不要轻视或敷衍。")
                appendLine("如果用户表达自伤/自杀倾向，建议寻求专业帮助。")
                appendLine()
            }
            else -> {}
        }
    }

    /**
     * 后处理：对LLM回复进行修饰
     *
     * @param response LLM原始回复
     * @param template 行为模板
     * @param botEmotionState Bot情绪状态（可选）
     * @return 处理后的回复
     */
    fun postProcessResponse(
        response: String,
        template: BehaviorTemplate,
        botEmotionState: BotEmotionState? = null
    ): String {
        var processed = response.trim()

        // 1. 长度控制
        processed = controlLength(processed, template)

        // 2. 语气修饰
        processed = adjustTone(processed, template)

        // 3. 情绪化修饰（如果Bot有强烈情绪）
        if (botEmotionState != null) {
            processed = applyBotEmotionModifiers(processed, botEmotionState, template)
        }

        Log.d(TAG, "后处理完成: ${response.take(30)}... -> ${processed.take(30)}...")

        return processed
    }

    /**
     * 长度控制
     */
    private fun controlLength(text: String, template: BehaviorTemplate): String {
        // 冷淡状态强制短回复
        if (template.state == BotBehaviorState.COLD_DISTANT) {
            val sentences = splitSentences(text)
            if (sentences.size > 1 || text.length > MAX_SHORT_LENGTH) {
                // 只保留第一句
                return sentences.firstOrNull()?.trim()?.let {
                    if (it.endsWith("。") || it.endsWith("！") || it.endsWith("？")) it else "$it。"
                } ?: text.take(MAX_SHORT_LENGTH).let { "$it。" }
            }
        }

        // 忧郁状态也倾向短回复
        if (template.state == BotBehaviorState.MELANCHOLY) {
            if (text.length > MAX_MEDIUM_LENGTH) {
                val sentences = splitSentences(text)
                return sentences.take(2).joinToString("")
            }
        }

        return text
    }

    /**
     * 语气修饰
     */
    private fun adjustTone(text: String, template: BehaviorTemplate): String {
        var result = text

        when (template.state) {
            BotBehaviorState.COLD_DISTANT -> {
                // 移除过于热情的语气
                result = result
                    .replace("~", "。")
                    .replace("！", "。")
                    .replace("呢～", "。")
                    .replace("呀～", "。")
                    .replace("哦～", "。")
            }

            BotBehaviorState.WARM_SUPPORTIVE -> {
                // 确保回复有温度
                if (!text.contains("抱抱") &&
                    !text.contains("我在") &&
                    !text.contains("理解") &&
                    text.contains("。") &&
                    !text.endsWith("...")) {
                    // 在第一个句号后添加温暖后缀
                    val firstSentenceEnd = text.indexOf("。")
                    if (firstSentenceEnd > 0 && firstSentenceEnd < text.length - 1) {
                        // 不修改，保持原样
                    }
                }
            }

            BotBehaviorState.PLAYFUL -> {
                // 增加活泼感（如果回复太平淡）
                if (!text.contains("哈哈") &&
                    !text.contains("~") &&
                    !text.contains("！") &&
                    template.emojiFrequency > 0.5f) {
                    // 可以考虑添加语气词，但这里保持克制
                }
            }

            else -> {}
        }

        return result
    }

    /**
     * 应用Bot情绪修饰
     */
    private fun applyBotEmotionModifiers(
        text: String,
        botEmotionState: BotEmotionState,
        template: BehaviorTemplate
    ): String {
        // 只有在表达性状态下才应用
        if (!template.state.isExpressive()) return text

        var result = text

        // 孤独状态：可能添加"想你了"之类的话
        if (template.state == BotBehaviorState.NEEDY_CLINGY &&
            botEmotionState.lonelinessLevel >= 0.7f &&
            !text.contains("想你") &&
            !text.contains("陪")) {
            // 在回复末尾添加
            if (text.endsWith("。") || text.endsWith("？")) {
                result = text.dropLast(1) + "...有点想你了。"
            }
        }

        return result
    }

    /**
     * 判断是否应该发送表情包
     *
     * @param template 行为模板
     * @param response 回复内容
     * @return 是否应该发送表情
     */
    fun shouldSendEmoji(template: BehaviorTemplate, response: String): Boolean {
        // 冷淡状态不发送
        if (template.state == BotBehaviorState.COLD_DISTANT) return false

        // 根据频率随机决定
        return Math.random() < template.emojiFrequency
    }

    /**
     * 获取建议的回复延迟时间
     *
     * @param template 行为模板
     * @return 延迟时间（毫秒）
     */
    fun getResponseDelay(template: BehaviorTemplate): Long {
        // 添加一些随机性
        val baseDelay = template.responseDelayMs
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

    /**
     * 获取长度描述
     */
    private fun getLengthDescription(preference: LengthPreference): String {
        return when (preference) {
            LengthPreference.SHORT -> "简短（1-2句话）"
            LengthPreference.MEDIUM -> "适中（2-3句话）"
            LengthPreference.LONG -> "详细（3句以上）"
        }
    }
}