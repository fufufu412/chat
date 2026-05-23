package com.example.chat.core.agent.skill

import com.example.chat.core.agent.model.ToolScope

/**
 * Skill 元数据，从 markdown frontmatter 中解析
 */
data class SkillMetadata(
    val id: String,
    val name: String = "",
    val toolScopes: List<ToolScope> = emptyList(),
    val triggerKeywords: List<String> = emptyList(),
    val priority: Int = 0,
    val appendable: Boolean = false
)

/**
 * Skill 完整条目：元数据 + 正文内容
 */
data class SkillEntry(
    val metadata: SkillMetadata,
    val content: String
)
