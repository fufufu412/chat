package com.example.chat.core.agent.skill

/**
 * Skill 的统一不可变数据模型（Planner-First / Hermes 规范）。
 *
 * 字段集已精简：仅保留对 Planner 决策真正有用的 4 项元数据（domain/priority/requirements），
 * `appendable` / `triggerKeywords` 等从未被消费过，已删除。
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
    val argumentHint: String = "",
    val version: String = "",
    val requirements: List<String> = emptyList(),
    val isDynamic: Boolean = false
) {
    fun summaryLine(): String =
        if (description.isBlank()) "- $id: $name"
        else "- $id: $description"

    companion object {
        private val TOOL_NAME_PATTERN = Regex("""\b([a-zA-Z_][a-zA-Z0-9_]{2,})\b""")

        fun scanToolsFromBody(body: String, knownToolNames: Set<String>): Set<String> {
            if (body.isBlank() || knownToolNames.isEmpty()) return emptySet()
            return TOOL_NAME_PATTERN.findAll(body)
                .map { it.groupValues[1] }
                .filter { it in knownToolNames }
                .toSet()
        }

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
                // tools = metadata.tools（显式声明） + body 扫描结果（隐式引用）
                tools = (meta.tools + scanToolsFromBody(entry.content, knownToolNames)).toSet(),
                scripts = entry.scripts,
                references = entry.references,
                assets = entry.assets,
                domain = meta.domain,
                priority = meta.priority,
                argumentHint = meta.argumentHint,
                version = meta.version,
                requirements = meta.requirements,
                isDynamic = isDynamic
            )
        }
    }
}