package com.example.chat.ui.chat

import android.content.Context
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.qualifiers.ApplicationContext
import com.example.chat.core.emotion.BotEmotionManager
import com.example.chat.core.emotion.BotEmotionState
import com.example.chat.core.emotion.EmotionAnalyzer
import com.example.chat.core.emotion.EmotionMatcher
import com.example.chat.core.emotion.EmotionResponseStrategy
import com.example.chat.core.emotion.UserEmotionHistory
import com.example.chat.core.emotion.UserEmotionState
import com.example.chat.core.intent.IntentRecognizer
import com.example.chat.core.intent.IntentLLMRecognizer
import com.example.chat.core.intent.IntentResult
import com.example.chat.core.intent.IntentType
import com.example.chat.core.intent.UserInput
import com.example.chat.core.memory.*
import com.example.chat.core.protocol.MCPManager
import com.example.chat.core.protocol.toToolDefinition
import com.example.chat.core.response.*
import com.example.chat.core.role.BotRole
import com.example.chat.core.role.RoleManager
import com.example.chat.infra.asr.ASRService
import com.example.chat.infra.tts.TTSService
import com.example.chat.infra.tts.TTSState
import com.example.chat.infra.tts.TTSParams
import com.example.chat.infra.notification.NotificationHelper
import com.example.chat.infra.logging.ChatLogger
import com.example.chat.infra.storage.MessageDao
import com.example.chat.infra.storage.MessageEntity
import com.example.chat.infra.storage.PreferencesStorage
import com.example.chat.infra.storage.SecureStorage
import com.example.chat.infra.storage.SessionDao
import com.example.chat.infra.storage.SessionEntity
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import java.util.UUID
import javax.inject.Inject

/**
 * TODO: 重构 God Class - ChatViewModel 承担了太多职责
 * 应该拆分为以下 Manager 类：
 * - MessageManager: 消息发送/接收/持久化
 * - ToolExecutionManager: 工具调用执行
 * - MediaManager: 图片/表情包/ASR/TTS
 * - SessionManager: 会话管理
 *
 * 当前有 18 个构造函数参数，需要简化为 4-5 个 Manager 依赖
 */
