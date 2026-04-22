package com.example.chat.ui.chat

import android.content.Context
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.qualifiers.ApplicationContext
import com.example.chat.core.emotion.EmotionAnalyzer
import com.example.chat.core.emotion.EmotionMatcher
import com.example.chat.core.intent.IntentRecognizer
import com.example.chat.core.intent.IntentLLMRecognizer
import com.example.chat.core.intent.IntentType
import com.example.chat.core.intent.UserInput
import com.example.chat.core.memory.*
import com.example.chat.core.protocol.MCPManager
import com.example.chat.core.protocol.toToolDefinition
import com.example.chat.core.response.*
import com.example.chat.core.role.RoleManager
import com.example.chat.infra.asr.ASRService
import com.example.chat.infra.tts.TTSService
import com.example.chat.infra.tts.TTSState
import com.example.chat.infra.tts.TTSParams
import com.example.chat.infra.notification.NotificationHelper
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

        // Observe ASR state
        viewModelScope.launch {
            asrService.transcription.collect { text ->
                if (text.isNotEmpty()) {
                    _uiState.update { it.copy(inputText = text) }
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
        }
    }

    private fun sendMessage(text: String, imageUri: String? = null, hideTextInBubble: Boolean = false) {
        viewModelScope.launch {
            // Immediately show loading state
            _uiState.update {
                it.copy(
                    isLoading = true,
                    isTyping = true,
                    typingMessage = "思考中..."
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

            // Determine message type
            val messageType = if (imageUri != null) "IMAGE" else "TEXT"

            // Create user message
            val userMessage = Message(
                id = UUID.randomUUID().toString(),
                sessionId = sessionId,
                sender = Sender.USER,
                type = if (imageUri != null) MessageType.IMAGE else MessageType.TEXT,
                content = text,
                timestamp = System.currentTimeMillis()
            )

            // Add to UI - keep typing indicator visible
            val uiMessage = ChatUiMessage(
                id = userMessage.id,
                sender = Sender.USER,
                type = messageType,
                content = text,
                timestamp = userMessage.timestamp,
                localImageUri = imageUri,
                hideTextInBubble = hideTextInBubble
            )
            _uiState.update {
                it.copy(
                    messages = it.messages + uiMessage,
                    inputText = "",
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
                    IntentType.IMAGE_GENERATE -> "正在火急火燎的绘制中..."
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
                android.util.Log.d("ChatViewModel", "========== Intent: ${intentResult.intent} ==========")
                android.util.Log.d("ChatViewModel", "Enabled tools count: ${enabledTools.size}")
                enabledTools.forEach { tool ->
                    android.util.Log.d("ChatViewModel", "  Tool: ${tool.function.name}")
                }

                // Handle greeting intent - quick reply without LLM
                if (intentResult.intent == IntentType.GREETING) {
                    val greetingResponse = generateGreetingResponse(intentResult.originalText)
                    val botMessageId = UUID.randomUUID().toString()
                    val botMessage = ChatUiMessage(
                        id = botMessageId,
                        sender = Sender.BOT,
                        type = "text",
                        content = greetingResponse,
                        timestamp = System.currentTimeMillis()
                    )
                    _uiState.update {
                        it.copy(
                            messages = it.messages + botMessage,
                            isLoading = false,
                            isTyping = false
                        )
                    }
                    // Persist bot greeting message
                    saveMessage(botMessage)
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
                    tools = enabledTools
                )

                // Generate response with HTTP logging
                android.util.Log.d("ChatViewModel", "========== Calling generateAndLog ==========")
                android.util.Log.d("ChatViewModel", "botMessageId: $botMessageId")
                val response = responseGenerator.generateAndLog(request, botMessageId)
                android.util.Log.d("ChatViewModel", "Response type: ${response::class.simpleName}")
                if (response is Response.TextResponse) {
                    android.util.Log.d("ChatViewModel", "Tool calls in response: ${response.toolCalls?.size ?: 0}")
                }
                android.util.Log.d("ChatViewModel", "========== generateAndLog completed ==========")

                // Handle tool calls if present
                var finalResponse = response
                if (response is Response.TextResponse && !response.toolCalls.isNullOrEmpty()) {
                    finalResponse = handleToolCallsAndContinue(response, response.toolCalls)
                }

                // Add bot response to UI
                val botMessage = messageFromResponse(finalResponse, botMessageId)
                android.util.Log.d("ChatViewModel", "Bot message type: ${botMessage.type}, imageUrl: ${botMessage.imageUrl}")
                _uiState.update {
                    it.copy(
                        messages = it.messages + botMessage,
                        isLoading = false,
                        isTyping = false,
                        isGeneratingImage = false,
                        currentToolCalls = emptyList()  // Clear tool calls after done
                    )
                }

                // Persist bot response message
                saveMessage(botMessage)

                // Store bot message with the same ID used for logging
                val botMsg = Message(
                    id = botMessageId,
                    sessionId = sessionId,
                    sender = Sender.BOT,
                    type = MessageType.TEXT,
                    content = when (finalResponse) {
                        is Response.TextResponse -> finalResponse.text
                        is Response.ImageResponse -> "[图片] ${finalResponse.imageUrl}"
                        is Response.EmojiResponse -> finalResponse.emojis.joinToString("")
                        else -> "[响应]"
                    },
                    timestamp = System.currentTimeMillis()
                )
                if (sessionId.isNotEmpty()) {
                    val userNickname = preferencesStorage.userNickname ?: "用户"
                    val botName = roleManager.getActiveRole()?.name ?: "助手"
                    slidingWindowMemory.remember(botMsg)
                    // Bot messages are part of conversation, use CHAT intent for memory extraction
                    viewModelScope.launch {
                        contextManager.rememberWithKG(sessionId, botMsg, IntentType.CHAT, userNickname, botName)
                    }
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
                                                content = matchedStickerName,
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
     * Handle MCP tool calls and continue response generation
     */
    private suspend fun handleToolCallsAndContinue(
        response: Response.TextResponse,
        toolCalls: List<ResponseToolCall>
    ): Response.TextResponse {
        val toolCallInfos = mutableListOf<ToolCallInfo>()

        // Show tool calls in UI
        _uiState.update {
            it.copy(currentToolCalls = toolCalls.map { tc ->
                ToolCallInfo(
                    id = tc.id,
                    name = tc.name,
                    arguments = tc.arguments,
                    isLoading = true
                )
            })
        }

        // Get AndroidToolCenter instance
        val androidToolCenter = com.example.chat.infra.androidtool.AndroidToolCenter.getInstance(appContext)

        // Invoke each tool
        val results = mutableListOf<Pair<String, String>>()
        for (tc in toolCalls) {
            // Check if it's a device control tool
            val isDeviceControlTool = tc.name in com.example.chat.infra.androidtool.DeviceControlToolProvider.DEVICE_CONTROL_TOOL_NAMES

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

        // Build tool result message for UI
        val toolResultText = buildString {
            append("🔧 工具调用结果:\n")
            for ((id, result) in results) {
                val tc = toolCalls.find { it.id == id }
                append("• ${tc?.name}: $result\n")
            }
        }

        // Update the response text with tool results
        return response.copy(text = response.text + "\n\n" + toolResultText)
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
            _uiState.update { it.copy(recordingDuration = 0) }
            // Put transcription in input box for user to send manually
            val text = asrService.transcription.value
            if (text.isNotEmpty()) {
                _uiState.update { it.copy(inputText = text) }
            }
        }
    }

    private fun cancelRecording() {
        recordingTimerJob?.cancel()
        recordingTimerJob = null
        viewModelScope.launch {
            asrService.stopListening()
            // Clear transcription since we canceled
            _uiState.update { it.copy(inputText = "", recordingDuration = 0) }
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

    // Greeting responses based on user's greeting
    private fun generateGreetingResponse(userText: String): String {
        val trimmedText = userText.trim().lowercase()
        return when {
            trimmedText == "你好" || trimmedText == "您好" -> "嗨~ o(*￣▽￣*)ブ 你好呀！有什么想聊的吗？"
            trimmedText == "你好呀" || trimmedText == "你好啊" -> "嘿嘿~ (≧◡≦) 很高兴见到你！今天心情怎么样？"
            trimmedText == "嗨" || trimmedText == "嗨~" -> "嗨嗨~ (・ω・)ノ 欢迎回来！有什么需要帮忙的吗？"
            trimmedText == "在吗" || trimmedText == "在不在" -> "在在在！ヾ(≧▽≦*)o 在的呢！想说些什么呀？"
            trimmedText == "早上好" -> "早安呀~ ☀新的一天开始啦！要元气满满哦！"
            trimmedText == "上午好" -> "上午好~ (๑•̀ㅂ•́)و✧ 工作顺利吗？加油！"
            trimmedText == "中午好" -> "中午好~ (´▽｀) 吃午饭了吗？别饿着肚子哦~"
            trimmedText == "下午好" -> "下午好~ (｡･ω･｡) 下午也要继续保持好状态！"
            trimmedText == "晚上好" -> "晚上好~ 忙碌了一天，辛苦啦！"
            trimmedText == "晚安" -> "晚安~ (๑˘ᵕ˘)zzZ 好梦哦，明天见！"
            trimmedText == "哈喽" || trimmedText == "哈啰" -> "哈喽~ ٩(๑❛ᴗ❛๑)۶ 怎么了怎么了？"
            trimmedText == "hello" || trimmedText == "hi" || trimmedText == "hey" -> "Hey hey! ヾ(•ω•`)o How can I help you today?"
            trimmedText == "很高兴见到你" || trimmedText == "见到你很高兴" -> "嘿嘿，我也很高兴见到你！(≧◡≦) 我们开始聊天吧~"
            trimmedText == "好久不见" -> "哇！好久不见！(*´▽`*) 最近怎么样？有没有什么有趣的事想分享？"
            trimmedText == "拜拜" || trimmedText == "再见" || trimmedText == "下次见" || trimmedText == "回头见" -> "拜拜~ (｡･ω･｡)ﾉ♡ 有需要随时叫我哦！"
            else -> "嗨~ o(*￣▽￣*)ブ 你好呀！想说些什么呢？"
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
                content = "以下是根据您的描述生成的图片:\n\n${response.prompt}",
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

        // Load messages for this session
        loadMessages()
    }

    /**
     * Load persisted messages for the current session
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

    override fun onCleared() {
        super.onCleared()
        ttsService.release()
        asrService.release()
    }
}
