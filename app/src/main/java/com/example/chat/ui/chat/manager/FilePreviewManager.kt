package com.example.chat.ui.chat.manager

import android.content.Context
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.content.ContentValues
import android.provider.MediaStore
import android.provider.OpenableColumns
import androidx.annotation.RequiresApi
import com.example.chat.infra.file.FileParser
import com.example.chat.ui.chat.model.ParseState
import com.example.chat.ui.chat.model.PendingFile
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File
import java.security.MessageDigest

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

        /** 文件名中哈希前缀的字符数（取 SHA-256 前 N 位） */
        private const val HASH_NAME_LENGTH = 12

        /** 匹配系统自动追加的重名标记，如 ` (1)`, ` (2)` 等（紧在扩展名前） */
        private val DUPLICATE_MARKER_REGEX = Regex("""\s*\(\d+\)(?=\.[^.]+$)""")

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
     * 校验并把 URI 复制到共享存储 /sdcard/Documents/ChatApp/，创建 PENDING 的 PendingFile。
     *
     * 文件名 = SHA-256 哈希前 12 位 + 原始文件名，保证：
     * - 同一文件重复上传自动去重（同名覆盖）
     * - 路径确定，LLM 始终拿到真实路径
     *
     * Android 10+（API 29+）：使用 MediaStore 写入，无需额外权限
     * Android 9-（API 26-28）：直接写入，需 WRITE_EXTERNAL_STORAGE（manifest 已声明）
     *   若权限不足则兜底回退到 cacheDir/files/（原行为）
     *
     * 共享路径可供 Termux（~/storage/shared/Documents/ChatApp/）和
     * ShellTool/Shizuku（/sdcard/Documents/ChatApp/）直接访问。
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
        // 对原始文件名归一化：去掉哈希前缀 + 去掉系统重名标记 (1)
        val displayName = name.replace(DUPLICATE_MARKER_REGEX, "")
        val (localUri, localPath) = copyToLocal(uri, displayName)
            ?: return@withContext AddResult.CopyFailed
        val pending = PendingFile(
            uri = localUri,
            localFilePath = localPath,
            fileName = displayName,  // 存归一化后的名，LLM 看到的文件名更干净
            fileType = ext,
            fileSize = size,
            parseState = ParseState.PENDING
        )
        _files.add(pending)
        AddResult.Added(pending)
    }

    /**
     * 读取文件内容 → 计算 SHA-256 哈希 → 以哈希前缀命名 → 写入目标目录。
     *
     * 同一内容即使多次上传也只会产生同一文件名，天然去重且路径确定。
     * 兼容场景：第二次上传时 name 可能已含哈希前缀（MediaStore DISPLAY_NAME 回读），
     * 会先剥离再拼接，防止堆叠成 hash_hash_原名。
     */
    private fun copyToLocal(uri: Uri, name: String): Pair<Uri, String>? {
        val bytes = try {
            context.contentResolver.openInputStream(uri)?.use { it.readBytes() }
        } catch (e: Exception) { null } ?: return null
        val hash = sha256Hex(bytes).take(HASH_NAME_LENGTH)
        // 剥离 name 中已存在的所有哈希前缀（兼容二次上传 MediaStore DISPLAY_NAME 回读），
        // 使用 (?:...)+ 量词防止任何堆叠场景。
        val cleanName = name.replace(Regex("^(?:[0-9a-f]{12}_)+"), "")
        val fileName = "${hash}_$cleanName"
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            copyToLocalViaMediaStore(fileName, bytes)
        } else {
            copyToLocalDirect(fileName, bytes) ?: copyToLocalLegacy(fileName, bytes)
        }
    }

    /**
     * API 29+：通过 MediaStore 写入共享存储。
     * 文件最终在 /storage/emulated/0/Documents/ChatApp/{hash}_{name}。
     * 已存在同名文件时直接复用（去重）。
     */
    @RequiresApi(Build.VERSION_CODES.Q)
    private fun copyToLocalViaMediaStore(fileName: String, bytes: ByteArray): Pair<Uri, String>? {
        val relativePath = "${Environment.DIRECTORY_DOCUMENTS}/ChatApp"
        val resolver = context.contentResolver
        val hashPrefix = fileName.substringBefore("_", "")

        // 1. 精确查重：同路径 + 同名文件已存在则直接复用
        queryExistingDownload(resolver, relativePath, fileName)?.let { uri ->
            val realPath = "${Environment.getExternalStorageDirectory()}/$relativePath/$fileName"
            return uri to realPath
        }

        // 2. 模糊查重：同一 hash 的文件之前可能被系统自动重命名为 (1)、(2) 等，
        //    这种情况下直接复用已有文件，避免继续产生新的重复文件。
        if (hashPrefix.isNotEmpty()) {
            queryExistingByHashPrefix(resolver, relativePath, hashPrefix)?.let { (uri, realName) ->
                val realPath = "${Environment.getExternalStorageDirectory()}/$relativePath/$realName"
                return uri to realPath
            }
        }

        val values = ContentValues().apply {
            put(MediaStore.Downloads.DISPLAY_NAME, fileName)
            put(MediaStore.Downloads.RELATIVE_PATH, relativePath)
            put(MediaStore.Downloads.IS_PENDING, 1)
        }
        val itemUri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
            ?: return null

        try {
            resolver.openOutputStream(itemUri)?.use { it.write(bytes) }
                ?: run { resolver.delete(itemUri, null, null); return null }
        } catch (e: Exception) {
            resolver.delete(itemUri, null, null)
            return null
        }

        values.clear()
        values.put(MediaStore.Downloads.IS_PENDING, 0)
        resolver.update(itemUri, values, null, null)

        // 3. 回读 MediaStore 实际写入的 DISPLAY_NAME。如果系统因重名自动加了 (1) 后缀，
        //    说明并发/残留等原因导致精确/模糊查重都漏掉了已有文件；删除新写入的重复项，
        //    并复用已存在的同名文件，保证目录里始终只有一个目标文件。
        val actualName = queryDisplayName(resolver, itemUri)
        if (actualName != null && actualName != fileName) {
            resolver.delete(itemUri, null, null)
            queryExistingDownload(resolver, relativePath, fileName)?.let { uri ->
                return uri to "${Environment.getExternalStorageDirectory()}/$relativePath/$fileName"
            }
            if (hashPrefix.isNotEmpty()) {
                queryExistingByHashPrefix(resolver, relativePath, hashPrefix)?.let { (uri, realName) ->
                    return uri to "${Environment.getExternalStorageDirectory()}/$relativePath/$realName"
                }
            }
            return null
        }

        val realPath = "${Environment.getExternalStorageDirectory()}/$relativePath/$fileName"
        return itemUri to realPath
    }

    /** 查询 MediaStore 中是否已存在同名文件，返回其 content URI。 */
    @RequiresApi(Build.VERSION_CODES.Q)
    private fun queryExistingDownload(
        resolver: android.content.ContentResolver,
        relativePath: String,
        fileName: String
    ): Uri? {
        val projection = arrayOf(MediaStore.Downloads._ID)
        val selection = "${MediaStore.Downloads.RELATIVE_PATH} = ? AND ${MediaStore.Downloads.DISPLAY_NAME} = ?"
        val selArgs = arrayOf(relativePath, fileName)
        resolver.query(
            MediaStore.Downloads.EXTERNAL_CONTENT_URI,
            projection, selection, selArgs, null
        )?.use { cursor ->
            if (cursor.moveToFirst()) {
                val id = cursor.getLong(0)
                return Uri.withAppendedPath(
                    MediaStore.Downloads.EXTERNAL_CONTENT_URI,
                    id.toString()
                )
            }
        }
        return null
    }

    /**
     * 按 hash 前缀模糊查重。
     *
     * 同一内容的文件被系统自动重命名为 `hash_xxx (1).pdf`、`hash_xxx (2).pdf` 后，
     * 精确查询会失败；通过 `DISPLAY_NAME LIKE 'hash_\_%'` 可以找回这些历史残留文件并复用。
     */
    @RequiresApi(Build.VERSION_CODES.Q)
    private fun queryExistingByHashPrefix(
        resolver: android.content.ContentResolver,
        relativePath: String,
        hashPrefix: String
    ): Pair<Uri, String>? {
        val projection = arrayOf(MediaStore.Downloads._ID, MediaStore.Downloads.DISPLAY_NAME)
        // 下划线在 LIKE 中是通配符，用 ESCAPE 转义为字面量下划线
        val selection = "${MediaStore.Downloads.RELATIVE_PATH} = ? AND ${MediaStore.Downloads.DISPLAY_NAME} LIKE ? ESCAPE '\\'"
        val selArgs = arrayOf(relativePath, "${hashPrefix}\\_%")
        resolver.query(
            MediaStore.Downloads.EXTERNAL_CONTENT_URI,
            projection, selection, selArgs, null
        )?.use { cursor ->
            if (cursor.moveToFirst()) {
                val idIdx = cursor.getColumnIndexOrThrow(MediaStore.Downloads._ID)
                val nameIdx = cursor.getColumnIndexOrThrow(MediaStore.Downloads.DISPLAY_NAME)
                val id = cursor.getLong(idIdx)
                val realName = cursor.getString(nameIdx) ?: return null
                return Uri.withAppendedPath(
                    MediaStore.Downloads.EXTERNAL_CONTENT_URI,
                    id.toString()
                ) to realName
            }
        }
        return null
    }

    /** 回读指定 MediaStore URI 的 DISPLAY_NAME。 */
    @RequiresApi(Build.VERSION_CODES.Q)
    private fun queryDisplayName(resolver: android.content.ContentResolver, uri: Uri): String? {
        resolver.query(uri, arrayOf(MediaStore.Downloads.DISPLAY_NAME), null, null, null)?.use { cursor ->
            if (cursor.moveToFirst()) {
                return cursor.getString(0)
            }
        }
        return null
    }

    /** API 26-28：直接写入 /sdcard/Documents/ChatApp/（需 WRITE_EXTERNAL_STORAGE），已存在则跳过。 */
    private fun copyToLocalDirect(fileName: String, bytes: ByteArray): Pair<Uri, String>? {
        return try {
            val dir = File(Environment.getExternalStorageDirectory(), SHARED_RELATIVE_PATH)
                .apply { mkdirs() }
            val target = File(dir, fileName)
            if (!target.exists()) target.writeBytes(bytes)
            Uri.fromFile(target) to target.absolutePath
        } catch (e: Exception) {
            null
        }
    }

    /** 兜底：回退到 cacheDir/files/，已存在则跳过。 */
    private fun copyToLocalLegacy(fileName: String, bytes: ByteArray): Pair<Uri, String>? {
        return try {
            val dir = File(context.cacheDir, "files").apply { mkdirs() }
            val target = File(dir, fileName)
            if (!target.exists()) target.writeBytes(bytes)
            Uri.fromFile(target) to target.absolutePath
        } catch (e: Exception) {
            null
        }
    }

    private fun sha256Hex(bytes: ByteArray): String {
        val md = MessageDigest.getInstance("SHA-256")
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
