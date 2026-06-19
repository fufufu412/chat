package com.example.chat.core.message

import com.example.chat.core.memory.Message
import com.example.chat.ui.chat.ChatUiMessage
import com.example.chat.ui.chat.QuotedMessage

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
     * 创建用户 UI 消息（支持多图）
     */
    fun createUserUiMessage(
        text: String,
        imageUris: List<String> = emptyList(),
        quotedMessage: QuotedMessage?,
        hideTextInBubble: Boolean = false
    ): ChatUiMessage

    /**
     * 创建用户消息（用于记忆存储，支持多图）
     */
    fun createUserMessage(
        text: String,
        sessionId: String,
        imageUris: List<String> = emptyList(),
        quotedMessage: QuotedMessage?
    ): Message

    /**
     * 创建表情包用户 UI 消息
     */
    fun createEmojiUserUiMessage(
        stickerName: String,
        stickerDescription: String,
        emotionTags: List<String>,
        imageUri: String
    ): ChatUiMessage

    /**
     * 创建表情包用户消息（用于记忆存储）
     */
    fun createEmojiUserMessage(
        stickerName: String,
        stickerDescription: String,
        emotionTags: List<String>,
        sessionId: String
    ): Message

    /**
     * 处理图片 URI，转换为 Base64
     */
    suspend fun processImageToBase64(imageUri: String): Result<String>
}