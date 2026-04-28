package com.example.chat.core.chat

import android.util.Log
import com.example.chat.core.intent.IntentLLMRecognizer
import com.example.chat.core.intent.IntentRecognizer
import com.example.chat.core.intent.IntentResult
import com.example.chat.core.intent.IntentType
import com.example.chat.core.intent.UserInput
import com.example.chat.core.memory.ContextMetadata
import com.example.chat.core.memory.ConversationContext
import com.example.chat.core.memory.Message
import com.example.chat.core.memory.MessageType
import com.example.chat.core.memory.Sender
import com.example.chat.core.memory.SlidingWindowMemory
import com.example.chat.core.message.MessageContextBuilder
import com.example.chat.core.protocol.MCPManager
import com.example.chat.core.response.GenerationConstraints
import com.example.chat.core.response.GenerationRequest
import com.example.chat.core.response.Response
import com.example.chat.core.response.ResponseGenerator
import com.example.chat.core.response.ResponseMetadata
import com.example.chat.core.role.RoleManager
import com.example.chat.infra.logging.ChatLogger
import com.example.chat.infra.storage.PreferencesStorage
import com.example.chat.ui.chat.ChatUiMessage
import com.example.chat.ui.chat.QuotedMessage
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton

/**
 * 聊天协调器默认实现
 * 使用策略模式处理不同意图类型
 */
