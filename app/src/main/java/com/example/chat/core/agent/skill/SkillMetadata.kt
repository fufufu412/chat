package com.example.chat.core.agent.skill

/**
 * Skill 元数据，从 markdown frontmatter 中解析
 */
data class SkillMetadata(
    val id: String,
    val name: String = "",
    /** 能力域标识，仅用于编排器分组展示（如 "local", "mcp"） */
    val domain: String = "",
    val triggerKeywords: List<String> = emptyList(),
    val priority: Int = 0,
    val appendable: Boolean = false,
    val capabilitySummary: String = "",
    /** 该 skill 需要的工具名列表，为空表示不限制 */
    val toolNames: List<String> = emptyList()
)

/**
 * Skill 完整条目：元数据 + 正文内容
 */
data class SkillEntry(
    val metadata: SkillMetadata,
    val content: String
)
