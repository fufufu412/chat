package com.example.chat.infra.cli.tools

import android.content.Context
import android.net.Uri
import com.example.chat.annotations.Tool
import com.example.chat.annotations.ToolMethod
import com.example.chat.annotations.ToolParam
import com.example.chat.core.agent.tool.ToolStructuredResult
import com.example.chat.core.role.RoleManager
import com.example.chat.infra.file.FileParser
import com.example.chat.infra.file.RoleFileStore
import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.android.EntryPointAccessors
import dagger.hilt.components.SingletonComponent
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

/**
 * createFile 工具的结构化返回结果
 *
 * - [userMessage] 是给 LLM 看的（仅「文件已保存：xxx.txt」）
 * - [filePath] 等字段只走 [extra] 通道，**LLM 不可见**
 *
 * 历史变更：旧版本把这五个字段塞进同一个 JSON 字符串返回给 LLM，导致 LLM 经常把本地
 * filePath 回显到用户回复中。现版本通过 [ToolStructuredResult] 接口把 LLM-facing 文本
 * 和系统 metadata 解耦，根除该泄漏。
 */
data class CreateFileResult(
    override val userMessage: String,
    val filePath: String,
    val fileName: String,
    val fileType: String,
    val fileSize: Long
) : ToolStructuredResult {
    override val extra: Map<String, Any?>
        get() = mapOf(
            KEY_FILE_PATH to filePath,
            KEY_FILE_NAME to fileName,
            KEY_FILE_TYPE to fileType,
            KEY_FILE_SIZE to fileSize
        )

    /** 错误场景（userMessage 以「错误」开头） */
    val isError: Boolean get() = userMessage.startsWith("错误")

    companion object {
        const val KEY_FILE_PATH = "filePath"
        const val KEY_FILE_NAME = "fileName"
        const val KEY_FILE_TYPE = "fileType"
        const val KEY_FILE_SIZE = "fileSize"

        /** 错误场景构造（无文件元数据） */
        fun failure(message: String) = CreateFileResult(
            userMessage = message,
            filePath = "",
            fileName = "",
            fileType = "",
            fileSize = 0L
        )
    }
}

/**
 * 文件创建工具
 * 创建文本文件并保存到应用私有目录
 */
@Tool(name = "FileTool", category = "文件管理")
class FileTool(private val context: Context) {

    companion object {
        private const val MAX_FILE_SIZE = 5 * 1024 * 1024 // 5MB
    }

    @EntryPoint
    @InstallIn(SingletonComponent::class)
    interface FileToolEntryPoint {
        fun roleManager(): RoleManager
    }

    private val roleManager: RoleManager by lazy {
        EntryPointAccessors.fromApplication(
            context.applicationContext,
            FileToolEntryPoint::class.java
        ).roleManager()
    }

    @ToolMethod(
        name = "createFile",
        title = "创建文件",
        description = "创建指定格式的文件并保存到设备本地。支持 txt/md/json/csv/xml/html/kt/java/py 等文本格式。文件保存后 UI 会自动渲染文件卡片，用户可在「聊天文件」管理。"
    )
    suspend fun createFile(
        @ToolParam("fileName", description = "文件名，含扩展名，如 note.md") fileName: String,
        @ToolParam("content", description = "文件内容") content: String,
        @ToolParam("fileType", description = "文件类型：txt/md/json/csv/xml/html/kt/java/py等", defaultValue = "txt") fileType: String = "txt"
    ): CreateFileResult = withContext(Dispatchers.IO) {
        if (content.toByteArray().size > MAX_FILE_SIZE) {
            return@withContext CreateFileResult.failure("错误：文件内容超过 5MB 限制，请精简内容")
        }

        val sanitized = sanitizeFileName(fileName)
        if (sanitized.isBlank()) {
            return@withContext CreateFileResult.failure("错误：文件名非法")
        }

        // 按当前角色分目录归属
        val roleId = roleManager.getActiveRole()?.id ?: RoleFileStore.DEFAULT_ROLE_ID
        val dir = RoleFileStore.createdFileDir(context.filesDir, roleId)

        val timestamp = System.currentTimeMillis()
        val finalName = "${timestamp}_$sanitized"
        val file = File(dir, finalName)
        file.writeText(content)

        CreateFileResult(
            userMessage = "文件已保存：$sanitized",
            filePath = file.absolutePath,
            fileName = sanitized,
            fileType = fileType.lowercase(),
            fileSize = file.length()
        )
    }

    private fun sanitizeFileName(name: String): String {
        return name.replace(Regex("[\\\\/:*?\"<>|\\x00]"), "")
            .replace("..", "")
            .trim()
    }

    @ToolMethod(
        name = "readFile",
        title = "读取文件",
        description = "读取并解析本地文件内容。支持 txt/md/json/csv/xml/html/kt/java/py/pdf/docx/xlsx/pptx 等格式。传入本地文件路径，返回解析后的文本内容。仅支持本地文件路径，不支持 http/https/ftp 等网络路径。"
    )
    suspend fun readFile(
        @ToolParam("filePath", description = "文件的完整路径") filePath: String
    ): String = withContext(Dispatchers.IO) {
        // 校验：仅支持本地文件路径，不支持 URL/网络路径
        if (filePath.startsWith("http://", ignoreCase = true) ||
            filePath.startsWith("https://", ignoreCase = true) ||
            filePath.startsWith("ftp://", ignoreCase = true)
        ) {
            return@withContext "错误：readFile 仅支持读取本地文件，不支持网络路径 - $filePath"
        }

        val file = File(filePath)
        if (!file.exists()) {
            return@withContext "错误：文件不存在 - $filePath"
        }

        val ext = file.extension.lowercase()
        if (!FileParser.isSupported(ext)) {
            return@withContext "错误：不支持的文件类型 - $ext"
        }

        try {
            val uri = Uri.fromFile(file)
            val result = FileParser.parse(context, uri, ext)
            FileParser.formatFileForLLM(
                fileName = file.name,
                fileType = ext,
                fileSizeBytes = file.length(),
                parsedContent = result.content,
                isTruncated = result.isTruncated
            )
        } catch (e: Exception) {
            "错误：文件解析失败 - ${e.message}"
        }
    }
}
