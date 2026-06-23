package com.example.chat.core.response.strategy

import com.example.chat.core.personality.ResponseLengthType
import com.example.chat.core.personality.RolePersonalityConfig
import com.example.chat.core.prompt.PromptRuntime
import com.example.chat.core.response.RolePersonalizerResponse.SummaryContext
import com.example.chat.core.role.BotRole

/**
 * 表情包消息策略
 *
 * 当用户发送表情包时，润色器不应复述表情包的结构化信息，
 * 而应聚焦于理解用户表达的情绪，结合对话语境和记忆做出自然的情感回应。
 *
 * 语境来源（由 RolePersonalizerResponse 共享注入，策略无需重复）：
 * - 短期记忆：历史对话作为 user/assistant message 对
 * - 对话焦点：最近2条消息（你上一轮说了什么 + 对方回了什么）
 * - 情感上下文：用户/Bot情绪状态、行为参数
 * - 长期记忆：AgentMemoryRepository + 知识图谱 + 记忆片段
 */
object EmojiStickerStrategy : PersonalizerStrategy {

    override val taskTemplateId: String = PromptRuntime.EMOJI_STICKER_TASK

    private const val PREFIX = "【question】："
    private const val EMOJI_PREFIX = "[用户发送了表情包:"

    override fun StringBuilder.appendTaskInstructions(context: SummaryContext) {
        appendLine("## 任务")
        appendLine("用户给你发了一个表情包，请结合当前对话语境和你对用户的了解，理解表情包表达的情绪，用你的角色人格和说话风格自然地回应。")
        appendLine()
        appendLine("## 规则")
        appendLine("- 表情包是用户在表达当下的心情，不是在问你问题，不需要解答或分析")
        appendLine("- 结合对话上下文理解表情包的语境：用户为什么在这个时候发这个表情？是回应你上一轮说的话，还是表达了新的心情？")
        appendLine("- 根据表情包传达的情绪做出情感回应：开心就一起开心，难过就安慰，无聊就找话题，惊讶就一起惊讶")
        appendLine("- 如果你对用户有长期记忆或了解，可以结合这些信息让回应更有温度")
        appendLine("- 不要复述表情包的描述、名称或标签，用户知道自己发了什么")
        appendLine("- 像朋友之间发表情包一样自然回应，可以简短")
        appendLine("- 情感和人格影响你的回应态度，但始终要对用户的情绪做出回应")
    }

    override fun StringBuilder.appendContentToReply(rawAnswer: String) {
        // 从 rawAnswer 中提取表情包的情感信息
        val content = rawAnswer.removePrefix(PREFIX)

        // 解析结构化字段
        val name = extractField(content, "[用户发送了表情包: ", "]")
        val description = extractLine(content, "描述：")
        val emotionTags = extractLine(content, "情绪标签：")

        appendLine()
        appendLine("## 用户发送的表情包")
        if (name != null) {
            appendLine("名称：$name")
        }
        if (description != null) {
            appendLine("含义：$description")
        }
        if (emotionTags != null) {
            appendLine("情绪：$emotionTags")
        }
    }

    override fun StringBuilder.appendStyleRules(role: BotRole, config: RolePersonalityConfig?) {
        appendLine("- 表情包回应通常简短：1-3 句即可，不要长篇大论")
        config?.let {
            appendLine("- 配置回复长度：${describeConfigResponseLength(it.responseLength)}")
        }
    }

    private fun extractField(text: String, prefix: String, suffix: String): String? {
        val start = text.indexOf(prefix)
        if (start < 0) return null
        val end = text.indexOf(suffix, start + prefix.length)
        if (end < 0) return null
        return text.substring(start + prefix.length, end).trim()
    }

    private fun extractLine(text: String, linePrefix: String): String? {
        val start = text.indexOf(linePrefix)
        if (start < 0) return null
        val end = text.indexOf('\n', start + linePrefix.length)
        val line = if (end < 0) {
            text.substring(start + linePrefix.length)
        } else {
            text.substring(start + linePrefix.length, end)
        }
        return line.trim().ifBlank { null }
    }

    private fun describeConfigResponseLength(length: ResponseLengthType): String = when (length) {
        ResponseLengthType.SHORT -> "简短回应，1-2 句即可"
        ResponseLengthType.MEDIUM -> "适中回应，2-3 句"
        ResponseLengthType.LONG -> "可以多聊几句"
    }

    /**
     * 判断 rawAnswer 是否为表情包消息
     */
    fun isEmojiMessage(rawAnswer: String): Boolean {
        val content = rawAnswer.removePrefix(PREFIX)
        return content.startsWith(EMOJI_PREFIX)
    }
}
