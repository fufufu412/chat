package com.example.chat.core.agent.skill

import android.content.Context
import android.util.Log
import com.example.chat.core.agent.parser.FrontmatterParser
import com.google.gson.Gson
import com.google.gson.JsonSyntaxException
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import javax.inject.Inject
import javax.inject.Singleton

/**
 * 动态 skill 持久化与注册中枢
 *
 * 设计目标：让 LLM 通过 [com.example.chat.infra.cli.tools.SkillGeneratorTool] 在运行时
 * 创建/更新/删除 skill，重启后仍然可用。
 *
 * 落盘路径与 [com.example.chat.infra.cli.tools.TermuxTool.executeScript] 的脚本查找
 * 路径完全一致（`filesDir/skills/{id}/scripts/`），生成的脚本直接可被现有执行链路调用，
 * 不需要新增执行通道。
 *
 * 流程：
 * 1. 校验 id 合法性 + 不冲突
 * 2. 解析 frontmatter 拿到 metadata.requirements
 * 3. **先**调用 [PipDependencyManager.ensure] 装依赖（失败直接返回，不写盘）
 * 4. 装成功后落盘 SKILL.md + scripts 目录
 * 5. registerDynamic 到 [AgentSkillLoader]
 *
 * 失败原子化：依赖装不上时磁盘干净，避免出现"有 skill 文件但跑不了"的中间态。
 */
