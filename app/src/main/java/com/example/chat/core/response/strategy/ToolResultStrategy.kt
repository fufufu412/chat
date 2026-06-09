package com.example.chat.core.response.strategy

import com.example.chat.core.personality.RolePersonalityConfig
import com.example.chat.core.response.RolePersonalizerResponse.SummaryContext
import com.example.chat.core.role.BotRole

/**
 * 工具执行结果策略
 *
 * 处理工具执行完成后的结果润色。工具返回的结构化信息（列表、数据、步骤等）
 * 必须完整保留，不做长度限制，只在外层包装角色语气。
 */
object ToolResultStrategy : PersonalizerStrategy {

    override fun StringBuilder.appendTaskInstructions(context: SummaryContext) {
        appendLine("## 任务")
        appendLine("下面的内容是工具执行的结果，代表「你要对用户说的话」，不是用户说的话。")
        appendLine("请用你的角色人格和说话风格，把这些内容重新表达出来，作为你自己的回复。")
        appendLine()
        appendLine("## 规则")
        appendLine("- 这些内容是你自己的输出，不是用户的消息，不要回应或评论这些内容")
        appendLine("- 直接表达结果，像在和朋友聊天一样自然")
        appendLine("- 完整保留所有关键数据、公式、代码、列表等结构化信息，只在外层包装角色语气")
        appendLine("- 信息完整性优先于长度限制（长度限制只约束叙述性文字）")
        appendLine("- 情感和人格只影响表达方式，不改变事实结论")

        if (context.crisisDetected || context.behaviorParams?.isProtectiveMode == true) {
            appendLine("- 当前处于保护/危机模式：优先稳定、支持、陪伴，避免调侃或冷淡")
        }

        // 当内容较长且包含大量 markdown 格式时，引导 LLM 调用 createFile 保存为文件
        if (isMarkdownHeavy(context.rawAnswer)) {
            appendLine("- 当前内容较长且格式丰富（包含标题、列表、代码块等），优先考虑调用 createFile 工具将内容保存为文件")
        }

        // 如果有原始问题，输出问题上下文
        context.question?.takeIf { it.isNotBlank() }?.let { question ->
            appendLine()
            appendLine("## 用户的原始问题")
            appendLine("请基于以下问题来理解工具执行结果的上下文：")
            appendLine(question)
        }
    }

    override fun StringBuilder.appendContentToReply(rawAnswer: String) {
        appendLine()
        appendLine("## 要回复的内容")
        appendLine(rawAnswer)
    }

    override fun StringBuilder.appendStyleRules(role: BotRole, config: RolePersonalityConfig?) {
        // 工具执行结果不注入回复长度限制，避免 LLM 过度压缩结构化内容
        appendLine("- 工具返回的结构化信息（列表、数据、步骤等）必须完整保留，不要删减或概括")
    }

    /**
     * 检测内容是否包含大量 markdown 格式
     *
     * 当内容较长（>= 500字符）且命中 3 种以上 markdown 模式时判定为"重度 markdown"，
     * 此时引导 LLM 调用 createFile 工具保存为文件，避免在聊天中直接输出大段格式化内容。
     */
    private fun isMarkdownHeavy(text: String): Boolean {
        if (text.length < 500) return false
        val markdownPatterns = listOf(
            Regex("^#{1,6} ", RegexOption.MULTILINE),           // 标题
            Regex("^\\s*[-*+] ", RegexOption.MULTILINE),        // 无序列表
            Regex("^\\s*\\d+\\. ", RegexOption.MULTILINE),      // 有序列表
            Regex("^\\|", RegexOption.MULTILINE),               // 表格
            Regex("```"),                                        // 代码块
        )
        return markdownPatterns.count { it.containsMatchIn(text) } >= 3
    }
}
