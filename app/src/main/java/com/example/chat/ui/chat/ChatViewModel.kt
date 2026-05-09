package com.example.chat.ui.chat

import android.content.Context
import android.util.Log
import com.example.chat.core.chat.ChatCoordinator
import com.example.chat.core.emotion.behavior.BehaviorParamsCalculator
import com.example.chat.core.emotion.manager.BotEmotionManager
import com.example.chat.core.emotion.sticker.StickerSelector
import com.example.chat.core.media.MediaManager
import com.example.chat.core.memory.Sender
import com.example.chat.core.message.MessageContextBuilder
import com.example.chat.core.message.MessageManager
import com.example.chat.core.protocol.MCPManager
import com.example.chat.core.response.Response
import com.example.chat.core.response.ResponseGenerator
import com.example.chat.core.session.SessionManager
import com.example.chat.infra.notification.NotificationHelper
import com.example.chat.infra.storage.PreferencesStorage
import com.example.chat.infra.storage.SecureStorage
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import java.util.UUID
import javax.inject.Inject

/**
 * 聊天界面 ViewModel
 *
 * 重构后的版本，职责委托给以下 Manager：
 * - SessionManager: 会话管理
 * - MessageManager: 消息持久化
 * - MediaManager: ASR/TTS 媒体处理
 * - ChatCoordinator: 消息处理协调
 * - MCPManager: MCP 工具管理
 */
