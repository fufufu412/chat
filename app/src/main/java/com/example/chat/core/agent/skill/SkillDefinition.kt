package com.example.chat.core.agent.skill

/**
 * Skill 的统一不可变数据模型（Planner-First 架构）
 *
 * 设计目标：
 * - 替代 [SkillEntry] 作为 Planner / ToolDispatcher / PromptBuilder 的公共数据契约
 * - 字段命名贴近 Hermes 风格（紧凑的 name + description + tools），便于 system prompt 渲染
 * - body / scripts / references / assets 延迟使用，由 [SkillInjector] 在首次调用时按需注入
 *
 * 与 [SkillEntry] 的关系：
 * - 阶段 A 二者并存。底层加载仍走 [AgentSkillLoader.loadSkillEntry]，由 [SkillRegistry]
 *   把 [SkillEntry] 适配为 [SkillDefinition] 对外暴露。
 * - 阶段 F 收敛后 [SkillEntry] 仅保留为 loader 内部数据结构；Planner 路径完全用 [SkillDefinition]。
 *
 * @property id skill 标识（即 [SkillEntry.skillDir]，作为 ToolDispatcher 的路由 key）
 * @property name 人类可读的名称（system prompt 中显示）
 * @property description 一句话能力描述（供 Planner 选择 skill）
 * @property allowedTools 该 skill 偏好的工具白名单（已合并 [SkillEntry.BASE_TOOLS]）
 * @property body SKILL.md 正文（不包含 frontmatter），由 [SkillInjector] lazy 注入
 * @property scripts scripts/ 目录下的脚本文件名列表
 * @property references references/ 目录下的参考文档文件名列表
 * @property assets assets/ 目录下的资源文件名列表
 * @property domain 能力域：`local` / `mcp` / `system`
 * @property priority 优先级（高优先 skill 在 system prompt 索引中靠前）
 * @property appendable 是否可与其他 skill 同时被启用
 * @property triggerKeywords 触发关键词（用于场景化 SkillScope 过滤的可选输入）
 * @property argumentHint 参数提示（如 `[类别]`）
 * @property version 版本号
 * @property requirements 动态脚本型 skill 的 pip 依赖
 * @property isDynamic 是否为运行时动态注册（如 MCP 自动生成或 SkillGeneratorTool 创建）
 */
data class SkillDefinition(
    val id: String,
    val name: String,
    val description: String,
    val allowedTools: List<String>,
    val body: String,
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
        /**
         * 从 [SkillEntry] 适配为 [SkillDefinition]
         *
         * - `id` 取自 [SkillEntry.skillDir]
         * - `allowedTools` 使用 [SkillEntry.effectiveAllowedTools]（已含 BASE_TOOLS）
         * - `body` 即 [SkillEntry.content]（已剥离 frontmatter）
         */
        fun fromSkillEntry(entry: SkillEntry, isDynamic: Boolean = false): SkillDefinition {
            val meta = entry.metadata
            return SkillDefinition(
                id = entry.skillDir,
                name = meta.name.ifBlank { entry.skillDir },
                description = meta.description,
                allowedTools = entry.effectiveAllowedTools,
                body = entry.content,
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
