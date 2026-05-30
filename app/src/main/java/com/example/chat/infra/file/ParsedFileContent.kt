package com.example.chat.infra.file

/**
 * 文件解析结果
 * @param content 解析出的文本内容（可能已被截断）
 * @param isTruncated 是否因大小限制被截断
 */
data class ParsedFileContent(
    val content: String,
    val isTruncated: Boolean
)
