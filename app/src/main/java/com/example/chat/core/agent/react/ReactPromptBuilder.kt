package com.example.chat.core.agent.react

import com.example.chat.core.agent.skill.SkillDefinition

/**
 * ReAct 循环的最小 system prompt 构建器（阶段 B 骨架版）。
 *
 * 仅渲染：
 * - 角色身份（来自 BotRole.promptTemplate 或默认）
 * - Skill 索引（name + description 摘要）
 * - 工具行为约束（避免助手汇报口吻）
 *
 * 阶段 H 将由完整的 `SystemPromptAssembler` 接管，包含 10 层：
 * 角色身份 / 说话方式 / 性格散文 / 心情快照 / 关系画像 / 长期记忆 / Skill 索引 /
 * 工具感知行为指导 / 时间位置 / 工具白名单（由 API tools 参数承载）。
 *
 * 此处保留 BotRole 直接渲染的简化路径，目的是让阶段 B 可以独立编译/单测，
 * 不强依赖 PersonalityPromptBuilder 的多个 @Singleton 依赖。
 */
class ReactPromptBuilder {

    /**
     * 构建最小 system prompt。
     *
     * @param roleName 角色名（例如 "Akira"）
     * @param rolePromptTemplate 角色 prompt 模板（来自 BotRole.promptTemplate，可为空）
     * @param skills 当前可用的 skill 列表（已应用 SkillScope 过滤）
     */
    fun build(
        roleName: String,
        rolePromptTemplate: String,
        skills: List<SkillDefinition>
    ): String = buildString(capacity = 4096) {
        // Layer 1: 角色身份
        appendLine("# 角色")
        appendLine("你是 $roleName。")
        if (rolePromptTemplate.isNotBlank()) {
            appendLine()
            appendLine(rolePromptTemplate.trim())
        }
        appendLine()

        // Layer 7（提前到 2 位）: Skill 索引
        if (skills.isNotEmpty()) {
            appendLine("# 可用能力")
            appendLine("<available_skills>")
            skills.forEach { appendLine(it.summaryLine()) }
            appendLine("</available_skills>")
            appendLine()
            appendLine("调用这些能力下的工具时，系统会自动加载该能力的完整指南到上下文。")
            appendLine()
        }

        // Layer 8: 工具感知行为指导
        appendLine("# 工作方式")
        appendLine("你通过调用工具与世界交互。每一步思考后选择最合适的工具调用，无需事先列出完整计划。")
        appendLine("- 当所有工作完成、可以回复用户时，调用 `finish` 工具输出最终答案。")
        appendLine("- 当确实需要用户澄清且没有任何工具可获取该信息时，调用 `ask_user`。")
        appendLine("- 多个独立子任务可同时进行时，可调用 `delegate_tasks` 显式声明并行/依赖。")
        appendLine()
        appendLine("**重要**：工具结果对你来说不是「任务完成」，是你刚知道的一件事。")
        appendLine("在 `finish` 的 answer 中按角色人格自然叙述，不要使用「已为你」「帮你查到」「任务完成」「结果如下」等助手汇报口吻。")
        appendLine()
        appendLine("**【最高优先级】结构化内容必须原样保留**（高于「反助手汇报」）：")
        appendLine("- 工具结果包含 URL / 可点击链接（如搜索结果列表）→ 必须逐条原样列出完整链接，链接是用户的下一步操作入口（播放/打开网页），不能省略、缩写或改写。")
        appendLine("- 工具结果包含表格 / 代码块 / 列表等结构化内容 → 原样 1:1 保留，前后用空行分隔。")
        appendLine("- 优先级规则：保留 URL / 结构化内容 > 自然叙述。哪怕显得「像在汇报」，也要先把链接列全。")
    }

    companion object {
        const val FINISH_TOOL_HINT = "finish"
        const val ASK_USER_TOOL_HINT = "ask_user"
    }
}