@Singleton
class DynamicSkillStore @Inject constructor(
    @ApplicationContext private val context: Context,
    private val skillLoader: AgentSkillLoader,
    private val pipManager: PipDependencyManager,
) {
    companion object {
        private const val TAG = "DynamicSkillStore"
        private const val SKILLS_DIR = "skills"
        private const val SCRIPTS_SUBDIR = "scripts"
        private const val SKILL_FILE = "SKILL.md"

        /** id 合法字符：小写字母、数字、下划线，2~40 字符 */
        private val ID_REGEX = Regex("^[a-z][a-z0-9_]{1,39}$")

        /** 单个脚本最大字节，与 TermuxConstants.MAX_SCRIPT_BYTES 对齐 */
        private const val MAX_SCRIPT_BYTES = 64 * 1024

        /** SKILL.md 最大字节，防止 LLM 生成失控的大文件 */
        private const val MAX_SKILL_MD_BYTES = 128 * 1024

        /** 允许的脚本扩展名（与 TermuxTool 解释器映射一致） */
        private val ALLOWED_EXTENSIONS = setOf("py", "sh")
    }

    private val rootDir: File get() = File(context.filesDir, SKILLS_DIR)

    private val gson = Gson()

    /** 内置 assets skill id 缓存，用于阻止覆盖 */
    @Volatile
    private var assetIdsCache: Set<String>? = null

    /**
     * App 启动时调用一次：扫描 `filesDir/skills`，把以前生成的 skill 重新注册到内存。
     *
     * 不会触发依赖安装——假设之前装过且本地还在；如果某个包被 Termux 升级搞丢了，
     * 实际调用脚本时报错，用户重新走 createSkill / updateSkill 即可。
     *
     * 恢复时会扫描 scripts 子目录填充 entry.scripts，使详情页能正确显示脚本列表。
     */
    suspend fun restoreOnBoot(): Int = withContext(Dispatchers.IO) {
        val root = rootDir
        if (!root.exists() || !root.isDirectory) return@withContext 0

        val assetIds = loadAssetIds()
        var count = 0
        root.listFiles { f -> f.isDirectory }?.forEach { dir ->
            val id = dir.name
            // 静态 assets 的 id 不算动态（assets 由 AgentSkillLoader 自己加载）
            if (id in assetIds) return@forEach

            val skillMdFile = File(dir, SKILL_FILE)
            if (!skillMdFile.exists()) return@forEach

            try {
                val md = skillMdFile.readText()
                val entry = parseToEntry(id, md) ?: return@forEach
                // ★ 扫描 scripts 子目录，填充 scripts 列表
                val scriptDir = File(dir, SCRIPTS_SUBDIR)
                val scripts = if (scriptDir.exists() && scriptDir.isDirectory) {
                    scriptDir.listFiles { f -> f.isFile }?.map { it.name }?.sorted() ?: emptyList()
                } else emptyList()
                val restored = entry.copy(scripts = scripts)
                skillLoader.registerDynamic(restored)
                count++
                Log.d(TAG, "恢复动态 skill: $id (scripts=${scripts.size})")
            } catch (e: Exception) {
                Log.w(TAG, "恢复 skill 失败 $id: ${e.message}")
            }
        }
        Log.i(TAG, "动态 skill 恢复完成: $count 个")
        count
    }

    /**
     * 创建/更新动态 skill。
     *
     * @param id skill 目录名 = skill id（仅 [a-z0-9_]）
     * @param skillMd 完整 SKILL.md（含 frontmatter）
     * @param scripts 可选脚本列表
     * @param overwrite 同 id 已存在时是否覆盖。assets 内置 skill 永远拒绝覆盖。
     */
    suspend fun create(
        id: String,
        skillMd: String,
        scripts: List<ScriptFile> = emptyList(),
        overwrite: Boolean = false,
    ): Result<SkillEntry> = withContext(Dispatchers.IO) {
        // 1. 入参校验
        if (!ID_REGEX.matches(id)) {
            return@withContext failure("id 不合法: $id（要求小写字母开头，仅含 a-z 0-9 _ ，长度 2-40）")
        }
        if (skillMd.toByteArray().size > MAX_SKILL_MD_BYTES) {
            return@withContext failure("SKILL.md 过大（>${MAX_SKILL_MD_BYTES}B）")
        }
        if (id in loadAssetIds()) {
            return@withContext failure("id '$id' 是内置 skill，不允许覆盖，请改名")
        }

        val skillDir = File(rootDir, id)
        if (skillDir.exists() && !overwrite) {
            return@withContext failure("skill '$id' 已存在，如需更新请用 updateSkill 或加 overwrite=true")
        }

        scripts.forEach { sf ->
            val v = validateScript(sf)
            if (v != null) return@withContext failure(v)
        }

        // 2. 解析 frontmatter
        val entry = parseToEntry(id, skillMd)
            ?: return@withContext failure("SKILL.md frontmatter 解析失败（检查 --- 分隔与 YAML 缩进）")

        // 3. ★ 先装依赖
        val requirements = entry.metadata.requirements
        var pipReport: PipDependencyManager.EnsureReport? = null
        if (requirements.isNotEmpty()) {
            try {
                pipReport = pipManager.ensure(requirements)
            } catch (e: PipDependencyManager.PipInstallException) {
                return@withContext failure("依赖安装失败: ${e.message}")
            } catch (e: IllegalArgumentException) {
                return@withContext failure("依赖声明非法: ${e.message}")
            } catch (e: Exception) {
                return@withContext failure("依赖安装异常: ${e.javaClass.simpleName}: ${e.message}")
            }
        }

        // 4. 落盘
        try {
            // 覆盖时先清空，避免残留旧脚本
            if (skillDir.exists()) skillDir.deleteRecursively()
            skillDir.mkdirs()

            File(skillDir, SKILL_FILE).writeText(skillMd)

            if (scripts.isNotEmpty()) {
                val scriptDir = File(skillDir, SCRIPTS_SUBDIR)
                scriptDir.mkdirs()
                scripts.forEach { sf ->
                    val target = File(scriptDir, sf.filename)
                    // 二次保险：写入前再校验路径未越界
                    if (!target.canonicalPath.startsWith(scriptDir.canonicalPath)) {
                        throw IllegalStateException("脚本路径越界: ${sf.filename}")
                    }
                    target.writeText(sf.content)
                }
            }
        } catch (e: Exception) {
            // 落盘失败：清理半成品，避免残留
            try { skillDir.deleteRecursively() } catch (_: Exception) {}
            return@withContext failure("写入磁盘失败: ${e.message}")
        }

        // 5. 注册到 AgentSkillLoader 的 dynamic 列表
        val finalEntry = entry.copy(
            skillDir = id,
            scripts = scripts.map { it.filename }
        )
        skillLoader.registerDynamic(finalEntry)

        Log.i(TAG, "创建 skill 成功: $id, requirements=$requirements, pip=$pipReport")
        Result.success(finalEntry)
    }

    /** [create] 的便捷别名，语义上更清楚 */
    suspend fun update(
        id: String,
        skillMd: String,
        scripts: List<ScriptFile> = emptyList(),
    ): Result<SkillEntry> = create(id, skillMd, scripts, overwrite = true)

    /**
     * 删除动态 skill。
     * 内置 assets skill 永远拒绝删除。
     */
    suspend fun delete(id: String): Result<Unit> = withContext(Dispatchers.IO) {
        if (!ID_REGEX.matches(id)) return@withContext failureUnit("id 不合法: $id")
        if (id in loadAssetIds()) return@withContext failureUnit("'$id' 是内置 skill，不允许删除")

        val skillDir = File(rootDir, id)
        if (!skillDir.exists()) {
            // 也清掉内存注册（防止仅注册未落盘的残留态）
            skillLoader.unregisterDynamic(id)
            return@withContext failureUnit("skill '$id' 不存在")
        }

        try {
            skillDir.deleteRecursively()
            skillLoader.unregisterDynamic(id)
            Log.i(TAG, "删除 skill: $id")
            Result.success(Unit)
        } catch (e: Exception) {
            failureUnit("删除失败: ${e.message}")
        }
    }

    /** 列出当前内存中注册的所有动态 skill */
    fun listDynamic(): List<SkillEntry> {
        return skillLoader.getDynamicIds().mapNotNull { skillLoader.loadSkillEntry(it) }
    }

    // ========== 内部 ==========

    private fun parseToEntry(id: String, skillMd: String): SkillEntry? {
        return try {
            val parsed = FrontmatterParser.parse(skillMd)
            if (parsed.fields.isEmpty()) return null
            val metadata = fieldsToMetadata(parsed.fields)
            if (metadata.name.isBlank()) return null
            SkillEntry(
                metadata = metadata,
                content = parsed.content,
                skillDir = id,
            )
        } catch (e: Exception) {
            Log.w(TAG, "frontmatter 解析失败: ${e.message}")
            null
        }
    }

    /**
     * 与 AgentSkillLoader 内部 fieldsToMetadata 等价。
     * 复制一份是为了不污染 loader 的私有 API；两边字段一致即可。
     */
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
            allowedTools = strList("allowed-tools"),
            argumentHint = str("argument-hint"),
            version = str("version"),
            domain = str("metadata.domain"),
            priority = int("metadata.priority"),
            appendable = bool("metadata.appendable"),
            triggerKeywords = strList("metadata.triggerKeywords"),
            requirements = strList("metadata.requirements")
        )
    }

    private fun validateScript(sf: ScriptFile): String? {
        if (sf.filename.isBlank()) return "脚本文件名为空"
        if ("/" in sf.filename || "\\" in sf.filename || ".." in sf.filename) {
            return "脚本文件名不允许路径分隔符或..：${sf.filename}"
        }
        val ext = sf.filename.substringAfterLast('.', "").lowercase()
        if (ext !in ALLOWED_EXTENSIONS) {
            return "脚本扩展名不支持: $ext（仅允许 ${ALLOWED_EXTENSIONS.joinToString(",")}）"
        }
        val bytes = sf.content.toByteArray().size
        if (bytes > MAX_SCRIPT_BYTES) {
            return "脚本 ${sf.filename} 过大（${bytes}B > ${MAX_SCRIPT_BYTES}B）"
        }
        return null
    }

    /**
     * 扫描 assets/skills 目录，收集所有内置 skill id，防止动态 skill 覆盖。
     * 结果缓存到 [assetIdsCache]。
     */
    private fun loadAssetIds(): Set<String> {
        assetIdsCache?.let { return it }
        val ids = try {
            context.assets.list(SKILLS_DIR)
                ?.filter { dir ->
                    context.assets.list("$SKILLS_DIR/$dir")?.contains(SKILL_FILE) == true
                }?.toSet() ?: emptySet()
        } catch (e: Exception) {
            Log.w(TAG, "扫描 assets skill 失败: ${e.message}")
            emptySet()
        }
        assetIdsCache = ids
        return ids
    }

    private fun <T> failure(msg: String): Result<T> {
        Log.w(TAG, msg)
        return Result.failure(IllegalStateException(msg))
    }

    private fun failureUnit(msg: String): Result<Unit> = failure(msg)

    /**
     * 单个脚本文件
     * @property filename 仅文件名（不含路径），扩展名 .py 或 .sh
     * @property content 脚本内容（UTF-8 文本）
     */
    data class ScriptFile(val filename: String, val content: String)

    /**
     * 从 JSON 字符串解析脚本列表，工具入口使用。
     * 接受 `[{"filename":"x.py","content":"..."}]` 形式。
     */
    fun parseScriptsJson(json: String): Result<List<ScriptFile>> {
        if (json.isBlank() || json.trim() == "[]") return Result.success(emptyList())
        return try {
            val arr = gson.fromJson(json, Array<ScriptFile>::class.java)
            Result.success(arr?.toList() ?: emptyList())
        } catch (e: JsonSyntaxException) {
            Result.failure(IllegalArgumentException("scripts JSON 解析失败: ${e.message}"))
        }
    }
}
