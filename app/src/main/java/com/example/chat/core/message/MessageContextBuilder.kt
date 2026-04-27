package com.example.chat.core.message

import android.net.Uri
import android.util.Base64
import android.util.Log
import com.example.chat.core.memory.Message
import com.example.chat.core.memory.MessageType
import com.example.chat.core.memory.Sender
import com.example.chat.ui.chat.ChatUiMessage
import com.example.chat.ui.chat.QuotedMessage
import java.util.UUID

/**
 * 消息上下文构建器
 * 职责：构建消息内容、处理引用消息、处理图片数据
 */
interface MessageContextBuilder {
    /**
     * 构建消息内容（包含引用消息）
     */
    fun buildMessageContent(text: String, quotedMessage: QuotedMessage?): String

    /**
     * 创建用户 UI 消息
     */
    fun createUserUiMessage(
        text: String,
        imageUri: String?,
        quotedMessage: QuotedMessage?,
        hideTextInBubble: Boolean = false
    ): ChatUiMessage

    /**
     * 创建用户消息（用于记忆存储）
     */
    fun createUserMessage(
        text: String,
        sessionId: String,
        imageUri: String?,
        quotedMessage: QuotedMessage?
    ): Message

    /**
     * 处理图片 URI，转换为 Base64
     */
    suspend fun processImageToBase64(imageUri: String): Result<String>
}