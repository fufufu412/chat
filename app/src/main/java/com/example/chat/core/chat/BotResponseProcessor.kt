package com.example.chat.core.chat

import android.util.Log
import com.example.chat.core.memory.Message
import com.example.chat.core.memory.MessageType
import com.example.chat.core.memory.Sender
import com.example.chat.core.memory.SlidingWindowMemory
import com.example.chat.core.memory.ToolContextManager
import com.example.chat.core.memory.model.ToolExecutionRecord
import com.example.chat.core.protocol.MCPManager
import com.example.chat.core.response.Response
import com.example.chat.core.response.ResponseToolCall
import com.example.chat.ui.chat.ChatUiMessage
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Bot 响应处理器
 * 从 AgentChatCoordinator 提取的响应转换和 MCP App 工具处理逻辑
 *
 * 职责：
 * - 将 Response 转换为 ChatUiMessage 列表
 * - 处理 MCP App 工具调用
 * - 记录工具执行到 ToolContextManager
 * - 存储消息到短期记忆
 */
@Singleton
class BotResponseProcessor @Inject constructor(
    private val mcpManager: MCPManager,
    private val slidingWindowMemory: SlidingWindowMemory,
    private val preprocessor: MessagePreprocessor,
    private val botMessageBuilder: BotMessageBuilder,
    private val toolResultSummarizer: ToolResultSummarizer,
    private val toolContextManager: ToolContextManager,
) {
    companion object {
        private const val TAG = "BotResponseProcessor"
    }

    /** 跟踪已通过 onMcpAppReady 即时渲染的 MCP App 工具名，避免 handleMCPAppToolCalls 重复创建 */
    val emittedMcpAppTools = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()

    /**
     * 处理 Bot 响应，转换为 ChatUiMessage 列表
     */
    suspend fun processResponse(
        response: Response,
        sessionId: String,
        messageId: String
    ): Result<List<ChatUiMessage>> {
        return try {
            val messages = mutableListOf<ChatUiMessage>()

            when (response) {
                is Response.TextResponse -> {
                    val baseTimestamp = System.currentTimeMillis()

                    val mcpAppMessages = handleMCPAppToolCalls(response.toolCalls, messageId, baseTimestamp)
                    if (mcpAppMessages.isNotEmpty()) {
                        Log.d(TAG, "Found ${mcpAppMessages.size} MCP App tool calls")
                        messages.addAll(mcpAppMessages)
                    }

                    val successCalls = response.toolCalls?.filter { it.isSuccess && it.result != null } ?: emptyList()
                    for (call in successCalls) {
                        val record = ToolExecutionRecord(
                            toolName = call.name,
                            toolType = toolResultSummarizer.determineToolType(call.name),
                            argumentsSummary = toolResultSummarizer.summarizeArguments(call.arguments),
                            resultSummary = toolResultSummarizer.sanitizeAndTruncateResult(call.result!!),
                            sequenceIndex = toolContextManager.nextSequenceIndex(sessionId),
                            timestamp = System.currentTimeMillis()
                        )
                        toolContextManager.recordToolExecution(sessionId, record)
                        Log.d(TAG, "Recorded tool execution: ${call.name} (seq=${record.sequenceIndex}, sessionId=$sessionId)")
                    }

                    if (response.text.isNotBlank()) {
                        val textStartIndex = mcpAppMessages.size
                        val newSentences = botMessageBuilder.buildSentences(
                            text = response.text,
                            ctx = BotMessageBuilder.Context(
                                messageId = messageId,
                                sessionId = sessionId,
                                baseTimestamp = baseTimestamp,
                                startIndex = textStartIndex,
                                intent = response.metadata.intent,
                            ),
                        )
                        Log.d(TAG, "Split response into ${newSentences.size} sentence units")
                        messages.addAll(newSentences)

                        if (sessionId.isNotEmpty() && newSentences.isNotEmpty()) {
                            // 拆分后第一条只是首句，记忆需要完整原文（用 response.text 即可，
                            // 避免再 join 一遍导致空白被 trim 影响）
                            val fullContent = response.text

                            val botMetadata = mutableMapOf<String, Any>()
                            val visionResults = response.toolCalls
                                ?.filter { it.name == "analyzeImage" && it.isSuccess && !it.result.isNullOrBlank() }
                                ?.map { it.result!! }
                                ?: emptyList()
                            if (visionResults.isNotEmpty()) {
                                botMetadata["visionAnalysis"] = visionResults
                                Log.d(TAG, "Stored ${visionResults.size} vision analysis results in bot message metadata")
                            }

                            val botMsg = Message(
                                id = messageId,
                                sessionId = sessionId,
                                sender = Sender.BOT,
                                type = MessageType.TEXT,
                                content = fullContent,
                                timestamp = System.currentTimeMillis(),
                                metadata = botMetadata.toMap()
                            )
                            slidingWindowMemory.remember(botMsg)
                            preprocessor.postprocess(sessionId, botMsg)
                        }
                    }
                }

                is Response.ImageResponse -> {
                    messages.add(
                        ChatUiMessage(
                            id = messageId, sender = Sender.BOT, type = "IMAGE", content = "图片",
                            timestamp = System.currentTimeMillis(), imageUrl = response.imageUrl,
                            intent = response.metadata.intent, logMessageId = messageId
                        )
                    )
                    if (sessionId.isNotEmpty()) {
                        val imageBase64 = readLocalImageBase64(response.imageUrl)
                        val botMsg = Message(
                            id = messageId, sessionId = sessionId, sender = Sender.BOT,
                            type = MessageType.IMAGE, content = "图片", timestamp = System.currentTimeMillis(),
                            metadata = mapOf("imageUrl" to response.imageUrl, "imageBase64" to (imageBase64 ?: ""))
                        )
                        slidingWindowMemory.remember(botMsg)
                    }
                }

                is Response.EmojiResponse -> {
                    messages.add(
                        ChatUiMessage(
                            id = messageId, sender = Sender.BOT, type = "EMOJI",
                            content = response.emojis.joinToString(""), timestamp = System.currentTimeMillis(),
                            emojis = response.emojis, intent = response.metadata.intent, logMessageId = messageId
                        )
                    )
                }

                is Response.VoiceResponse -> {
                    messages.add(
                        ChatUiMessage(
                            id = messageId, sender = Sender.BOT, type = "VOICE", content = "[语音]",
                            timestamp = System.currentTimeMillis(), intent = response.metadata.intent, logMessageId = messageId
                        )
                    )
                }

                is Response.MultiModalResponse -> {
                    val baseTimestamp = System.currentTimeMillis()
                    val textContents = mutableListOf<String>()

                    response.components.forEachIndexed { index, component ->
                        when (component) {
                            is Response.ImageResponse -> messages.add(ChatUiMessage(
                                id = UUID.randomUUID().toString(), sender = Sender.BOT, type = "IMAGE", content = "图片",
                                timestamp = baseTimestamp + index, imageUrl = component.imageUrl,
                                intent = response.metadata.intent, logMessageId = messageId
                            ))
                            is Response.TextResponse -> {
                                messages.add(ChatUiMessage(
                                    id = UUID.randomUUID().toString(), sender = Sender.BOT, type = "TEXT",
                                    content = component.text, timestamp = baseTimestamp + index,
                                    intent = response.metadata.intent, logMessageId = messageId
                                ))
                                if (component.text.isNotBlank()) textContents.add(component.text)
                            }
                            is Response.EmojiResponse -> messages.add(ChatUiMessage(
                                id = UUID.randomUUID().toString(), sender = Sender.BOT, type = "EMOJI",
                                content = component.emojis.joinToString(""), timestamp = baseTimestamp + index,
                                emojis = component.emojis, intent = response.metadata.intent, logMessageId = messageId
                            ))
                            is Response.VoiceResponse -> messages.add(ChatUiMessage(
                                id = UUID.randomUUID().toString(), sender = Sender.BOT, type = "VOICE", content = "[语音]",
                                timestamp = baseTimestamp + index, intent = response.metadata.intent, logMessageId = messageId
                            ))
                            is Response.ErrorResponse -> messages.add(ChatUiMessage(
                                id = UUID.randomUUID().toString(), sender = Sender.BOT, type = "TEXT",
                                content = "错误: ${component.message}", timestamp = baseTimestamp + index,
                                intent = response.metadata.intent, logMessageId = messageId
                            ))
                            else -> Log.w(TAG, "Unknown component type in MultiModalResponse: ${component::class.simpleName}")
                        }
                    }

                    if (sessionId.isNotEmpty() && messages.isNotEmpty()) {
                        if (textContents.isNotEmpty()) {
                            val fullText = textContents.joinToString("")
                            val botMsg = Message(
                                id = messageId, sessionId = sessionId, sender = Sender.BOT,
                                type = MessageType.TEXT, content = fullText, timestamp = System.currentTimeMillis()
                            )
                            slidingWindowMemory.remember(botMsg)
                        }
                        val imageComponent = response.components.filterIsInstance<Response.ImageResponse>().firstOrNull()
                        if (imageComponent != null) {
                            val imageBase64 = readLocalImageBase64(imageComponent.imageUrl)
                            val imageMsg = Message(
                                id = "${messageId}_image", sessionId = sessionId, sender = Sender.BOT,
                                type = MessageType.IMAGE, content = "图片", timestamp = System.currentTimeMillis(),
                                metadata = mapOf("imageUrl" to imageComponent.imageUrl, "imageBase64" to (imageBase64 ?: ""))
                            )
                            slidingWindowMemory.remember(imageMsg)
                        }
                    }
                }

                is Response.ErrorResponse -> {
                    messages.add(
                        ChatUiMessage(
                            id = messageId, sender = Sender.BOT, type = "TEXT",
                            content = "错误: ${response.message}", timestamp = System.currentTimeMillis()
                        )
                    )
                }
            }

            Result.success(messages)
        } catch (e: Exception) {
            Log.e(TAG, "Failed to process bot response", e)
            Result.failure(e)
        }
    }

    /**
     * 处理 MCP App 工具调用，生成 MCP_APP 类型的 ChatUiMessage
     */
    fun handleMCPAppToolCalls(
        toolCalls: List<ResponseToolCall>?,
        messageId: String,
        baseTimestamp: Long
    ): List<ChatUiMessage> {
        if (toolCalls.isNullOrEmpty()) return emptyList()

        val successfulCalls = toolCalls.filter { tc ->
            tc.result != null && !tc.result.contains("错误") &&
            tc.name !in emittedMcpAppTools
        }

        if (successfulCalls.isEmpty()) {
            Log.d(TAG, "No successful MCP App tool calls, skip rendering")
            return emptyList()
        }

        val lastSuccessfulCalls = successfulCalls.reversed().distinctBy { it.name }.reversed()
        Log.d(TAG, "Filtered MCP App tool calls: ${toolCalls.size} -> ${lastSuccessfulCalls.size}")

        val mcpAppMessages = mutableListOf<ChatUiMessage>()
        lastSuccessfulCalls.forEachIndexed { index, toolCall ->
            val tool = mcpManager.getToolByName(toolCall.name)
            val uiUri = tool?.meta?.ui?.resourceUri
            if (uiUri != null) {
                val serverId = mcpManager.getServerIdByToolName(toolCall.name)
                val serverName = serverId?.let { mcpManager.getServerNameById(it) } ?: toolCall.name
                mcpAppMessages.add(
                    ChatUiMessage(
                        id = UUID.randomUUID().toString(), sender = Sender.BOT, type = "MCP_APP",
                        content = tool.description, timestamp = baseTimestamp + index, intent = null,
                        logMessageId = messageId, mcpAppUri = uiUri, mcpAppServerId = serverId,
                        mcpAppToolName = serverName, mcpAppTtlExpiresAt = System.currentTimeMillis() + 30 * 60 * 1000L
                    )
                )
            }
        }

        emittedMcpAppTools.clear()
        return mcpAppMessages
    }

    private fun readLocalImageBase64(imageUrl: String): String? {
        if (!imageUrl.startsWith("/") && !imageUrl.startsWith("file://")) return null
        return try {
            val file = java.io.File(imageUrl)
            if (file.exists()) {
                val bytes = file.readBytes()
                android.util.Base64.encodeToString(bytes, android.util.Base64.NO_WRAP)
            } else null
        } catch (e: Exception) {
            Log.w(TAG, "Failed to read local image: ${e.message}")
            null
        }
    }
}
