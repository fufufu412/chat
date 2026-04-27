package com.example.chat.core.message

import com.example.chat.core.response.Response
import com.example.chat.ui.chat.ChatUiMessage

/**
 * 消息管理器接口
 * 职责：消息持久化、格式转换、句子分割
 */
interface MessageManager {
    // 消息持久化
    suspend fun saveMessage(message: ChatUiMessage, sessionId: String)

    // 格式转换
    fun messageFromResponse(response: Response, messageId: String): ChatUiMessage

    // 文本处理
    fun splitIntoSentences(text: String): List<String>

    // 会话时间戳更新
    suspend fun updateSessionTimestamp(sessionId: String, timestamp: Long)

    // 元数据提取
    fun extractMetadataFromJson(metadataJson: String?): Map<String, String>
}