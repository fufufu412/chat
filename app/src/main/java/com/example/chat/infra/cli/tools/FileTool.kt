package com.example.chat.infra.cli.tools

import android.content.Context
import android.net.Uri
import com.example.chat.annotations.Tool
import com.example.chat.annotations.ToolMethod
import com.example.chat.annotations.ToolParam
import com.example.chat.core.role.RoleManager
import com.example.chat.infra.file.FileParser
import com.example.chat.infra.file.RoleFileStore
import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.android.EntryPointAccessors
import dagger.hilt.components.SingletonComponent
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File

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
        description = "创建指定格式的文件并保存到设备本地。支持 txt/md/json/csv/xml/html/kt/java/py 等文本格式。返回文件路径和元信息 JSON。"
    )
    suspend fun createFile(
        @ToolParam("fileName", description = "文件名，含扩展名，如 note.md") fileName: String,
        @ToolParam("content", description = "文件内容") content: String,
        @ToolParam("fileType", description = "文件类型：txt/md/json/csv/xml/html/kt/java/py等", defaultValue = "txt") fileType: String = "txt"
    ): String = withContext(Dispatchers.IO) {
        if (content.toByteArray().size > MAX_FILE_SIZE) {
            return@withContext "错误：文件内容超过 5MB 限制，请精简内容"
        }

        val sanitized = sanitizeFileName(fileName)
        if (sanitized.isBlank()) {
            return@withContext "错误：文件名非法"
        }

        // 按当前角色分目录归属
        val roleId = roleManager.getActiveRole()?.id ?: RoleFileStore.DEFAULT_ROLE_ID
        val dir = RoleFileStore.createdFileDir(context.filesDir, roleId)

        val timestamp = System.currentTimeMillis()
        val finalName = "${timestamp}_$sanitized"
        val file = File(dir, finalName)
        file.writeText(content)

        JSONObject().apply {
            put("filePath", file.absolutePath)
            put("fileName", sanitized)
            put("fileType", fileType.lowercase())
            put("size", file.length())
        }.toString()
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
