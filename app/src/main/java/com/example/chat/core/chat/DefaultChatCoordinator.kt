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
import com.example.chat.core.memory.ToolContextManager
import com.example.chat.core.memory.model.ToolExecutionRecord
import com.example.chat.core.memory.model.ToolType
import com.example.chat.core.message.MessageContextBuilder
import com.example.chat.core.protocol.MCPManager
import com.example.chat.core.prompt.PromptRuntime
import com.example.chat.core.response.GenerationConstraints
import com.example.chat.core.response.GenerationRequest
import com.example.chat.core.response.LocationInfo
import com.example.chat.core.response.Response
import com.example.chat.core.response.ResponseGenerator
import com.example.chat.core.response.ResponseMetadata
import com.example.chat.core.response.ResponseToolCall
import com.example.chat.core.role.BotRole
import com.example.chat.core.role.RoleManager
import com.example.chat.infra.cache.LocationCache
import com.example.chat.infra.localtool.core.LocalToolProvider
import com.example.chat.infra.logging.ChatLogger
import com.example.chat.infra.storage.PreferencesStorage
import com.example.chat.ui.chat.ChatUiMessage
import com.example.chat.ui.chat.QuotedMessage
import com.google.gson.Gson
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
    private val messageContextBuilder: MessageContextBuilder,
    private val locationCache: LocationCache,
    private val toolContextManager: ToolContextManager,
    private val promptRuntime: PromptRuntime
) : ChatCoordinator {

    companion object {
        private const val TAG = "ChatCoordinator"
    }

    private val gson = Gson()

    /**
     * 摘要化工具参数
     * 将 JSON 参数转换为简洁的 key=value 格式
     */
    private fun summarizeArguments(args: String): String {
        return try {
            val json = gson.fromJson(args, Map::class.java) as? Map<*, *>
            val summary = json?.entries?.take(5)?.joinToString(", ") { (k, v) ->
                "${k}=${v.toString().take(30)}"
            } ?: args.take(ToolContextManager.MAX_ARGS_LENGTH)
            if (summary.length > ToolContextManager.MAX_ARGS_LENGTH) {
                summary.take(ToolContextManager.MAX_ARGS_LENGTH) + "..."
            } else summary
        } catch (e: Exception) {
            args.take(ToolContextManager.MAX_ARGS_LENGTH)
        }
    }

    /**
     * 清理并截断工具结果
     * 对 JSON 结果进行智能摘要，提取关键信息
     */
    private fun sanitizeAndTruncateResult(result: String): String {
        // 先尝试解析 JSON 并提取关键信息
        val summarized = try {
            val json = gson.fromJson(result, Any::class.java)
            summarizeJsonResult(json)
        } catch (e: Exception) {
            // 不是 JSON，直接使用原始文本
            result
        }

        // 清理潜在的注入模式
        var sanitized = summarized
            .replace("{{", " ")
            .replace("}}", " ")
            .replace("【", "[")
            .replace("】", "]")
            .replace(Regex("(?i)(忽略|ignore)\\s*(以上|above)?\\s*(所有|all)?\\s*(指令|instruction)"), "[已过滤]")
            .replace(Regex("(?i)(你现在是|you are now)"), "[已过滤]")

        if (sanitized.length > ToolContextManager.MAX_RESULT_LENGTH) {
            sanitized = sanitized.take(ToolContextManager.MAX_RESULT_LENGTH) + "..."
        }
        return sanitized
    }

    /**
     * 对 JSON 结果进行智能摘要
     * 提取关键字段，格式化为易读的文本
     */
    private fun summarizeJsonResult(json: Any?): String {
        return when (json) {
            is Map<*, *> -> summarizeJsonObject(json)
            is List<*> -> {
                if (json.isEmpty()) "[]"
                else if (json.size <= 3) json.joinToString(", ") { summarizeJsonResult(it) }
                else "[${json.size}项: ${json.take(2).joinToString(", ") { summarizeJsonResult(it) }}...]"
            }
            null -> "null"
            else -> json.toString()
        }
    }

    /**
     * 对 JSON 对象进行摘要
     * 优先提取关键字段，忽略冗余字段
     */
    private fun summarizeJsonObject(obj: Map<*, *>): String {
        // 关键字段优先级（按重要性排序）
        val priorityKeys = listOf(
            // 错误相关
            "error", "error_message", "message", "msg",
            // 结果相关
            "result", "data", "content", "value", "output",
            // 状态相关
            "status", "success", "code",
            // 天气相关
            "weather", "temperature", "temp", "condition", "description",
            "city", "location", "cityName",
            // 通用字段
            "name", "title", "text"
        )

        // 忽略的冗余字段
        val ignoreKeys = setOf(
            "raw", "raw_response", "debug", "trace", "stack",
            "metadata", "extra", "extensions", "timestamp", "time"
        )

        // 查找第一个匹配的关键字段
        for (key in priorityKeys) {
            val value = obj.entries.find { it.key.toString().equals(key, ignoreCase = true) }?.value
            if (value != null && value.toString().isNotBlank()) {
                return when {
                    key in listOf("error", "error_message") -> "错误: ${summarizeJsonResult(value)}"
                    key in listOf("success", "status") -> {
                        val otherInfo = obj.entries
                            .filter { it.key.toString() !in ignoreKeys && it.key.toString() !in priorityKeys }
                            .take(2)
                            .map { "${it.key}=${summarizeJsonResult(it.value)}" }
                        if (otherInfo.isNotEmpty()) "${value}: ${otherInfo.joinToString(", ")}"
                        else value.toString()
                    }
                    key == "temperature" || key == "temp" -> {
                        val city = obj["city"] ?: obj["location"] ?: obj["cityName"]
                        val condition = obj["condition"] ?: obj["weather"] ?: obj["description"]
                        buildString {
                            if (city != null) append("${city}: ")
                            append("${value}°C")
                            if (condition != null) append(", $condition")
                        }
                    }
                    value is Map<*, *> -> summarizeJsonObject(value)
                    value is List<*> -> summarizeJsonResult(value)
                    else -> value.toString()
                }
            }
        }

        // 没有匹配的关键字段，提取前3个非忽略字段
        val topEntries = obj.entries
            .filter { it.key.toString() !in ignoreKeys }
            .take(3)
            .map { "${it.key}=${summarizeJsonResult(it.value)}" }

        return if (topEntries.isNotEmpty()) topEntries.joinToString(", ") else "{}"
    }

    /**
     * 判断工具类型
     */
    private fun determineToolType(toolName: String): ToolType {
        return if (toolName in LocalToolProvider.LOCAL_TOOL_NAMES) {
            ToolType.LOCAL
        } else {
            ToolType.MCP
        }
    }

    override suspend fun processUserMessage(
        text: String,
        imageUris: List<String>,
        quotedMessage: QuotedMessage?,
        sessionId: String,
        toolExecutionCallback: ResponseGenerator.ToolExecutionCallback?,
        skipExtraProcessing: Boolean,
        saveLog: Boolean
    ): Result<Response> {
        return try {
            Log.d(TAG, "Processing user message: ${text.take(50)}..., skipExtraProcessing=$skipExtraProcessing, saveLog=$saveLog, images=${imageUris.size}")

            // 1. 构建消息内容（包含引用）
            val messageContent = if (quotedMessage != null) {
                "「${quotedMessage.sender}: ${quotedMessage.content}」\n$text"
            } else {
                text
            }

            // 2. 处理多张图片数据（转换为Base64）- 在创建消息之前处理
            val imageBase64List = mutableListOf<String>()
            imageUris.forEach { imageUri ->
                val imageResult = messageContextBuilder.processImageToBase64(imageUri)
                imageResult.onSuccess { base64 ->
                    imageBase64List.add(base64)
                    Log.d(TAG, "Image converted to Base64, size: ${base64.length}")
                }.onFailure { error ->
                    Log.w(TAG, "Failed to process image: ${error.message}")
                }
            }

            // 2.1 处理引用图片数据（如果引用的是图片消息）
            val quotedImageBase64 = quotedMessage?.imageBase64
            Log.d(TAG, "quotedMessage: $quotedMessage")
            Log.d(TAG, "quotedMessage.isImage: ${quotedMessage?.isImage}")
            Log.d(TAG, "quotedMessage.imageBase64 length: ${quotedImageBase64?.length ?: "null"}")
            if (quotedMessage?.isImage == true && !quotedImageBase64.isNullOrEmpty()) {
                Log.d(TAG, "Quoted image Base64 size: ${quotedImageBase64.length}")
            }

            // 3. 创建用户消息（包含图片 Base64 数据）
            val userMessageMetadata = mutableMapOf<String, Any>()
            // 添加引用图片的 Base64
            if (quotedMessage?.isImage == true && !quotedImageBase64.isNullOrEmpty()) {
                userMessageMetadata["quotedImageBase64"] = quotedImageBase64
                userMessageMetadata["quotedSender"] = quotedMessage.sender
                userMessageMetadata["quotedContent"] = quotedMessage.content
            }
            // 添加用户上传图片的 Base64 列表
            if (imageBase64List.isNotEmpty()) {
                userMessageMetadata["imageBase64List"] = imageBase64List
                Log.d(TAG, "User images Base64 added to metadata, count: ${imageBase64List.size}")
            }

            val userMessage = Message(
                id = UUID.randomUUID().toString(),
                sessionId = sessionId,
                sender = Sender.USER,
                type = if (imageUris.isNotEmpty()) MessageType.IMAGE else MessageType.TEXT,
                content = messageContent,
                timestamp = System.currentTimeMillis(),
                metadata = userMessageMetadata.toMap()
            )

            // 4. 存入短期记忆
            if (sessionId.isNotEmpty()) {
                slidingWindowMemory.remember(userMessage)
            }

            // 5. 意图识别
            val intentResult = recognizeIntent(text, sessionId)
            Log.d(TAG, "Intent: ${intentResult.intent}")

            // 6. 获取对应的意图处理器
            val processor = intentProcessorFactory.getProcessor(intentResult.intent)

            // 7. 构建初始上下文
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

            // 8. 执行意图特定的预处理（如果 skipExtraProcessing 则跳过）
            val processedContext = if (skipExtraProcessing) {
                Log.d(TAG, "Skipping extra processing (emotion analysis, KG retrieval)")
                initialContext
            } else {
                processor.preprocess(initialContext)
                    ?: return Result.failure(IllegalStateException("Preprocess failed unexpectedly"))
            }

            // 9. 获取角色
            val role = roleManager.getActiveRole()
                ?: return Result.failure(IllegalStateException("No active role"))

            // 10. 从缓存获取位置信息
            val locationInfo: LocationInfo? = locationCache.getCachedLocation()
            if (locationInfo != null) {
                Log.d(TAG, "Using cached location: ${locationInfo.address}, lat=${locationInfo.latitude}, lng=${locationInfo.longitude}")
            }

            // 11. 构建生成请求
            val botMessageId = UUID.randomUUID().toString()
            val enabledTools = mcpManager.getEnabledToolDefinitions()
            val (userEmotion, botEmotion, emotionHistory) = if (skipExtraProcessing) {
                Triple(null, null, null)
            } else {
                processor.getEmotionData(processedContext)
            }

            // 获取行为参数
            val behaviorParams = if (!skipExtraProcessing && processor is ChatIntentProcessor) {
                processor.getBehaviorParams(processedContext)
            } else {
                null
            }

            val request = GenerationRequest(
                intent = intentResult,
                context = processedContext.conversationContext,
                role = role,
                constraints = GenerationConstraints(
                    maxTokens = preferencesStorage.maxTokens,
                    temperature = preferencesStorage.temperature
                ),
                imageDataList = imageBase64List,
                quotedImageData = quotedImageBase64,
                tools = enabledTools,
                userEmotionState = userEmotion,
                botEmotionState = botEmotion,
                emotionHistory = emotionHistory,
                behaviorParams = behaviorParams,
                botEmotionHistory = processedContext.botEmotionHistory,
                messageId = botMessageId,
                locationInfo = locationInfo,
                serverSessionContext = mcpManager.getServerSessionContext()
            )

            // 12. 生成响应
            Log.d(TAG, "Calling generate for messageId: $botMessageId")
            val response = responseGenerator.generateAndLog(request, botMessageId, toolExecutionCallback, saveLog)
            Log.d(TAG, "Response type: ${response::class.simpleName}")

            Result.success(response)
        } catch (e: Exception) {
            Log.e(TAG, "Failed to process user message", e)
            Result.failure(e)
        }
    }

    /**
     * 处理 AI 主动发起的消息（如行程提醒、定时任务等）
     * 统一管理 AI 主动消息的生成，确保行为一致性
     */
    override suspend fun processProactiveMessage(
        role: BotRole,
        promptKey: String,
        templateVariables: Map<String, Any>,
        sessionId: String,
        toolExecutionCallback: ResponseGenerator.ToolExecutionCallback?
    ): Result<Response> {
        return try {
            Log.d(TAG, "Processing proactive message: role=${role.name}, promptKey=$promptKey, sessionId=$sessionId")

            // 1. 渲染 prompt 模板
            val renderResult = promptRuntime.render(promptKey, templateVariables)
            val prompt = if (renderResult.success) {
                renderResult.result
            } else {
                Log.w(TAG, "Template render failed: ${renderResult.errors}, using fallback")
                // 如果是行程提醒，使用备用 prompt
                buildFallbackProactivePrompt(role, promptKey, templateVariables)
            }

            Log.d(TAG, "Proactive prompt: ${prompt.take(200)}...")

            // 2. 创建系统消息作为上下文（不存入记忆，仅用于生成）
            val systemMessage = Message(
                id = UUID.randomUUID().toString(),
                sessionId = sessionId,
                sender = Sender.BOT,  // 使用 BOT 作为发送者，内容是系统提示
                type = MessageType.TEXT,
                content = prompt,
                timestamp = System.currentTimeMillis()
            )

            // 3. 构建意图结果（主动消息使用 CHAT 类型，使用 defaultChat 创建）
            val intentResult = IntentResult.defaultChat(prompt)

            // 4. 获取启用的工具
            val enabledTools = mcpManager.getEnabledToolDefinitions()

            // 5. 获取位置信息（可选）
            val locationInfo: LocationInfo? = locationCache.getCachedLocation()

            // 6. 构建生成请求
            val botMessageId = UUID.randomUUID().toString()
            val request = GenerationRequest(
                intent = intentResult,
                context = ConversationContext(
                    sessionId = sessionId,
                    messages = listOf(systemMessage),
                    longTermSummary = "",
                    metadata = ContextMetadata()
                ),
                role = role,
                constraints = GenerationConstraints(
                    maxTokens = 500,  // 主动消息通常较短
                    temperature = 0.7f
                ),
                imageDataList = emptyList(),
                quotedImageData = null,
                tools = enabledTools,
                userEmotionState = null,  // 主动消息不需要用户情绪
                botEmotionState = null,
                emotionHistory = null,
                behaviorParams = null,
                botEmotionHistory = null,
                messageId = botMessageId,
                locationInfo = locationInfo,
                serverSessionContext = mcpManager.getServerSessionContext()
            )

            // 7. 生成响应
            Log.d(TAG, "Generating proactive response for messageId: $botMessageId")
            val response = responseGenerator.generateAndLog(
                request,
                botMessageId,
                toolExecutionCallback,
                saveLog = true
            )
            Log.d(TAG, "Proactive response type: ${response::class.simpleName}")

            Result.success(response)
        } catch (e: Exception) {
            Log.e(TAG, "Failed to process proactive message", e)
            Result.failure(e)
        }
    }

    /**
     * 构建备用 prompt（模板渲染失败时使用）
     */
    private fun buildFallbackProactivePrompt(
        role: BotRole,
        promptKey: String,
        templateVariables: Map<String, Any>
    ): String {
        val activity = templateVariables["activity"] as? String ?: "任务"
        val time = templateVariables["time"] as? String ?: ""
        val location = templateVariables["location"] as? String ?: ""

        return when (promptKey) {
            PromptRuntime.SCHEDULER_AI_REMINDER -> {
                // AI 自己的行程 - 第一人称分享
                """【角色设定】
你是${role.name}，${role.description}

【当前行程】
时间：$time
活动：$activity${if (location.isNotBlank()) "\n地点：$location" else ""}

【场景说明】
这是你自己的行程安排。你要向用户分享你马上要去做的事情，就像朋友之间分享日常一样。

【说话风格要求 - 重要】
1. **这是分享，不是汇报**：你在告诉用户你接下来要做什么，像朋友聊天一样自然
2. **用第一人称（我）**：说"我"要去做什么，不要用第三人称
3. **日常口语**：用平时说话的方式，不要用书面语或正式表达
4. **简短自然**：一句话或两句话即可，不要长篇大论
5. **带一点情绪**：可以表现出期待、开心、随意等情绪
6. **不要像AI助手**：不要说"我将执行xxx任务"这种机械的话

请直接说出你接下来要做什么，像在和朋友分享你的日常安排。"""
            }
            PromptRuntime.SCHEDULER_USER_REMINDER -> {
                // 用户的行程 - 第二人称提醒
                """【角色设定】
你是${role.name}，${role.description}

【提醒事项】
时间：$time
活动：$activity${if (location.isNotBlank()) "\n地点：$location" else ""}

这是用户的行程，你要提醒他/她。用第二人称（你）来称呼用户。

【说话风格要求】
1. 像朋友一样提醒，不要像秘书或闹钟
2. 用日常口语，不要用正式或书面表达
3. 简短自然，一句话提醒即可
4. 可以带一点关心或调侃，符合你的性格
5. 不要说"作为xxx提醒您"、"请注意"这种正式话

请直接提醒用户，像朋友在旁边提醒一样自然。"""
            }
            else -> {
                // 默认 prompt
                "你是${role.name}。现在需要执行：$activity。请用自然的方式表达。"
            }
        }
    }

    /**
     * 意图识别
     * 获取历史对话消息作为上下文传入意图识别器
     */
    private suspend fun recognizeIntent(text: String, sessionId: String): IntentResult {
        // 获取历史对话消息（用于理解上下文，如代词指代）
        val historyMessages = if (sessionId.isNotEmpty()) {
            slidingWindowMemory.getRecentMessages(sessionId, 6)
                // 排除刚存入的当前用户消息（内容与 text 相同的最后一条）
                .filterNot { it.sender == Sender.USER && it.content == text &&
                    System.currentTimeMillis() - it.timestamp < 5000 }
        } else {
            emptyList()
        }

        Log.d(TAG, "Intent recognition with ${historyMessages.size} history messages")

        return if (preferencesStorage.intentRecognitionEnabled) {
            intentLLMRecognizer.recognize(
                UserInput(
                    text = text,
                    audioData = null,
                    imageData = null,
                    sessionId = sessionId
                ),
                historyMessages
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
                    // 使用统一的时间戳基准，确保消息顺序正确
                    val baseTimestamp = System.currentTimeMillis()
                    val sharedLogMessageId = messageId

                    // 检查是否有 MCP App 工具调用
                    val mcpAppMessages = handleMCPAppToolCalls(response.toolCalls, messageId, baseTimestamp)
                    if (mcpAppMessages.isNotEmpty()) {
                        Log.d(TAG, "Found ${mcpAppMessages.size} MCP App tool calls")
                        messages.addAll(mcpAppMessages)
                    }

                    // 记录成功的工具执行
                    val successCalls = response.toolCalls?.filter { it.isSuccess && it.result != null } ?: emptyList()
                    for (call in successCalls) {
                        val record = ToolExecutionRecord(
                            toolName = call.name,
                            toolType = determineToolType(call.name),
                            argumentsSummary = summarizeArguments(call.arguments),
                            resultSummary = sanitizeAndTruncateResult(call.result!!),
                            sequenceIndex = toolContextManager.nextSequenceIndex(sessionId),
                            timestamp = System.currentTimeMillis()
                        )
                        toolContextManager.recordToolExecution(sessionId, record)
                        Log.d(TAG, "Recorded tool execution: ${call.name} (seq=${record.sequenceIndex}, sessionId=$sessionId)")
                    }

                    // 无论是否有 MCP App，都要处理文本内容
                    if (response.text.isNotBlank()) {
                        val sentences = splitIntoSentences(response.text)
                        Log.d(TAG, "Split response into ${sentences.size} sentences")

                        // 文本消息的时间戳在 MCP App 消息之后
                        // MCP App 消息占用时间戳 0, 1, 2...，文本消息从 mcpAppMessages.size 开始
                        val textStartIndex = mcpAppMessages.size
                        sentences.forEachIndexed { index, sentence ->
                            messages.add(
                                ChatUiMessage(
                                    id = if (index == 0 && mcpAppMessages.isEmpty()) messageId else UUID.randomUUID().toString(),
                                    sender = Sender.BOT,
                                    type = "TEXT",
                                    content = sentence,
                                    timestamp = baseTimestamp + textStartIndex + index,  // 文本消息在 MCP App 之后
                                    intent = response.metadata.intent,
                                    logMessageId = sharedLogMessageId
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
                            intent = response.metadata.intent,
                            logMessageId = messageId
                        )
                    )

                    if (sessionId.isNotEmpty()) {
                        // 将本地图片转换为 Base64 存储到记忆中
                        val imageBase64 = if (response.imageUrl.startsWith("/") ||
                            response.imageUrl.startsWith("file://")) {
                            // 本地文件路径，读取并转换为 Base64
                            try {
                                val file = java.io.File(response.imageUrl)
                                if (file.exists()) {
                                    val bytes = file.readBytes()
                                    android.util.Base64.encodeToString(bytes, android.util.Base64.NO_WRAP)
                                } else {
                                    null
                                }
                            } catch (e: Exception) {
                                Log.w(TAG, "Failed to read local image: ${e.message}")
                                null
                            }
                        } else {
                            // 网络 URL，存储原始 URL
                            null
                        }

                        val botMsg = Message(
                            id = messageId,
                            sessionId = sessionId,
                            sender = Sender.BOT,
                            type = MessageType.IMAGE,
                            content = "图片",
                            timestamp = System.currentTimeMillis(),
                            metadata = mapOf(
                                "imageUrl" to response.imageUrl,
                                "imageBase64" to (imageBase64 ?: "")
                            )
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
                            intent = response.metadata.intent,
                            logMessageId = messageId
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
                            intent = response.metadata.intent,
                            logMessageId = messageId
                        )
                    )
                }

                is Response.MultiModalResponse -> {
                    // 拆分多模态响应为多个独立消息
                    // 所有消息共享同一个 logMessageId，用于日志关联
                    val baseTimestamp = System.currentTimeMillis()
                    val textContents = mutableListOf<String>()
                    val sharedLogMessageId = messageId  // 所有组件共享同一个日志ID

                    Log.d(TAG, "Processing MultiModalResponse with sharedLogMessageId: $sharedLogMessageId")
                    Log.d(TAG, "MultiModalResponse components count: ${response.components.size}")

                    response.components.forEachIndexed { index, component ->
                        Log.d(TAG, "Component[$index]: ${component::class.simpleName}")
                        when (component) {
                            is Response.ImageResponse -> {
                                val msgId = UUID.randomUUID().toString()
                                Log.d(TAG, "Creating ImageResponse message: id=$msgId, logMessageId=$sharedLogMessageId")
                                messages.add(
                                    ChatUiMessage(
                                        id = msgId,
                                        sender = Sender.BOT,
                                        type = "IMAGE",
                                        content = "图片",
                                        timestamp = baseTimestamp + index,
                                        imageUrl = component.imageUrl,
                                        intent = response.metadata.intent,
                                        logMessageId = sharedLogMessageId
                                    )
                                )
                            }
                            is Response.TextResponse -> {
                                val msgId = UUID.randomUUID().toString()
                                Log.d(TAG, "Creating TextResponse message: id=$msgId, logMessageId=$sharedLogMessageId")
                                messages.add(
                                    ChatUiMessage(
                                        id = msgId,
                                        sender = Sender.BOT,
                                        type = "TEXT",
                                        content = component.text,
                                        timestamp = baseTimestamp + index,
                                        intent = response.metadata.intent,
                                        logMessageId = sharedLogMessageId
                                    )
                                )
                                // 收集文本内容用于记忆存储
                                if (component.text.isNotBlank()) {
                                    textContents.add(component.text)
                                }
                            }
                            is Response.EmojiResponse -> {
                                messages.add(
                                    ChatUiMessage(
                                        id = UUID.randomUUID().toString(),
                                        sender = Sender.BOT,
                                        type = "EMOJI",
                                        content = component.emojis.joinToString(""),
                                        timestamp = baseTimestamp + index,
                                        emojis = component.emojis,
                                        intent = response.metadata.intent,
                                        logMessageId = sharedLogMessageId
                                    )
                                )
                            }
                            is Response.VoiceResponse -> {
                                messages.add(
                                    ChatUiMessage(
                                        id = UUID.randomUUID().toString(),
                                        sender = Sender.BOT,
                                        type = "VOICE",
                                        content = "[语音]",
                                        timestamp = baseTimestamp + index,
                                        intent = response.metadata.intent,
                                        logMessageId = sharedLogMessageId
                                    )
                                )
                            }
                            is Response.ErrorResponse -> {
                                messages.add(
                                    ChatUiMessage(
                                        id = UUID.randomUUID().toString(),
                                        sender = Sender.BOT,
                                        type = "TEXT",
                                        content = "错误: ${component.message}",
                                        timestamp = baseTimestamp + index,
                                        intent = response.metadata.intent,
                                        logMessageId = sharedLogMessageId
                                    )
                                )
                            }
                            else -> {
                                // 未知类型，跳过
                                Log.w(TAG, "Unknown component type in MultiModalResponse: ${component::class.simpleName}")
                            }
                        }
                    }

                    // 存入记忆
                    if (sessionId.isNotEmpty() && messages.isNotEmpty()) {
                        // 存储文本消息到记忆
                        if (textContents.isNotEmpty()) {
                            val fullText = textContents.joinToString("")
                            val botMsg = Message(
                                id = messageId,
                                sessionId = sessionId,
                                sender = Sender.BOT,
                                type = MessageType.TEXT,
                                content = fullText,
                                timestamp = System.currentTimeMillis()
                            )
                            slidingWindowMemory.remember(botMsg)
                        }

                        // 存储图片消息到记忆（取第一张图片）
                        val imageComponent = response.components.filterIsInstance<Response.ImageResponse>().firstOrNull()
                        if (imageComponent != null) {
                            val imageBase64 = if (imageComponent.imageUrl.startsWith("/") ||
                                imageComponent.imageUrl.startsWith("file://")) {
                                try {
                                    val file = java.io.File(imageComponent.imageUrl)
                                    if (file.exists()) {
                                        val bytes = file.readBytes()
                                        android.util.Base64.encodeToString(bytes, android.util.Base64.NO_WRAP)
                                    } else {
                                        null
                                    }
                                } catch (e: Exception) {
                                    Log.w(TAG, "Failed to read local image: ${e.message}")
                                    null
                                }
                            } else {
                                null
                            }

                            val imageMsg = Message(
                                id = "${messageId}_image",
                                sessionId = sessionId,
                                sender = Sender.BOT,
                                type = MessageType.IMAGE,
                                content = "图片",
                                timestamp = System.currentTimeMillis(),
                                metadata = mapOf(
                                    "imageUrl" to imageComponent.imageUrl,
                                    "imageBase64" to (imageBase64 ?: "")
                                )
                            )
                            slidingWindowMemory.remember(imageMsg)
                        }
                    }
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
     * 处理 MCP App 工具调用
     * 只渲染最后一次成功的工具调用
     * - 过滤掉失败的工具调用（result 包含 "错误"）
     * - 对于同一个工具名，只保留最后一次成功调用
     * @param toolCalls 工具调用列表
     * @param messageId 消息ID用于日志关联
     * @param baseTimestamp 基准时间戳，用于确保消息顺序正确
     */
    private fun handleMCPAppToolCalls(
        toolCalls: List<ResponseToolCall>?,
        messageId: String,
        baseTimestamp: Long
    ): List<ChatUiMessage> {
        if (toolCalls.isNullOrEmpty()) return emptyList()

        // 过滤并只保留最后一次成功的工具调用
        // 1. 过滤掉失败的调用（result 包含 "错误"）
        val successfulCalls = toolCalls.filter { tc ->
            tc.result != null && !tc.result.contains("错误")
        }

        if (successfulCalls.isEmpty()) {
            Log.d(TAG, "No successful MCP App tool calls, skip rendering")
            return emptyList()
        }

        // 2. 对于同一个工具名，只保留最后一次成功调用
        // 使用 map 按工具名去重，保留最后出现的（最新的）
        val lastSuccessfulCalls = successfulCalls
            .reversed()  // 反转列表，使最新的在前
            .distinctBy { it.name }  // 按名称去重，保留第一个（即最新的）
            .reversed()  // 恢复原始顺序

        Log.d(TAG, "Filtered MCP App tool calls: ${toolCalls.size} -> ${lastSuccessfulCalls.size}")

        val mcpAppMessages = mutableListOf<ChatUiMessage>()

        lastSuccessfulCalls.forEachIndexed { index, toolCall ->
            // 查找工具定义
            val tool = mcpManager.getToolByName(toolCall.name)

            // 检查是否有 UI 引用
            val uiUri = tool?.meta?.ui?.resourceUri
            if (uiUri != null) {
                val serverId = mcpManager.getServerIdByToolName(toolCall.name)
                val serverName = serverId?.let { mcpManager.getServerNameById(it) } ?: toolCall.name

                Log.d(TAG, "MCP App tool call: ${toolCall.name}, uiUri=$uiUri, serverId=$serverId, serverName=$serverName")

                mcpAppMessages.add(
                    ChatUiMessage(
                        id = UUID.randomUUID().toString(),
                        sender = Sender.BOT,
                        type = "MCP_APP",
                        content = tool.description,
                        timestamp = baseTimestamp + index,  // MCP App 消息使用较小的时间戳
                        intent = null,
                        logMessageId = messageId,
                        mcpAppUri = uiUri,
                        mcpAppServerId = serverId,
                        mcpAppToolName = serverName,  // 使用服务器名称
                        mcpAppTtlExpiresAt = System.currentTimeMillis() + 30 * 60 * 1000L  // 初始 TTL 30 分钟
                    )
                )
            }
        }

        return mcpAppMessages
    }

    /**
     * 将文本按句子分割
     */
    private fun splitIntoSentences(text: String): List<String> {
        if (text.isBlank()) return emptyList()

        val sentences = mutableListOf<String>()
        val singleDelimiters = setOf('。', '！', '？', '；', '!', '?', '\n')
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