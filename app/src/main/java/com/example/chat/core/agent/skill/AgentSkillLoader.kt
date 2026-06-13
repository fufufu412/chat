package com.example.chat.core.agent.skill

import android.content.Context
import android.util.Log
import com.example.chat.core.agent.parser.FrontmatterParser
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton

/**
 * 从 assets/skills/ 目录加载 Agent 的 Skill 指导文件
 *
 * 目录结构：每个 skill 一个子目录，目录名即 skill id，目录内包含 SKILL.md：
 * ```
 * assets/skills/
 *   news_query/
 *     SKILL.md              # 主指令文件（必须）
 *     scripts/              # 可选 - 可执行脚本
 *       helper.py
 *     references/           # 可选 - 按需加载的参考文档
 *       patterns.md
 *     assets/               # 可选 - 模板、图片等资源
 *       template.html
 * ```
 *
 * SKILL.md frontmatter 字段对齐 Claude Code 规范：
 * ```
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
 */
@Singleton
class AgentSkillLoader @Inject constructor(
    @ApplicationContext private val context: Context
) {
    companion object {
        private const val TAG = "AgentSkillLoader"
        private const val SKILLS_DIR = "skills"
        private const val SKILL_FILE = "SKILL.md"

        /**
         * LOCAL 工具 askUser 的 KSP 编译期名（HumanAssistTool.askUser，驼峰）
         *
         * 统一注入到所有 skill 的 allowedTools，使 LLM 在白名单过滤后仍可调用 ask_user
         * 向用户提问。SubAgentPromptBuilder.filterToolsBySkills 按此名做白名单匹配。
         *
         * 动态 skill 的注入由 McpSkillGenerator.buildSkillEntry 负责（保持一致）。
         */
        private const val LOCAL_ASK_USER_TOOL = "askUser"
    }

    private val contentCache = java.util.concurrent.ConcurrentHashMap<String, String>()
    private val entryCache = java.util.concurrent.ConcurrentHashMap<String, SkillEntry>()
    private val dynamicSkills = java.util.concurrent.ConcurrentHashMap<String, SkillEntry>()

    /**
     * 注册动态生成的 skill（运行时生成，非 assets 文件）
     */
    fun registerDynamic(entry: SkillEntry) {
        dynamicSkills[entry.skillDir] = entry
        entryCache[entry.skillDir] = entry
    }

    /**
     * 注销动态 skill
     */
    fun unregisterDynamic(id: String) {
        dynamicSkills.remove(id)
        entryCache.remove(id)
    }

    /**
     * 清除所有动态 skill
     */
    fun clearDynamic() {
        dynamicSkills.keys.toList().forEach { unregisterDynamic(it) }
    }

    /**
     * 获取所有动态 skill 的 id 集合（用于 UI 区分静态/动态）
     */
    fun getDynamicIds(): Set<String> = dynamicSkills.keys.toSet()

    /**
     * 根据 agentId 加载 skill 正文内容（向后兼容）
     */
    fun loadSkill(agentId: String): String? {
        return loadSkillEntry(agentId)?.content
    }

    /**
     * 加载完整的 SkillEntry（元数据 + 正文 + 子资源列表）
     */
    fun loadSkillEntry(agentId: String): SkillEntry? {
        entryCache[agentId]?.let { return it }

        val rawContent = loadRawContent(agentId) ?: return null
        val result = FrontmatterParser.parse(rawContent)
        val metadata = fieldsToMetadata(result.fields)
        val base = SkillEntry(metadata = metadata, content = result.content)
        // 扫描可选子目录（scripts/references/assets）
        val scripts = listSkillResources(agentId, "scripts")
        // 有脚本时提取到文件系统（供 TermuxTool 执行）
        if (scripts.isNotEmpty()) {
            extractScripts(agentId, scripts)
        }
        val entry = base.copy(
            skillDir = agentId,
            scripts = scripts,
            references = listSkillResources(agentId, "references"),
            assets = listSkillResources(agentId, "assets")
        )
        entryCache[agentId] = entry
        return entry
    }

    /**
     * 按 domain 筛选适用的 skill，按 priority 降序排列
     */
    fun findSkills(domain: String): List<SkillEntry> {
        return loadAllSkillEntries()
            .filter { it.metadata.domain.equals(domain, ignoreCase = true) }
            .sortedByDescending { it.metadata.priority }
    }

    /**
     * 加载所有 SkillEntry（静态 assets + 动态注册）
     */
    fun loadAllSkillEntries(): List<SkillEntry> {
        val staticEntries = try {
            val dirs = context.assets.list(SKILLS_DIR) ?: emptyArray()
            dirs.filter { dir ->
                // 只保留包含 SKILL.md 的子目录
                context.assets.list("$SKILLS_DIR/$dir")
                    ?.contains(SKILL_FILE) == true
            }.mapNotNull { dirName ->
                loadSkillEntry(dirName)
            }
        } catch (e: Exception) {
            Log.w(TAG, "Failed to list skills directory: ${e.message}")
            emptyList()
        }
        // 追加动态 skill（去重：动态 skill 覆盖同 id 的静态 skill）
        val staticIds = staticEntries.map { it.skillDir }.toSet()
        val extraDynamic = dynamicSkills.values.filter { it.skillDir !in staticIds }
        return staticEntries + extraDynamic
    }

    /**
     * 加载可用的 SkillEntry（排除 domain: system 的内部 skill）
     */
    fun loadAvailableSkillEntries(): List<SkillEntry> {
        val entries = loadAllSkillEntries().filter { it.metadata.domain != "system" }
        Log.d(TAG, "available.skills=${entries.joinToString { "${it.skillDir}:${it.metadata.domain}" }}")
        return entries
    }

    private fun loadRawContent(agentId: String): String? {
        contentCache[agentId]?.let { return it }
        return try {
            val filePath = "$SKILLS_DIR/$agentId/$SKILL_FILE"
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
     * 将 assets 中的脚本提取到 filesDir（供 TermuxTool 执行）
     *
     * 每次启动都覆盖，确保脚本与 assets 保持同步。
     */
    private fun extractScripts(skillId: String, scriptFiles: List<String>) {
        try {
            val targetDir = java.io.File(context.filesDir, "$SKILLS_DIR/$skillId/scripts")
            if (!targetDir.exists()) targetDir.mkdirs()

            for (fileName in scriptFiles) {
                val targetFile = java.io.File(targetDir, fileName)
                val assetPath = "$SKILLS_DIR/$skillId/scripts/$fileName"
                try {
                    context.assets.open(assetPath).use { input ->
                        targetFile.outputStream().use { output ->
                            input.copyTo(output)
                        }
                    }
                    Log.d(TAG, "Extracted script: $skillId/scripts/$fileName")
                } catch (e: Exception) {
                    Log.w(TAG, "Failed to extract script: $assetPath - ${e.message}")
                }
            }
        } catch (e: Exception) {
            Log.w(TAG, "Failed to extract scripts for $skillId: ${e.message}")
        }
    }

    /**
     * 加载 skill 目录下的子资源文件
     *
     * 用于访问 skill 捆绑的脚本、参考文档、资源等：
     * ```
     * loadSkillResource("pdf", "scripts/check_fillable_fields.py")
     * loadSkillResource("pdf", "references/api-docs.md")
     * ```
     *
     * @param skillId skill 目录名
     * @param relativePath 相对于 skill 目录的路径（如 "scripts/helper.py"）
     * @return 文件内容，不存在时返回 null
     */
    fun loadSkillResource(skillId: String, relativePath: String): String? {
        val cacheKey = "$skillId/$relativePath"
        contentCache[cacheKey]?.let { return it }
        return try {
            val filePath = "$SKILLS_DIR/$skillId/$relativePath"
            val content = context.assets.open(filePath).bufferedReader().use { it.readText() }
            contentCache[cacheKey] = content
            Log.d(TAG, "Loaded resource: $skillId/$relativePath (${content.length} chars)")
            content
        } catch (e: Exception) {
            Log.d(TAG, "No resource: $skillId/$relativePath")
            null
        }
    }

    /**
     * 列出 skill 目录下某个子目录中的文件名
     *
     * @param skillId skill 目录名
     * @param subDir 子目录名（如 "scripts", "references", "assets"）
     * @return 文件名列表，子目录不存在时返回空列表
     */
    fun listSkillResources(skillId: String, subDir: String): List<String> {
        return try {
            context.assets.list("$SKILLS_DIR/$skillId/$subDir")?.toList() ?: emptyList()
        } catch (e: Exception) {
            emptyList()
        }
    }

    /**
     * 将 FrontmatterParser 解析出的扁平字段转为 SkillMetadata
     *
     * 嵌套块字段以 "parent.child" 形式传入（如 "metadata.domain"）。
     */
    @Suppress("UNCHECKED_CAST")
    private fun fieldsToMetadata(fields: Map<String, Any>): SkillMetadata {
        fun str(key: String) = fields[key]?.toString() ?: ""
        fun int(key: String) = (fields[key] as? Number)?.toInt() ?: 0
        fun bool(key: String) = fields[key] as? Boolean ?: false
        fun strList(key: String): List<String> = when (val v = fields[key]) {
            is List<*> -> v.mapNotNull { it?.toString() }
            is String -> FrontmatterParser.parseList(v)
            else -> emptyList()
        }

        return SkillMetadata(
            name = str("name"),
            description = str("description"),
            // 统一注入 LOCAL askUser；去重防止 SKILL.md 手动声明时重复
            allowedTools = (strList("allowed-tools") + LOCAL_ASK_USER_TOOL).distinct(),
            argumentHint = str("argument-hint"),
            version = str("version"),
            domain = str("metadata.domain"),
            priority = int("metadata.priority"),
            appendable = bool("metadata.appendable"),
            triggerKeywords = strList("metadata.triggerKeywords")
        )
    }
}