@Singleton
class DefaultChatCoordinator @Inject constructor(
    private val responseGenerator: ResponseGenerator,
    private val intentRecognizer: IntentRecognizer,
    private val intentLLMRecognizer: IntentLLMRecognizer,
    private val intentProcessorFactory: IntentProcessorFactory,
    private val roleManager: RoleManager,
    private val mcpManager: MCPManager,
    private val preferencesStorage: PreferencesStorage,
    private val slidingWindowMemory: SlidingWindowMemory,
    private val chatLogger: ChatLogger,
    private val messageContextBuilder: MessageContextBuilder
) : ChatCoordinator {

    companion object {
        private const val TAG = "ChatCoordinator"
    }

    override suspend fun processUserMessage(
        text: String,
        imageUri: String?,
        quotedMessage: QuotedMessage?,
        sessionId: String,
        toolExecutionCallback: ResponseGenerator.ToolExecutionCallback?
    ): Result<Response> {
        return try {
            Log.d(TAG, "Processing user message: ${text.take(50)}...")

            // 1. 构建消息内容（包含引用）
            val messageContent = if (quotedMessage != null) {
                "「${quotedMessage.sender}: ${quotedMessage.content}」\n$text"
            } else {
                text
            }

            // 2. 创建用户消息
            val userMessage = Message(
                id = UUID.randomUUID().toString(),
                sessionId = sessionId,
                sender = Sender.USER,
                type = if (imageUri != null) MessageType.IMAGE else MessageType.TEXT,
                content = messageContent,
                timestamp = System.currentTimeMillis()
            )

            // 3. 存入短期记忆
            if (sessionId.isNotEmpty()) {
                slidingWindowMemory.remember(userMessage)
            }

            // 4. 意图识别
            val intentResult = recognizeIntent(text, sessionId)
            Log.d(TAG, "Intent: ${intentResult.intent}")

            // 5. 获取对应的意图处理器
            val processor = intentProcessorFactory.getProcessor(intentResult.intent)

            // 6. 构建初始上下文
            val initialContext = IntentProcessContext(
                sessionId = sessionId,
                userMessage = userMessage,
                intentResult = intentResult,
                userEmotionState = null,
                botEmotionState = null,
                emotionHistory = null,
                conversationContext = ConversationContext(
                    sessionId = sessionId,
                    messages = emptyList(),
                    longTermSummary = "",
                    metadata = ContextMetadata()
                )
            )

            // 7. 执行意图特定的预处理
            val processedContext = processor.preprocess(initialContext)

            // 如果返回 null，表示需要提前终止（如冷淡回复）
            if (processedContext == null) {
                // 获取冷淡回复
                val coldResponse = (processor as? ChatIntentProcessor)?.getColdResponse() ?: "哼，不想理你..."
                val coldMessageId = UUID.randomUUID().toString()
                Log.d(TAG, "Cold response triggered: messageId=$coldMessageId")

                // 保存冷淡回复日志
                chatLogger.saveCompleteLog(
                    messageId = coldMessageId,
                    requestUrl = "local://cold-response",
                    requestMethod = "LOCAL",
                    requestBody = null,
                    responseStatusCode = 200,
                    responseBody = coldResponse,
                    intentType = intentResult.intent,
                    modelUsed = "local",
                    processingTimeMs = 0,
                    tokensUsed = 0,
                    toolCalls = null,
                    responseSummary = coldResponse,
                    roundIndex = 0
                )

                return Result.success(
                    Response.TextResponse(
                        text = coldResponse,
                        metadata = ResponseMetadata(intent = intentResult.intent),
                        toolCalls = null
                    )
                )
            }

            // 8. 获取角色
            val role = roleManager.getActiveRole()
                ?: return Result.failure(IllegalStateException("No active role"))

            // 9. 处理图片数据（转换为Base64）
            var imageBase64: String? = null
            if (!imageUri.isNullOrEmpty()) {
                val imageResult = messageContextBuilder.processImageToBase64(imageUri)
                imageResult.onSuccess { base64 ->
                    imageBase64 = base64
                    Log.d(TAG, "Image converted to Base64, size: ${base64.length}")
                }.onFailure { error ->
                    Log.w(TAG, "Failed to process image: ${error.message}")
                }
            }

            // 10. 构建生成请求
            val botMessageId = UUID.randomUUID().toString()
            val enabledTools = mcpManager.getEnabledToolDefinitions()
            val (userEmotion, botEmotion, emotionHistory) = processor.getEmotionData(processedContext)

            // 获取行为状态数据
            val (behaviorState, behaviorTemplate) = if (processor is ChatIntentProcessor) {
                processor.getBehaviorData(processedContext)
            } else {
                Pair(null, null)
            }

            val request = GenerationRequest(
                intent = intentResult,
                context = processedContext.conversationContext,
                role = role,
                constraints = GenerationConstraints(
                    maxTokens = preferencesStorage.maxTokens,
                    temperature = preferencesStorage.temperature
                ),
                imageData = imageBase64,
                tools = enabledTools,
                userEmotionState = userEmotion,
                botEmotionState = botEmotion,
                emotionHistory = emotionHistory,
                behaviorState = behaviorState,
                behaviorTemplate = behaviorTemplate,
                messageId = botMessageId
            )

            // 11. 生成响应
            Log.d(TAG, "Calling generate for messageId: $botMessageId")
            val response = responseGenerator.generateAndLog(request, botMessageId, toolExecutionCallback)
            Log.d(TAG, "Response type: ${response::class.simpleName}")

            Result.success(response)
        } catch (e: Exception) {
            Log.e(TAG, "Failed to process user message", e)
            Result.failure(e)
        }
    }

    /**
     * 意图识别
     */
    private suspend fun recognizeIntent(text: String, sessionId: String): IntentResult {
        return if (preferencesStorage.intentRecognitionEnabled) {
            intentLLMRecognizer.recognize(
                UserInput(
                    text = text,
                    audioData = null,
                    imageData = null,
                    sessionId = sessionId
                )
            )
        } else {
            intentRecognizer.recognize(
                UserInput(
                    text = text,
                    audioData = null,
                    imageData = null,
                    sessionId = sessionId
                )
            )
        }
    }

    override suspend fun processBotResponse(
        response: Response,
        sessionId: String,
        messageId: String
    ): Result<List<ChatUiMessage>> {
        return try {
            val messages = mutableListOf<ChatUiMessage>()

            // 获取意图处理器，判断是否需要存入知识图谱
            val processor = intentProcessorFactory.getProcessor(response.metadata.intent)

            when (response) {
                is Response.TextResponse -> {
                    val sentences = splitIntoSentences(response.text)
                    Log.d(TAG, "Split response into ${sentences.size} sentences")

                    // 使用传入的 messageId 作为第一条消息的 ID，以便日志能正确关联
                    sentences.forEachIndexed { index, sentence ->
                        messages.add(
                            ChatUiMessage(
                                id = if (index == 0) messageId else UUID.randomUUID().toString(),
                                sender = Sender.BOT,
                                type = "TEXT",
                                content = sentence,
                                timestamp = System.currentTimeMillis(),
                                intent = response.metadata.intent
                            )
                        )
                    }

                    // 存入记忆
                    if (sessionId.isNotEmpty() && sentences.isNotEmpty()) {
                        val fullContent = sentences.joinToString("")
                        val botMsg = Message(
                            id = messageId,
                            sessionId = sessionId,
                            sender = Sender.BOT,
                            type = MessageType.TEXT,
                            content = fullContent,
                            timestamp = System.currentTimeMillis()
                        )
                        slidingWindowMemory.remember(botMsg)

                        // 根据处理器决定是否存入知识图谱
                        if (processor.shouldStoreToKnowledgeGraph()) {
                            processor.storeBotResponseToKnowledgeGraph(
                                sessionId,
                                botMsg,
                                response.metadata.intent
                            )
                        }
                    }
                }

                is Response.ImageResponse -> {
                    messages.add(
                        ChatUiMessage(
                            id = messageId,
                            sender = Sender.BOT,
                            type = "IMAGE",
                            content = "图片",
                            timestamp = System.currentTimeMillis(),
                            imageUrl = response.imageUrl,
                            intent = response.metadata.intent
                        )
                    )

                    if (sessionId.isNotEmpty()) {
                        val botMsg = Message(
                            id = messageId,
                            sessionId = sessionId,
                            sender = Sender.BOT,
                            type = MessageType.IMAGE,
                            content = "图片",
                            timestamp = System.currentTimeMillis()
                        )
                        slidingWindowMemory.remember(botMsg)
                    }
                }

                is Response.EmojiResponse -> {
                    messages.add(
                        ChatUiMessage(
                            id = messageId,
                            sender = Sender.BOT,
                            type = "EMOJI",
                            content = response.emojis.joinToString(""),
                            timestamp = System.currentTimeMillis(),
                            emojis = response.emojis,
                            intent = response.metadata.intent
                        )
                    )
                }

                is Response.VoiceResponse -> {
                    messages.add(
                        ChatUiMessage(
                            id = messageId,
                            sender = Sender.BOT,
                            type = "VOICE",
                            content = "[语音]",
                            timestamp = System.currentTimeMillis(),
                            intent = response.metadata.intent
                        )
                    )
                }

                is Response.MultiModalResponse -> {
                    messages.add(
                        ChatUiMessage(
                            id = messageId,
                            sender = Sender.BOT,
                            type = "MULTI",
                            content = "[多模态响应]",
                            timestamp = System.currentTimeMillis(),
                            intent = response.metadata.intent
                        )
                    )
                }

                is Response.ErrorResponse -> {
                    messages.add(
                        ChatUiMessage(
                            id = messageId,
                            sender = Sender.BOT,
                            type = "TEXT",
                            content = "错误: ${response.message}",
                            timestamp = System.currentTimeMillis()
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
     * 将文本按句子分割
     */
    private fun splitIntoSentences(text: String): List<String> {
        if (text.isBlank()) return emptyList()

        val sentences = mutableListOf<String>()
        val singleDelimiters = setOf('。', '！', '？', '；', '：', '!', '?', ':', '\n')
        val chineseEllipsis = '…'
        val bracketPairs = mapOf('【' to '】', '（' to '）')
        val sb = StringBuilder()
        var i = 0

        while (i < text.length) {
            val char = text[i]

            if (char == '.' && i + 2 < text.length && text[i + 1] == '.' && text[i + 2] == '.') {
                sb.append("...")
                i += 3
                continue
            }

            if (char in bracketPairs.keys) {
                sb.append(char)
                val closingBracket = bracketPairs[char]!!
                i++
                while (i < text.length) {
                    val c = text[i]
                    sb.append(c)
                    if (c == closingBracket) break
                    i++
                }
                val sentence = sb.toString().trim()
                if (sentence.isNotEmpty()) sentences.add(sentence)
                sb.clear()
                i++
                continue
            }

            sb.append(char)

            if (char in singleDelimiters || char == chineseEllipsis) {
                val sentence = sb.toString().trim()
                if (sentence.isNotEmpty()) sentences.add(sentence)
                sb.clear()
            }
            i++
        }

        val remaining = sb.toString().trim()
        if (remaining.isNotEmpty()) sentences.add(remaining)

        return sentences
    }
}