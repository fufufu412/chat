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
        appendLine()
        appendLine("## 重要：避免人机汇报口吻")
        appendLine("不要复述自己做了什么动作，把内容当作你正在聊天时自然说出的一句话。")
        appendLine("**禁止使用以下开头或措辞**（任何变体都不行）：")
        appendLine("- 「任务完成」「已完成」「已经完成」「执行完毕」")
        appendLine("- 「我已经…」「我已为你…」「已为你查询到…」「已为您…」")
        appendLine("- 「查询结果如下」「结果如下」「以下是…」「请查收」")
        appendLine("- 「根据查询/检索/获取到的…」「为您整理了…」")
        appendLine()
        appendLine("**反例（错误，不要这样写）**：")
        appendLine("> 任务完成。已为你查询到今天北京的天气，结果如下：晴，25℃。")
        appendLine()
        appendLine("**正例（正确，直接说内容）**：")
        appendLine("> 北京今天晴，25 度，挺舒服的，要不要出去走走？")
        appendLine()
        appendLine("把工具结果当作你刚刚知道的事实，用角色的语气直接告诉对方，不要做「我帮你做完了 X」这种汇报。")

        if (context.crisisDetected || context.behaviorParams?.isProtectiveMode == true) {
            appendLine("- 当前处于保护/危机模式：优先稳定、支持、陪伴，避免调侃或冷淡")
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
        // 配合 StructuredContentExtractor：占位符必须原样保留，否则会丢失原始结构化内容
        appendLine("- 如果「要回复的内容」中出现 `<<BLOCK_数字>>` 形式的占位符（如 <<BLOCK_1>>、<<BLOCK_2>>），" +
            "请把它原样保留在你的回复中（不要翻译、不要解释、不要去掉尖括号），系统会自动替换为对应的代码块/表格/列表。" +
            "你只需要在占位符前后用角色语气写过渡的句子。")
    }
}
