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
 * @property requirements pip 依赖声明（从 metadata 块提取），如 ["requests", "beautifulsoup4>=4.12"]。
 *                       仅对动态生成的脚本型 skill 有意义；静态 skill 留空。由 DynamicSkillStore
 *                       在创建/恢复时调用 PipDependencyManager.ensure() 自动安装。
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
    val triggerKeywords: List<String> = emptyList(),
    val requirements: List<String> = emptyList()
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
) {
    companion object {
        /**
         * 所有 SkillEntry 的基类默认工具集
         *
         * 通过 [effectiveAllowedTools] 注入到每个 skill 的最终白名单，保证所有 skill
         * 都能调用这些工具，无需在 SKILL.md 手动声明或在加载器/生成器里追加。
         *
         * - `askUser`：LOCAL 工具名（HumanAssistTool.askUser，KSP 编译期生成），
         *   用于 LLM 在白名单过滤后仍可向用户提问。
         *
         * 新增基类工具时，在此处追加即可，调用方（SubAgentPromptBuilder 等）
         * 只需使用 [effectiveAllowedTools] 即可自动获得。
         */
        val BASE_TOOLS: List<String> = listOf("askUser")
    }

    /**
     * 实际可用的工具白名单 = SKILL.md 声明的 [SkillMetadata.allowedTools] + 基类默认工具。
     *
     * 调用方（SubAgent 工具白名单过滤等）应使用此属性，而非 [metadata].allowedTools，
     * 以保证所有 skill 都能使用 [BASE_TOOLS] 等基类默认工具。
     */
    val effectiveAllowedTools: List<String>
        get() = (metadata.allowedTools + BASE_TOOLS).distinct()
}
