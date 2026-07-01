package com.example.chat.core.chat

import android.util.Log
import com.example.chat.core.agent.tool.artifact.McpAppInterceptor
import com.example.chat.core.agent.tool.artifact.ToolArtifactBus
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
 * - 处理 MCP App 工具调用（去重：跳过已由拦截器链实时推送的 MCP App）
 * - 记录工具执行到 ToolContextManager
 * - 存储消息到短期记忆
 */
@Singleton
class BotResponseProcessor @Inject constructor(
    private val mcpManager: MCPManager,
    private val slidingWindowMemory: SlidingWindowMemory,
    private val preprocessor: MessagePreprocessor,
    private val toolResultSummarizer: ToolResultSummarizer,
    private val toolContextManager: ToolContextManager,
    private val toolArtifactBus: ToolArtifactBus,
    private val mcpAppInterceptor: McpAppInterceptor,
) {
    companion object {
        private const val TAG = "BotResponseProcessor"
    }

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
                        val textMsgId = if (mcpAppMessages.isEmpty()) messageId else UUID.randomUUID().toString()
                        val textMessage = ChatUiMessage(
                            id = textMsgId,
                            sender = Sender.BOT,
                            type = "TEXT",
                            content = response.text,
                            timestamp = baseTimestamp + mcpAppMessages.size,
                            intent = response.metadata.intent,
                            logMessageId = messageId,
                        )
                        messages.add(textMessage)
                        Log.d(TAG, "Created single text message for response")

                        if (sessionId.isNotEmpty()) {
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
     *
     * 此方法作为拦截器链的**兜底路径**：仅当拦截器链因时序原因未实时发布
     * MCP App artifact 时，由后处理扫描 toolCalls 列表补充创建卡片。
     *
     * 关键：如果 [ToolArtifactBus.emittedMcpAppTools] 为空，说明当前轮次
     * 没有任何 MCP App 工具被拦截器链处理过，后处理不应创建任何卡片。
     * 这避免了跨轮次累积的 toolCallHistory 中历史 MCP App 工具调用
     * 被重复创建卡片的问题。
     */
    fun handleMCPAppToolCalls(
        toolCalls: List<ResponseToolCall>?,
        messageId: String,
        baseTimestamp: Long
    ): List<ChatUiMessage> {
        if (toolCalls.isNullOrEmpty()) return emptyList()

        // 当前轮次没有 MCP App 工具被拦截器链处理过 → 后处理不应创建任何卡片
        // 避免跨轮次累积的 toolCallHistory 中历史 MCP App 工具调用被重复创建卡片
        val alreadyEmitted = toolArtifactBus.emittedMcpAppTools
        if (alreadyEmitted.isEmpty()) {
            Log.d(TAG, "No MCP App tools emitted by interceptor chain this turn, skip post-processing")
            return emptyList()
        }

        val successfulCalls = toolCalls.filter { tc ->
            tc.result != null && !tc.result.contains("错误") &&
            tc.name !in alreadyEmitted
        }

        // 进一步过滤：已被 McpAppInterceptor key 级去重的工具也不创建新卡片
        // （同 serverId+uiUri 已有面板，后处理也不应重复创建）
        val dedupedCalls = successfulCalls.filter { tc ->
            val tool = mcpManager.getToolByName(tc.name)
            val uiUri = tool?.meta?.ui?.resourceUri
            val serverId = mcpManager.getServerIdByToolName(tc.name)
            if (uiUri != null && serverId != null && mcpAppInterceptor.hasEmittedKey(serverId, uiUri)) {
                Log.d(TAG, "MCP App post-processing: key=$serverId:$uiUri already emitted, skip ${tc.name}")
                false
            } else {
                true
            }
        }

        if (dedupedCalls.isEmpty()) {
            Log.d(TAG, "All MCP App tool calls already emitted by interceptor chain, skip rendering")
            return emptyList()
        }

        val lastSuccessfulCalls = dedupedCalls.reversed().distinctBy { it.name }.reversed()
        Log.d(TAG, "MCP App post-processing fallback: ${toolCalls.size} total -> ${lastSuccessfulCalls.size} unemitted")

        val mcpAppMessages = mutableListOf<ChatUiMessage>()
        lastSuccessfulCalls.forEachIndexed { index, toolCall ->
            val tool = mcpManager.getToolByName(toolCall.name)
            val uiUri = tool?.meta?.ui?.resourceUri
            if (uiUri != null) {
                val serverId = mcpManager.getServerIdByToolName(toolCall.name)
                val serverName = if (serverId == com.example.chat.core.protocol.local.LocalMCPServer.SERVER_ID) {
                    // 本地工具：使用工具类所属分类名称（如"定时提醒"），而非固定"本地工具"
                    com.example.chat.infra.cli.core.registry.GeneratedToolRegistryBridge.displayInfo[toolCall.name]?.category
                        ?: mcpManager.getServerNameById(serverId)
                } else {
                    serverId?.let { mcpManager.getServerNameById(it) } ?: toolCall.name
                }
                // sessionId 仅由实时拦截器链路（ChatViewModel.handleMcpAppArtifact）填充；
                // 后处理兜底场景无法拿到 sessionId，留 null。
                mcpAppMessages.add(
                    ChatUiMessage(
                        id = UUID.randomUUID().toString(), sender = Sender.BOT, type = "MCP_APP",
                        content = tool.description, timestamp = baseTimestamp + index, intent = null,
                        logMessageId = messageId, mcpAppUri = uiUri, mcpAppServerId = serverId,
                        mcpAppToolName = serverName, mcpAppTtlExpiresAt = System.currentTimeMillis() + 30 * 60 * 1000L,
                        mcpAppSessionId = null,
                    )
                )
            }
        }

        // 清除已消费的去重标记，避免影响下次对话
        toolArtifactBus.emittedMcpAppTools.clear()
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

    /**
     * Markdown 格式净化器（确定性保障层）
     *
     * 从原 [com.example.chat.core.response.MarkdownSanitizer] 移植并精简：
     * - 新架构下 LLM 一次生成回复，不再有 StructuredContentExtractor 占位符抽取/回填，
     *   因此 `restore/哨兵占位符/PUA` 三段逻辑全部删除
     * - 保留：删除结构化块前后的 `---` 分隔线、确保结构化块前后各 1 空行、折叠多余空行
     *   作为 Markdown 渲染前的最后一道兜底
     */
    object MarkdownSanitizer {
        /** 水平分隔线：3 个及以上短横线（也兼容 *** 和 ___） */
        private val THEMATIC_BREAK = Regex("""(?m)^[ ]{0,3}[-*_][ ]{0,2}[-*_][ ]{0,2}[-*_][ \t]*$""")
        /** 3 个及以上连续换行 → 折叠为 2 个（1 个空行） */
        private val EXCESS_NEWLINES = Regex("""\n{3,}""")

        fun sanitize(text: String): String {
            if (text.isBlank()) return text
            var working = text
            working = removeThematicBreaksNearBlocks(working)
            working = ensureBlankLinesAroundBlocks(working)
            working = working.replace(EXCESS_NEWLINES, "\n\n").trim()
            return working
        }

        private fun removeThematicBreaksNearBlocks(text: String): String {
            val lines = text.lines()
            val result = mutableListOf<String>()
            for (i in lines.indices) {
                val line = lines[i]
                if (THEMATIC_BREAK.matches(line)) {
                    val prevLine = result.lastOrNull()?.trim() ?: ""
                    val nextLine = lines.getOrNull(i + 1)?.trim() ?: ""
                    val nearBlock = isBlockStart(nextLine) || isBlockEnd(prevLine)
                    if (nearBlock) continue
                }
                result.add(line)
            }
            return result.joinToString("\n")
        }

        private fun ensureBlankLinesAroundBlocks(text: String): String {
            val lines = text.lines()
            val result = mutableListOf<String>()
            var i = 0
            while (i < lines.size) {
                val line = lines[i]
                if (isBlockStartLine(lines, i)) {
                    if (result.isNotEmpty() && result.last().isNotBlank()) result.add("")
                    result.add(line)
                    val blockEnd = findBlockEnd(lines, i)
                    for (j in (i + 1)..blockEnd) result.add(lines[j])
                    if (blockEnd < lines.size - 1 && lines[blockEnd + 1].isNotBlank()) result.add("")
                    i = blockEnd + 1
                } else {
                    result.add(line)
                    i++
                }
            }
            return result.joinToString("\n")
        }

        private fun isBlockStartLine(lines: List<String>, i: Int): Boolean {
            val trimmed = lines[i].trim()
            if (trimmed.startsWith("```")) return true
            if (trimmed.startsWith("$$")) return true
            if (trimmed.startsWith("|")) {
                val prevTrimmed = if (i > 0) lines[i - 1].trim() else ""
                return !prevTrimmed.startsWith("|")
            }
            return false
        }

        private fun isBlockStart(trimmedLine: String): Boolean =
            trimmedLine.startsWith("|") || trimmedLine.startsWith("```") || trimmedLine.startsWith("$$")

        private fun isBlockEnd(trimmedLine: String): Boolean =
            trimmedLine == "```" || trimmedLine == "$$" ||
                (trimmedLine.endsWith("|") && trimmedLine.startsWith("|"))

        private fun findBlockEnd(lines: List<String>, startIndex: Int): Int {
            val firstLine = lines[startIndex].trim()
            if (firstLine.startsWith("```")) {
                for (i in (startIndex + 1) until lines.size) {
                    if (lines[i].trim() == "```") return i
                }
                return lines.size - 1
            }
            if (firstLine.startsWith("$$")) {
                if (firstLine.endsWith("$$") && firstLine.length > 4) return startIndex
                for (i in (startIndex + 1) until lines.size) {
                    if (lines[i].trim().endsWith("$$")) return i
                }
                return lines.size - 1
            }
            var end = startIndex
            for (i in (startIndex + 1) until lines.size) {
                val trimmed = lines[i].trim()
                if (trimmed.startsWith("|")) end = i else if (trimmed.isEmpty()) continue else break
            }
            return end
        }
    }
}