@HiltViewModel
class ChatViewModel @Inject constructor(
    private val intentRecognizer: IntentRecognizer,
    private val intentLLMRecognizer: IntentLLMRecognizer,
    private val slidingWindowMemory: SlidingWindowMemory,
    private val contextManager: ContextManager,
    private val responseGenerator: ResponseGenerator,
    private val roleManager: RoleManager,
    private val ttsService: TTSService,
    private val asrService: ASRService,
    private val preferencesStorage: PreferencesStorage,
    private val secureStorage: SecureStorage,
    private val mcpManager: MCPManager,
    private val messageDao: MessageDao,
    private val sessionDao: SessionDao,
    private val emotionAnalyzer: EmotionAnalyzer,
    private val userEmotionHistory: UserEmotionHistory,
    private val botEmotionManager: BotEmotionManager,
    private val emotionResponseStrategy: EmotionResponseStrategy,
    private val chatLogger: ChatLogger,
    @ApplicationContext private val appContext: Context
) : ViewModel() {

    private val _uiState = MutableStateFlow(ChatUiState())
    val uiState: StateFlow<ChatUiState> = _uiState.asStateFlow()

    // Session ID is now dynamic based on current role
    private var sessionId: String = ""

    init {
        // Load MCP servers and connect
        val savedServers = secureStorage.getMCPServers()
        mcpManager.loadServers(savedServers)


        val currentRole = roleManager.getActiveRole()
        _uiState.update {
            it.copy(currentRole = currentRole, ttsEnabled = preferencesStorage.ttsEnabled)
        }

        // Initialize session and load messages for current role
        viewModelScope.launch {
            initializeSessionForCurrentRole()
        }

        // Observe MCP tools
        viewModelScope.launch {
            mcpManager.availableTools.collect { tools ->
                _uiState.update { it.copy(availableTools = tools) }
            }
        }

        viewModelScope.launch {
            mcpManager.enabledTools.collect { enabledIds ->
                _uiState.update { it.copy(enabledToolIds = enabledIds) }
            }
        }

        // Connect to enabled MCP servers
        viewModelScope.launch {
            mcpManager.connectAllEnabled()
        }

        // Observe ASR state - 实时更新 liveTranscription（录音过程中显示在浮层）
        viewModelScope.launch {
            asrService.transcription.collect { text ->
                // 只有在录音过程中才更新 liveTranscription
                if (_uiState.value.isRecording) {
                    _uiState.update { it.copy(liveTranscription = text) }
                }
            }
        }

        viewModelScope.launch {
            asrService.isListening.collect { isListening ->
                _uiState.update { it.copy(isRecording = isListening) }
            }
        }

        // Observe ASR errors
        viewModelScope.launch {
            asrService.error.collect { error ->
                error?.let {
                    _uiState.update { state -> state.copy(error = it) }
                }
            }
        }

        // Observe TTS state
        viewModelScope.launch {
            ttsService.state.collect { ttsState ->
                _uiState.update { it.copy(isSpeaking = ttsState is TTSState.Speaking) }
            }
        }
    }

    fun onEvent(event: ChatUiEvent) {
        when (event) {
            is ChatUiEvent.SendMessage -> sendMessage(event.text, event.imageUri, event.hideTextInBubble)
            is ChatUiEvent.SendVoice -> sendVoiceMessage(event.audioData)
            is ChatUiEvent.SendImage -> sendImageMessage(event.imageUri)
            ChatUiEvent.StartRecording -> startRecording()
            ChatUiEvent.StopRecording -> stopRecording()
            ChatUiEvent.CancelRecording -> cancelRecording()
            ChatUiEvent.ToggleRole -> toggleRole()
            is ChatUiEvent.SelectRole -> selectRole(event.roleId)
            ChatUiEvent.ClearChat -> clearChat()
            ChatUiEvent.Retry -> retry()
            ChatUiEvent.DismissError -> dismissError()
            ChatUiEvent.RefreshRole -> refreshRole()
            is ChatUiEvent.ToggleTool -> toggleTool(event.toolId)
            ChatUiEvent.ToggleToolsPanel -> toggleToolsPanel()
            ChatUiEvent.RefreshTools -> refreshTools()
            ChatUiEvent.ToggleSpeaker -> toggleSpeaker()
            ChatUiEvent.ToggleExpandMenu -> { /* Handled in Activity */ }
            ChatUiEvent.ToggleEmojiPicker -> { /* Handled in Activity */ }
            is ChatUiEvent.QuoteMessage -> quoteMessage(event.messageId, event.sender, event.content, event.isImage)
            ChatUiEvent.RemoveQuote -> removeQuote()
        }
    }

    /**
     * 引用消息
     */
    private fun quoteMessage(messageId: String, sender: String, content: String, isImage: Boolean) {
        _uiState.update {
            it.copy(
                quotedMessage = QuotedMessage(
                    messageId = messageId,
                    sender = sender,
                    content = if (isImage) "[图片]" else content,
                    isImage = isImage
                )
            )
        }
    }

    /**
     * 取消引用
     */
    private fun removeQuote() {
        _uiState.update { it.copy(quotedMessage = null) }
    }

    private fun sendMessage(text: String, imageUri: String? = null, hideTextInBubble: Boolean = false) {
        viewModelScope.launch {
            // Immediately show loading state and clear previous tool calls
            _uiState.update {
                it.copy(
                    isLoading = true,
                    isTyping = true,
                    typingMessage = "思考中...",
                    currentToolCalls = emptyList(),  // 发送新消息时清空之前的工具调用状态
                    isWaitingForToolResults = false
                )
            }

            // Convert image URI to base64 if present
            val imageData = imageUri?.let { uriString ->
                try {
                    val uri = android.net.Uri.parse(uriString)
                    val inputStream = com.example.chat.ChatApplication.appContext.contentResolver.openInputStream(uri)
                    val bytes = inputStream?.readBytes()
                    inputStream?.close()
                    bytes?.let { android.util.Base64.encodeToString(it, android.util.Base64.NO_WRAP) }
                } catch (e: Exception) {
                    android.util.Log.e("ChatViewModel", "Failed to read image: ${e.message}")
                    null
                }
            }

            // 获取引用消息
            val quotedMessage = _uiState.value.quotedMessage

            // Determine message type
            val messageType = if (imageUri != null) "IMAGE" else "TEXT"

            // 构建消息内容（包含引用）
            val messageContent = if (quotedMessage != null) {
                val quotePrefix = "「${quotedMessage.sender}: ${quotedMessage.content}」\n"
                quotePrefix + text
            } else {
                text
            }

            // Create user message
            val userMessage = Message(
                id = UUID.randomUUID().toString(),
                sessionId = sessionId,
                sender = Sender.USER,
                type = if (imageUri != null) MessageType.IMAGE else MessageType.TEXT,
                content = messageContent,
                timestamp = System.currentTimeMillis()
            )

            // Add to UI - keep typing indicator visible
            val uiMessage = ChatUiMessage(
                id = userMessage.id,
                sender = Sender.USER,
                type = messageType,
                content = messageContent,
                timestamp = userMessage.timestamp,
                localImageUri = imageUri,
                hideTextInBubble = hideTextInBubble
            )
            _uiState.update {
                it.copy(
                    messages = it.messages + uiMessage,
                    inputText = "",
                    quotedMessage = null,  // 清除引用
                    isLoading = true,
                    isTyping = true,
                    typingMessage = "思考中..."
                )
            }

            // Persist user message
            saveMessage(uiMessage)

            // Store in memory (短期记忆)
            if (sessionId.isNotEmpty()) {
                slidingWindowMemory.remember(userMessage)
            } else {
                android.util.Log.w("ChatViewModel", "Session not initialized, skipping memory storage")
            }

            try {
                // 分析用户输入的情感（使用LLM）
                val userEmotionState = emotionAnalyzer.analyzeUserInput(text)
                android.util.Log.d("ChatViewModel", "User emotion: ${userEmotionState.getEmotionLabel()}, intensity: ${userEmotionState.intensity}")

                // 记录用户情感到历史
                userEmotionHistory.addEmotion(userEmotionState)

                // Intent recognition - use LLM if enabled
                val intentResult = if (preferencesStorage.intentRecognitionEnabled) {
                    intentLLMRecognizer.recognize(
                        UserInput(
                            text = text,
                            audioData = null,
                            imageData = imageData?.toByteArray(),
                            sessionId = sessionId
                        )
                    )
                } else {
                    intentRecognizer.recognize(
                        UserInput(
                            text = text,
                            audioData = null,
                            imageData = imageData?.toByteArray(),
                            sessionId = sessionId
                        )
                    )
                }

                // Update typing message based on intent
                val typingMessage = when (intentResult.intent) {
                    IntentType.IMAGE_GENERATE -> "正在翻找相册..."
                    IntentType.VOICE_INPUT -> "正在处理语音..."
                    IntentType.SYSTEM_COMMAND -> "正在处理命令..."
                    else -> "思考中..."
                }
                val isGeneratingImage = intentResult.intent == IntentType.IMAGE_GENERATE
                _uiState.update { it.copy(typingMessage = typingMessage, isGeneratingImage = isGeneratingImage) }

                // 记忆提取：仅当 IntentType 为 CHAT 时才提取到后端
                if (sessionId.isNotEmpty()) {
                    val userNickname = preferencesStorage.userNickname ?: "用户"
                    val botName = roleManager.getActiveRole()?.name ?: "助手"
                    viewModelScope.launch {
                        contextManager.rememberWithKG(sessionId, userMessage, intentResult.intent, userNickname, botName)
                    }
                }

                // Generate response (使用增强上下文，包含知识图谱记忆)
                val context = contextManager.getEnhancedContext(sessionId)
                val role = roleManager.getActiveRole() ?: return@launch

                // Create message ID upfront for logging
                val botMessageId = UUID.randomUUID().toString()
                val enabledTools = mcpManager.getEnabledToolDefinitions()

                if(intentResult.intent == IntentType.MCP_INVOKE || intentResult.intent == IntentType.DEVICE_CONTROL){
                    android.util.Log.d("ChatViewModel", "========== Intent: ${intentResult.intent} ==========")
                    android.util.Log.d("ChatViewModel", "Enabled tools count: ${enabledTools.size}")
                    enabledTools.forEach { tool ->
                        android.util.Log.d("ChatViewModel", "  Tool: ${tool.function.name}")
                    }
                }

                // 更新Bot情绪状态（基于用户输入）
                botEmotionManager.updateOnUserMessage(text, userEmotionState)
                updateBotEmotionState()
                android.util.Log.d("ChatViewModel", "Bot emotion: ${botEmotionManager.getCurrentState().mood}, anger=${botEmotionManager.getCurrentState().angerLevel}")

                // 检查是否应该使用冷淡回复（愤怒状态）
                if (botEmotionManager.shouldUseColdResponse()) {
                    val coldResponse = botEmotionManager.getColdResponse()
                    val botMessageId = UUID.randomUUID().toString()
                    val botMessage = ChatUiMessage(
                        id = botMessageId,
                        sender = Sender.BOT,
                        type = "TEXT",
                        content = coldResponse,
                        timestamp = System.currentTimeMillis()
                    )
                    _uiState.update {
                        it.copy(
                            messages = it.messages + botMessage,
                            isLoading = false,
                            isTyping = false
                        )
                    }
                    saveMessage(botMessage)
                    // 不执行工具调用，直接返回
                    return@launch
                }

                val request = GenerationRequest(
                    intent = intentResult,
                    context = context,
                    role = role,
                    constraints = GenerationConstraints(
                        maxTokens = preferencesStorage.maxTokens,
                        temperature = preferencesStorage.temperature
                    ),
                    imageData = imageData,
                    tools = enabledTools,
                    userEmotionState = userEmotionState,
                    botEmotionState = botEmotionManager.getCurrentState(),
                    emotionHistory = userEmotionHistory,
                    messageId = botMessageId
                )

                // Generate response
                android.util.Log.d("ChatViewModel", "========== Calling generate ==========")
                android.util.Log.d("ChatViewModel", "botMessageId: $botMessageId")

                // Create tool execution callback to update UI
                val toolCallback = object : ResponseGenerator.ToolExecutionCallback {
                    override fun onToolStart(toolName: String, arguments: String) {
                        android.util.Log.d("ChatViewModel", "Tool started: $toolName")
                        // Update UI to show loading state
                        _uiState.update { state ->
                            state.copy(
                                currentToolCalls = listOf(
                                    ToolCallInfo(
                                        id = "current",
                                        name = toolName,
                                        arguments = arguments,
                                        isLoading = true
                                    )
                                ),
                                isWaitingForToolResults = true
                            )
                        }
                    }

                    override fun onToolResult(toolName: String, result: String, isError: Boolean) {
                        android.util.Log.d("ChatViewModel", "Tool result: $toolName -> $result (error=$isError)")
                        // Update UI to show result
                        _uiState.update { state ->
                            state.copy(
                                currentToolCalls = listOf(
                                    ToolCallInfo(
                                        id = "current",
                                        name = toolName,
                                        arguments = "",
                                        result = result,
                                        isLoading = false,
                                        error = if (isError) result else null,
                                        resultTimestamp = System.currentTimeMillis()
                                    )
                                ),
                                isWaitingForToolResults = false
                            )
                        }
                    }
                }

                val response = responseGenerator.generateAndLog(request, botMessageId, toolCallback)
                android.util.Log.d("ChatViewModel", "Response type: ${response::class.simpleName}")
                if (response is Response.TextResponse) {
                    android.util.Log.d("ChatViewModel", "Tool calls in response: ${response.toolCalls?.size ?: 0}")
                }
                android.util.Log.d("ChatViewModel", "========== generate completed ==========")

                // Note: Tool calls are now handled inside generateAndLog with callback
                // The response returned is already the final response after tool execution
                val finalResponse = response

                // 处理文本响应：按句子分割成多个消息气泡，逐个显示
                // 注意：ImageResponse 需要单独处理，不放入 responseText 以免创建 TEXT 类型消息
                val responseText = when (finalResponse) {
                    is Response.TextResponse -> finalResponse.text
                    is Response.EmojiResponse -> finalResponse.emojis.joinToString("")
                    else -> null
                }

                // 处理 ImageResponse - 直接创建 IMAGE 类型消息
                if (finalResponse is Response.ImageResponse) {
                    val botMessage = messageFromResponse(finalResponse, botMessageId)
                    _uiState.update {
                        it.copy(
                            messages = it.messages + botMessage,
                            isLoading = false,
                            isTyping = false,
                            isGeneratingImage = false,
                            isWaitingForToolResults = false,
                            currentToolCalls = emptyList()
                        )
                    }
                    saveMessage(botMessage)

                    // 存入记忆
                    if (sessionId.isNotEmpty()) {
                        val botMsg = Message(
                            id = botMessageId,
                            sessionId = sessionId,
                            sender = Sender.BOT,
                            type = MessageType.IMAGE,
                            content = "图片",
                            timestamp = System.currentTimeMillis()
                        )
                        slidingWindowMemory.remember(botMsg)
                    }
                } else if (responseText != null) {
                    // 按句子分割
                    val sentences = splitIntoSentences(responseText)
                    android.util.Log.d("ChatViewModel", "Split response into ${sentences.size} sentences")

                    // 先添加第一个句子
                    val firstMsg = ChatUiMessage(
                        id = botMessageId,
                        sender = Sender.BOT,
                        type = "TEXT",
                        content = sentences.firstOrNull() ?: "",
                        timestamp = System.currentTimeMillis()
                    )
                    _uiState.update {
                        it.copy(
                            messages = it.messages + firstMsg,
                            isLoading = false,
                            isTyping = true,
                            isGeneratingImage = false,
                            isWaitingForToolResults = false
                            // 注意：不清空 currentToolCalls，让灵动岛自动隐藏
                        )
                    }
                    saveMessage(firstMsg)

                    // 逐个显示剩余句子，每隔100ms添加一个
                    sentences.drop(1).forEachIndexed { index, sentence ->
                        delay(100)
                        val msgId = UUID.randomUUID().toString()
                        val msg = ChatUiMessage(
                            id = msgId,
                            sender = Sender.BOT,
                            type = "TEXT",
                            content = sentence,
                            timestamp = System.currentTimeMillis()
                        )
                        _uiState.update {
                            it.copy(messages = it.messages + msg)
                        }
                        saveMessage(msg)
                    }

                    // 所有句子显示完成，清空工具调用状态
                    _uiState.update {
                        it.copy(
                            isTyping = false,
                            isWaitingForToolResults = false,
                            currentToolCalls = emptyList()
                        )
                    }

                    // 合并所有句子内容存入记忆
                    val fullContent = sentences.joinToString("")
                    val botMsg = Message(
                        id = botMessageId,
                        sessionId = sessionId,
                        sender = Sender.BOT,
                        type = MessageType.TEXT,
                        content = fullContent,
                        timestamp = System.currentTimeMillis()
                    )
                    if (sessionId.isNotEmpty()) {
                        val userNickname = preferencesStorage.userNickname ?: "用户"
                        val botName = roleManager.getActiveRole()?.name ?: "助手"
                        slidingWindowMemory.remember(botMsg)
                        viewModelScope.launch {
                            contextManager.rememberWithKG(sessionId, botMsg, IntentType.CHAT, userNickname, botName)
                        }
                    }
                } else {
                    // 其他响应类型（VoiceResponse, MultiModalResponse, ErrorResponse）直接显示
                    val botMessage = messageFromResponse(finalResponse, botMessageId)
                    _uiState.update {
                        it.copy(
                            messages = it.messages + botMessage,
                            isLoading = false,
                            isTyping = false,
                            isGeneratingImage = false,
                            isWaitingForToolResults = false,
                            currentToolCalls = emptyList()
                        )
                    }
                    saveMessage(botMessage)
                }

                // Show notification for final response (only when app is in background)
                if (finalResponse is Response.TextResponse && !_uiState.value.isInForeground) {
                    val activeRole = roleManager.getActiveRole()
                    if (activeRole != null) {
                        val responseText = finalResponse.text
                        val displayContent = if (responseText.length > 100) responseText.take(100) + "..." else responseText
                        android.util.Log.d("ChatViewModel", "Showing response notification: ${displayContent}")
                        NotificationHelper.showTaskResultNotification(
                            context = appContext,
                            roleName = activeRole.name,
                            roleId = activeRole.id,
                            title = "miku",
                            content = displayContent,
                            messageId = botMessageId
                        )
                    }
                }

                // TTS if enabled
                if (preferencesStorage.ttsEnabled && finalResponse is Response.TextResponse) {
                    val voiceName = preferencesStorage.ttsVoiceName
                    val result = ttsService.speak(finalResponse.text, TTSParams(voiceName = voiceName))
                    if (result.isFailure) {
                        android.util.Log.e("ChatViewModel", "TTS speak failed: ${result.exceptionOrNull()?.message}")
                    }
                }

                // Async emotion analysis and auto-send emoji (after response is returned)
                if (preferencesStorage.autoSendEmojiEnabled && finalResponse is Response.TextResponse) {
                    viewModelScope.launch {
                        try {
                            val emotionResult = emotionAnalyzer.analyze(finalResponse.text)
                            if (emotionResult.shouldTrigger()) {
                                val matchedStickerName = EmotionMatcher.findBestMatch(emotionResult)
                                if (matchedStickerName != null) {
                                    // Get fileName from sticker name
                                    val fileName = com.example.chat.core.emotion.StickerEmotionMapping.getFileName(matchedStickerName)
                                    if (fileName != null) {
                                        android.util.Log.d("ChatViewModel", "Auto-sending emoji: $matchedStickerName, fileName: $fileName")
                                        // Create emoji sticker object
                                        val sticker = EmojiSticker(
                                            id = matchedStickerName.hashCode().toString(),
                                            name = matchedStickerName,
                                            fileName = fileName
                                        )
                                        // Copy to cache
                                        val cacheUri = EmojiStickerLoader.copyToCache(appContext, sticker)
                                        if (cacheUri != null) {
                                            // Create and send emoji message
                                            val emojiMessageId = UUID.randomUUID().toString()
                                            val emojiBotMessage = ChatUiMessage(
                                                id = emojiMessageId,
                                                sender = Sender.BOT,
                                                type = "EMOJI",
                                                content = matchedStickerName, // 表情包描述，用于预览显示
                                                timestamp = System.currentTimeMillis(),
                                                hideTextInBubble = true,
                                                localImageUri = cacheUri.toString(),
                                                emojis = listOf(matchedStickerName)
                                            )
                                            // Add to UI
                                            _uiState.update {
                                                it.copy(messages = it.messages + emojiBotMessage)
                                            }
                                            // Persist emoji message
                                            saveMessage(emojiBotMessage)
                                        }
                                    }
                                }
                            }
                        } catch (e: Exception) {
                            android.util.Log.e("ChatViewModel", "Auto emoji failed: ${e.message}")
                        }
                    }
                }
            } catch (e: Exception) {
                _uiState.update {
                    it.copy(
                        isLoading = false,
                        isTyping = false,
                        isGeneratingImage = false,
                        error = e.message
                    )
                }
            }
        }
    }

    /**
     * Split text into sentences by delimiters: 。！？……；：,.!?:
     * 【】和（）成对出现，不会单独分割
     * 注意：逗号（，）和顿号（、）不作为分隔符
     */
    private fun splitIntoSentences(text: String): List<String> {
        if (text.isBlank()) return emptyList()

        val sentences = mutableListOf<String>()
        val singleDelimiters = setOf('。', '！', '？', '；', '：', '!', '?', ':', '\n')
        // 中文省略号 … (U+2026)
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

    /**
     * Handle MCP tool calls and continue response generation
     */
    private suspend fun handleToolCallsAndContinue(
        response: Response.TextResponse,
        toolCalls: List<ResponseToolCall>,
        intentResult: IntentResult,
        activeRole: BotRole
    ): Response.TextResponse {
        val toolCallInfos = mutableListOf<ToolCallInfo>()

        // Show tool calls in UI
        _uiState.update {
            it.copy(
                currentToolCalls = toolCalls.map { tc ->
                    ToolCallInfo(
                        id = tc.id,
                        name = tc.name,
                        arguments = tc.arguments,
                        isLoading = true
                    )
                },
                isWaitingForToolResults = true
            )
        }
        android.util.Log.d("ChatViewModel", "handleToolCallsAndContinue: currentToolCalls set to ${toolCalls.size} items, isWaitingForToolResults=true")

        // Get AndroidToolCenter instance
        val androidToolCenter = com.example.chat.infra.androidtool.AndroidToolCenter.getInstance(appContext)

        // Invoke each tool
        val results = mutableListOf<Pair<String, String>>()
        for (tc in toolCalls) {
            // Check if it's a device control tool
            val isDeviceControlTool = tc.name in com.example.chat.infra.androidtool.DeviceControlToolProvider.DEVICE_CONTROL_TOOL_NAMES
            val args = com.google.gson.Gson().fromJson(tc.arguments, Map::class.java) as Map<String, Any?>

            if (isDeviceControlTool) {
                // Device control tool - use AndroidToolCenter with authorization
                try {
                    val args = com.google.gson.Gson().fromJson(tc.arguments, Map::class.java)
                        as Map<String, Any?>

                    val toolResult = androidToolCenter.callByMethodNameSuspend(tc.name, args)

                    val resultText = when (toolResult) {
                        is com.example.chat.infra.androidtool.ToolResult.Success -> {
                            toolResult.value?.toString() ?: "执行成功"
                        }
                        is com.example.chat.infra.androidtool.ToolResult.Error -> {
                            "错误: ${toolResult.message}"
                        }
                        is com.example.chat.infra.androidtool.ToolResult.PendingAuthorization -> {
                            "需要授权: ${toolResult.operation}"
                        }
                    }

                    results.add(tc.id to resultText)

                    // Update UI
                    _uiState.update { state ->
                        state.copy(
                            currentToolCalls = state.currentToolCalls.map { info ->
                                if (info.id == tc.id) {
                                    info.copy(
                                        result = resultText,
                                        isLoading = false,
                                        error = if (toolResult is com.example.chat.infra.androidtool.ToolResult.Error) toolResult.message else null
                                    )
                                } else info
                            }
                        )
                    }
                } catch (e: Exception) {
                    results.add(tc.id to "错误: ${e.message}")
                    _uiState.update { state ->
                        state.copy(
                            currentToolCalls = state.currentToolCalls.map { info ->
                                if (info.id == tc.id) {
                                    info.copy(
                                        result = "错误: ${e.message}",
                                        isLoading = false,
                                        error = e.message
                                    )
                                } else info
                            }
                        )
                    }
                }
            } else {
                // MCP tool - use mcpManager
                val serverId = findServerForTool(tc.name)
                android.util.Log.d("ChatViewModel", "MCP tool ${tc.name}: serverId=$serverId")
                if (serverId != null) {
                    try {
                        // Parse arguments
                        val args = com.google.gson.Gson().fromJson(tc.arguments, Map::class.java)
                            as Map<String, Any?>

                        val result = mcpManager.invokeTool(serverId, tc.name, args)

                        val resultText = if (result.success) {
                            result.result?.toString() ?: "执行成功"
                        } else {
                            "错误: ${result.error}"
                        }

                        results.add(tc.id to resultText)

                        // Update UI
                        _uiState.update { state ->
                            state.copy(
                                currentToolCalls = state.currentToolCalls.map { info ->
                                    if (info.id == tc.id) {
                                        info.copy(
                                            result = resultText,
                                            isLoading = false,
                                            error = if (!result.success) result.error else null
                                        )
                                    } else info
                                }
                            )
                        }
                    } catch (e: Exception) {
                        results.add(tc.id to "错误: ${e.message}")
                        _uiState.update { state ->
                            state.copy(
                                currentToolCalls = state.currentToolCalls.map { info ->
                                    if (info.id == tc.id) {
                                        info.copy(
                                            result = "错误: ${e.message}",
                                            isLoading = false,
                                            error = e.message
                                        )
                                    } else info
                                }
                            )
                        }
                    }
                } else {
                    results.add(tc.id to "错误: 未找到工具 ${tc.name}")
                }
            }
        }

        // Collect tool results for LLM follow-up
        val toolResultsWithResults = results.map { (id, resultText) ->
            ResponseToolCall(
                id = id,
                name = toolCalls.find { it.id == id }?.name ?: "",
                arguments = toolCalls.find { it.id == id }?.arguments ?: "{}",
                result = resultText
            )
        }

        // Send tool results back to LLM to get final response
        val responseId = (response as? Response.TextResponse)?.metadata?.responseId ?: ""
        if (responseId.isNotEmpty()) {
            try {
                val finalResponseText = responseGenerator.generateWithToolResults(
                    previousResponseId = responseId,
                    toolResults = toolResultsWithResults,
                    intent = intentResult,
                    role = activeRole,
                    context = ConversationContext(
                        sessionId = sessionId,
                        messages = emptyList(),
                        longTermSummary = "",
                        metadata = ContextMetadata()
                    ),
                    tools = mcpManager.getEnabledToolDefinitions(),
                    executedToolsCollector = null,
                    skipLogUpdate = false
                )
                // Return the final response with text from LLM
                return if (finalResponseText is Response.TextResponse) {
                    finalResponseText.copy(toolCalls = null) // Clear tool calls to avoid reprocessing
                } else {
                    finalResponseText as? Response.TextResponse ?: response
                }
            } catch (e: Exception) {
                android.util.Log.e("ChatViewModel", "generateWithToolResults failed: ${e.message}")
                // Fall back to returning the original response
            }
        }

        // 注意：工具执行结果已经在 currentToolCalls 中显示
        // Bot的回复保持原始的自然语言格式，不追加工具结果
        // 这样用户看到的回复是"已经打开微信啦"而不是"🔧 工具调用结果: launchApp: true"
        return response
    }

    /**
     * Find which MCP server has this tool
     */
    private fun findServerForTool(toolName: String): String? {
        val servers = mcpManager.servers.value
        for (server in servers) {
            if (server.tools.any { it.name == toolName }) {
                return server.id
            }
        }
        return null
    }

    private fun sendVoiceMessage(audioData: ByteArray) {
        viewModelScope.launch {
            _uiState.update { it.copy(isLoading = true) }

            // ASR will update inputText, put it in input box for user to send manually
            val text = asrService.transcription.value
            if (text.isNotEmpty()) {
                _uiState.update {
                    it.copy(
                        inputText = text,
                        isLoading = false
                    )
                }
            } else {
                _uiState.update {
                    it.copy(
                        isLoading = false,
                        error = "语音识别失败"
                    )
                }
            }
        }
    }

    private fun sendImageMessage(imageUri: String) {
        sendMessage("", imageUri)
    }

    private var recordingTimerJob: Job? = null

    private fun startRecording() {
        viewModelScope.launch {
            val result = asrService.startListening()
            if (result.isFailure) {
                // Show error to user
                val errorMsg = result.exceptionOrNull()?.message ?: "录音启动失败"
                _uiState.update { it.copy(error = errorMsg) }
                return@launch
            }
            // Start duration timer
            recordingTimerJob?.cancel()
            recordingTimerJob = launch {
                var duration = 0
                while (isActive) {
                    delay(1000)
                    duration++
                    _uiState.update { it.copy(recordingDuration = duration) }
                }
            }
        }
    }

    private fun stopRecording() {
        recordingTimerJob?.cancel()
        recordingTimerJob = null
        viewModelScope.launch {
            asrService.stopListening()
            // 获取最终识别结果并注入到输入框
            val text = asrService.transcription.value
            _uiState.update { it.copy(
                recordingDuration = 0,
                liveTranscription = "",  // 清除实时显示
                inputText = text  // 将识别结果注入输入框
            ) }
        }
    }

    private fun cancelRecording() {
        recordingTimerJob?.cancel()
        recordingTimerJob = null
        viewModelScope.launch {
            asrService.stopListening()
            // 清除所有录音相关状态
            _uiState.update { it.copy(
                inputText = "",
                recordingDuration = 0,
                liveTranscription = ""
            ) }
        }
    }

    private fun toggleSpeaker() {
        val newTtsEnabled = !preferencesStorage.ttsEnabled
        preferencesStorage.ttsEnabled = newTtsEnabled
        _uiState.update { it.copy(ttsEnabled = newTtsEnabled) }
    }

    private fun toggleRole() {
        val roles = roleManager.listRoles()
        val currentRole = _uiState.value.currentRole
        val currentIndex = roles.indexOfFirst { it.id == currentRole?.id }
        val nextIndex = (currentIndex + 1) % roles.size
        selectRole(roles[nextIndex].id)
    }

    private fun selectRole(roleId: String) {
        roleManager.setActiveRole(roleId)
        _uiState.update {
            it.copy(currentRole = roleManager.getActiveRole())
        }
        // Re-initialize session and load messages for the new role
        viewModelScope.launch {
            initializeSessionForCurrentRole()
        }
    }

    private fun clearChat() {
        slidingWindowMemory.forget(sessionId)
        viewModelScope.launch {
            contextManager.clearContext(sessionId)
        }
        // Clear messages from database for this session
        viewModelScope.launch {
            try {
                messageDao.deleteMessagesBySession(sessionId)
            } catch (e: Exception) {
                android.util.Log.e("ChatViewModel", "Failed to clear messages: ${e.message}")
            }
        }
        _uiState.update {
            it.copy(messages = emptyList())
        }
    }

    private fun retry() {
        val lastUserMessage = _uiState.value.messages.lastOrNull { it.sender == Sender.USER }
        lastUserMessage?.let {
            _uiState.update { state ->
                state.copy(messages = state.messages.filter { msg -> msg.id != it.id })
            }
            sendMessage(it.content)
        }
    }

    private fun dismissError() {
        _uiState.update { it.copy(error = null) }
    }

    private fun refreshRole() {
        // Re-fetch the active role from roleManager in case it was updated
        val updatedRole = roleManager.getActiveRole()
        _uiState.update {
            it.copy(currentRole = updatedRole)
        }
    }

    private fun toggleTool(toolId: String) {
        mcpManager.toggleTool(toolId)
    }

    private fun toggleToolsPanel() {
        _uiState.update { it.copy(isToolsExpanded = !it.isToolsExpanded) }
    }

    /**
     * Update foreground state - called from Activity lifecycle
     */
    fun setInForeground(inForeground: Boolean) {
        _uiState.update { it.copy(isInForeground = inForeground) }
    }

    private fun refreshTools() {
        viewModelScope.launch {
            mcpManager.refreshAllTools()
        }
    }

    private fun messageFromResponse(response: Response, messageId: String): ChatUiMessage {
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
     * Initialize or get session for current role
     */
    private suspend fun initializeSessionForCurrentRole() {
        val role = roleManager.getActiveRole() ?: return
        val roleId = role.id

        // Find existing session for this role or create new one
        var session = sessionDao.getSessionByRole(roleId)
        if (session == null) {
            // Create new session for this role
            val newSessionId = java.util.UUID.randomUUID().toString()
            session = SessionEntity(
                id = newSessionId,
                title = role.name,
                createdAt = System.currentTimeMillis(),
                updatedAt = System.currentTimeMillis(),
                roleId = roleId
            )
            sessionDao.insertSession(session)
            android.util.Log.d("ChatViewModel", "Created new session ${newSessionId} for role ${roleId}")
        }

        sessionId = session.id
        android.util.Log.d("ChatViewModel", "Using session ${sessionId} for role ${roleId}")

        _uiState.update { it.copy(sessionId = sessionId) }

        // Observe messages using Flow for real-time updates
        observeMessages()
    }

    /**
     * Observe messages using Flow for real-time updates
     * This will automatically refresh the UI when new messages are saved
     */
    private fun observeMessages() {
        if (sessionId.isEmpty()) return

        viewModelScope.launch {
            messageDao.getMessagesBySession(sessionId).collect { entities ->
                val messages = entities.map { entity ->
                    val metadata = extractMetadataFromJson(entity.metadataJson)
                    ChatUiMessage(
                        id = entity.id,
                        sender = if (entity.sender == "USER") Sender.USER else Sender.BOT,
                        type = entity.type,
                        content = entity.content,
                        timestamp = entity.timestamp,
                        imageUrl = metadata["imageUrl"],
                        localImageUri = metadata["localImageUri"],
                        hideTextInBubble = metadata["hideTextInBubble"] == "true"
                    )
                }
                // 首次加载完成后关闭加载状态
                _uiState.update { it.copy(
                    messages = messages,
                    isInitialLoading = false
                ) }
                android.util.Log.d("ChatViewModel", "Messages updated via Flow: ${messages.size}")
            }
        }
    }

    /**
     * Load persisted messages for the current session (legacy, use observeMessages instead)
     */
    private suspend fun loadMessages() {
        try {
            val entities = messageDao.getRecentMessages(sessionId, 100)
            val messages = entities.map { entity ->
                val metadata = extractMetadataFromJson(entity.metadataJson)
                ChatUiMessage(
                    id = entity.id,
                    sender = if (entity.sender == "USER") Sender.USER else Sender.BOT,
                    type = entity.type,
                    content = entity.content,
                    timestamp = entity.timestamp,
                    imageUrl = metadata["imageUrl"],
                    localImageUri = metadata["localImageUri"],
                    hideTextInBubble = metadata["hideTextInBubble"] == "true"
                )
            }
            _uiState.update { it.copy(messages = messages) }
        } catch (e: Exception) {
            android.util.Log.e("ChatViewModel", "Failed to load messages: ${e.message}")
        }
    }

    /**
     * Extract metadata from JSON
     */
    private fun extractMetadataFromJson(metadataJson: String?): Map<String, String> {
        if (metadataJson.isNullOrBlank()) return emptyMap()
        return try {
            @Suppress("UNCHECKED_CAST")
            val map = com.google.gson.Gson().fromJson(metadataJson, Map::class.java) as Map<String, Any>
            map.mapValues { it.value?.toString() ?: "" }
        } catch (e: Exception) {
            emptyMap()
        }
    }

    /**
     * Extract imageUrl from metadata JSON
     */
    private fun extractImageUrlFromMetadata(metadataJson: String?): String? {
        if (metadataJson.isNullOrBlank()) return null
        return try {
            val map = com.google.gson.Gson().fromJson(metadataJson, Map::class.java)
            map["imageUrl"] as? String
        } catch (e: Exception) {
            null
        }
    }

    /**
     * Ensure session exists in database
     */
    /**
     * Save a message to the database
     */
    private suspend fun saveMessage(message: ChatUiMessage) {
        // Guard: don't save if session is not initialized
        if (sessionId.isEmpty()) {
            android.util.Log.w("ChatViewModel", "Session not initialized, skipping message save")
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
            if (message.hideTextInBubble) {
                metadataMap["hideTextInBubble"] = "true"
            }
            val metadata = if (metadataMap.isNotEmpty()) {
                com.google.gson.Gson().toJson(metadataMap)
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
            // Update session timestamp
            sessionDao.updateTimestamp(sessionId, message.timestamp)
        } catch (e: Exception) {
            android.util.Log.e("ChatViewModel", "Failed to save message: ${e.message}")
        }
    }

    /**
     * 更新UI中的Bot情绪状态
     */
    private fun updateBotEmotionState() {
        val emotionState = botEmotionManager.getCurrentState()
        _uiState.update { it.copy(botEmotionState = emotionState) }
    }

    override fun onCleared() {
        super.onCleared()
        ttsService.release()
        asrService.release()
    }
}
