package com.example.chat.ui.chat.manager

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import com.example.chat.infra.file.FileParser
import com.example.chat.ui.chat.model.ParseState
import com.example.chat.ui.chat.model.PendingFile
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File

/**
 * 管理待发送文件：校验、复制到本地、异步解析、发送前校验。
 * 仅在主线程被 ChatActivity 调用；解析切换到 IO。
 */
class FilePreviewManager(private val context: Context) {

    companion object {
        const val MAX_FILES = 3
        const val MAX_SINGLE_FILE_BYTES = 5L * 1024 * 1024   // 5MB
        const val MAX_TOTAL_BYTES = 15L * 1024 * 1024        // 15MB
        const val PARSE_TIMEOUT_MS = 30_000L

        /** 纯校验逻辑（可单测）：新文件能否加入 */
        fun validateNewFile(
            currentCount: Int,
            currentTotalBytes: Long,
            newFileBytes: Long
        ): ValidationResult = when {
            currentCount >= MAX_FILES -> ValidationResult.TooMany
            newFileBytes > MAX_SINGLE_FILE_BYTES -> ValidationResult.FileTooLarge
            currentTotalBytes + newFileBytes > MAX_TOTAL_BYTES -> ValidationResult.TotalTooLarge
            else -> ValidationResult.Ok
        }
    }

    sealed class ValidationResult {
        data object Ok : ValidationResult()
        data object TooMany : ValidationResult()
        data object FileTooLarge : ValidationResult()
        data object TotalTooLarge : ValidationResult()
    }

    sealed class AddResult {
        data class Added(val file: PendingFile) : AddResult()
        data class Rejected(val reason: ValidationResult, val unsupported: Boolean = false) : AddResult()
        data object CopyFailed : AddResult()
    }

    private val _files = mutableListOf<PendingFile>()
    val files: List<PendingFile> get() = _files.toList()

    fun count(): Int = _files.size
    fun totalBytes(): Long = _files.sumOf { it.fileSize }
    fun isEmpty(): Boolean = _files.isEmpty()
    fun hasFailed(): Boolean = _files.any { it.parseState == ParseState.FAILED }
    /** 仍有文件处于 PENDING/PARSING 状态，解析未结束 */
    fun isParsing(): Boolean = _files.any {
        it.parseState == ParseState.PENDING || it.parseState == ParseState.PARSING
    }

    fun removeAt(uri: Uri) {
        _files.removeAll { it.uri == uri }
    }

    fun clear() {
        _files.clear()
    }

    /**
     * 查询 URI 的文件名与大小。
     * content:// URI 通过 ContentResolver 查询；
     * file:// URI 直接从 File 读取（ContentResolver 对 file:// 可能返回空 Cursor）。
     */
    private fun queryNameAndSize(uri: Uri): Pair<String, Long> {
        // file:// URI：直接从 File 读取
        if (uri.scheme == "file") {
            val file = File(uri.path ?: return "file" to 0L)
            return (file.name ?: "file") to file.length()
        }

        // content:// URI：通过 ContentResolver 查询
        var name = "file"
        var size = 0L
        context.contentResolver.query(uri, null, null, null, null)?.use { c ->
            val nameIdx = c.getColumnIndex(OpenableColumns.DISPLAY_NAME)
            val sizeIdx = c.getColumnIndex(OpenableColumns.SIZE)
            if (c.moveToFirst()) {
                if (nameIdx >= 0) name = c.getString(nameIdx) ?: name
                if (sizeIdx >= 0) size = c.getLong(sizeIdx)
            }
        }
        return name to size
    }

    private fun extOf(fileName: String): String =
        fileName.substringAfterLast('.', "").lowercase()

    /**
     * 校验并把 URI 复制到 cacheDir/files/，创建 PENDING 的 PendingFile。
     */
    suspend fun addFile(uri: Uri): AddResult = withContext(Dispatchers.IO) {
        val (name, size) = queryNameAndSize(uri)
        val validation = validateNewFile(count(), totalBytes(), size)
        if (validation != ValidationResult.Ok) {
            return@withContext AddResult.Rejected(validation)
        }
        val ext = extOf(name)
        if (!FileParser.isSupported(ext)) {
            return@withContext AddResult.Rejected(ValidationResult.Ok, unsupported = true)
        }
        val localUri = copyToLocal(uri, name) ?: return@withContext AddResult.CopyFailed
        val pending = PendingFile(
            uri = localUri,
            fileName = name,
            fileType = ext,
            fileSize = size,
            parseState = ParseState.PENDING
        )
        _files.add(pending)
        AddResult.Added(pending)
    }

    private fun copyToLocal(uri: Uri, name: String): Uri? = try {
        val input = context.contentResolver.openInputStream(uri) ?: return null
        val dir = File(context.cacheDir, "files").apply { mkdirs() }
        val out = File(dir, "${System.currentTimeMillis()}_$name")
        out.outputStream().use { input.copyTo(it) }
        Uri.fromFile(out)
    } catch (e: Exception) {
        null
    }

    /**
     * 解析单个文件，返回更新后的 PendingFile，并写回内部列表。
     * 超时 / 异常都标记为 FAILED。
     */
    suspend fun parse(target: PendingFile): PendingFile {
        markState(target.uri, ParseState.PARSING)
        val updated = try {
            val result = withTimeoutOrNull(PARSE_TIMEOUT_MS) {
                FileParser.parse(context, target.uri, target.fileType)
            } ?: throw IllegalStateException("解析超时")
            target.copy(
                parseState = ParseState.SUCCESS,
                parsedContent = result.content,
                contentPreview = result.content.take(FileParser.PREVIEW_CHARS),
                isTruncated = result.isTruncated,
                error = null
            )
        } catch (e: Exception) {
            target.copy(parseState = ParseState.FAILED, error = e.message ?: "解析失败")
        }
        replace(updated)
        return updated
    }

    private fun markState(uri: Uri, state: ParseState) {
        val idx = _files.indexOfFirst { it.uri == uri }
        if (idx >= 0) _files[idx] = _files[idx].copy(parseState = state)
    }

    private fun replace(file: PendingFile) {
        val idx = _files.indexOfFirst { it.uri == file.uri }
        if (idx >= 0) _files[idx] = file
    }

    /** 构建发送给 LLM 的完整文本（用户文本 + 附件） */
    fun buildLLMText(userText: String): String {
        val llmFiles = _files
            .filter { it.parseState == ParseState.SUCCESS }
            .map {
                FileParser.LLMFile(
                    fileName = it.fileName,
                    fileType = it.fileType,
                    fileSizeBytes = it.fileSize,
                    parsedContent = it.parsedContent ?: "",
                    isTruncated = it.isTruncated
                )
            }
        return FileParser.formatFilesForLLM(llmFiles, userText)
    }
}
