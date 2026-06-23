package com.example.chat.core.response.strategy

import com.example.chat.core.personality.RolePersonalityConfig
import com.example.chat.core.prompt.PromptRuntime
import com.example.chat.core.response.RolePersonalizerResponse.SummaryContext
import com.example.chat.core.role.BotRole

/**
 * 工具执行结果策略
 *
 * 处理工具执行完成后的结果润色。两个目标：
 * 1. **骨架冻结**：结构化块（占位符 / 表格 / 代码 / 公式 / 列表）必须 1:1 保留
 * 2. **去人机汇报口吻**：根除「任务完成 / 已为你 / 帮你查好了 / 结果如下」这类助手腔
 *
 * 去 helper 腔的关键不是黑名单（黑名单越长反而越锚定），而是改写 prompt 框架——
 * 不再告诉模型"这是任务结果"，而是告诉它"你刚知道一件事，正在和朋友闲聊时顺嘴
 * 说一句"。配合「正向开头硬约束 + 内容段尾最终提醒」三处冗余锚定。
 */
object ToolResultStrategy : PersonalizerStrategy {

    override val taskTemplateId: String = PromptRuntime.TOOL_RESULT_TASK

    override fun buildTemplateVariables(context: SummaryContext): Map<String, Any> = mapOf(
        "hasCrisis" to (context.crisisDetected || context.behaviorParams?.isProtectiveMode == true),
        "hasQuestion" to (context.question?.isNotBlank() == true),
        "question" to (context.question ?: "")
    )

    override fun StringBuilder.appendTaskInstructions(context: SummaryContext) {
        appendLine("## 你的处境")
        appendLine("你刚刚得知了下面这些信息（具体内容在「## 你刚知道的事」里）。")
        appendLine("现在你要在和对方聊天时自然地把它说出来——不是在执行任务，不是在做汇报，不是在交付结果。")
        appendLine("就是闲聊里顺嘴说一句你刚知道的事。")
        appendLine()
        appendLine("## 怎么开口（正向硬约束）")
        appendLine("回复的第一个字，必须是下面三种之一：")
        appendLine("- 事实本身（一个数字、地名、名词或占位符 <<BLOCK_1>> 这样的形式）")
        appendLine("- 对方的称呼")
        appendLine("- 一个短的自然语气词（嗯 / 哦 / 欸 / 嘿）")
        appendLine()
        appendLine("**禁止**任何「我已…」「已为你/为您…」「帮你/为你…查/找/做了…」「任务…」「执行…」")
        appendLine("「查询/检索/获取/整理到…」「结果如下」「以下是…」「请查收」「根据…的数据/信息…」")
        appendLine("一类的开场白——这些都是助手汇报口吻，不是聊天。**包括它们的同义改写也不行**。")
        appendLine()
        appendLine("写之前在心里默念一遍：我是在和朋友说话，不是在交作业。")
        appendLine()
        appendLine("## 内容骨架冻结（**最重要**）")
        appendLine("- 占位符 <<BLOCK_1>>、<<BLOCK_2>> 这种形式必须 **逐字符照抄**，不要改大小写、不要加空格、不要包反引号、不要加粗")
        appendLine("- 占位符下一行可能有 `[摘要: ...]`，这是帮你理解占位符内容的参考信息，**不要出现在你的输出中**")
        appendLine("- 占位符 / 表格 / 代码块前后必须各留一个空行，独立成段，不要塞进一句话末尾")
        appendLine("- 表格、代码块、公式、列表如果直接出现在原文里，也要 1:1 保留（不翻译、不重排、不解释）")
        appendLine("- 过渡话总长 ≤ 2 句；如果整段就是一个占位符，**直接输出占位符不加任何过渡**")
        appendLine("- 情感和人格只影响过渡话的语气，不改变结构化块里的任何事实")
        appendLine("- 不要在占位符或结构化块前后插入 `---` 分隔线")
        appendLine("- 不要在回复末尾追加对结构化块内容的总结句（避免与结构化块本身重复）")
        appendLine()
        appendLine("## 反例 vs 正例")
        appendLine("✗ 错的（助手汇报）：")
        appendLine("  任务完成。已为你查询到天津明天的天气，结果如下：")
        appendLine("  <<BLOCK_1>>")
        appendLine()
        appendLine("（错在「任务完成」「已为你查询到」「结果如下」——这是在汇报动作，不是聊天。）")
        appendLine()
        appendLine("✓ 对的（自然进入事实）：")
        appendLine("  明天天津这边")
        appendLine("  <<BLOCK_1>>")
        appendLine("  白天多云、晚上转晴，挺舒服的。")
        appendLine()
        appendLine("（对在没有任何「我做了什么」，第一个意群直接就是话题/事实，过渡句简短自然。）")

        if (context.crisisDetected || context.behaviorParams?.isProtectiveMode == true) {
            appendLine()
            appendLine("当前处于保护/危机模式：过渡句优先稳定、支持、陪伴，避免调侃或冷淡。")
        }

        // 如果有原始问题，输出问题上下文
        context.question?.takeIf { it.isNotBlank() }?.let { question ->
            appendLine()
            appendLine("## 对方刚才问的")
            appendLine("（用来理解上下文，不要复述这个问题，更不要用「关于你问的…」这种助手腔回应）")
            appendLine(question)
        }
    }

    override fun StringBuilder.appendContentToReply(rawAnswer: String) {
        appendLine()
        appendLine("## 你刚知道的事")
        appendLine(rawAnswer)
    }

    override fun StringBuilder.appendStyleRules(role: BotRole, config: RolePersonalityConfig?) {
        // 风格规则已合并进 tool_result_task_template.json。
        // 模板渲染失败时走 appendTaskInstructions 兜底（内含完整风格规则）。
    }
}
