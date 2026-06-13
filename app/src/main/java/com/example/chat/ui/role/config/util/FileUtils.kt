package com.example.chat.ui.role.config.util

import android.content.Context
import android.net.Uri
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.util.UUID

/**
 * 将 Uri 指向的文件复制到内部存储
 * @return 复制后的本地文件绝对路径，失败返回 null
 */
suspend fun copyUriToInternalStorage(context: Context, uri: Uri, subDir: String): String? {
    return try {
        val inputStream = context.contentResolver.openInputStream(uri) ?: return null
        val dir = File(context.filesDir, subDir)
        if (!dir.exists()) dir.mkdirs()
        val file = File(dir, "${UUID.randomUUID()}.jpg")
        withContext(Dispatchers.IO) {
            file.outputStream().use { out -> inputStream.use { it.copyTo(out) } }
        }
        file.absolutePath
    } catch (_: Exception) {
        null
    }
}
