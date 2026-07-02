package com.example.chat.infra.cli.tools

import android.content.Context
import android.net.Uri
import android.os.Environment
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
import java.io.IOException
import androidx.core.net.toUri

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
        private const val MAX_FILENAME_LEN = 200          // 单段文件名最大字符数
        private const val MAX_NAME_RETRIES = 5            // 同名冲突重试次数

        // 文件名白名单：字母数字、中文、点号、下划线、短横线、空格
        private val FILENAME_WHITELIST = Regex("[^A-Za-z0-9._\\-\\u4e00-\\u9fa5 ]")

        /**
         * readFile 支持的文本/配置文件扩展名。
         *
         * 与 [com.example.chat.infra.file.FileParser.TEXT_TYPES] 对齐（避免 createFile 与
         * readFile 对「哪些是文本」的定义不一致），并补充用户场景中常见的配置/数据/脚本格式：
         * - 数据/结构化文本：json / csv / tsv / xml / yaml / yml
         * - 配置：properties / ini / conf
         * - 日志/脚本/查询：log / sh / sql
         * - 样式/标记：css
         *
         * 二进制格式（pdf / docx / xlsx / pptx / 图片等）仍不在此列，由 OfficeFileParser / PdfFileParser 单独处理。
         */
        val READABLE_TEXT_EXTS: Set<String> = setOf(
            // 通用文本 / 文档
            "txt", "text", "md", "markdown", "log",
            // 标记 / 样式
            "html", "htm", "xml", "css",
            // 数据 / 配置
            "json", "csv", "tsv", "yaml", "yml", "properties", "ini", "conf",
            // 代码 / 脚本 / 查询
            "kt", "kts", "java", "py", "js", "mjs", "ts", "tsx", "jsx",
            "c", "cpp", "h", "hpp", "go", "rs", "swift", "sh", "sql"
        )
    }

    @EntryPoint
    @InstallIn(SingletonComponent::class)
    interface FileToolEntryPoint {
        fun roleManager(): RoleManager
        fun fileReadConfig(): com.example.chat.infra.file.FileReadConfig
    }

    private val roleManager: RoleManager by lazy {
        EntryPointAccessors.fromApplication(
            context.applicationContext,
            FileToolEntryPoint::class.java
        ).roleManager()
    }

    private val fileReadConfig: com.example.chat.infra.file.FileReadConfig by lazy {
        EntryPointAccessors.fromApplication(
            context.applicationContext,
            FileToolEntryPoint::class.java
        ).fileReadConfig()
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
        // 1) 文件名加固：basename + 白名单 + 截断 + 去首尾点
        val sanitized = sanitizeFileName(fileName)
        if (sanitized.isBlank()) {
            return@withContext CreateFileResult.failure("错误：文件名非法")
        }

        // 2) 扩展名白名单（与 readFile/FileParser 对齐，避免「写得进读不出」）
        val ext = sanitized.substringAfterLast('.', "").lowercase()
        if (ext.isEmpty() || !FileParser.isSupported(ext)) {
            return@withContext CreateFileResult.failure("错误：不支持的文件类型 - ${ext.ifEmpty { "无扩展名" }}")
        }

        // 3) 大小校验：UTF-8 单字符最多 4 字节，先走快速通道避免编码
        //    超过快速通道阈值才真编码一次（同时复用 bytes 用于写入与 fileSize）
        val bytes: ByteArray = if (content.length.toLong() * 4L < MAX_FILE_SIZE) {
            content.toByteArray(Charsets.UTF_8)
        } else {
            val encoded = content.toByteArray(Charsets.UTF_8)
            if (encoded.size > MAX_FILE_SIZE) {
                return@withContext CreateFileResult.failure("错误：文件内容超过 5MB 限制，请精简内容")
            }
            encoded
        }

        // 4) 按当前角色分目录归属
        val roleId = roleManager.getActiveRole()?.id ?: RoleFileStore.DEFAULT_ROLE_ID
        val dir = RoleFileStore.createdFileDir(context.filesDir, roleId)

        // 5) 解决同名冲突：基础名 = "{ts}_{sanitized}"，冲突时追加随机短码
        val timestamp = System.currentTimeMillis()
        val baseName = "${timestamp}_$sanitized"
        val target = resolveUniquePath(dir, baseName)
            ?: return@withContext CreateFileResult.failure("错误：文件名冲突，写入失败")

        // 6) 原子写入：先写 .tmp 再 rename，半截文件不会被 readFile 看到
        val tmp = File(dir, "${target.name}.tmp")
        try {
            tmp.writeBytes(bytes)
            if (!tmp.renameTo(target)) {
                tmp.delete()
                return@withContext CreateFileResult.failure("错误：文件保存失败")
            }
        } catch (e: IOException) {
            tmp.delete()
            return@withContext CreateFileResult.failure("错误：文件写入异常 - ${e.message}")
        }

        CreateFileResult(
            userMessage = "文件已保存：$sanitized",
            filePath = target.absolutePath,
            fileName = sanitized,
            fileType = ext,                       // 以实际扩展名为准，忽略 LLM 传入的不一致值
            fileSize = bytes.size.toLong()        // 复用已知大小，省一次 stat
        )
    }

    /**
     * 解析 readFile 的入参路径为本地 [File]。
     *
     * 协议支持:
     *  - 绝对路径 → 原样返回
     *  - `files://<relative>` → 解析为 `File(filesDir, <relative>)`,用于读回 ObservationEnricher
     *    协议化时落盘的产物文件
     *  - 其他 scheme(`http://`/`https://`/`ftp://`)已在上游被拒绝,这里兜底 null
     *
     * 防御:
     *  - 拒绝空相对路径
     *  - 拒绝以 `/` 开头的相对路径(避免 `files:///etc/passwd` 这类越界)
     *  - 拒绝含 `..` 的相对路径(让下游的 filesRoot 白名单校验彻底兜底)
     *
     * @return 解析后的 [File];协议非法或路径越界时返回 null(由调用方报错)
     */
    internal fun resolveLocalFile(rawPath: String): File? {
        val prefix = "files://"
        if (!rawPath.startsWith(prefix, ignoreCase = true)) {
            // 非协议路径:作为绝对/相对路径直接交给 File()
            return File(rawPath)
        }
        val relative = rawPath.substring(prefix.length)
        if (relative.isBlank() || relative.startsWith("/")) return null
        if (relative.contains("..")) return null
        return File(context.filesDir, relative)
    }

    /**
     * 文件名清洗：
     * 1. 取 basename，剥离任何路径片段（防 `..`/`/` 穿越）
     * 2. 白名单过滤：只保留字母数字、中文、点号、下划线、短横线、空格
     * 3. 去掉首尾的点号与空格（避免隐藏文件 / Windows 保留名问题）
     * 4. 截断到 [MAX_FILENAME_LEN] 字符，保留扩展名
     *
     * 标记 internal 以便单测访问，不属于公开 API。
     */
    internal fun sanitizeFileName(name: String): String {
        // 1) basename：File.name 自动取最后一段，无论分隔符是 / 还是 \
        val base = File(name.replace('\\', '/')).name

        // 2) 白名单
        val filtered = base.replace(FILENAME_WHITELIST, "")

        // 3) 去首尾点号与空格
        val trimmed = filtered.trim().trim('.')
        if (trimmed.isEmpty()) return ""

        // 4) 截断（保留扩展名）
        return if (trimmed.length <= MAX_FILENAME_LEN) {
            trimmed
        } else {
            val dot = trimmed.lastIndexOf('.')
            if (dot <= 0 || dot < trimmed.length - 10) {
                // 无扩展名 或 扩展名过长（视为伪扩展名）：直接截断
                trimmed.substring(0, MAX_FILENAME_LEN)
            } else {
                val ext = trimmed.substring(dot)               // 含点号
                val stemMax = MAX_FILENAME_LEN - ext.length
                trimmed.substring(0, stemMax.coerceAtLeast(1)) + ext
            }
        }
    }

    /**
     * 同名冲突解决：若 [baseName] 已存在，在 stem 后追加 4 位随机短码（如 note_a3f1.md），
     * 最多重试 [MAX_NAME_RETRIES] 次。返回最终可用的目标 File；超过重试次数返回 null。
     */
    private fun resolveUniquePath(dir: File, baseName: String): File? {
        val target = File(dir, baseName)
        if (!target.exists()) return target

        val dot = baseName.lastIndexOf('.')
        val stem = if (dot > 0) baseName.substring(0, dot) else baseName
        val ext = if (dot > 0) baseName.substring(dot) else ""

        repeat(MAX_NAME_RETRIES) {
            val suffix = "%04x".format((Math.random() * 0xFFFF).toInt())
            val candidate = File(dir, "${stem}_$suffix$ext")
            if (!candidate.exists()) return candidate
        }
        return null
    }

    @ToolMethod(
        name = "readFile",
        title = "读取文件",
        description = """读取并解析本地文件内容。支持纯文本、配置、数据与代码文件，包括：
- 通用文本/文档：txt、md、log、html、css、xml
- 数据/配置：json、csv、tsv、yaml、yml、properties、ini、conf
- 代码/脚本/查询：kt、java、py、js、ts、jsx、tsx、c、cpp、h、hpp、go、rs、swift、sh、sql

二进制格式（pdf / docx / xlsx / pptx / 图片等）不支持读取。

大文件读取建议：使用 startLine / endLine / maxLines 参数分块读取，避免单次返回吃光上下文窗口。
例如 10000 行的日志文件：readFile(path, startLine=1, maxLines=500) 先读头 500 行，
观察内容后再 readFile(path, startLine=501, maxLines=500) 读下一段。

支持的路径形式:
- 绝对路径（如 /data/.../files/notes.md）：直接读取
- files:// 相对路径（如 files://scripts-output/script_weather_xxx.txt）：自动解析为 filesDir 下的文件，
  可直接用于读回 <output path="files://..."> 协议标签里指代的产物
- 不支持 http/https/ftp 等网络路径"""
    )
    suspend fun readFile(
        @ToolParam("filePath", description = "文件的完整路径。支持绝对路径或 files:// 相对路径（如 files://scripts-output/xxx.txt，会解析为 filesDir 下的文件）") filePath: String,
        @ToolParam("startLine", description = "起始行号（1-based，含），默认 1", defaultValue = "1") startLine: Int = 1,
        @ToolParam("endLine", description = "结束行号（1-based，含），默认到文件末尾", defaultValue = "-1") endLine: Int = -1,
        @ToolParam("maxLines", description = "本块最多返回多少行（防止 LLM 误传巨大范围），默认 500", defaultValue = "500") maxLines: Int = 500
    ): String = withContext(Dispatchers.IO) {
        // 校验：仅支持本地文件路径，不支持 URL/网络路径
        if (filePath.startsWith("http://", ignoreCase = true) ||
            filePath.startsWith("https://", ignoreCase = true) ||
            filePath.startsWith("ftp://", ignoreCase = true)
        ) {
            return@withContext "错误：readFile 仅支持读取本地文件，不支持网络路径 - $filePath"
        }

        // files:// 协议解析：把 ObservationEnricher 写入上下文的相对路径转成本地文件
        // 协议：files://<filesDir-relative-path> → File(filesDir, <relative-path>)
        // 这是闭环 ObservationEnricher → LLM → readFile 的关键一步
        val resolved = resolveLocalFile(filePath)
            ?: return@withContext "错误：files:// 路径非法 - $filePath"
        val file = resolved

        if (!file.exists()) {
            // 兜底：路径可能来自 content:// URI 的路径部分（如 /external/downloads/123）
            // LLM 在同一对话中可能沿用之前记忆的 content URI 路径而非真实文件路径。
            val contentUri = resolveContentUri(filePath)
            if (contentUri != null) {
                return@withContext readContentUri(contentUri, filePath, startLine, endLine, maxLines)
            }
            return@withContext "错误：文件不存在 - $filePath"
        }

        // 越界检查：仅允许读应用私有目录或共享上传目录下的文件，防止 LLM 把任意系统路径喂进来
        // 合法路径：
        //   - filesDir（createFile / RoleFileStore + scripts-output 产物）
        //   - cacheDir（历史用户附件缓存，旧版本上传路径）
        //   - /sdcard/Documents/ChatApp/（共享上传目录，Termux/Shizuku 均可访问）
        val canonical = try {
            file.canonicalPath
        } catch (e: IOException) {
            return@withContext "错误：路径解析失败 - ${e.message}"
        }
        val filesRoot = context.filesDir.canonicalPath
        val cacheRoot = context.cacheDir.canonicalPath
        val sharedRoot = try {
            File(Environment.getExternalStorageDirectory(), "Documents/ChatApp").canonicalPath
        } catch (e: Exception) { null }
        val isAllowed = canonical.startsWith(filesRoot) ||
            canonical.startsWith(cacheRoot) ||
            (sharedRoot != null && canonical.startsWith(sharedRoot))
        if (!isAllowed) {
            return@withContext "错误：拒绝读取应用私有目录或共享上传目录之外的文件"
        }

        val ext = file.extension.lowercase()
        if (ext !in READABLE_TEXT_EXTS) {
            return@withContext "错误：readFile 仅支持文本和代码文件，不支持 $ext 格式"
        }

        try {
            val uri = Uri.fromFile(file)
            val parsed = FileParser.parse(context, uri, ext)
            val cfg = fileReadConfig

            // 按行窗口切分（startLine / endLine / maxLines），所有支持的文件类型均为文本
            val effectiveMaxLines = if (maxLines <= 0) cfg.maxLinesPerChunk else maxLines.coerceAtMost(cfg.maxLinesPerChunk)
            val s = if (startLine < 1) 1 else startLine
            val e = if (endLine < 0) Int.MAX_VALUE else endLine
            val result = FileParser.truncateByLines(
                content = parsed.content,
                startLine = s,
                endLine = e,
                maxLines = effectiveMaxLines,
                truncateChars = cfg.maxChunkChars
            )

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

    // ========== content:// URI 兜底解析 ==========

    /** 将类似 `/external/downloads/123` 的路径还原为 `content://media/external/downloads/123`。 */
    private fun resolveContentUri(path: String): Uri? {
        // 匹配 /external/<collection>/<id> 模式，这是 content://media 的 URI 路径部分
        if (path.startsWith("/external/")) {
            val uri = "content://media$path".toUri()
            // 快速验证：尝试通过 ContentResolver 获取 type
            val mimeType = try {
                context.contentResolver.getType(uri)
            } catch (e: Exception) { null }
            if (mimeType != null) return uri
        }
        return null
    }

    /** 通过 ContentResolver 读取 content:// URI 指向的文件。 */
    private suspend fun readContentUri(
        contentUri: Uri,
        originalPath: String,
        startLine: Int,
        endLine: Int,
        maxLines: Int
    ): String = withContext(Dispatchers.IO) {
        // 从 ContentResolver 获取 MIME type 和 displayName 以推断扩展名
        val mimeType = context.contentResolver.getType(contentUri) ?: "application/octet-stream"
        val ext = mimeToExt(mimeType)
        if (ext !in READABLE_TEXT_EXTS) {
            return@withContext "错误：readFile 仅支持文本和代码文件，不支持 $ext 格式（MIME: $mimeType）"
        }
        try {
            val parsed = FileParser.parse(context, contentUri, ext)
            val cfg = fileReadConfig
            val effectiveMaxLines = if (maxLines <= 0) cfg.maxLinesPerChunk else maxLines.coerceAtMost(cfg.maxLinesPerChunk)
            val s = if (startLine < 1) 1 else startLine
            val e = if (endLine < 0) Int.MAX_VALUE else endLine
            val result = FileParser.truncateByLines(
                content = parsed.content,
                startLine = s,
                endLine = e,
                maxLines = effectiveMaxLines,
                truncateChars = cfg.maxChunkChars
            )
            FileParser.formatFileForLLM(
                fileName = contentUri.lastPathSegment ?: "file",
                fileType = ext,
                fileSizeBytes = parsed.content.length.toLong(),
                parsedContent = result.content,
                isTruncated = result.isTruncated
            )
        } catch (e: Exception) {
            "错误：通过 content URI 读取失败 - ${e.message}"
        }
    }

    /** 简单 MIME → 扩展名映射（覆盖常见文档类型）。 */
    private fun mimeToExt(mime: String): String = when {
        mime.contains("text/plain") -> "txt"
        mime.contains("text/markdown") || mime.contains("text/x-markdown") -> "md"
        mime.contains("text/html") -> "html"
        mime.contains("text/css") -> "css"
        mime.contains("text/xml") || mime.contains("application/xml") -> "xml"
        mime.contains("text/csv") || mime.contains("application/csv") -> "csv"
        mime.contains("text/yaml") || mime.contains("application/yaml") || mime.contains("application/x-yaml") -> "yaml"
        mime.contains("text/x-shellscript") || mime.contains("application/x-sh") || mime.contains("text/x-sh") -> "sh"
        mime.contains("application/sql") -> "sql"
        mime.contains("json") -> "json"
        mime.contains("csv") -> "csv"
        mime.contains("pdf") -> "pdf"
        mime.contains("wordprocessingml") || mime.contains("msword") -> "docx"
        mime.contains("spreadsheetml") || mime.contains("excel") -> "xlsx"
        mime.contains("presentationml") || mime.contains("powerpoint") -> "pptx"
        mime.contains("xml") -> "xml"
        mime.contains("kotlin") || mime.contains("x-kotlin") -> "kt"
        mime.contains("java") -> "java"
        mime.contains("python") || mime.contains("x-python") -> "py"
        mime.contains("javascript") -> "js"
        mime.contains("typescript") -> "ts"
        else -> "txt"
    }
}
