package com.example.chat.infra.file

import android.annotation.SuppressLint
import android.content.Context
import android.net.Uri

/**
 * 文件解析入口：按扩展名分发到具体解析器。
 * 同时承载可在 JVM 单测的纯逻辑：类型判断、截断、LLM 格式化。
 */
object FileParser {

    // 内容截断默认值（字符数）。设计文档第 2.1 节为 1MB，这里以字符近似。
    // 实际运行时阈值走 FileReadConfig 注入，保留此常量供单测 / 非注入路径使用。
    const val CONTENT_TRUNCATE_CHARS = 200_000
    const val PREVIEW_CHARS = 500
    /** 分块读取时每块最大行数（防止 LLM 一次请求极长行范围时把上下文吃光） */
    const val DEFAULT_MAX_LINES_PER_CHUNK = 500
    /** 单 chunk 字符数硬上限（保护 observation 截断链路前的预过滤） */
    const val DEFAULT_MAX_CHUNK_CHARS = 200_000

    private val TEXT_TYPES = setOf(
        "txt", "text", "md", "markdown", "json", "csv", "xml", "html", "htm",
        "kt", "kts", "java", "py", "js", "mjs", "ts", "tsx",
        "c", "cpp", "h", "hpp", "go", "rs", "swift"
    )
    private val PDF_TYPES = setOf("pdf")
    private val OFFICE_TYPES = setOf("docx", "xlsx", "pptx", "doc", "xls", "ppt")

    fun isSupported(fileType: String): Boolean {
        val t = fileType.lowercase()
        return t in TEXT_TYPES || t in PDF_TYPES || t in OFFICE_TYPES
    }

    /** 全文截断到阈值字符数（保留默认值） */
    fun truncate(content: String): ParsedFileContent = truncate(content, CONTENT_TRUNCATE_CHARS)

    /**
     * 全文截断到指定阈值字符数。
     *
     * 走 [FileReadConfig] 注入路径时，调用方传 `fileReadConfig.contentTruncateChars`。
     */
    fun truncate(content: String, maxChars: Int): ParsedFileContent {
        if (maxChars <= 0) return ParsedFileContent(content, isTruncated = false)
        return if (content.length > maxChars) {
            ParsedFileContent(content.substring(0, maxChars), isTruncated = true)
        } else {
            ParsedFileContent(content, isTruncated = false)
        }
    }

    /**
     * 按行号窗口切分（readFile 分块读取主入口）。
     *
     * @param content 已读取的全文
     * @param startLine 起始行号（1-based，含）；null 表示从头开始
     * @param endLine 结束行号（1-based，含）；null 表示到末尾
     * @param maxLines 最多保留多少行；防止 LLM 误传巨大范围。null 表示不限制
     * @return ParsedFileContent（isTruncated 仅由 [truncateChars] 触发，与行窗口无关）
     */
    fun truncateByLines(
        content: String,
        startLine: Int? = null,
        endLine: Int? = null,
        maxLines: Int? = DEFAULT_MAX_LINES_PER_CHUNK,
        truncateChars: Int = 0
    ): ParsedFileContent {
        val lines = content.split('\n')
        val totalLines = lines.size
        val s = (startLine ?: 1).coerceAtLeast(1)
        val e = (endLine ?: totalLines).coerceAtMost(totalLines)
        if (s > e) return ParsedFileContent("", isTruncated = false)

        val effectiveEnd = if (maxLines != null && maxLines > 0) {
            (s + maxLines - 1).coerceAtMost(e)
        } else e

        val selected = lines.subList(s - 1, effectiveEnd)
        val text = selected.joinToString("\n")
        val wasLineLimited = effectiveEnd < e
        val charResult = if (truncateChars > 0 && text.length > truncateChars) {
            text.substring(0, truncateChars) to true
        } else text to false

        // 元信息：被切掉了多少，便于 LLM 决定是否要再调一次
        val header = buildString {
            if (startLine != null || endLine != null || wasLineLimited) {
                appendLine("[分块范围: 第 $s-$effectiveEnd 行 / 共 $totalLines 行]")
                if (wasLineLimited) appendLine("[超出 maxLines=${maxLines} 截断，请用更窄 startLine/endLine 继续读取]")
            }
        }
        return ParsedFileContent(
            content = header + charResult.first,
            isTruncated = charResult.second || wasLineLimited
        )
    }

    /** 用于 LLM 格式化的轻量结构（避免依赖 Android Uri，便于测试） */
    data class LLMFile(
        val fileName: String,
        val fileType: String,
        val fileSizeBytes: Long,
        val parsedContent: String,
        val isTruncated: Boolean,
        val filePath: String? = null   // 共享存储上的真实路径，供 LLM 引用后传给 Termux/Shizuku 工具
    )

    @SuppressLint("DefaultLocale")
    fun formatFileSize(bytes: Long): String = when {
        bytes < 1024 -> "$bytes B"
        bytes < 1024 * 1024 -> "${bytes / 1024} KB"
        else -> String.format("%.1f MB", bytes / (1024.0 * 1024.0))
    }

    fun formatFileForLLM(
        filePath: String? = null,
        fileName: String,
        fileType: String,
        fileSizeBytes: Long,
        parsedContent: String,
        isTruncated: Boolean
    ): String {
        val sizeStr = formatFileSize(fileSizeBytes)
        val truncatedNote = if (isTruncated) "\n(内容过长，已截断)" else ""
        val pathLine = if (!filePath.isNullOrBlank()) "\n路径: $filePath" else ""
        return """
[文件: $fileName]$pathLine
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
                formatFileForLLM(
                    filePath = it.filePath,
                    fileName = it.fileName,
                    fileType = it.fileType,
                    fileSizeBytes = it.fileSizeBytes,
                    parsedContent = it.parsedContent,
                    isTruncated = it.isTruncated
                )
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
