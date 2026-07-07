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

        /** P1 协议化重构:共享 lib 目录下的资产名列表 */
        private val SHARED_LIB_ASSETS = listOf(SkillsPath.OUTPUT_PY)

        /** 同步标记,避免每个 skill 触发 extractScripts 时重复同步 lib */
        @Volatile private var sharedLibSynced = false
    }

    private val contentCache = java.util.concurrent.ConcurrentHashMap<String, String>()
    private val entryCache = java.util.concurrent.ConcurrentHashMap<String, SkillEntry>()
    private val dynamicSkills = java.util.concurrent.ConcurrentHashMap<String, SkillEntry>()

    // 内部锁，用于 loadSkillEntry 内部首次加载的串行化（Kotlin 的
    // ConcurrentHashMap.compute 不接受 null 返回值，故采用 synchronized 块
    // 配合 getOrPut 模式；此锁粒度细，仅在首次加载同一 skill 时短暂竞争）
    private val loadLock = Any()

    /**
     * 用户禁用的 skill id 集合（运行时内存态，由 UI 写入持久化偏好后同步进来）。
     *
     * 过滤点（所有公开的「查询/列表」API 都会跳过该集合）：
     * - [loadAllSkillEntries] / [loadAvailableSkillEntries]：list 入口
     * - [findSkills]                       ：按 domain 列表
     * - [loadSkillEntry] / [loadSkill]     ：单 skill 加载
     * - [loadSkillResource]                ：静态/动态子资源
     * - [listSkillResources]               ：子目录文件列表
     *
     * 注：注册/反注册接口 [registerDynamic] / [unregisterDynamic] 不动 disabled 集合，
     * 仅作为内存态过滤层。
     */
    @Volatile
    private var disabledIds: Set<String> = emptySet()

    /**
     * 替换内存中的 disabled 集合。
     *
     * 调用方负责把同样的 Set 持久化到 PreferencesStorage.disabledSkillIds。
     * 不清空 entryCache：缓存的 SkillEntry 仍然有效，下游入口处统一过滤即可。
     */
    fun setDisabledIds(ids: Set<String>) {
        disabledIds = ids.toSet()
    }

    /** 当前 disabled 集合（用于 UI 同步/调试） */
    fun getDisabledIds(): Set<String> = disabledIds

    /** 判定单个 skill 是否被禁用 */
    fun isDisabled(skillId: String): Boolean = skillId in disabledIds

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
        if (agentId in disabledIds) return null
        return loadSkillEntry(agentId)?.content
    }

    /**
     * 加载完整的 SkillEntry（元数据 + 正文 + 子资源列表）
     *
     * 修复历史：原实现 check-then-act 竞争——并发首次加载同一 skill
     * 时多个线程同时通过 entryCache?.let 检查后各自执行 IO/解析。
     * 现用 synchronized(loadLock) 串行化首次加载：仅 cache miss 路径
     * 持锁，cache hit 路径无锁开销。脚本提取（IO 写）放在锁外执行，
     * 避免异常污染锁内状态。
     *
     * 注意：理论上更严谨的写法是 ConcurrentHashMap.computeIfAbsent，
     * 但 Kotlin 的 ConcurrentHashMap 不接受 compute 函数返回 null，
     * 故采用同步块方案。
     */
    fun loadSkillEntry(agentId: String): SkillEntry? {
        if (agentId in disabledIds) return null
        // 快速路径：cache 命中直接返回
        entryCache[agentId]?.let { cached ->
            // 脚本提取幂等操作，仅在 cache 命中时补做（首次加载已在锁内路径处理）
            if (cached.scripts.isNotEmpty()) {
                extractScripts(agentId, cached.scripts)
            }
            return cached
        }

        // 慢速路径：cache miss，持锁串行化加载
        return synchronized(loadLock) {
            // 双重检查：进入锁内再次检查 cache（其他线程可能已加载完成）
            entryCache[agentId]?.let { return@synchronized it }

            val rawContent = loadRawContent(agentId) ?: return@synchronized null
            val result = FrontmatterParser.parse(rawContent)
            val metadata = fieldsToMetadata(result.fields)
                .let { m -> m.copy(ui = validateSkillUi(agentId, m.ui)) }
            val base = SkillEntry(metadata = metadata, content = result.content)
            val scripts = listSkillResources(agentId, "scripts")
            val references = listSkillResources(agentId, "references")
            val assets = listSkillResources(agentId, "assets")
            val entry = base.copy(
                skillDir = agentId,
                scripts = scripts,
                references = references,
                assets = assets
            )
            entryCache[agentId] = entry
            // 脚本提取在锁内执行一次（extractScripts 内部有 try/catch，不会污染锁）
            if (scripts.isNotEmpty()) {
                extractScripts(agentId, scripts)
            }
            entry
        }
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
     * 加载所有 SkillEntry（静态 assets + 动态注册，已过滤 disabled）
     */
    fun loadAllSkillEntries(): List<SkillEntry> {
        val staticEntries = try {
            val dirs = context.assets.list(SkillsPath.RELATIVE_ROOT) ?: emptyArray()
            dirs.filter { dir ->
                // 只保留包含 SKILL.md 的子目录
                context.assets.list(SkillsPath.assetSkillDir(dir))
                    ?.contains(SkillsPath.SKILL_MD) == true
            }.mapNotNull { dirName ->
                loadSkillEntry(dirName)
            }
        } catch (e: Exception) {
            Log.w(TAG, "Failed to list skills directory: ${e.message}")
            emptyList()
        }
        // 追加动态 skill（去重：动态 skill 覆盖同 id 的静态 skill）
        val staticIds = staticEntries.map { it.skillDir }.toSet()
        val extraDynamic = dynamicSkills.values
            .filter { it.skillDir !in staticIds }
            .filter { it.skillDir !in disabledIds }
        return staticEntries + extraDynamic
    }

    /**
     * 加载可用的 SkillEntry（排除 domain: system 的内部 skill，已过滤 disabled）
     */
    fun loadAvailableSkillEntries(): List<SkillEntry> {
        val entries = loadAllSkillEntries().filter { it.metadata.domain != "system" }
        Log.d(TAG, "available.skills=${entries.joinToString { "${it.skillDir}:${it.metadata.domain}" }}")
        return entries
    }

    private fun loadRawContent(agentId: String): String? {
        contentCache[agentId]?.let { return it }
        return try {
            val filePath = SkillsPath.assetSkillPath(agentId, SkillsPath.SKILL_MD)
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
            val targetDir = SkillsPath.scriptsDir(context, skillId)
            if (!targetDir.exists()) targetDir.mkdirs()

            for (fileName in scriptFiles) {
                val targetFile = java.io.File(targetDir, fileName)
                val assetPath = SkillsPath.assetSkillPath(skillId, "${SkillsPath.SCRIPTS}/$fileName")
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

            // P1 协议化重构:同步共享 lib 库(每个 skill 触发一次,内部去重)
            extractSharedLibs()
        } catch (e: Exception) {
            Log.w(TAG, "Failed to extract scripts for $skillId: ${e.message}")
        }
    }

    /**
     * P1 协议化重构:把 assets/skills/lib 目录下的共享库复制到 filesDir/skills/lib。
     *
     * 设计:全局只同步一次(`sharedLibSynced` 标记)。Python 脚本通过 ../../lib
     * 路径 import,Termux 端对应 `$TERMUX_SKILLS_ROOT/lib`(由 TermuxTool.executeScript 同步)。
     *
     * 失败容错:单个文件复制失败不抛,只 log warn。
     */
    private fun extractSharedLibs() {
        if (sharedLibSynced) return
        synchronized(this) {
            if (sharedLibSynced) return
            try {
                val targetDir = SkillsPath.libDir(context)
                if (!targetDir.exists()) targetDir.mkdirs()
                for (fileName in SHARED_LIB_ASSETS) {
                    val assetPath = SkillsPath.assetLibPath(fileName)
                    val targetFile = java.io.File(targetDir, fileName)
                    try {
                        context.assets.open(assetPath).use { input ->
                            targetFile.outputStream().use { output ->
                                input.copyTo(output)
                            }
                        }
                        Log.d(TAG, "Extracted shared lib: lib/$fileName")
                    } catch (e: Exception) {
                        Log.w(TAG, "Failed to extract shared lib: $assetPath - ${e.message}")
                    }
                }
                sharedLibSynced = true
            } catch (e: Exception) {
                Log.w(TAG, "Failed to extract shared libs: ${e.message}")
            }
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
     * 查找顺序：先查 assets（静态 skill），未命中再回退到 filesDir（动态 skill）。
     * 这样 [com.example.chat.core.agent.skill.DynamicSkillStore] 落盘到
     * `filesDir/skills/{id}/` 的资源也能被 UI 和工具复用。
     *
     * @param skillId skill 目录名
     * @param relativePath 相对于 skill 目录的路径（如 "scripts/helper.py"）
     * @return 文件内容，不存在时返回 null
     */
    fun loadSkillResource(skillId: String, relativePath: String): String? {
        if (skillId in disabledIds) return null
        val cacheKey = "$skillId/$relativePath"
        contentCache[cacheKey]?.let { return it }
        // 1) assets 优先（静态 skill）
        try {
            val filePath = SkillsPath.assetSkillPath(skillId, relativePath)
            val content = context.assets.open(filePath).bufferedReader().use { it.readText() }
            contentCache[cacheKey] = content
            Log.d(TAG, "Loaded resource(assets): $skillId/$relativePath (${content.length} chars)")
            return content
        } catch (_: Exception) {
            // 落到 filesDir 兜底
        }
        // 2) filesDir 兜底（动态 skill）
        return try {
            val f = java.io.File(SkillsPath.skillDir(context, skillId), relativePath)
            if (!f.exists() || !f.isFile) return null
            // 防路径越界（避免传入 ../ 跳出 skill 根）
            val skillRoot = SkillsPath.skillDir(context, skillId)
            if (!f.canonicalPath.startsWith(skillRoot.canonicalPath)) return null
            val content = f.readText()
            contentCache[cacheKey] = content
            Log.d(TAG, "Loaded resource(filesDir): $skillId/$relativePath (${content.length} chars)")
            content
        } catch (e: Exception) {
            Log.d(TAG, "No resource: $skillId/$relativePath - ${e.message}")
            null
        }
    }

    /**
     * 列出 skill 目录下某个子目录中的文件名
     *
     * 查找顺序：assets 优先，未命中再回退到 filesDir，保证动态 skill 的资源也能被列出。
     *
     * @param skillId skill 目录名
     * @param subDir 子目录名（如 "scripts", "references", "assets"）
     * @return 文件名列表，子目录不存在时返回空列表
     */
    fun listSkillResources(skillId: String, subDir: String): List<String> {
        if (skillId in disabledIds) return emptyList()
        // 1) assets
        val fromAssets = try {
            context.assets.list(SkillsPath.assetSkillPath(skillId, subDir))?.toList() ?: emptyList()
        } catch (_: Exception) {
            emptyList()
        }
        if (fromAssets.isNotEmpty()) return fromAssets
        // 2) filesDir 兜底
        return try {
            val dir = java.io.File(SkillsPath.skillDir(context, skillId), subDir)
            if (!dir.exists() || !dir.isDirectory) emptyList()
            else dir.listFiles { f -> f.isFile }?.map { it.name } ?: emptyList()
        } catch (_: Exception) {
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
            argumentHint = str("argument-hint"),
            version = str("version"),
            domain = str("metadata.domain"),
            priority = int("metadata.priority"),
            requirements = strList("metadata.requirements"),
            tools = strList("metadata.tools"),
            ui = str("ui")
        )
    }

    /**
     * 校验 SKILL.md frontmatter 的 `ui:` 字段格式。
     * 仅允许 `ui://local/<id>[.html]`，与 [LocalUIResources.PREFIX] 约束保持一致。
     * 非法值降级为空串（视为未声明），避免 typo 让运行时才 404。
     */
    private fun validateSkillUi(skillId: String, raw: String): String {
        if (raw.isBlank()) return ""
        val ok = raw.matches(Regex("^ui://local/[a-z0-9-]+(\\.html)?$"))
        return if (ok) raw else {
            Log.w(TAG, "Skill '$skillId' ui='$raw' 不合法（期望 ui://local/<id>），已忽略")
            ""
        }
    }
}