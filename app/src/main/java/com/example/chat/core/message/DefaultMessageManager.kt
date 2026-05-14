package com.example.chat.core.message

import android.util.Log
import com.example.chat.core.memory.Sender
import com.example.chat.core.response.Response
import com.example.chat.infra.storage.MessageDao
import com.example.chat.infra.storage.MessageEntity
import com.example.chat.infra.storage.SessionDao
import com.example.chat.ui.chat.ChatUiMessage
import com.example.chat.ui.chat.VoiceCallMetadata
import com.google.gson.Gson
import javax.inject.Inject
import javax.inject.Singleton

/**
 * 消息管理器默认实现
 */
@Singleton
class DefaultMessageManager @Inject constructor(
    private val messageDao: MessageDao,
    private val sessionDao: SessionDao,
    private val gson: Gson
) : MessageManager {

    companion object {
        private const val TAG = "MessageManager"
    }

    override suspend fun saveMessage(message: ChatUiMessage, sessionId: String) {
        if (sessionId.isEmpty()) {
            Log.w(TAG, "Session not initialized, skipping message save")
            return
        }
        try {
            val metadataMap = mutableMapOf<String, String>()
            if (message.imageUrl != null) {
                metadataMap["imageUrl"] = message.imageUrl
            }
            if (message.localImageUri != null) {
                metadataMap["localImageUri"] = message.localImageUri
            }
            // 保存所有图片 URI 列表（多图支持）
            if (message.imageUris.isNotEmpty()) {
                metadataMap["imageUris"] = gson.toJson(message.imageUris)
            }
            if (message.hideTextInBubble) {
                metadataMap["hideTextInBubble"] = "true"
            }
            // 保存 logMessageId 用于日志关联
            if (!message.logMessageId.isNullOrBlank()) {
                metadataMap["logMessageId"] = message.logMessageId
            }
            // 保存引用消息信息
            message.quotedMessage?.let { quoted ->
                metadataMap["quotedMessageId"] = quoted.messageId
                metadataMap["quotedSender"] = quoted.sender
                metadataMap["quotedContent"] = quoted.content
                metadataMap["quotedIsImage"] = if (quoted.isImage) "true" else "false"
                quoted.imageUrl?.let { metadataMap["quotedImageUrl"] = it }
                quoted.imageBase64?.let { metadataMap["quotedImageBase64"] = it }
            }
            // 保存语音通话元数据
            message.voiceCallMetadata?.let { callMeta ->
                metadataMap["voiceCallDuration"] = callMeta.durationSeconds.toString()
                metadataMap["voiceCallStatus"] = callMeta.status.name
                metadataMap["voiceCallCaller"] = callMeta.caller.name
            }
            // 保存 TTS 音频信息
            if (message.audioFilePath != null) {
                metadataMap["audioFilePath"] = message.audioFilePath
            }
            if (message.audioDuration > 0) {
                metadataMap["audioDuration"] = message.audioDuration.toString()
            }
            if (message.isAudioLoading) {
                metadataMap["isAudioLoading"] = "true"
            }
            // 保存 MCP App 信息
            if (!message.mcpAppUri.isNullOrBlank()) {
                metadataMap["mcpAppUri"] = message.mcpAppUri
            }
            if (!message.mcpAppServerId.isNullOrBlank()) {
                metadataMap["mcpAppServerId"] = message.mcpAppServerId
            }
            if (!message.mcpAppToolName.isNullOrBlank()) {
                metadataMap["mcpAppToolName"] = message.mcpAppToolName
            }
            if (message.mcpAppTtlExpiresAt > 0) {
                metadataMap["mcpAppTtlExpiresAt"] = message.mcpAppTtlExpiresAt.toString()
            }
            val metadata = if (metadataMap.isNotEmpty()) {
                gson.toJson(metadataMap)
            } else null

            messageDao.insertMessage(
                MessageEntity(
                    id = message.id,
                    sessionId = sessionId,
                    sender = if (message.sender == Sender.USER) "USER" else "BOT",
                    type = message.type,
                    content = message.content,
                    timestamp = message.timestamp,
                    metadataJson = metadata
                )
            )
            // 更新会话时间戳
            updateSessionTimestamp(sessionId, message.timestamp)
        } catch (e: Exception) {
            Log.e(TAG, "Failed to save message: ${e.message}")
        }
    }

    /**
     * 更新消息 TTL（类似 Redis TTL 续期）
     * 只更新 metadata 中的 mcpAppTtlExpiresAt 字段
     */
    override suspend fun updateMessageTtl(messageId: String, ttlExpiresAt: Long) {
        try {
            val existingMessage = messageDao.getMessageById(messageId) ?: run {
                Log.w(TAG, "Message not found for TTL update: $messageId")
                return
            }

            // 解析现有 metadata
            val metadataMap = if (existingMessage.metadataJson != null) {
                gson.fromJson(existingMessage.metadataJson, mutableMapOf<String, String>().javaClass)
            } else {
                mutableMapOf()
            }

            // 更新 TTL
            metadataMap["mcpAppTtlExpiresAt"] = ttlExpiresAt.toString()

            // 保存更新后的消息
            messageDao.updateMessage(
                existingMessage.copy(metadataJson = gson.toJson(metadataMap))
            )
            Log.d(TAG, "Updated TTL for message $messageId to $ttlExpiresAt")
        } catch (e: Exception) {
            Log.e(TAG, "Failed to update message TTL: ${e.message}")
        }
    }

    override fun messageFromResponse(response: Response, messageId: String): ChatUiMessage {
        return when (response) {
            is Response.TextResponse -> ChatUiMessage(
                id = messageId,
                sender = Sender.BOT,
                type = "TEXT",
                content = response.text,
                timestamp = System.currentTimeMillis(),
                intent = response.metadata.intent
            )
            is Response.ImageResponse -> ChatUiMessage(
                id = messageId,
                sender = Sender.BOT,
                type = "IMAGE",
                content = "图片",
                timestamp = System.currentTimeMillis(),
                imageUrl = response.imageUrl,
                intent = response.metadata.intent
            )
            is Response.EmojiResponse -> ChatUiMessage(
                id = messageId,
                sender = Sender.BOT,
                type = "EMOJI",
                content = response.emojis.joinToString(""),
                timestamp = System.currentTimeMillis(),
                emojis = response.emojis,
                intent = response.metadata.intent
            )
            is Response.VoiceResponse -> ChatUiMessage(
                id = messageId,
                sender = Sender.BOT,
                type = "VOICE",
                content = "[语音]",
                timestamp = System.currentTimeMillis(),
                intent = response.metadata.intent
            )
            is Response.MultiModalResponse -> ChatUiMessage(
                id = messageId,
                sender = Sender.BOT,
                type = "MULTI",
                content = "[多模态响应]",
                timestamp = System.currentTimeMillis(),
                intent = response.metadata.intent
            )
            is Response.ErrorResponse -> ChatUiMessage(
                id = messageId,
                sender = Sender.BOT,
                type = "TEXT",
                content = "错误: ${response.message}",
                timestamp = System.currentTimeMillis()
            )
        }
    }

    /**
     * 将文本按句子分割
     * 分隔符：。！？……；：,.!?:
     * 【】和（）成对出现，不会单独分割
     * 注意：逗号（，）和顿号（、）不作为分隔符
     */
    override fun splitIntoSentences(text: String): List<String> {
        if (text.isBlank()) return emptyList()

        val sentences = mutableListOf<String>()
        val singleDelimiters = setOf('。', '！', '？', '；', '：', '!', '?', ':', '\n')
        val chineseEllipsis = '…'
        val bracketPairs = mapOf('【' to '】', '（' to '）')
        val sb = StringBuilder()
        var i = 0

        while (i < text.length) {
            val char = text[i]

            // 处理英文省略号 ... - 不分句，直接追加到当前句子
            if (char == '.' && i + 2 < text.length && text[i + 1] == '.' && text[i + 2] == '.') {
                sb.append(char)
                sb.append(char)
                sb.append(char)
                i += 3
                continue
            }

            // 检查是否是成对括号的开头
            if (char in bracketPairs.keys) {
                sb.append(char)
                val closingBracket = bracketPairs[char]!!
                i++
                // 收集到对应的闭括号
                while (i < text.length) {
                    val c = text[i]
                    sb.append(c)
                    if (c == closingBracket) {
                        break
                    }
                    i++
                }
                // 把括号对作为一句
                val sentence = sb.toString().trim()
                if (sentence.isNotEmpty()) {
                    sentences.add(sentence)
                }
                sb.clear()
                i++
                continue
            }

            sb.append(char)

            // 检查是否是单字符分隔符（不包括逗号和顿号）
            if (char in singleDelimiters || char == chineseEllipsis) {
                val sentence = sb.toString().trim()
                if (sentence.isNotEmpty()) {
                    sentences.add(sentence)
                }
                sb.clear()
            }
            i++
        }

        // 处理剩余的文本
        val remaining = sb.toString().trim()
        if (remaining.isNotEmpty()) {
            sentences.add(remaining)
        }

        return sentences
    }

    override suspend fun updateSessionTimestamp(sessionId: String, timestamp: Long) {
        try {
            sessionDao.updateTimestamp(sessionId, timestamp)
        } catch (e: Exception) {
            Log.e(TAG, "Failed to update session timestamp: ${e.message}")
        }
    }

    override fun extractMetadataFromJson(metadataJson: String?): Map<String, String> {
        if (metadataJson.isNullOrBlank()) return emptyMap()
        return try {
            @Suppress("UNCHECKED_CAST")
            val map = gson.fromJson(metadataJson, Map::class.java) as Map<String, Any>
            map.mapValues { it.value?.toString() ?: "" }
        } catch (e: Exception) {
            emptyMap()
        }
    }
}