@HiltViewModel
class ChatViewModel @Inject constructor(
    @ApplicationContext private val context: Context,
    private val chatCoordinator: ChatCoordinator,
    private val messageManager: MessageManager,
    private val messageContextBuilder: MessageContextBuilder,
    private val mediaManager: MediaManager,
    private val sessionManager: SessionManager,
    private val mcpManager: MCPManager,
    private val botEmotionManager: BotEmotionManager,
    private val stickerSelector: StickerSelector,
    private val preferencesStorage: PreferencesStorage,
    private val secureStorage: SecureStorage
) : ViewModel() {

    companion object {
        private const val TAG = "ChatViewModel"
    }

    private val _uiState = MutableStateFlow(ChatUiState())
    val uiState: StateFlow<ChatUiState> = _uiState.asStateFlow()

    init {
        // 加载 MCP 服务器
        val savedServers = secureStorage.getMCPServers()
        mcpManager.loadServers(savedServers)

        // 初始化当前角色
        _uiState.update {
            it.copy(
                currentRole = sessionManager.getCurrentRole(),
                ttsEnabled = preferencesStorage.ttsEnabled
            )
        }

        // 初始化会话
        viewModelScope.launch {
            initializeSession()
        }

        // 观察 MCP 工具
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

        // 连接 MCP 服务器
        viewModelScope.launch {
            mcpManager.connectAllEnabled()
        }

        // 观察媒体状态
        observeMediaStates()
    }

    /**
     * 观察媒体状态
     */
    private fun observeMediaStates() {
        viewModelScope.launch {
            mediaManager.isRecording.collect { isRecording ->
                _uiState.update { it.copy(isRecording = isRecording) }
            }
        }

        viewModelScope.launch {
            mediaManager.transcription.collect { text ->
                if (_uiState.value.isRecording) {
                    _uiState.update { it.copy(liveTranscription = text) }
                }
            }
        }

        viewModelScope.launch {
            mediaManager.recordingDuration.collect { duration ->
                _uiState.update { it.copy(recordingDuration = duration) }
            }
        }

        viewModelScope.launch {
            mediaManager.asrError.collect { error ->
                error?.let {
                    _uiState.update { state -> state.copy(error = it) }
                }
            }
        }

        viewModelScope.launch {
            mediaManager.isSpeaking.collect { isSpeaking ->
                _uiState.update { it.copy(isSpeaking = isSpeaking) }
            }
        }

        viewModelScope.launch {
            mediaManager.ttsEnabled.collect { enabled ->
                _uiState.update { it.copy(ttsEnabled = enabled) }
            }
        }
    }

    /**
     * 初始化会话
     */
    private suspend fun initializeSession() {
        val role = sessionManager.getCurrentRole()
        if (role != null) {
            val result = sessionManager.initializeSessionForRole(role.id)
            result.onSuccess { sessionId ->
                _uiState.update { it.copy(sessionId = sessionId, isInitialLoading = true) }

                // 加载草稿
                val draft = sessionManager.getDraft(sessionId)
                if (!draft.isNullOrBlank()) {
                    _uiState.update { it.copy(inputText = draft) }
                    Log.d(TAG, "Loaded draft for session $sessionId: ${draft.take(20)}...")
                }

                // 观察消息
                viewModelScope.launch {
                    sessionManager.observeMessages(sessionId).collect { messages ->
                        _uiState.update {
                            it.copy(
                                messages = messages,
                                isInitialLoading = false
                            )
                        }
                    }
                }
            }
        }
    }

    /**
     * 事件处理入口
     */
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
            is ChatUiEvent.QuoteMessage -> quoteMessage(event.messageId, event.sender, event.content, event.isImage, event.imageUrl, event.imageBase64)
            ChatUiEvent.RemoveQuote -> removeQuote()
            is ChatUiEvent.UpdateInputText -> updateInputText(event.text)
            ChatUiEvent.SaveDraft -> saveDraft()
        }
    }

    // ==================== 输入文本操作 ====================

    private fun updateInputText(text: String) {
        _uiState.update { it.copy(inputText = text) }
    }

    // ==================== 草稿操作 ====================

    private fun saveDraft() {
        val sessionId = _uiState.value.sessionId
        val inputText = _uiState.value.inputText
        if (sessionId.isNotEmpty()) {
            viewModelScope.launch {
                sessionManager.saveDraft(sessionId, inputText)
            }
        }
    }

    // ==================== 消息发送 ====================

    private fun sendMessage(text: String, imageUri: String? = null, hideTextInBubble: Boolean = false) {
        viewModelScope.launch {
            val sessionId = _uiState.value.sessionId
            if (sessionId.isEmpty()) {
                Log.w(TAG, "Session not initialized")
                return@launch
            }

            // 更新 UI 状态
            _uiState.update {
                it.copy(
                    isLoading = true,
                    isTyping = true,
                    typingMessage = "思考中...",
                    currentToolCalls = emptyList(),
                    isWaitingForToolResults = false
                )
            }

            // 获取引用消息
            val quotedMessage = _uiState.value.quotedMessage
            Log.d(TAG, "sendMessage: quotedMessage=$quotedMessage, imageBase64=${quotedMessage?.imageBase64?.length ?: "null"}")

            // 使用 MessageContextBuilder 创建用户消息
            val userMessage = messageContextBuilder.createUserUiMessage(
                text = text,
                imageUri = imageUri,
                quotedMessage = quotedMessage,
                hideTextInBubble = hideTextInBubble
            )

            // 更新 UI
            _uiState.update {
                it.copy(
                    messages = it.messages + userMessage,
                    inputText = "",
                    quotedMessage = null,
                    isLoading = true,
                    isTyping = true
                )
            }

            // 持久化用户消息
            messageManager.saveMessage(userMessage, sessionId)

            // 创建工具执行回调
            val toolCallback = object : ResponseGenerator.ToolExecutionCallback {
                override fun onToolStart(toolName: String, arguments: String) {
                    Log.d(TAG, "Tool started: $toolName")
                    val toolCallInfo = com.example.chat.ui.chat.ToolCallInfo(
                        id = java.util.UUID.randomUUID().toString(),
                        name = toolName,
                        arguments = arguments,
                        isLoading = true
                    )
                    _uiState.update { state ->
                        state.copy(
                            currentToolCalls = state.currentToolCalls + toolCallInfo,
                            isWaitingForToolResults = true
                        )
                    }
                }

                override fun onToolResult(toolName: String, result: String, isError: Boolean) {
                    Log.d(TAG, "Tool result: $toolName, error=$isError")
                    _uiState.update { state ->
                        val updatedCalls = state.currentToolCalls.map { call ->
                            if (call.name == toolName && call.isLoading) {
                                call.copy(
                                    isLoading = false,
                                    result = result,
                                    error = if (isError) result else null,
                                    resultTimestamp = System.currentTimeMillis()
                                )
                            } else call
                        }
                        state.copy(
                            currentToolCalls = updatedCalls,
                            isWaitingForToolResults = updatedCalls.any { it.isLoading }
                        )
                    }
                }
            }

            // 调用协调器处理消息
            val result = chatCoordinator.processUserMessage(
                text = text,
                imageUri = imageUri,
                quotedMessage = quotedMessage,
                sessionId = sessionId,
                toolExecutionCallback = toolCallback
            )

            result.onSuccess { response ->
                handleBotResponse(response, sessionId)
            }.onFailure { error ->
                _uiState.update {
                    it.copy(
                        isLoading = false,
                        isTyping = false,
                        isGeneratingImage = false,
                        error = error.message
                    )
                }
            }
        }
    }

    /**
     * 处理 Bot 响应
     */
    private suspend fun handleBotResponse(response: Response, sessionId: String) {
        // 调试日志：检查 response.metadata.logMessageId 的值
        Log.d(TAG, "========== handleBotResponse ==========")
        Log.d(TAG, "response type: ${response::class.simpleName}")
        Log.d(TAG, "response.metadata.logMessageId: '${response.metadata.logMessageId}'")
        Log.d(TAG, "response.metadata.logMessageId.isEmpty: ${response.metadata.logMessageId.isEmpty()}")
        Log.d(TAG, "response.metadata.logMessageId.isBlank: ${response.metadata.logMessageId.isBlank()}")

        // 使用日志保存时使用的 messageId，确保日志和消息 ID 一致
        val botMessageId = response.metadata.logMessageId.ifEmpty {
            val newId = UUID.randomUUID().toString()
            Log.d(TAG, "logMessageId is empty, generating new UUID: $newId")
            newId
        }
        Log.d(TAG, "handleBotResponse: using messageId=$botMessageId")

        // 处理响应
        val result = chatCoordinator.processBotResponse(response, sessionId, botMessageId)

        result.onSuccess { messages ->
            if (messages.isEmpty()) {
                _uiState.update {
                    it.copy(
                        isLoading = false,
                        isTyping = false,
                        isGeneratingImage = false,
                        currentToolCalls = emptyList()
                    )
                }
                return@onSuccess
            }

            // 检查是否在后台，如果在后台则发送通知
            val isInForeground = _uiState.value.isInForeground
            Log.d(TAG, "handleBotResponse: isInForeground=$isInForeground")

            // 逐个显示消息，使用情绪影响的动态延迟
            // 计算 Bot 情绪状态对应的行为参数
            val botEmotionState = _uiState.value.botEmotionState
            val behaviorParams = BehaviorParamsCalculator.calculate(botEmotionState)

            // responseDelayMs 是总延迟时间（500-3000ms），分摊到每条消息
            val totalDelay = behaviorParams.responseDelayMs
            val messageCount = messages.size
            val perMessageDelay = if (messageCount > 1) {
                (totalDelay / (messageCount - 1)).coerceIn(50L, 500L)
            } else {
                0L
            }

            Log.d(TAG, "Message display delay: total=$totalDelay ms, perMessage=$perMessageDelay ms, messages=$messageCount, mood=${botEmotionState.mood}")

            messages.forEachIndexed { index, msg ->
                if (index > 0) delay(perMessageDelay)

                _uiState.update {
                    it.copy(messages = it.messages + msg)
                }

                // 持久化消息
                messageManager.saveMessage(msg, sessionId)
            }

            // 更新最终状态
            _uiState.update {
                it.copy(
                    isLoading = false,
                    isTyping = false,
                    isGeneratingImage = false,
                    isWaitingForToolResults = false,
                    currentToolCalls = emptyList()
                )
            }

            // 如果在后台，发送通知
            if (!isInForeground && response is Response.TextResponse) {
                val role = _uiState.value.currentRole
                val roleName = role?.name ?: "AI助手"
                val roleId = role?.id ?: ""
                val responseText = response.text

                Log.d(TAG, "App in background, showing notification for: ${responseText.take(50)}...")
                NotificationHelper.showTaskResultNotification(
                    context = context,
                    roleName = roleName,
                    roleId = roleId,
                    title = "新消息",
                    content = responseText,
                    messageId = botMessageId
                )
            }

            // TTS 播放
            if (preferencesStorage.ttsEnabled && response is Response.TextResponse) {
                mediaManager.speak(response.text)
            }

            // 自动发送表情包
            handleAutoEmoji(response, sessionId)

            // 更新 Bot 情绪状态
            updateBotEmotionState()
        }.onFailure { error ->
            Log.e(TAG, "Failed to process bot response", error)
            _uiState.update {
                it.copy(
                    isLoading = false,
                    isTyping = false,
                    error = error.message
                )
            }
        }
    }

    /**
     * 自动发送表情包
     * 仅对 CHAT 意图生效，其他意图不发送表情包
     */
    private suspend fun handleAutoEmoji(response: Response, sessionId: String) {
        // 检查功能开关
        if (!preferencesStorage.autoSendEmojiEnabled) {
            Log.d(TAG, "Auto emoji is disabled")
            return
        }

        // 仅对 CHAT 意图发送表情包
        if (response.metadata.intent != com.example.chat.core.intent.IntentType.CHAT) {
            Log.d(TAG, "Intent is not CHAT, skip auto emoji. Intent: ${response.metadata.intent}")
            return
        }

        // 仅处理文本响应
        if (response !is Response.TextResponse) {
            Log.d(TAG, "Response is not TextResponse, skip auto emoji")
            return
        }

        val botText = response.text
        if (botText.isBlank()) {
            Log.d(TAG, "Bot text is empty, skip auto emoji")
            return
        }

        // 获取Bot当前情绪状态
        val botEmotionState = botEmotionManager.getCurrentState()

        // 选择最合适的表情包
        val stickerFileName = stickerSelector.selectSticker(botText, botEmotionState)

        if (stickerFileName == null) {
            Log.d(TAG, "No suitable sticker found for response")
            return
        }

        Log.d(TAG, "Auto sending sticker: $stickerFileName")

        // 创建表情包消息
        val emojiMessage = ChatUiMessage(
            id = java.util.UUID.randomUUID().toString(),
            sender = Sender.BOT,
            type = "EMOJI",
            content = stickerFileName,
            timestamp = System.currentTimeMillis(),
            imageUrl = "file:///android_asset/emoji/$stickerFileName",
            hideTextInBubble = true
        )

        // 更新UI
        _uiState.update {
            it.copy(messages = it.messages + emojiMessage)
        }

        // 持久化消息
        messageManager.saveMessage(emojiMessage, sessionId)

        Log.d(TAG, "Auto emoji sent successfully: $stickerFileName")
    }

    // ==================== 媒体操作 ====================

    private fun startRecording() {
        viewModelScope.launch {
            val result = mediaManager.startRecording()
            if (result.isFailure) {
                _uiState.update {
                    it.copy(error = result.exceptionOrNull()?.message ?: "录音启动失败")
                }
            }
        }
    }

    private fun stopRecording() {
        val text = mediaManager.stopRecording()
        _uiState.update {
            it.copy(
                recordingDuration = 0,
                liveTranscription = "",
                inputText = text
            )
        }
    }

    private fun cancelRecording() {
        mediaManager.cancelRecording()
        _uiState.update {
            it.copy(
                inputText = "",
                recordingDuration = 0,
                liveTranscription = ""
            )
        }
    }

    private fun toggleSpeaker() {
        mediaManager.toggleTtsEnabled()
    }

    private fun sendVoiceMessage(audioData: ByteArray) {
        viewModelScope.launch {
            _uiState.update { it.copy(isLoading = true) }
            val text = mediaManager.transcription.value
            if (text.isNotEmpty()) {
                _uiState.update {
                    it.copy(inputText = text, isLoading = false)
                }
            } else {
                _uiState.update {
                    it.copy(isLoading = false, error = "语音识别失败")
                }
            }
        }
    }

    private fun sendImageMessage(imageUri: String) {
        sendMessage("", imageUri)
    }

    // ==================== 会话操作 ====================

    private fun toggleRole() {
        val roles = sessionManager.listRoles()
        val currentRole = _uiState.value.currentRole
        val currentIndex = roles.indexOfFirst { it.id == currentRole?.id }
        val nextIndex = (currentIndex + 1) % roles.size
        selectRole(roles[nextIndex].id)
    }

    private fun selectRole(roleId: String) {
        viewModelScope.launch {
            val result = sessionManager.switchRole(roleId)
            result.onSuccess { sessionId ->
                _uiState.update {
                    it.copy(
                        currentRole = sessionManager.getCurrentRole(),
                        sessionId = sessionId,
                        messages = emptyList()
                    )
                }

                // 观察新会话的消息
                viewModelScope.launch {
                    sessionManager.observeMessages(sessionId).collect { messages ->
                        _uiState.update { it.copy(messages = messages) }
                    }
                }
            }
        }
    }

    private fun clearChat() {
        val sessionId = _uiState.value.sessionId
        viewModelScope.launch {
            sessionManager.clearSession(sessionId)
        }
        _uiState.update {
            it.copy(messages = emptyList())
        }
    }

    private fun refreshRole() {
        sessionManager.refreshRole()
        _uiState.update {
            it.copy(currentRole = sessionManager.getCurrentRole())
        }
    }

    // ==================== MCP 工具操作 ====================

    private fun toggleTool(toolId: String) {
        mcpManager.toggleTool(toolId)
    }

    private fun toggleToolsPanel() {
        _uiState.update { it.copy(isToolsExpanded = !it.isToolsExpanded) }
    }

    private fun refreshTools() {
        viewModelScope.launch {
            mcpManager.refreshAllTools()
        }
    }

    // ==================== 其他操作 ====================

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

    private fun quoteMessage(messageId: String, sender: String, content: String, isImage: Boolean, imageUrl: String? = null, imageBase64: String? = null) {
        Log.d(TAG, "quoteMessage: messageId=$messageId, sender=$sender, isImage=$isImage, imageUrl=$imageUrl, imageBase64=${imageBase64?.length ?: "null"}")
        _uiState.update {
            it.copy(
                quotedMessage = QuotedMessage(
                    messageId = messageId,
                    sender = sender,
                    content = if (isImage) "[图片]" else content,
                    isImage = isImage,
                    imageUrl = imageUrl,
                    imageBase64 = imageBase64
                )
            )
        }
    }

    private fun removeQuote() {
        _uiState.update { it.copy(quotedMessage = null) }
    }

    /**
     * 更新 UI 中的 Bot 情绪状态
     */
    private fun updateBotEmotionState() {
        val emotionState = botEmotionManager.getCurrentState()
        _uiState.update { it.copy(botEmotionState = emotionState) }
    }

    /**
     * 设置前台状态
     */
    fun setInForeground(inForeground: Boolean) {
        _uiState.update { it.copy(isInForeground = inForeground) }
    }

    override fun onCleared() {
        super.onCleared()
        mediaManager.release()
    }
}