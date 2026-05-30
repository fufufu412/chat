package com.example.chat.infra.file

import android.content.Context
import android.net.Uri
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * 纯文本/代码文件解析：直接按 UTF-8 读取，超阈值截断。
 */
object TextFileParser {
    suspend fun parse(context: Context, uri: Uri): ParsedFileContent = withContext(Dispatchers.IO) {
        val text = context.contentResolver.openInputStream(uri)?.use { input ->
            input.readBytes().toString(Charsets.UTF_8)
        } ?: throw IllegalStateException("无法读取文件内容")
        FileParser.truncate(text)
    }
}
