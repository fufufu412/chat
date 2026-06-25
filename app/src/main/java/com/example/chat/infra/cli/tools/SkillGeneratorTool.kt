package com.example.chat.infra.cli.tools

import android.content.Context
import android.util.Log
import com.example.chat.annotations.Tool
import com.example.chat.annotations.ToolMethod
import com.example.chat.annotations.ToolParam
import com.example.chat.core.agent.skill.DynamicSkillStore
import com.example.chat.core.agent.tool.ToolStructuredResult
import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.android.EntryPointAccessors
import dagger.hilt.components.SingletonComponent
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

/**
 * 技能生成器工具的结构化返回结果
 *
 * - [userMessage] LLM 可见的友好摘要（与 FileTool 行为对齐）
 * - [skillMdPath] / [scriptPaths] 等元数据走 [extra] 通道，LLM 不可见
 *   系统通过 AgentChatCoordinator.onToolExtra 把这些路径转成 onFileCreated 回调，
 *   让 SKILL.md 和每个脚本在聊天界面渲染成文件卡片。
 *
 * 历史变更：旧版本返回纯 String，UI 完全看不到生成的文件，对用户不透明。
 * 现版本沿用 [ToolStructuredResult] 三通道约定，与 FileTool.CreateFileResult 同构。
 */
data class SkillOperationResult(
    override val userMessage: String,
    val operation: String,
    val skillId: String,
    val skillName: String,
    val skillMdPath: String,
    val skillMdSize: Long,
    val scriptPaths: List<ScriptFileInfo>,
    val requirements: List<String>,
    val isError: Boolean = false,
) : ToolStructuredResult {
    override val extra: Map<String, Any?>
        get() = mapOf(
            KEY_OPERATION to operation,
            KEY_SKILL_ID to skillId,
            KEY_SKILL_NAME to skillName,
            KEY_SKILL_MD_PATH to skillMdPath,
            KEY_SKILL_MD_SIZE to skillMdSize,
            KEY_SCRIPT_PATHS to scriptPaths,
            KEY_REQUIREMENTS to requirements,
            KEY_IS_ERROR to isError,
        )

    /** 单个脚本的文件元信息（path / name / size / ext） */
    data class ScriptFileInfo(
        val filePath: String,
        val fileName: String,
        val fileSize: Long,
        val fileType: String,
    )

    companion object {
        const val KEY_OPERATION = "operation"
        const val KEY_SKILL_ID = "skillId"
        const val KEY_SKILL_NAME = "skillName"
        const val KEY_SKILL_MD_PATH = "skillMdPath"
        const val KEY_SKILL_MD_SIZE = "skillMdSize"
        const val KEY_SCRIPT_PATHS = "scriptPaths"
        const val KEY_REQUIREMENTS = "requirements"
        const val KEY_IS_ERROR = "isError"

        /** 操作类型常量 */
        const val OP_CREATE = "create"
        const val OP_UPDATE = "update"
        const val OP_DELETE = "delete"

        /** 错误场景构造 */
        fun failure(message: String) = SkillOperationResult(
            userMessage = message,
            operation = "",
            skillId = "",
            skillName = "",
            skillMdPath = "",
            skillMdSize = 0L,
            scriptPaths = emptyList(),
            requirements = emptyList(),
            isError = true,
        )
    }
}

/**
 * 技能生成器工具
 *
 * 供 skill_generator 元技能调用，在运行时创建/更新/删除动态 skill。
 * 生成产物持久化到 `filesDir/skills/{id}/`，重启后仍可用。
 *
 * 设计要点：
 * - 所有 IO 走 `withContext(Dispatchers.IO)`，禁止 runBlocking
 * - 依赖安装前置：DynamicSkillStore.create 在落盘前先装 pip 依赖
 * - 脚本通过现有 TermuxTool.executeScript 通道执行，无需新增执行器
 * - 返回 [SkillOperationResult]（实现 [ToolStructuredResult]），
 *   AgentChatCoordinator 会把 SKILL.md 与每个脚本转成文件卡片推到聊天界面
 */
@Tool(name = "SkillGeneratorTool", category = "技能管理")
class SkillGeneratorTool(private val context: Context) {

