package com.example.chat.ui.chat.manager

import android.content.Context
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.content.ContentValues
import android.provider.MediaStore
import android.provider.OpenableColumns
import android.util.Log
import androidx.annotation.RequiresApi
import com.example.chat.infra.file.FileParser
import com.example.chat.ui.chat.model.ParseState
import com.example.chat.ui.chat.model.PendingFile
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File
import java.util.UUID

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

        /** 共享存储上的上传目录（相对路径），Termux/Shizuku 均可访问 */
        const val SHARED_RELATIVE_PATH = "Documents/ChatApp"

        /** 内部工作目录名 */
        private const val WORK_DIR = "upload_files"

        private const val TAG = "FilePreviewManager"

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
     * 校验并把 URI 复制到应用内部工作目录，创建 PENDING 的 PendingFile。
     *
     * **设计决策**：主路径使用应用 cacheDir/upload_files/ 作为工作目录：
     * - 无 MediaStore 兼容性问题（不同厂商 RELATIVE_PATH 格式不一致）
     * - 无权限问题
     * - 无同名文件冲突
     * - 每次上传使用 UUID 作为唯一文件名，天然避免重复
     *
     * 上传成功后，异步同步到共享存储（供 Termux/Shizuku 访问），同步失败不影响聊天功能。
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
        val (localUri, localPath) = copyToWorkDir(uri, name)
            ?: return@withContext AddResult.CopyFailed
        val pending = PendingFile(
            uri = localUri,
            localFilePath = localPath,
            fileName = name,
            fileType = ext,
            fileSize = size,
            parseState = ParseState.PENDING
        )
        _files.add(pending)
        AddResult.Added(pending)
    }

    /**
     * 将源 URI 的内容流式复制到应用内部工作目录。
     *
     * 文件名策略：`{UUID短码}_{原始文件名}`，保证唯一且可读。
     * 使用流式复制（8KB 缓冲区），避免将整个文件读入内存导致 OOM。
     *
     * @return (本地 file:// URI, 本地文件路径)，失败返回 null
     */
    private fun copyToWorkDir(sourceUri: Uri, originalName: String): Pair<Uri, String>? {
        return try {
            val workDir = File(context.cacheDir, WORK_DIR).apply { mkdirs() }
            // UUID 短码（取前8位）+ 原始文件名，保证唯一性
            val uniqueId = UUID.randomUUID().toString().take(8)
            val targetName = "${uniqueId}_$originalName"
            val targetFile = File(workDir, targetName)

            context.contentResolver.openInputStream(sourceUri)?.use { input ->
                targetFile.outputStream().use { output ->
                    // 流式复制，8KB 缓冲区，避免大文件 OOM
                    val buffer = ByteArray(8 * 1024)
                    var bytesRead: Int
                    while (input.read(buffer).also { bytesRead = it } != -1) {
                        output.write(buffer, 0, bytesRead)
                    }
                }
            } ?: run {
                Log.e(TAG, "openInputStream returned null for $sourceUri")
                return null
            }

            val localUri = Uri.fromFile(targetFile)
            localUri to targetFile.absolutePath
        } catch (e: Exception) {
            Log.e(TAG, "copyToWorkDir failed for $sourceUri", e)
            null
        }
    }

    /**
     * 将本地工作文件异步同步到共享存储（供 Termux/Shizuku 等外部工具访问）。
     *
     * 此方法应在消息发送成功后调用，同步失败不影响聊天功能。
     * 使用 SHA-256 哈希前缀命名，实现内容去重（同一内容只保留一份）。
     *
     * @return 共享存储上的文件路径，失败返回 null
     */
    suspend fun syncToSharedStorage(localPath: String, fileName: String): String? =
        withContext(Dispatchers.IO) {
            try {
                val sourceFile = File(localPath)
                if (!sourceFile.exists()) return@withContext null

                val bytes = sourceFile.readBytes()
                val hash = sha256Hex(bytes).take(12)
                // 剥离文件名中可能存在的哈希前缀或 UUID 前缀
                val cleanName = fileName.replace(Regex("^(?:[0-9a-f]{8}_| [0-9a-f]{12}_)"), "")
                val sharedFileName = "${hash}_$cleanName"

                val sharedPath = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    syncViaMediaStore(sharedFileName, bytes)
                } else {
                    syncDirect(sharedFileName, bytes) ?: syncLegacy(sharedFileName, bytes)
                }

                if (sharedPath != null) {
                    Log.d(TAG, "syncToSharedStorage: $fileName → $sharedPath")
                } else {
                    Log.w(TAG, "syncToSharedStorage failed for $fileName, LLM 将使用内部路径")
                }
                sharedPath
            } catch (e: Exception) {
                Log.e(TAG, "syncToSharedStorage error for $localPath", e)
                null
            }
        }

    /**
     * API 29+：通过 MediaStore 写入共享存储。
     * 已存在同名文件时直接复用（去重）。
     */
    @RequiresApi(Build.VERSION_CODES.Q)
    private fun syncViaMediaStore(fileName: String, bytes: ByteArray): String? {
        val relativePath = "${Environment.DIRECTORY_DOCUMENTS}/ChatApp"
        val resolver = context.contentResolver
        val hashPrefix = fileName.substringBefore("_", "")

        // 1. 精确查重：同路径 + 同名文件已存在则直接复用
        queryByDisplayName(resolver, relativePath, fileName)?.let { uri ->
            val realPath = "${Environment.getExternalStorageDirectory()}/$relativePath/$fileName"
            return realPath
        }

        // 2. 模糊查重：同一 hash 前缀的文件可能被系统重命名
        if (hashPrefix.isNotEmpty()) {
            queryByHashPrefix(resolver, relativePath, hashPrefix)?.let { (_, realName) ->
                val realPath = "${Environment.getExternalStorageDirectory()}/$relativePath/$realName"
                return realPath
            }
        }

        // 3. 写入新文件
        val values = ContentValues().apply {
            put(MediaStore.Files.FileColumns.DISPLAY_NAME, fileName)
            put(MediaStore.Files.FileColumns.RELATIVE_PATH, relativePath)
            put(MediaStore.Files.FileColumns.MIME_TYPE, mimeTypeFromExt(fileName))
            put(MediaStore.Files.FileColumns.IS_PENDING, 1)
        }
        val collection = MediaStore.Files.getContentUri("external")
        val itemUri = resolver.insert(collection, values) ?: return null

        try {
            resolver.openOutputStream(itemUri)?.use { it.write(bytes) }
                ?: run { resolver.delete(itemUri, null, null); return null }
        } catch (e: Exception) {
            resolver.delete(itemUri, null, null)
            return null
        }

        values.clear()
        values.put(MediaStore.Files.FileColumns.IS_PENDING, 0)
        try {
            resolver.update(itemUri, values, null, null)
        } catch (e: Exception) {
            Log.w(TAG, "MediaStore update IS_PENDING=0 failed", e)
            // 文件已写入，只是 IS_PENDING 状态未更新，某些设备仍可读取
        }

        // 4. 回读实际 DISPLAY_NAME，检测系统是否自动重命名
        val actualName = queryDisplayNameFromFile(resolver, itemUri)
        if (actualName != null && actualName != fileName) {
            // 系统自动加了后缀，说明有冲突；删除新写入的重复项
            Log.w(TAG, "MediaStore auto-renamed $fileName → $actualName, removing duplicate")
            resolver.delete(itemUri, null, null)
            // 再次查询原始文件名
            queryByDisplayName(resolver, relativePath, fileName)?.let {
                return "${Environment.getExternalStorageDirectory()}/$relativePath/$fileName"
            }
            queryByHashPrefix(resolver, relativePath, hashPrefix)?.let { (_, realName) ->
                return "${Environment.getExternalStorageDirectory()}/$relativePath/$realName"
            }
            return null
        }

        return "${Environment.getExternalStorageDirectory()}/$relativePath/$fileName"
    }

    /** 通过 MediaStore Files 表精确查询指定 DISPLAY_NAME 的文件 */
    @RequiresApi(Build.VERSION_CODES.Q)
    private fun queryByDisplayName(
        resolver: android.content.ContentResolver,
        relativePath: String,
        fileName: String
    ): Uri? {
        // 尝试两种 RELATIVE_PATH 格式（带/不带尾部斜杠），兼容不同设备
        val pathVariants = listOf(relativePath, "$relativePath/")
        for (path in pathVariants) {
            val selection = "${MediaStore.Files.FileColumns.RELATIVE_PATH} = ? AND ${MediaStore.Files.FileColumns.DISPLAY_NAME} = ?"
            val selArgs = arrayOf(path, fileName)
            resolver.query(
                MediaStore.Files.getContentUri("external"),
                arrayOf(MediaStore.Files.FileColumns._ID),
                selection, selArgs, null
            )?.use { cursor ->
                if (cursor.moveToFirst()) {
                    val id = cursor.getLong(cursor.getColumnIndexOrThrow(MediaStore.Files.FileColumns._ID))
                    return Uri.withAppendedPath(MediaStore.Files.getContentUri("external"), id.toString())
                }
            }
        }
        return null
    }

    /** 按 hash 前缀模糊查重 */
    @RequiresApi(Build.VERSION_CODES.Q)
    private fun queryByHashPrefix(
        resolver: android.content.ContentResolver,
        relativePath: String,
        hashPrefix: String
    ): Pair<Uri, String>? {
        val pathVariants = listOf(relativePath, "$relativePath/")
        for (path in pathVariants) {
            val projection = arrayOf(MediaStore.Files.FileColumns._ID, MediaStore.Files.FileColumns.DISPLAY_NAME)
            val selection = "${MediaStore.Files.FileColumns.RELATIVE_PATH} = ? AND ${MediaStore.Files.FileColumns.DISPLAY_NAME} LIKE ? ESCAPE '\\'"
            val selArgs = arrayOf(path, "${hashPrefix}\\_%")
            resolver.query(
                MediaStore.Files.getContentUri("external"),
                projection, selection, selArgs, null
            )?.use { cursor ->
                if (cursor.moveToFirst()) {
                    val id = cursor.getLong(cursor.getColumnIndexOrThrow(MediaStore.Files.FileColumns._ID))
                    val realName = cursor.getString(cursor.getColumnIndexOrThrow(MediaStore.Files.FileColumns.DISPLAY_NAME))
                    val uri = Uri.withAppendedPath(MediaStore.Files.getContentUri("external"), id.toString())
                    return uri to realName
                }
            }
        }
        return null
    }

    /** 回读指定 MediaStore URI 的 DISPLAY_NAME（Files 表） */
    @RequiresApi(Build.VERSION_CODES.Q)
    private fun queryDisplayNameFromFile(resolver: android.content.ContentResolver, uri: Uri): String? {
        resolver.query(uri, arrayOf(MediaStore.Files.FileColumns.DISPLAY_NAME), null, null, null)?.use { cursor ->
            if (cursor.moveToFirst()) {
                return cursor.getString(0)
            }
        }
        return null
    }

    /** API 26-28：直接写入 /sdcard/Documents/ChatApp/（需 WRITE_EXTERNAL_STORAGE），已存在则跳过。 */
    private fun syncDirect(fileName: String, bytes: ByteArray): String? {
        return try {
            val dir = File(Environment.getExternalStorageDirectory(), SHARED_RELATIVE_PATH)
                .apply { mkdirs() }
            val target = File(dir, fileName)
            if (!target.exists()) target.writeBytes(bytes)
            target.absolutePath
        } catch (e: Exception) {
            null
        }
    }

    /** 兜底：回退到 files/ 目录，已存在则跳过。 */
    private fun syncLegacy(fileName: String, bytes: ByteArray): String? {
        return try {
            val dir = File(context.filesDir, "shared_files").apply { mkdirs() }
            val target = File(dir, fileName)
            if (!target.exists()) target.writeBytes(bytes)
            target.absolutePath
        } catch (e: Exception) {
            null
        }
    }

    /** 根据文件扩展名推断 MIME 类型 */
    private fun mimeTypeFromExt(fileName: String): String {
        val ext = fileName.substringAfterLast('.', "").lowercase()
        return when (ext) {
            "pdf" -> "application/pdf"
            "docx" -> "application/vnd.openxmlformats-officedocument.wordprocessingml.document"
            "xlsx" -> "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet"
            "pptx" -> "application/vnd.openxmlformats-officedocument.presentationml.presentation"
            "doc" -> "application/msword"
            "xls" -> "application/vnd.ms-excel"
            "ppt" -> "application/vnd.ms-powerpoint"
            "txt", "md", "markdown" -> "text/plain"
            "json" -> "application/json"
            "csv" -> "text/csv"
            "xml" -> "application/xml"
            "html", "htm" -> "text/html"
            "kt", "kts", "java", "py", "js", "ts", "tsx", "mjs" -> "text/plain"
            "c", "cpp", "h", "hpp", "go", "rs", "swift" -> "text/plain"
            else -> "application/octet-stream"
        }
    }

    private fun sha256Hex(bytes: ByteArray): String {
        val md = java.security.MessageDigest.getInstance("SHA-256")
        return md.digest(bytes).joinToString("") { "%02x".format(it) }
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
                    filePath = it.localFilePath,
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
