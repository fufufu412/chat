package com.example.chat.core.agent.skill

/**
 * Skill 的统一不可变数据模型（Planner-First / Hermes 规范）。
 *
 * Hermes / Claude Code 行为：
 * - `name` + `description` 是必填字段，展示在 system prompt `<available_skills>` 索引中
 * - `body`（SKILL.md 正文）由 [SkillInjector] 在 LLM 首次调用该 skill 相关工具时 lazy 注入
 * - `tools` 从 body 文本中自动扫描已知工具名，**仅用于 ToolDispatcher 做 skill 归属判断**
 * - Skill 不是 Agent —— 它是"如何组合使用工具"的知识指南
 *
 * @property id skill 标识（即 skillDir，如 "weather"）
 * @property name 人类可读的名称
 * @property description 一句话能力描述
 * @property body SKILL.md 正文（已剥离 frontmatter）
 * @property tools 从 body 文本扫描出的工具名集合（归属该 skill 的工具）
 * @property scripts scripts/ 下的脚本文件名
 * @property references references/ 下的参考文档文件名
 * @property assets assets/ 下的资源文件名
 * @property domain `local` / `mcp` / `system`
 * @property priority 优先级（高优先在索引中靠前）
 * @property appendable 是否可与其他 skill 同时被启用
 * @property triggerKeywords 触发关键词
 * @property argumentHint 参数提示
 * @property version 版本号
 * @property requirements pip 依赖（仅动态 skill）
 * @property isDynamic 是否为运行时动态注册
 */
data class SkillDefinition(
    val id: String,
    val name: String,
    val description: String,
    val body: String,
    val tools: Set<String> = emptySet(),
    val scripts: List<String> = emptyList(),
    val references: List<String> = emptyList(),
    val assets: List<String> = emptyList(),
    val domain: String = "",
    val priority: Int = 0,
    val appendable: Boolean = false,
    val triggerKeywords: List<String> = emptyList(),
    val argumentHint: String = "",
    val version: String = "",
    val requirements: List<String> = emptyList(),
    val isDynamic: Boolean = false
) {
    /** 一句话摘要：供 system prompt `<available_skills>` 索引段使用 */
    fun summaryLine(): String =
        if (description.isBlank()) "- $id: $name"
        else "- $id: $description"

    companion object {
        private val TOOL_NAME_PATTERN = Regex("""\b([a-zA-Z_][a-zA-Z0-9_]{2,})\b""")

        /**
         * 从 body 文本扫描已知工具名。
         *
         * @param body SKILL.md 正文
         * @param knownToolNames 已知的工具名全集（来自 ToolRegistry.getAllToolDefinitions）
         * @return body 中出现的已知工具名集合
         */
        fun scanToolsFromBody(body: String, knownToolNames: Set<String>): Set<String> {
            if (body.isBlank() || knownToolNames.isEmpty()) return emptySet()
            return TOOL_NAME_PATTERN.findAll(body)
                .map { it.groupValues[1] }
                .filter { it in knownToolNames }
                .toSet()
        }

        /**
         * 从 [SkillEntry] 适配为 [SkillDefinition]。
         *
         * @param entry 底层加载器返回的 entry
         * @param knownToolNames 全量已知工具名（用于 body 扫描），可空则 tools 为空
         * @param isDynamic 是否为运行时动态注册
         */
        fun fromSkillEntry(
            entry: SkillEntry,
            knownToolNames: Set<String> = emptySet(),
            isDynamic: Boolean = false
        ): SkillDefinition {
            val meta = entry.metadata
            return SkillDefinition(
                id = entry.skillDir,
                name = meta.name.ifBlank { entry.skillDir },
                description = meta.description,
                body = entry.content,
                tools = scanToolsFromBody(entry.content, knownToolNames),
                scripts = entry.scripts,
                references = entry.references,
                assets = entry.assets,
                domain = meta.domain,
                priority = meta.priority,
                appendable = meta.appendable,
                triggerKeywords = meta.triggerKeywords,
                argumentHint = meta.argumentHint,
                version = meta.version,
                requirements = meta.requirements,
                isDynamic = isDynamic
            )
        }
    }
}