    companion object {
        private const val TAG = "SkillGeneratorTool"
        private const val SKILL_FILE_NAME = "SKILL.md"
        private const val SCRIPTS_SUBDIR = "scripts"
    }

    @EntryPoint
    @InstallIn(SingletonComponent::class)
    interface SkillGeneratorEntryPoint {
        fun dynamicSkillStore(): DynamicSkillStore
    }

    private val store: DynamicSkillStore by lazy {
        EntryPointAccessors.fromApplication(
            context.applicationContext,
            SkillGeneratorEntryPoint::class.java
        ).dynamicSkillStore()
    }

    /**
     * 创建/更新动态 skill
     *
     * @param id skill 目录名（仅小写字母+数字+下划线，2-40字符），如 `github_stars`
     * @param skillMd 完整 SKILL.md 内容（必须含 frontmatter: name, description, metadata{domain,priority,requirements}）
     * @param scripts JSON 数组，每项 `{filename, content}`，如 `[{"filename":"stars.py","content":"#!/usr/bin/env python3\n..."}]`
     * @param overwrite 同 id 已存在时是否覆盖；内置 skill 永远拒绝覆盖
     */
    @ToolMethod(
        title = "创建技能",
        description = "创建一个新的动态 skill（Agent 能力），持久化落盘并自动注册。skillMd 需包含完整 YAML frontmatter + 正文；scripts 为 JSON 数组 [{filename,content}]。成功后会向聊天界面推送 SKILL.md 与每个脚本的文件卡片。"
    )
    suspend fun createSkill(
        @ToolParam("id", description = "skill 目录名/ID，小写字母数字下划线，2-40字符，如 github_stars")
        id: String,
        @ToolParam("skillMd", description = "完整 SKILL.md 内容，含 YAML frontmatter（name,description,metadata{domain,priority,requirements}）和正文")
        skillMd: String,
        @ToolParam(
            "scripts",
            description = "脚本列表 JSON：[{filename,content}]。Python 脚本必须使用 `from output import emit, emit_error` + `emit(summary,payload)` 双通道输出；执行器会自动注入 PYTHONPATH，禁止手写 sys.path.insert，禁止直接 print(json.dumps(...))",
            defaultValue = "[]"
        )
        scripts: String = "[]",
        @ToolParam("overwrite", description = "是否覆盖已存在的同名 skill。内置 skill 永远拒绝覆盖", defaultValue = "false")
        overwrite: Boolean = false,
    ): SkillOperationResult = withContext(Dispatchers.IO) {
        Log.d(TAG, "createSkill: id=$id, overwrite=$overwrite")

        val scriptList = store.parseScriptsJson(scripts).getOrElse { e ->
            return@withContext SkillOperationResult.failure("失败: ${e.message}")
        }

        store.create(id, skillMd, scriptList, overwrite).fold(
            onSuccess = { entry -> buildResult(id, SkillOperationResult.OP_CREATE, entry, scriptList) },
            onFailure = { e ->
                Log.w(TAG, "createSkill 失败: ${e.message}")
                SkillOperationResult.failure("失败: ${e.message ?: "未知错误"}")
            }
        )
    }

    /**
     * 更新已有动态 skill
     */
    @ToolMethod(
        title = "更新技能",
        description = "更新已存在的动态 skill 的 SKILL.md 和脚本。会完全替换旧内容。"
    )
    suspend fun updateSkill(
        @ToolParam("id", description = "skill 目录名/ID") id: String,
        @ToolParam("skillMd", description = "完整 SKILL.md 内容") skillMd: String,
        @ToolParam(
            "scripts",
            description = "脚本列表 JSON：[{filename,content}]。Python 脚本必须使用 `from output import emit, emit_error` + `emit(summary,payload)` 双通道输出；执行器会自动注入 PYTHONPATH，禁止手写 sys.path.insert，禁止直接 print(json.dumps(...))",
            defaultValue = "[]"
        ) scripts: String = "[]",
    ): SkillOperationResult = withContext(Dispatchers.IO) {
        Log.d(TAG, "updateSkill: id=$id")

        val scriptList = store.parseScriptsJson(scripts).getOrElse { e ->
            return@withContext SkillOperationResult.failure("失败: ${e.message}")
        }

        store.update(id, skillMd, scriptList).fold(
            onSuccess = { entry -> buildResult(id, SkillOperationResult.OP_UPDATE, entry, scriptList) },
            onFailure = { e -> SkillOperationResult.failure("失败: ${e.message ?: "未知错误"}") }
        )
    }

