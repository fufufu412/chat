package com.example.chat.core.agent.tool.artifact

import android.util.Log
import com.example.chat.core.agent.tool.ToolExecuteResult
import com.example.chat.infra.cli.tools.CreateFileResult
import javax.inject.Inject
import javax.inject.Singleton

/**
 * 文件路径拦截器：把 createFile / createSkill / updateSkill 的产物转为 [ToolArtifact.FileArtifact]。
 *
 * 触发条件（任一）：
 * - toolName == "createFile" 且 extra[KEY_FILE_PATH] 是 String
 * - toolName in {createSkill, updateSkill} 且 extra 含 scripts 列表（每个脚本一个 FileArtifact）
 * - toolName in {createSkill, updateSkill} 且 extra 含 skillMd 主文件路径
 *
 * 与旧 AgentChatCoordinator 内的 if-else 等价，但不再耦合在协调器中。
 */
@Singleton
class FilePathInterceptor @Inject constructor(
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

    private suspend fun publishSkillFiles(args: Map<String, Any?>, result: ToolExecuteResult): Int {
        val skillId = args["id"] as? String
        val scripts = (result.extra["scripts"] as? List<*>)?.filterIsInstance<Map<*, *>>() ?: emptyList()
        var count = 0

        // SKILL.md 主文件：路径在 result.text / extra["skillMdPath"] / 约定路径
        val skillMdPath = (result.extra["skillMdPath"] as? String)
            ?: skillId?.let { "/data/data/com.example.chat/files/skills/$it/SKILL.md" }
        if (skillMdPath != null) {
            val mdFile = java.io.File(skillMdPath)
            if (mdFile.exists()) {
                bus.publish(
                    ToolArtifact.FileArtifact(
                        toolName = "createSkill",
                        filePath = mdFile.absolutePath,
                        fileName = "SKILL.md",
                        fileType = "md",
                        fileSize = mdFile.length(),
                        skillId = skillId
                    )
                )
                count++
            } else {
                Log.w(name, "SKILL.md 不存在: $skillMdPath")
            }
        }

        // 每个脚本一个 FileArtifact
        for (script in scripts) {
            val filename = (script["filename"] as? String) ?: continue
            val scriptPath = skillId?.let { "/data/data/com.example.chat/files/skills/$it/scripts/$filename" }
                ?: filename
            val scriptFile = java.io.File(scriptPath)
            if (!scriptFile.exists()) continue
            bus.publish(
                ToolArtifact.FileArtifact(
                    toolName = "createSkill",
                    filePath = scriptFile.absolutePath,
                    fileName = filename,
                    fileType = filename.substringAfterLast('.', "").lowercase().ifEmpty { "txt" },
                    fileSize = scriptFile.length(),
                    skillId = skillId
                )
            )
            count++
        }
        return count
    }
}