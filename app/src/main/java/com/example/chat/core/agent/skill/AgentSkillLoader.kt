package com.example.chat.core.agent.skill

import android.content.Context
import android.util.Log
import com.example.chat.core.agent.model.ToolScope
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton

/**
 * 从 assets/skills/ 目录加载 Agent 的 Skill 指导文件（.md）
 *
 * 支持 YAML frontmatter 元数据：
 * ```
 * ---
 * id: device_control_agent
 * name: 设备操控指南
 * toolScopes: [LOCAL, ALL]
 * triggerKeywords: [屏幕, 点击, 搜索]
 * priority: 10
 * appendable: true
 * ---
 * # 正文内容...
 * ```
 */
@Singleton
class AgentSkillLoader @Inject constructor(
    @ApplicationContext private val context: Context
) {
    companion object {
        private const val TAG = "AgentSkillLoader"
        private const val SKILLS_DIR = "skills"
        private const val FRONTMATTER_DELIMITER = "---"
    }

    private val contentCache = mutableMapOf<String, String>()
    private val entryCache = mutableMapOf<String, SkillEntry>()

    /**
     * 根据 agentId 加载 skill 正文内容（向后兼容）
     */
    fun loadSkill(agentId: String): String? {
        return loadSkillEntry(agentId)?.content
    }

    /**
     * 加载完整的 SkillEntry（元数据 + 正文）
     */
    fun loadSkillEntry(agentId: String): SkillEntry? {
        entryCache[agentId]?.let { return it }

        val rawContent = loadRawContent(agentId) ?: return null
        val entry = parseFrontmatter(rawContent, agentId)
        entryCache[agentId] = entry
        return entry
    }

    /**
     * 按 ToolScope 筛选适用的 skill，按 priority 降序排列
     */
    fun findSkills(toolScope: ToolScope): List<SkillEntry> {
        return loadAllSkillEntries()
            .filter { toolScope in it.metadata.toolScopes }
            .sortedByDescending { it.metadata.priority }
    }

    /**
     * 加载所有 SkillEntry
     */
    fun loadAllSkillEntries(): List<SkillEntry> {
        return try {
            val files = context.assets.list(SKILLS_DIR) ?: emptyArray()
            files.filter { it.endsWith(".md") }
                .mapNotNull { fileName ->
                    val agentId = fileName.removeSuffix(".md")
                    loadSkillEntry(agentId)
                }
        } catch (e: Exception) {
            Log.w(TAG, "Failed to list skills directory: ${e.message}")
            emptyList()
        }
    }

    /**
     * 加载所有可用的 skill 文件（向后兼容）
     */
    fun loadAllSkills(): Map<String, String> {
        return loadAllSkillEntries().associate { it.metadata.id to it.content }
    }

    fun clearCache() {
        contentCache.clear()
        entryCache.clear()
    }

    private fun loadRawContent(agentId: String): String? {
        contentCache[agentId]?.let { return it }
        return try {
            val filePath = "$SKILLS_DIR/$agentId.md"
            val content = context.assets.open(filePath).bufferedReader().use { it.readText() }
            contentCache[agentId] = content
            Log.d(TAG, "Loaded skill: $agentId (${content.length} chars)")
            content
        } catch (e: Exception) {
            Log.d(TAG, "No skill file: $agentId")
            null
        }
    }

    /**
     * 解析 frontmatter + 正文
     *
     * 手动解析简易 YAML，不引入外部库。
     */
    private fun parseFrontmatter(rawContent: String, agentId: String): SkillEntry {
        val trimmed = rawContent.trimStart()
        if (!trimmed.startsWith(FRONTMATTER_DELIMITER)) {
            return SkillEntry(
                metadata = SkillMetadata(id = agentId),
                content = rawContent
            )
        }

        val afterFirst = trimmed.substring(3).trimStart('\n', '\r')
        val endIndex = afterFirst.indexOf("\n$FRONTMATTER_DELIMITER")
        if (endIndex < 0) {
            return SkillEntry(
                metadata = SkillMetadata(id = agentId),
                content = rawContent
            )
        }

        val yamlBlock = afterFirst.substring(0, endIndex)
        val content = afterFirst.substring(endIndex + 4).trimStart('\n', '\r')
        val metadata = parseYamlBlock(yamlBlock, agentId)

        return SkillEntry(metadata = metadata, content = content)
    }

    /**
     * 简易 YAML 解析器，仅支持：
     * - key: value（字符串/整数/布尔）
     * - key: [a, b, c]（字符串列表）
     */
    private fun parseYamlBlock(yaml: String, defaultId: String): SkillMetadata {
        var id = defaultId
        var name = ""
        var toolScopes = emptyList<ToolScope>()
        var triggerKeywords = emptyList<String>()
        var priority = 0
        var appendable = false
        var capabilitySummary = ""
        var toolNames = emptyList<String>()

        for (line in yaml.lines()) {
            val trimLine = line.trim()
            if (trimLine.isEmpty() || trimLine.startsWith("#")) continue

            val colonIndex = trimLine.indexOf(':')
            if (colonIndex < 0) continue

            val key = trimLine.substring(0, colonIndex).trim()
            val value = trimLine.substring(colonIndex + 1).trim()

            when (key) {
                "id" -> id = value
                "name" -> name = value
                "priority" -> priority = value.toIntOrNull() ?: 0
                "appendable" -> appendable = value.toBooleanStrictOrNull() ?: false
                "toolScopes" -> toolScopes = parseList(value).mapNotNull { parseToolScope(it) }
                "triggerKeywords" -> triggerKeywords = parseList(value)
                "capabilitySummary" -> capabilitySummary = value
                "toolNames" -> toolNames = parseList(value)
            }
        }

        return SkillMetadata(
            id = id,
            name = name,
            toolScopes = toolScopes,
            triggerKeywords = triggerKeywords,
            priority = priority,
            appendable = appendable,
            capabilitySummary = capabilitySummary,
            toolNames = toolNames
        )
    }

    /**
     * 解析 [a, b, c] 格式的列表
     */
    private fun parseList(value: String): List<String> {
        val inner = value.trim().removeSurrounding("[", "]")
        if (inner.isBlank()) return emptyList()
        return inner.split(",").map { it.trim() }.filter { it.isNotEmpty() }
    }

    private fun parseToolScope(value: String): ToolScope? {
        return when (value.uppercase()) {
            "LOCAL" -> ToolScope.LOCAL
            "MCP" -> ToolScope.MCP
            "ALL" -> ToolScope.ALL
            else -> null
        }
    }
}
