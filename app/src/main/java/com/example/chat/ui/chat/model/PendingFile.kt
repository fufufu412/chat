package com.example.chat.ui.chat.model

import android.net.Uri

/**
 * 待发送的本地文件
 */
data class PendingFile(
    val uri: Uri,                    // 复制到本地后的 file:// URI
    val localFilePath: String? = null, // 共享存储上的真实路径（供 Termux/Shizuku 等外部工具使用）
    val fileName: String,            // 文件名（含扩展名）
    val fileType: String,            // 扩展名（小写，无点）
    val fileSize: Long,              // 文件大小（字节）
    val parseState: ParseState = ParseState.PENDING,
    val parsedContent: String? = null,   // 解析后的完整（或截断后）文本
    val contentPreview: String? = null,  // 内容预览（前 500 字符）
    val isTruncated: Boolean = false,    // 是否因大小限制被截断
    val error: String? = null            // 解析失败时的错误信息
)

/**
 * 文件解析状态
 */
enum class ParseState {
    PENDING,   // 待解析（刚选择）
    PARSING,   // 正在解析
    SUCCESS,   // 解析成功
    FAILED     // 解析失败
}
