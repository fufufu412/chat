package com.example.chat.infra.cli.tools

import android.content.Context
import com.example.chat.annotations.Tool
import com.example.chat.annotations.ToolMethod
import com.example.chat.annotations.ToolParam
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
        private const val DIR_NAME = "created_files"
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

        val dir = File(context.filesDir, DIR_NAME)
        if (!dir.exists()) dir.mkdirs()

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
}
