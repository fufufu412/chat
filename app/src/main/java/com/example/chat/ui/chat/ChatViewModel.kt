package com.example.chat.ui.chat

import android.content.Context
import android.util.Log
import com.example.chat.core.chat.ChatOrchestrator
import com.example.chat.core.emotion.behavior.BehaviorParamsCalculator
import com.example.chat.core.emotion.manager.BotEmotionManager
import com.example.chat.core.mcp.McpController
import com.example.chat.core.media.MediaController
import com.example.chat.core.memory.Sender
import com.example.chat.core.response.Response
import com.example.chat.core.response.ResponseGenerator
import com.example.chat.infra.notification.NotificationHelper
import com.example.chat.infra.storage.PreferencesStorage
import com.example.chat.infra.tts.TTSParams
import com.example.chat.infra.tts.TtsEmotionMapper
import com.example.chat.infra.tts.TTSAudioRecorder
import com.example.chat.infra.tts.TTSService
import com.example.chat.ui.chat.player.AudioPlayerController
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
 * 重构后的版本，职责委托给以下 Controller：
 * - ChatOrchestrator: 业务编排（消息处理、会话、情绪）
 * - McpController: MCP 工具状态管理
 * - MediaController: 媒体状态管理
 */
@HiltViewModel
class ChatViewModel @Inject constructor(
    @ApplicationContext private val context: Context,
    private val orchestrator: ChatOrchestrator,
    private val preferencesStorage: PreferencesStorage,
    private val mcpController: McpController,
    private val mediaController: MediaController,
    private val botEmotionManager: BotEmotionManager,
    private val ttsService: TTSService,  // 注入 TTSService 接口，确保与 MediaManager 使用同一实例
    private val ttsAudioRecorder: TTSAudioRecorder  // 注入 TTSAudioRecorder
) : ViewModel() {

    companion object {
        private const val TAG = "ChatViewModel"
    }

    private val _uiState = MutableStateFlow(ChatUiState())
    val uiState: StateFlow<ChatUiState> = _uiState.asStateFlow()

    // 音频播放控制器
    private val audioPlayerController: AudioPlayerController = AudioPlayerController(context)

    init {
        // 初始化 MCP（传入 viewModelScope）
        mcpController.initialize()
        mcpController.observeTools(viewModelScope)
        viewModelScope.launch {
            mcpController.connectAllEnabled()
        }

        // 初始化媒体（传入 viewModelScope）
        mediaController.initialize()
        mediaController.observeMediaStates(viewModelScope)

        // 设置 TTS 音频数据回调，累积音频数据
        ttsService.setAudioDataCallback { pcmData ->
            ttsAudioRecorder.appendAudioData(pcmData)
        }

        // 初始化当前角色
        _uiState.update {
            it.copy(
                currentRole = orchestrator.getCurrentRole(),
                ttsEnabled = preferencesStorage.ttsEnabled
            )
        }

        // 初始化会话
        viewModelScope.launch {
            initializeSession()
        }

        // 观察状态
        observeMediaStates()
        observeMcpTools()
    }

    /**
     * 观察媒体状态
     */
    private fun observeMediaStates() {
        viewModelScope.launch {
            mediaController.isRecording.collect { isRecording ->
                _uiState.update { it.copy(isRecording = isRecording) }
            }
        }

        viewModelScope.launch {
            mediaController.transcription.collect { text ->
                if (_uiState.value.isRecording) {
                    _uiState.update { it.copy(liveTranscription = text) }
                }
            }
        }

        viewModelScope.launch {
            mediaController.recordingDuration.collect { duration ->
                _uiState.update { it.copy(recordingDuration = duration) }
            }
        }

        viewModelScope.launch {
            mediaController.asrError.collect { error ->
                error?.let {
                    _uiState.update { state -> state.copy(error = it) }
                }
            }
        }

        viewModelScope.launch {
            mediaController.isSpeaking.collect { isSpeaking ->
                _uiState.update { it.copy(isSpeaking = isSpeaking) }
            }
        }

        viewModelScope.launch {
            mediaController.ttsEnabled.collect { enabled ->
                _uiState.update { it.copy(ttsEnabled = enabled) }
            }
        }
    }

    /**
     * 观察 MCP 工具状态
     */
    private fun observeMcpTools() {
        viewModelScope.launch {
            mcpController.availableTools.collect { tools ->
                _uiState.update { it.copy(availableTools = tools) }
            }
        }

        viewModelScope.launch {
            mcpController.enabledTools.collect { enabledIds ->
                _uiState.update { it.copy(enabledToolIds = enabledIds) }
            }
        }
    }

    /**
     * 初始化会话
     */
    private suspend fun initializeSession() {
        val role = orchestrator.getCurrentRole()
        if (role != null) {
            val result = orchestrator.initializeSession(role.id)
            result.onSuccess { sessionId ->
                _uiState.update { it.copy(sessionId = sessionId, isInitialLoading = true) }

                // 加载草稿
                val draft = orchestrator.getDraft(sessionId)
                if (!draft.isNullOrBlank()) {
                    _uiState.update { it.copy(inputText = draft) }
                    Log.d(TAG, "Loaded draft for session $sessionId: ${draft.take(20)}...")
                }

                // 观察消息
                viewModelScope.launch {
                    orchestrator.observeMessages(sessionId).collect { messages ->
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
            is ChatUiEvent.SendMessage -> sendMessage(event.text, event.imageUris, event.hideTextInBubble)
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
                orchestrator.saveDraft(sessionId, inputText)
            }
        }
    }

    // ==================== 消息发送 ====================

    private fun sendMessage(text: String, imageUris: List<String> = emptyList(), hideTextInBubble: Boolean = false) {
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

            // 使用 Orchestrator 创建用户消息（支持多图）
            val userMessage = orchestrator.createUserUiMessage(
                text = text,
                imageUris = imageUris,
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
            orchestrator.saveMessage(userMessage, sessionId)

            // 创建工具执行回调
            val toolCallback = object : ResponseGenerator.ToolExecutionCallback {
                override fun onToolStart(toolName: String, arguments: String) {
                    Log.d(TAG, "Tool started: $toolName")
                    val toolCallInfo = ToolCallInfo(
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

            // 使用 Orchestrator 处理消息
            val result = orchestrator.processUserMessage(
                text = text,
                imageUris = imageUris,
                quotedMessage = quotedMessage,
                sessionId = sessionId,
                toolCallback = toolCallback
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

        // 使用日志保存时使用的 messageId，确保日志和消息 ID 一致
        val botMessageId = response.metadata.logMessageId.ifEmpty {
            val newId = UUID.randomUUID().toString()
            Log.d(TAG, "logMessageId is empty, generating new UUID: $newId")
            newId
        }
        Log.d(TAG, "handleBotResponse: using messageId=$botMessageId")

        // 处理响应
        val result = orchestrator.processBotResponse(response, sessionId, botMessageId)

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

            // TTS 启用时，将 TEXT 消息转换为 TTS_AUDIO_LOADING 占位消息
            val ttsEnabled = preferencesStorage.ttsEnabled && response is Response.TextResponse
            val displayMessages = if (ttsEnabled) {
                // 合并所有 TEXT 消息为一个 TTS_AUDIO_LOADING 占位消息
                val textContent = messages.filter { it.type == "TEXT" }.joinToString("") { it.content }
                if (textContent.isNotBlank()) {
                    listOf(
                        ChatUiMessage(
                            id = messages.first().id,  // 使用第一条消息的 ID
                            sender = Sender.BOT,
                            type = "TTS_AUDIO_LOADING",
                            content = textContent,
                            timestamp = messages.first().timestamp,
                            intent = response.metadata.intent,
                            logMessageId = botMessageId,
                            isAudioLoading = true
                        )
                    )
                } else {
                    messages
                }
            } else {
                messages
            }

            displayMessages.forEachIndexed { index, msg ->
                if (index > 0) delay(perMessageDelay)

                _uiState.update {
                    it.copy(messages = it.messages + msg)
                }

                // 持久化消息
                orchestrator.saveMessage(msg, sessionId)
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

            // 先更新 Bot 情绪状态，确保 TTS 使用最新的情绪参数
            updateBotEmotionState()

            // TTS 播放（带情感参数）并生成语音消息
            if (preferencesStorage.ttsEnabled && response is Response.TextResponse) {
                val botEmotionState = _uiState.value.botEmotionState
                val voiceType = preferencesStorage.ttsVoiceName
                // 将 BotMood 转换为 EmotionType
                val emotionType = when (botEmotionState.mood) {
                    com.example.chat.core.emotion.model.BotMood.HAPPY -> com.example.chat.core.emotion.model.EmotionType.JOY
                    com.example.chat.core.emotion.model.BotMood.ANGRY -> com.example.chat.core.emotion.model.EmotionType.ANGER
                    com.example.chat.core.emotion.model.BotMood.SAD -> com.example.chat.core.emotion.model.EmotionType.SADNESS
                    com.example.chat.core.emotion.model.BotMood.ANXIOUS -> com.example.chat.core.emotion.model.EmotionType.ANXIETY
                    com.example.chat.core.emotion.model.BotMood.LONELY -> com.example.chat.core.emotion.model.EmotionType.LONELINESS
                    com.example.chat.core.emotion.model.BotMood.CONFUSED -> com.example.chat.core.emotion.model.EmotionType.CONFUSION
                    com.example.chat.core.emotion.model.BotMood.NEUTRAL -> com.example.chat.core.emotion.model.EmotionType.NEUTRAL
                }
                val emotion = TtsEmotionMapper.mapEmotion(emotionType, voiceType)
                val ttsParams = TTSParams(
                    voiceName = voiceType,
                    emotion = emotion,
                    emotionScale = 4  // 默认情感强度
                )
                Log.d(TAG, "TTS with emotion: mood=${botEmotionState.mood}, mappedEmotion=$emotion, voice=$voiceType")

                // 启动 TTS 音频录制会话
                val ttsSessionId = java.util.UUID.randomUUID().toString()
                ttsAudioRecorder.startSession(ttsSessionId)

                // 播放 TTS
                mediaController.speak(response.text, ttsParams)

                // 等待 TTS 开始播放（最多等待 5 秒）
                var startWaitCount = 0
                while (!_uiState.value.isSpeaking && startWaitCount < 50) {
                    delay(100)
                    startWaitCount++
                }

                // 等待 TTS 完成（监听 isSpeaking 状态）
                var waitCount = 0
                while (_uiState.value.isSpeaking && waitCount < 120) {  // 最多等待 2 分钟
                    delay(1000)
                    waitCount++
                }

                // 保存 TTS 音频文件
                val audioResult = ttsAudioRecorder.finishSession()
                Log.d(TAG, "TTS audio result: $audioResult")
                if (audioResult != null) {
                    Log.d(TAG, "TTS audio saved: ${audioResult.filePath}, duration=${audioResult.durationSeconds}s")

                    // 更新最后一条 Bot 消息为 TTS_AUDIO 类型
                    val currentMessages = _uiState.value.messages
                    val lastBotMessageIndex = currentMessages.indexOfLast { it.sender == Sender.BOT && it.type == "TTS_AUDIO_LOADING" }

                    Log.d(TAG, "Updating TTS message: lastBotMessageIndex=$lastBotMessageIndex, currentMessages.size=${currentMessages.size}")
                    if (lastBotMessageIndex >= 0) {
                        val oldMessage = currentMessages[lastBotMessageIndex]
                        Log.d(TAG, "Old message: id=${oldMessage.id}, type=${oldMessage.type}, isAudioLoading=${oldMessage.isAudioLoading}")
                        // 更新现有消息
                        val updatedMessage = currentMessages[lastBotMessageIndex].copy(
                            type = "TTS_AUDIO",
                            audioFilePath = audioResult.filePath,
                            audioDuration = audioResult.durationSeconds,
                            isAudioLoading = false
                        )
                        Log.d(TAG, "New message: id=${updatedMessage.id}, type=${updatedMessage.type}, audioFilePath=${updatedMessage.audioFilePath}")
                        val updatedMessages = currentMessages.toMutableList()
                        updatedMessages[lastBotMessageIndex] = updatedMessage
                        _uiState.update { it.copy(messages = updatedMessages) }

                        // 持久化更新
                        orchestrator.saveMessage(updatedMessage, sessionId)
                    } else {
                        // 如果找不到占位消息，创建新的 TTS_AUDIO 消息
                        Log.w(TAG, "TTS_AUDIO_LOADING message not found, creating new TTS_AUDIO message")
                        val ttsAudioMessage = ChatUiMessage(
                            id = java.util.UUID.randomUUID().toString(),
                            sender = Sender.BOT,
                            type = "TTS_AUDIO",
                            content = response.text,
                            timestamp = System.currentTimeMillis(),
                            audioFilePath = audioResult.filePath,
                            audioDuration = audioResult.durationSeconds,
                            isAudioLoading = false
                        )
                        _uiState.update { it.copy(messages = it.messages + ttsAudioMessage) }
                        orchestrator.saveMessage(ttsAudioMessage, sessionId)
                    }
                }
            }

            // 自动发送表情包
            handleAutoEmoji(response, sessionId)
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
        val botEmotionState = orchestrator.getBotEmotionState()

        // 选择最合适的表情包
        val stickerFileName = orchestrator.selectSticker(botText, botEmotionState)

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
        orchestrator.saveMessage(emojiMessage, sessionId)

        Log.d(TAG, "Auto emoji sent successfully: $stickerFileName")
    }

    // ==================== 媒体操作 ====================

    private fun startRecording() {
        viewModelScope.launch {
            val result = mediaController.startRecording()
            if (result.isFailure) {
                _uiState.update {
                    it.copy(error = result.exceptionOrNull()?.message ?: "录音启动失败")
                }
            }
        }
    }

    private fun stopRecording() {
        val text = mediaController.stopRecording()
        _uiState.update {
            it.copy(
                recordingDuration = 0,
                liveTranscription = "",
                inputText = text
            )
        }
    }

    private fun cancelRecording() {
        mediaController.cancelRecording()
        _uiState.update {
            it.copy(
                inputText = "",
                recordingDuration = 0,
                liveTranscription = ""
            )
        }
    }

    private fun toggleSpeaker() {
        mediaController.toggleTtsEnabled()
    }

    private fun sendVoiceMessage(audioData: ByteArray) {
        viewModelScope.launch {
            _uiState.update { it.copy(isLoading = true) }
            val text = mediaController.transcription.value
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
        sendMessage("", listOf(imageUri))
    }

    // ==================== 会话操作 ====================

    private fun toggleRole() {
        val currentRole = _uiState.value.currentRole
        val roles = com.example.chat.ChatApplication.getRoleManager()?.listRoles() ?: return
        val currentIndex = roles.indexOfFirst { it.id == currentRole?.id }
        val nextIndex = (currentIndex + 1) % roles.size
        selectRole(roles[nextIndex].id)
    }

    private fun selectRole(roleId: String) {
        viewModelScope.launch {
            val result = orchestrator.switchRole(roleId)
            result.onSuccess { sessionId ->
                _uiState.update {
                    it.copy(
                        currentRole = orchestrator.getCurrentRole(),
                        sessionId = sessionId,
                        messages = emptyList()
                    )
                }

                // 观察新会话的消息
                viewModelScope.launch {
                    orchestrator.observeMessages(sessionId).collect { messages ->
                        _uiState.update { it.copy(messages = messages) }
                    }
                }
            }
        }
    }

    private fun clearChat() {
        val sessionId = _uiState.value.sessionId
        viewModelScope.launch {
            orchestrator.clearSession(sessionId)
        }
        _uiState.update {
            it.copy(messages = emptyList())
        }
    }

    private fun refreshRole() {
        _uiState.update {
            it.copy(currentRole = orchestrator.getCurrentRole())
        }
    }

    // ==================== MCP 工具操作 ====================

    private fun toggleTool(toolId: String) {
        mcpController.toggleTool(toolId)
    }

    private fun toggleToolsPanel() {
        _uiState.update { it.copy(isToolsExpanded = !it.isToolsExpanded) }
    }

    private fun refreshTools() {
        viewModelScope.launch {
            mcpController.refreshTools()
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
     * 获取音频播放控制器
     */
    fun getAudioPlayerController(): AudioPlayerController = audioPlayerController

    /**
     * 设置前台状态
     */
    fun setInForeground(inForeground: Boolean) {
        _uiState.update { it.copy(isInForeground = inForeground) }
    }

    override fun onCleared() {
        super.onCleared()
        mediaController.release()
        audioPlayerController.release()
        ttsAudioRecorder.cancelSession()
    }
}
