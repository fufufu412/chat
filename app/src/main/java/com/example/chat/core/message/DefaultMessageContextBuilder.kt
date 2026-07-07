package com.example.chat.core.message

import android.content.Context
import android.net.Uri
import android.util.Base64
import android.util.Log
import com.example.chat.core.memory.Message
import com.example.chat.core.memory.MessageType
import com.example.chat.core.memory.Sender
import com.example.chat.ui.chat.ChatUiMessage
import com.example.chat.ui.chat.QuotedMessage
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton
import androidx.core.net.toUri

/**
 * 消息上下文构建器默认实现
 */
@Singleton
class DefaultMessageContextBuilder @Inject constructor(
    private val context: Context
) : MessageContextBuilder {

    companion object {
        private const val TAG = "MessageContextBuilder"
    }

    /**
     * 构建消息内容（包含引用消息）
     * 格式：「引用者: 引用内容」\n实际消息
     */
    override fun buildMessageContent(text: String, quotedMessage: QuotedMessage?): String {
        return if (quotedMessage != null) {
            "「${quotedMessage.sender}: ${quotedMessage.content}」\n$text"
        } else {
            text
        }
    }

    /**
     * 创建用户 UI 消息（支持多图）
     */
    override fun createUserUiMessage(
        text: String,
        imageUris: List<String>,
        quotedMessage: QuotedMessage?,
        hideTextInBubble: Boolean
    ): ChatUiMessage {
        // 不再将引用内容合并到消息文本中，而是单独存储
        // 多图时，取第一张图片作为主图显示，其他图片存储在 imageUris 列表中
        return ChatUiMessage(
            id = UUID.randomUUID().toString(),
            sender = Sender.USER,
            type = if (imageUris.isNotEmpty()) "IMAGE" else "TEXT",
            content = text,  // 只保存用户输入的文本
            timestamp = System.currentTimeMillis(),
            localImageUri = imageUris.firstOrNull(),  // 第一张图片用于显示
            imageUris = imageUris,  // 所有图片URI列表
            hideTextInBubble = hideTextInBubble,
            quotedMessage = quotedMessage  // 引用消息单独存储
        )
    }

    /**
     * 创建用户消息（用于记忆存储，支持多图）
     */
    override fun createUserMessage(
        text: String,
        sessionId: String,
        imageUris: List<String>,
        quotedMessage: QuotedMessage?
    ): Message {
        val messageContent = buildMessageContent(text, quotedMessage)

        return Message(
            id = UUID.randomUUID().toString(),
            sessionId = sessionId,
            sender = Sender.USER,
            type = if (imageUris.isNotEmpty()) MessageType.IMAGE else MessageType.TEXT,
            content = messageContent,
            timestamp = System.currentTimeMillis()
        )
    }

    /**
     * 创建表情包用户 UI 消息
     */
    override fun createEmojiUserUiMessage(
        stickerName: String,
        stickerDescription: String,
        emotionTags: List<String>,
        imageUri: String
    ): ChatUiMessage {
        return ChatUiMessage(
            id = UUID.randomUUID().toString(),
            sender = Sender.USER,
            type = "EMOJI",
            content = stickerName,
            timestamp = System.currentTimeMillis(),
            localImageUri = imageUri,
            hideTextInBubble = true
        )
    }

    /**
     * 创建表情包用户消息（用于记忆存储）
     */
    override fun createEmojiUserMessage(
        stickerName: String,
        stickerDescription: String,
        emotionTags: List<String>,
        sessionId: String
    ): Message {
        val emotionTagsStr = emotionTags.joinToString("、")
        val content = "[用户发送了表情包: $stickerName]\n描述：$stickerDescription\n情绪标签：$emotionTagsStr"

        return Message(
            id = UUID.randomUUID().toString(),
            sessionId = sessionId,
            sender = Sender.USER,
            type = MessageType.EMOJI,
            content = content,
            timestamp = System.currentTimeMillis(),
            metadata = mapOf(
                "emojiStickerName" to stickerName,
                "emojiStickerDescription" to stickerDescription,
                "emojiEmotionTags" to emotionTags
            )
        )
    }

    /**
     * 处理图片 URI，转换为 Base64
     */
    override suspend fun processImageToBase64(imageUri: String): Result<String> {
        return try {
            val parsedUri = imageUri.toUri()
            val inputStream = context.contentResolver.openInputStream(parsedUri)
            val bytes = inputStream?.readBytes()
            inputStream?.close()

            if (bytes != null) {
                val base64 = Base64.encodeToString(bytes, Base64.NO_WRAP)
                Result.success(base64)
            } else {
                Result.failure(Exception("Failed to read image bytes"))
            }
        } catch (e: Exception) {
            Log.e(TAG, "Failed to process image URI: ${e.message}")
            Result.failure(e)
        }
    }
}