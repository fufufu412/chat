package com.example.chat.core.agent.skill

/**
 * Skill 元数据，从 SKILL.md frontmatter 中解析。
 *
 * Hermes / Claude Code 规范：
 * - `name` / `description` 是仅有的必填字段
 * - `allowed-tools` 在原规范中为**可选信息提示**，不是过滤器
 * - Planner-First 架构下所有工具全局可用，allowedTools 已废弃
 *
 * ```yaml
 * ---
 * name: 天气查询
 * description: 查询指定城市或当前位置的天气信息
 * metadata:
 *   domain: local
 *   priority: 5
 *   appendable: true
 *   triggerKeywords: [天气, 气温, 温度]
 * ---
 * ```
 *
 * @property name 显示名称
 * @property description 能力描述（用于 system prompt `<available_skills>` 摘要）
 * @property argumentHint 用户调用时的参数提示（如 "[类别]"）
 * @property version 版本号
 * @property domain 能力域标识（`local` / `mcp` / `system`）
 * @property priority 优先级（高优先在 system prompt 索引中靠前）
 * @property appendable 是否可与其他 skill 同时被启用
 * @property triggerKeywords 触发关键词（用于场景化 SkillScope 过滤）
 * @property requirements pip 依赖声明（仅动态脚本型 skill 使用）
 */
data class SkillMetadata(
    val name: String = "",
    val description: String = "",
    val argumentHint: String = "",
    val version: String = "",
    val domain: String = "",
    val priority: Int = 0,
    val appendable: Boolean = false,
    val triggerKeywords: List<String> = emptyList(),
    val requirements: List<String> = emptyList()
)

/**
 * Skill 完整条目：元数据 + 正文内容 + 捆绑资源列表。
 *
 * Planner-First 架构变更：
 * - 去掉 `BASE_TOOLS` / `effectiveAllowedTools` — 这两个是旧 SubAgent 白名单机制的残留
 * - 所有工具全局可见，Skill 是"如何使用工具"的指南，不是"允许使用哪些工具"的边界
 *
 * @property metadata 元数据
 * @property content SKILL.md 正文（剥离 frontmatter 后）
 * @property skillDir skill 目录名（即 skill id），用于定位捆绑资源
 * @property scripts scripts/ 目录下的文件名列表
 * @property references references/ 目录下的文件名列表
 * @property assets assets/ 目录下的文件名列表
 */
data class SkillEntry(
    val metadata: SkillMetadata,
    val content: String,
    val skillDir: String = "",
    val scripts: List<String> = emptyList(),
    val references: List<String> = emptyList(),
    val assets: List<String> = emptyList()
)
