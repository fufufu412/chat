package com.example.chat.infra.file

import android.content.Context
import android.net.Uri

/**
 * 文件解析入口：按扩展名分发到具体解析器。
 * 同时承载可在 JVM 单测的纯逻辑：类型判断、截断、LLM 格式化。
 */
object FileParser {

    // 内容截断阈值（字符数）。设计文档第 2.1 节为 1MB，这里以字符近似。
    const val CONTENT_TRUNCATE_CHARS = 200_000
    const val PREVIEW_CHARS = 500

    private val TEXT_TYPES = setOf(
        "txt", "text", "md", "markdown", "json", "csv", "xml", "html", "htm",
        "kt", "kts", "java", "py", "js", "mjs", "ts", "tsx",
        "c", "cpp", "h", "hpp", "go", "rs", "swift"
    )
    private val PDF_TYPES = setOf("pdf")
    private val OFFICE_TYPES = setOf("docx", "xlsx", "pptx")

    fun isSupported(fileType: String): Boolean {
        val t = fileType.lowercase()
        return t in TEXT_TYPES || t in PDF_TYPES || t in OFFICE_TYPES
    }

    /** 截断到阈值字符数 */
    fun truncate(content: String): ParsedFileContent {
        return if (content.length > CONTENT_TRUNCATE_CHARS) {
            ParsedFileContent(content.substring(0, CONTENT_TRUNCATE_CHARS), isTruncated = true)
        } else {
            ParsedFileContent(content, isTruncated = false)
        }
    }

    /** 用于 LLM 格式化的轻量结构（避免依赖 Android Uri，便于测试） */
    data class LLMFile(
        val fileName: String,
        val fileType: String,
        val fileSizeBytes: Long,
        val parsedContent: String,
        val isTruncated: Boolean
    )

    fun formatFileSize(bytes: Long): String = when {
        bytes < 1024 -> "$bytes B"
        bytes < 1024 * 1024 -> "${bytes / 1024} KB"
        else -> String.format("%.1f MB", bytes / (1024.0 * 1024.0))
    }

    fun formatFileForLLM(
        fileName: String,
        fileType: String,
        fileSizeBytes: Long,
        parsedContent: String,
        isTruncated: Boolean
    ): String {
        val sizeStr = formatFileSize(fileSizeBytes)
        val truncatedNote = if (isTruncated) "\n(内容过长，已截断)" else ""
        return """
[文件: $fileName]
类型: ${fileType.uppercase()}
大小: $sizeStr$truncatedNote
内容:
$parsedContent
""".trimIndent()
    }

    fun formatFilesForLLM(files: List<LLMFile>, userText: String): String {
        if (files.isEmpty()) return userText
        val section = "\n\n---附件文件---\n" +
            files.joinToString("\n\n") {
                formatFileForLLM(it.fileName, it.fileType, it.fileSizeBytes, it.parsedContent, it.isTruncated)
            } +
            "\n---附件结束---"
        return "$userText$section"
    }

    /**
     * 解析文件内容。在 IO 线程调用。
     * @return 成功返回 ParsedFileContent；失败抛异常（由调用方捕获）
     */
    suspend fun parse(context: Context, uri: Uri, fileType: String): ParsedFileContent {
        val t = fileType.lowercase()
        return when {
            t in TEXT_TYPES -> TextFileParser.parse(context, uri)
            t in PDF_TYPES -> PdfFileParser.parse(context, uri)
            t in OFFICE_TYPES -> OfficeFileParser.parse(context, uri, t)
            else -> throw IllegalArgumentException("不支持解析的文件类型: $fileType")
        }
    }
}
