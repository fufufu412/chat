package com.example.chat.core.agent.skill

/**
 * Skill 元数据，从 SKILL.md frontmatter 中解析（Hermes / Claude Code 精简规范）。
 *
 * 仅有 4 个字段：
 * - `name` / `description` 是必填
 * - `domain` 用于设备控制类 skill 的运行时互斥（a11y vs vision）
 * - `priority` 用于 system prompt `<available_skills>` 索引排序
 * - `requirements` 动态脚本型 skill 的 pip 依赖
 *
 * ```yaml
 * ---
 * name: 天气查询
 * description: 查询指定城市或当前位置的天气信息
 * metadata:
 *   domain: local
 *   priority: 5
 *   requirements: [requests]
 * ---
 * ```
 */
data class SkillMetadata(
    val name: String = "",
    val description: String = "",
    val argumentHint: String = "",
    val version: String = "",
    val domain: String = "",
    val priority: Int = 0,
    val requirements: List<String> = emptyList(),
    /** 该 skill 被 lazy 激活时需要注入的工具名列表（与旧 allowed-tools 不同——这是"加载时追加"，不是"白名单过滤"） */
    val tools: List<String> = emptyList()
)

/**
 * Skill 完整条目：元数据 + 正文内容 + 捆绑资源列表。
 */
data class SkillEntry(
    val metadata: SkillMetadata,
    val content: String,
    val skillDir: String = "",
    val scripts: List<String> = emptyList(),
    val references: List<String> = emptyList(),
    val assets: List<String> = emptyList()
)