package com.example.chat.core.agent.tool.artifact

import android.content.Context
import android.util.Log
import com.example.chat.core.agent.skill.SkillsPath
import com.example.chat.core.agent.tool.ToolExecuteResult
import com.example.chat.infra.cli.tools.CreateFileResult
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton

/**
 * 文件路径拦截器：把 createFile / createSkill / updateSkill 的产物转为 [ToolArtifact.FileArtifact]。
 *
 * 路径管理策略（类 Windows %APPDATA% 模式）：
 * createSkill / updateSkill 的 extra 只传递标识符（skillId + scriptNames），
 * 不传递绝对路径。FilePathInterceptor 通过 [SkillsPath] 统一解析真实文件路径，
 * 杜绝各方各自硬编码导致的路径不一致问题。
 *
 * 触发条件（任一）：
 * - toolName == "createFile" 且 extra[KEY_FILE_PATH] 是 String
 * - toolName in {createSkill, updateSkill} 且 extra 含 scriptNames 列表
 * - toolName in {createSkill, updateSkill} 且 extra 含 skillId
 */
@Singleton
class FilePathInterceptor @Inject constructor(
    @ApplicationContext private val context: Context,
    private val bus: ToolArtifactBus
) : ToolInterceptor {

    override val name: String = "FilePathInterceptor"

    override suspend fun intercept(
        toolName: String,
        args: Map<String, Any?>,
        result: ToolExecuteResult
    ): Int {
        return when (toolName) {
            "createFile" -> publishCreateFile(args, result)
            "createSkill", "updateSkill" -> publishSkillFiles(args, result)
            else -> 0
        }
    }

    private suspend fun publishCreateFile(args: Map<String, Any?>, result: ToolExecuteResult): Int {
        val path = (result.extra[CreateFileResult.KEY_FILE_PATH] as? String)?.takeIf { it.isNotBlank() }
            ?: return 0
        val fileName = (result.extra[CreateFileResult.KEY_FILE_NAME] as? String).orEmpty()
        val fileType = (result.extra[CreateFileResult.KEY_FILE_TYPE] as? String).orEmpty()
        val fileSize = (result.extra[CreateFileResult.KEY_FILE_SIZE] as? Long) ?: 0L
        bus.publish(
            ToolArtifact.FileArtifact(
                toolName = "createFile",
                filePath = path,
                fileName = fileName,
                fileType = fileType,
                fileSize = fileSize,
                skillId = null
            )
        )
        return 1
    }

    /**
     * 通过 SkillsPath 统一解析路径，而不依赖 extra 中的绝对路径。
     * extra 只传标识符（skillId + scriptNames），与 SkillGeneratorTool 的产出对齐。
     */
    private suspend fun publishSkillFiles(args: Map<String, Any?>, result: ToolExecuteResult): Int {
        val skillId = result.extra["skillId"] as? String
            ?: (args["id"] as? String) ?: return 0
        val scriptNames = (result.extra["scriptNames"] as? List<*>)
            ?.filterIsInstance<String>() ?: emptyList()
        var count = 0

        // SKILL.md — 通过 SkillsPath 统一解析
        val mdFile = SkillsPath.skillMdFile(context, skillId)
        if (mdFile.exists()) {
            val mdSize = (result.extra["skillMdSize"] as? Long) ?: mdFile.length()
            bus.publish(
                ToolArtifact.FileArtifact(
                    toolName = "createSkill",
                    filePath = mdFile.absolutePath,
                    fileName = SkillsPath.SKILL_MD,
                    fileType = "md",
                    fileSize = mdSize,
                    skillId = skillId
                )
            )
            count++
        } else {
            Log.w(name, "SKILL.md 不存在: ${mdFile.absolutePath}")
        }

        // 每个脚本 — 通过 SkillsPath 统一解析
        for (scriptName in scriptNames) {
            val scriptFile = SkillsPath.scriptFile(context, skillId, scriptName)
            if (!scriptFile.exists()) continue
            bus.publish(
                ToolArtifact.FileArtifact(
                    toolName = "createSkill",
                    filePath = scriptFile.absolutePath,
                    fileName = scriptName,
                    fileType = scriptName.substringAfterLast('.', "").lowercase().ifEmpty { "txt" },
                    fileSize = scriptFile.length(),
                    skillId = skillId
                )
            )
            count++
        }
        return count
    }
}