    /**
     * 删除动态 skill
     *
     * 删除场景不渲染文件卡片（文件已不存在），仅返回结构化结果给 LLM 与日志。
     * 若后续需要在聊天显示"已删除"通知，再单独接 type=SKILL_NOTICE。
     */
    @ToolMethod(
        title = "删除技能",
        description = "删除一个动态 skill（内置 skill 不可删除）"
    )
    suspend fun deleteSkill(
        @ToolParam("id", description = "要删除的 skill 目录名/ID") id: String,
    ): SkillOperationResult = withContext(Dispatchers.IO) {
        store.delete(id).fold(
            onSuccess = {
                SkillOperationResult(
                    userMessage = "已删除 skill '$id'",
                    operation = SkillOperationResult.OP_DELETE,
                    skillId = id,
                    skillName = "",
                    skillMdPath = "",
                    skillMdSize = 0L,
                    scriptPaths = emptyList(),
                    requirements = emptyList(),
                    isError = false,
                )
            },
            onFailure = { e -> SkillOperationResult.failure("失败: ${e.message ?: "未知错误"}") }
        )
    }

    /**
     * 列出所有动态 skill
     */
    @ToolMethod(
        title = "列出动态技能",
        description = "列出所有动态生成的 skill（非内置）"
    )
    fun listDynamicSkills(): String {
        val skills = store.listDynamic()
        if (skills.isEmpty()) return "当前无动态 skill。"
        return skills.joinToString("\n") { entry ->
            val meta = entry.metadata
            val scripts = if (entry.scripts.isNotEmpty()) " [${entry.scripts.size}个脚本]" else ""
            "- ${entry.skillDir}: ${meta.name}$scripts（${meta.description.take(60)}）"
        }.let { "当前 ${skills.size} 个动态 skill：\n$it" }
    }

    /**
     * 构造成功结果：聚合 skillMd 与脚本路径，让 UI 层把它们转成文件卡片。
     */
    private fun buildResult(
        id: String,
        operation: String,
        entry: com.example.chat.core.agent.skill.SkillEntry,
        scripts: List<DynamicSkillStore.ScriptFile>,
    ): SkillOperationResult {
        val skillDir = File(File(context.filesDir, "skills"), id)
        val skillMdFile = File(skillDir, SKILL_FILE_NAME)
        val skillMdPath = skillMdFile.absolutePath
        val skillMdSize = if (skillMdFile.exists()) skillMdFile.length() else 0L

        // ★ 先 SKILL.md 自身，再按 scripts 顺序发出，便于 UI 排序稳定
        val scriptInfos = scripts.map { sf ->
            val scriptFile = File(File(skillDir, SCRIPTS_SUBDIR), sf.filename)
            val size = if (scriptFile.exists()) scriptFile.length() else sf.content.toByteArray().size.toLong()
            SkillOperationResult.ScriptFileInfo(
                filePath = scriptFile.absolutePath,
                fileName = sf.filename,
                fileSize = size,
                fileType = sf.filename.substringAfterLast('.', "").lowercase().ifEmpty { "txt" },
            )
        }

        val sb = StringBuilder()
        val verb = if (operation == SkillOperationResult.OP_UPDATE) "已更新" else "已创建"
        sb.appendLine("✓ 技能『${entry.metadata.name}』（id=$id）$verb")
        if (scriptInfos.isNotEmpty()) {
            sb.appendLine("  脚本: ${scriptInfos.joinToString { it.fileName }}")
        }
        val req = entry.metadata.requirements
        if (req.isNotEmpty()) {
            sb.append("  依赖: ${req.joinToString()}")
        }

        return SkillOperationResult(
            userMessage = sb.toString().trimEnd(),
            operation = operation,
            skillId = id,
            skillName = entry.metadata.name,
            skillMdPath = skillMdPath,
            skillMdSize = skillMdSize,
            scriptPaths = scriptInfos,
            requirements = req,
            isError = false,
        )
    }
}