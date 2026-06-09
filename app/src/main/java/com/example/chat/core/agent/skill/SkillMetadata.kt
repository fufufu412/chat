package com.example.chat.core.agent.skill

/**
 * Skill 元数据，从 SKILL.md frontmatter 中解析
 *
 * 字段命名对齐 Claude Code SKILL.md 规范：
 * ```yaml
 * ---
 * name: 新闻查询
 * description: 新闻查询：提供最新、体育、科技、娱乐、健康、财经新闻。
 * allowed-tools: getLatestNews, getSportsNews, getTechNews
 * argument-hint: "[类别]"
 * version: "1.0.0"
 * metadata:
 *   domain: local
 *   priority: 5
 *   appendable: true
 *   triggerKeywords: [新闻, 资讯, 头条]
 * ---
 * ```
 *
 * @property name 显示名称
 * @property description 能力描述（用于编排器能力域摘要展示）
 * @property allowedTools 该 skill 需要的工具名列表，为空表示不限制
 * @property argumentHint 用户调用时的参数提示（如 "[类别]"）
 * @property version 版本号
 * @property domain 能力域标识（从 metadata 块提取，如 "local", "mcp"）
 * @property priority 优先级（从 metadata 块提取）
 * @property appendable 是否可与其他 skill 拼接（从 metadata 块提取）
 * @property triggerKeywords 触发关键词列表（从 metadata 块提取，用于任务匹配）
 */
data class SkillMetadata(
    val name: String = "",
    val description: String = "",
    val allowedTools: List<String> = emptyList(),
    val argumentHint: String = "",
    val version: String = "",
    // 从 metadata: 块提取的扩展字段
    val domain: String = "",
    val priority: Int = 0,
    val appendable: Boolean = false,
    val triggerKeywords: List<String> = emptyList()
)

/**
 * Skill 完整条目：元数据 + 正文内容
 *
 * @property metadata 元数据
 * @property content SKILL.md 正文（剥离 frontmatter 后）
 * @property skillDir skill 目录名（如 "news_query"），即 skill id，用于定位捆绑资源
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
