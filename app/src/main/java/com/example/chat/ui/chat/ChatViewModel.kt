package com.example.chat.ui.chat

import android.content.Context
import android.util.Log
import com.example.chat.core.agent.infra.AgentStopSignal
import com.example.chat.core.agent.tool.artifact.ToolArtifact
import com.example.chat.core.agent.tool.artifact.ToolArtifactBus
import com.example.chat.core.agent.tool.artifact.McpAppInterceptor
import com.example.chat.core.chat.ChatOrchestrator
import com.example.chat.core.emotion.manager.BotEmotionManager
import com.example.chat.core.emotion.sticker.StickerEmotionMapping
import com.example.chat.core.error.AgentError
import com.example.chat.core.error.ErrorClassifier
import com.example.chat.core.error.ErrorContext
import com.example.chat.core.error.ErrorPresenter
import com.example.chat.core.error.MediaError
import com.example.chat.core.mcp.McpController
import com.example.chat.core.media.MediaController
import com.example.chat.core.memory.Sender
import com.example.chat.core.response.Response
import com.example.chat.core.response.ResponseGenerator
import com.example.chat.core.role.ModelContextWindowMap
import com.example.chat.infra.event.ContextUsageBus
import com.example.chat.infra.service.BackgroundTaskExecutor
import com.example.chat.infra.storage.PreferencesStorage
import com.example.chat.infra.storage.SecureStorage
import com.example.chat.infra.tts.TTSParams
import com.example.chat.infra.tts.TtsEmotionMapper
import com.example.chat.infra.tts.TTSAudioRecorder
import com.example.chat.infra.tts.TTSService
import com.example.chat.ui.chat.player.AudioPlayerController
import com.example.chat.ui.chat.widget.FloatingLiveIslandManager
import com.example.chat.ui.chat.widget.TaskStateManager
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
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
    private val ttsAudioRecorder: TTSAudioRecorder,  // 注入 TTSAudioRecorder
    private val backgroundTaskExecutor: BackgroundTaskExecutor,  // 后台任务执行器
    private val secureStorage: SecureStorage,  // 用于检查 TTS 凭证是否已配置
    // MCP Apps 渲染器（全应用单例，与角色 Tab 共享）
    val mcpAppsRenderer: com.example.chat.core.protocol.mcpapps.MCPAppsRenderer,
    // 工具 artifact 事件总线（拦截器链产物：文件/MCP App/图片）
    private val toolArtifactBus: ToolArtifactBus,
    // MCP App 去重拦截器（用于 session 切换时清空去重记录）
    private val mcpAppInterceptor: McpAppInterceptor,
    // 灵动岛管理器（用于多任务状态显示）
    private val floatingLiveIslandManager: FloatingLiveIslandManager,
    // 错误分类与展示（统一路由失败到 UiError）
    private val errorClassifier: ErrorClassifier,
    private val errorPresenter: ErrorPresenter,
    // 上下文使用率事件总线（ReactRunner 在 LLM 调用前后 emit 当前估算）
    private val contextUsageBus: ContextUsageBus,
    // 终端日志缓存（进程级 Hilt 单例）；typing 结束时清空，避免下次 typing 残留旧内容
    private val typingStreamStore: com.example.chat.ui.chat.widget.TypingStreamStore
) : ViewModel() {

    companion object {
        private const val TAG = "ChatViewModel"
        // 复用 Gson 实例，避免 onToolStart 中每次创建新实例
        private val ARGS_GSON = com.google.gson.Gson()
        // 与 ChatActivity.TYPING_INDICATOR.id / TypingMessageViewHolder.TYPING_MESSAGE_ID
        // 保持一致，作为 TypingStreamStore 的 key
        private const val TYPING_INDICATOR_ID = "typing_indicator"
        // 🔧 ANR 修复：工具回调批量合并窗口（ms）
        private const val TOOL_BATCH_INTERVAL_MS = 50L
    }

    /**
     * 🔧 ANR 修复：工具结果更新数据（用于节流缓冲）
     */
    private data class ToolResultUpdate(
        val toolCallId: String,
        val toolName: String,
        val result: String,
        val isError: Boolean,
        val serverId: String?,
        val invokeResult: com.example.chat.core.protocol.InvokeResult?
    )

    /**
     * 🔧 ANR 修复：刷新待处理的工具回调批量更新到 _uiState。
     * 在主线程执行，将缓冲区中的 onToolStart / onToolResult 合并为单次 _uiState.update。
     */
    private fun flushPendingToolUpdates() {
        val starts = synchronized(pendingToolStarts) {
            val copy = pendingToolStarts.toList()
            pendingToolStarts.clear()
            copy
        }
        val results = synchronized(pendingToolResults) {
            val copy = pendingToolResults.toList()
            pendingToolResults.clear()
            copy
        }
        if (starts.isEmpty() && results.isEmpty()) return

        _uiState.update { state ->
            var currentCalls = state.currentToolCalls
            var waiting = state.isWaitingForToolResults

            // 批量添加 onToolStart
            for (info in starts) {
                currentCalls = currentCalls + info
                waiting = true
            }

            // 批量应用 onToolResult
            for (update in results) {
                currentCalls = currentCalls.map { call ->
                    if (call.id == update.toolCallId ||
                        (update.toolCallId.isBlank() && call.name == update.toolName && call.isLoading)
                    ) {
                        call.copy(
                            isLoading = false,
                            result = update.result,
                            error = if (update.isError) update.result else null,
                            resultTimestamp = System.currentTimeMillis()
                        )
                    } else call
                }
                waiting = currentCalls.any { it.isLoading }
            }

            state.copy(
                currentToolCalls = currentCalls,
                isWaitingForToolResults = waiting
            )
        }

        // 通知灵动岛（灵动岛自身有内部节流，高频调用无影响）
        for (info in starts) {
            val sessionId = _uiState.value.sessionId
            floatingLiveIslandManager.onToolStart(info.name, info.arguments, sessionId)
        }
        for (update in results) {
            val sessionId = _uiState.value.sessionId
            floatingLiveIslandManager.onToolResult(update.toolName, update.result, update.isError, sessionId)
        }
    }

    /**
     * 🔧 ANR 修复：启动工具回调节流定时器。
     * 首次 pending 时启动，定时在主线程刷新缓冲区。
     */
    private fun ensureToolBatchTimer() {
        if (toolBatchJob?.isActive == true) return
        toolBatchJob = viewModelScope.launch(Dispatchers.Main) {
            while (true) {
                delay(TOOL_BATCH_INTERVAL_MS)
                flushPendingToolUpdates()
            }
        }
    }

    private val _uiState = MutableStateFlow(ChatUiState())
    val uiState: StateFlow<ChatUiState> = _uiState.asStateFlow()

    // 🔧 ANR 修复：消息 ID 去重缓存（替代每次遍历整个 messages 列表的 .map{}.toSet()）
    // 在所有 messages 增删路径中同步维护，确保 O(1) 去重检查
    private val messageIdSet = mutableSetOf<String>()

    // 🔧 ANR 修复：工具回调节流缓冲区
    // 工具回调在 IO 线程密集触发时，将更新先推入缓冲区，
    // 由主线程定时（50ms）批量合并应用，避免主线程消息队列拥塞
    private val pendingToolStarts = mutableListOf<ToolCallInfo>()
    private val pendingToolResults = mutableListOf<ToolResultUpdate>()
    private var toolBatchJob: Job? = null

    // 当前正在执行的生成任务 Job，用于支持"停止生成"
    private var currentGenerationJob: Job? = null

    // 消息观察 Job，切换角色时取消旧的、创建新的，避免重复收集器
    private var messagesObserverJob: Job? = null

    // 音频播放控制器
    private val audioPlayerController: AudioPlayerController = AudioPlayerController(context)

    // MCP Manager（用于缓存操作）
    val mcpManager: com.example.chat.core.protocol.MCPManager
        get() = mcpController.getMCPManager()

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

        // 订阅上下文使用率事件 → 推送到 ChatUiState.orchestratorTokensUsed
        // ContextWindowIndicatorController 已基于 tokensUsed + contextWindow 显示百分比
        viewModelScope.launch {
            contextUsageBus.events.collectLatest { snapshot ->
                _uiState.update {
                    it.copy(
                        orchestratorTokensUsed = snapshot.currentTokens,
                        contextWindow = if (snapshot.contextWindow > 0) snapshot.contextWindow
                        else it.contextWindow
                    )
                }
            }
        }

        // 设置 TTS 音频数据回调，累积音频数据
        ttsService.setAudioDataCallback { pcmData ->
            ttsAudioRecorder.appendAudioData(pcmData)
        }

        // 恢复后台任务执行状态：如果 Agent 仍在后台运行（Activity 被销毁后重建），
        // 恢复 isTyping/isLoading 状态，确保 UI 显示 typing indicator 和嵌入式卡片
        if (AgentStopSignal.isAgentRunning) {
            Log.d(TAG, "Restoring typing state: AgentStopSignal.isAgentRunning=true")
            _uiState.update {
                it.copy(
                    isLoading = true,
                    isTyping = true,
                    typingMessage = "思考中..."
                )
            }
            // 恢复灵动岛任务状态到嵌入式卡片
            val currentTasks = floatingLiveIslandManager.getCurrentTasks()
            if (currentTasks.isNotEmpty()) {
                _uiState.update { state ->
                    state.copy(
                        isWaitingForToolResults = currentTasks.any { it is TaskStateManager.TaskState.Loading },
                        currentToolCalls = currentTasks.mapIndexed { index, task ->
                            ToolCallInfo(
                                id = "restored_tool_$index",
                                name = task.taskId.toolName,
                                arguments = "",
                                isLoading = task is TaskStateManager.TaskState.Loading,
                                result = if (task is TaskStateManager.TaskState.Success) task.summary else null,
                                error = if (task is TaskStateManager.TaskState.Error) task.error else null,
                                resultTimestamp = if (task !is TaskStateManager.TaskState.Loading) System.currentTimeMillis() else 0L
                            )
                        }
                    )
                }
            }
        }

        // 初始化当前角色
        _uiState.update {
            it.copy(
                currentRole = orchestrator.getCurrentRole(),
                ttsEnabled = preferencesStorage.ttsEnabled
            )
        }

        // 初始化当前模型上下文窗口信息（含恢复持久化的 token 用量）
        refreshModelContextWindow()

        // 初始化会话
        viewModelScope.launch {
            initializeSession()
        }

        // 观察 ToolArtifactBus：拦截器产出的文件/MCP App/图片 artifact → 即时推送给 UI
        observeToolArtifacts()

        // 观察状态
        observeMediaStates()
        observeMcpTools()

        // 监听硬件按键停止信号（音量键）
        viewModelScope.launch {
            AgentStopSignal.stopFlow.collect {
                Log.d(TAG, "Received stop signal from AgentStopSignal, calling stopGeneration()")
                stopGeneration()
            }
        }

        // 监听 isTyping 由 true → false 的边沿：清空进程级终端缓存（TypingStreamStore），
        // 避免下次 typing 重新打开时残留上一次的内容。
        // 集中在此处订阅，覆盖所有 isTyping=false 的路径（handleMessagesReady / stopGeneration /
        // onAgentBackgroundComplete / 各种 onFailure 分支），避免散落写多份代码。
        // 与 TypingMessageViewHolder.clearTerminal() 形成双重保险：
        // - ViewHolder 路径：fadeOut 退场动画结束后调用
        // - ViewModel 路径：State 切换瞬间清空，保证后续重建/重进时 store 已为空
        viewModelScope.launch {
            _uiState
                .map { it.isTyping }
                .distinctUntilChanged()
                .collect { isTyping ->
                    if (!isTyping) {
                        typingStreamStore.clear(TYPING_INDICATOR_ID)
                    }
                }
        }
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
                    // 路由到业务错误通道，让 ErrorBannerView 显示（带"去设置"等动作）
                    _uiState.update { state ->
                        state.copy(uiError = errorPresenter.present(it))
                    }
                }
            }
        }

        viewModelScope.launch {
            mediaController.ttsError.collect { error ->
                error?.let {
                    // 路由到业务错误通道（与 asrError 一致）
                    _uiState.update { state ->
                        state.copy(uiError = errorPresenter.present(it))
                    }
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
     * 订阅 ToolArtifactBus（拦截器链产出）：
     * - FileArtifact → 文件消息卡片
     * - McpAppArtifact → MCP App WebView 卡片
     * - ImageArtifact → 图片消息
     *
     * 取代旧 AgentChatCoordinator 内的 onToolExtra + onMcpAppReady + onImageGenerated 硬编码分支。
     */
    private fun observeToolArtifacts() {
        viewModelScope.launch {
            toolArtifactBus.events.collect { artifact ->
                when (artifact) {
                    is ToolArtifact.FileArtifact -> handleFileArtifact(artifact)
                    is ToolArtifact.McpAppArtifact -> handleMcpAppArtifact(artifact)
                    is ToolArtifact.ImageArtifact -> handleImageArtifact(artifact)
                    // P1 协议化重构:脚本产物(走 ScriptOutputInterceptor)
                    is ToolArtifact.ScriptOutputArtifact -> handleScriptOutputArtifact(artifact)
                }
            }
        }
    }

    /**
     * 处理脚本产物 artifact (P1 协议化重构)。
     *
     * 复用 FileArtifact 的渲染路径(ScriptOutputArtifact 已实现 filePath/fileName/fileType/fileSize),
     * 在消息流上挂一个产物卡片,供用户点击查看完整内容。
     */
    private fun handleScriptOutputArtifact(artifact: ToolArtifact.ScriptOutputArtifact) {
        // 复用 FileArtifact 的处理路径 — 字段语义一致
        // handleFileArtifact 是 suspend,通过 viewModelScope.launch 启动协程
        viewModelScope.launch {
            handleFileArtifact(
                ToolArtifact.FileArtifact(
                    toolName = artifact.toolName,
                    filePath = artifact.artifactPath,
                    fileName = artifact.fileName,
                    fileType = artifact.format,
                    fileSize = artifact.sizeBytes,
                    skillId = artifact.skillId
                )
            )
        }
    }

    private suspend fun handleFileArtifact(artifact: ToolArtifact.FileArtifact) {
        val sessionId = _uiState.value.sessionId
        if (sessionId.isEmpty()) return
        val botMessageId = "file_${System.currentTimeMillis()}"
        val msg = ChatUiMessage(
            id = botMessageId,
            sender = Sender.BOT,
            type = "FILE",
            content = artifact.fileName.ifBlank { artifact.filePath },
            timestamp = System.currentTimeMillis(),
            filePath = artifact.filePath,
            fileName = artifact.fileName,
            fileType = artifact.fileType,
            fileSize = artifact.fileSize,
            intent = null,
            logMessageId = botMessageId,
            skillId = artifact.skillId
        )
        orchestrator.saveMessage(msg, sessionId)
        // 🔧 ANR 修复：使用 messageIdSet 去重
        if (messageIdSet.add(msg.id)) {
            _uiState.update { state ->
                state.copy(messages = state.messages + msg)
            }
        }
    }

    private suspend fun handleMcpAppArtifact(artifact: ToolArtifact.McpAppArtifact) {
        val sessionId = _uiState.value.sessionId
        if (sessionId.isEmpty()) return
        val botMessageId = "mcp_app_${System.currentTimeMillis()}"
        val msg = ChatUiMessage(
            id = botMessageId,
            sender = Sender.BOT,
            type = "MCP_APP",
            content = artifact.serverName ?: artifact.toolName,
            timestamp = System.currentTimeMillis(),
            intent = null,
            logMessageId = botMessageId,
            mcpAppUri = artifact.uiUri,
            mcpAppServerId = artifact.serverId,
            mcpAppToolName = artifact.serverName,
            mcpAppTtlExpiresAt = System.currentTimeMillis() + 30 * 60 * 1000L,
            mcpAppSessionId = artifact.sessionId,
        )
        orchestrator.saveMessage(msg, sessionId)
        // 🔧 ANR 修复：使用 messageIdSet 去重
        if (messageIdSet.add(msg.id)) {
            _uiState.update { state ->
                state.copy(messages = state.messages + msg)
            }
        }
    }

    private suspend fun handleImageArtifact(artifact: ToolArtifact.ImageArtifact) {
        val sessionId = _uiState.value.sessionId
        if (sessionId.isEmpty()) return
        val botMessageId = "img_${System.currentTimeMillis()}"
        val msg = ChatUiMessage(
            id = botMessageId,
            sender = Sender.BOT,
            type = "IMAGE",
            content = "[图片]",
            timestamp = System.currentTimeMillis(),
            imageUrl = artifact.imagePath,
            intent = null,
            logMessageId = botMessageId
        )
        orchestrator.saveMessage(msg, sessionId)
        // 🔧 ANR 修复：使用 messageIdSet 去重
        if (messageIdSet.add(msg.id)) {
            _uiState.update { state ->
                state.copy(messages = state.messages + msg)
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

                // 观察消息（使用 messagesObserverJob 管理，切换角色时取消旧的）
                messagesObserverJob?.cancel()
                messagesObserverJob = viewModelScope.launch {
                    orchestrator.observeMessages(sessionId)
                        // 🔧 ANR 修复：轻量级 distinctUntilChanged 比较器
                        // 从 11 字段逐项比较简化为 4 字段快速指纹（id + type + content + audioLoading）
                        // 其余字段变化（imageUrl/mcpAppUri 等）有独立处理路径，不依赖 Room Flow 触发
                        // mcpAppTtlExpiresAt 故意不比较（TTL 变化有独立处理路径）
                        .distinctUntilChanged { old: List<ChatUiMessage>, new: List<ChatUiMessage> ->
                            if (old.size != new.size) return@distinctUntilChanged false
                            old.zip(new).all { (o, n) ->
                                o.id == n.id && o.type == n.type && o.content == n.content && o.isAudioLoading == n.isAudioLoading
                            }
                        }
                        .collect { messages ->
                            // 🔧 ANR 修复：Room Flow 替换整个消息列表时，同步重建 messageIdSet
                            messageIdSet.clear()
                            messageIdSet.addAll(messages.map { it.id })
                            // 首次加载不受 isTyping 屏蔽影响：
                            // Activity 重建后恢复 isTyping=true 时，Room Flow 必须能
                            // 正常发射首次消息并关闭 loadingOverlay，否则界面卡死。
                            if (_uiState.value.isInitialLoading) {
                                _uiState.update {
                                    it.copy(messages = messages, isInitialLoading = false)
                                }
                                return@collect
                            }
                            // typing 期间屏蔽 Room Flow 更新：handleMessagesReady 会把
                            // 最终 bot 回复原子写入（同时 isTyping=false），
                            // 若不在此处屏蔽，Room Flow 会抢先用 messages=[..., bot回复]
                            // 更新 state，但此时 isTyping 仍为 true，UI 会把 typing 顶到
                            // bot 回复下方（"下滑一下"的根源）。
                            // 工具产物（MCP App/图片/文件）由 onMcpAppReady /
                            // onImageGenerated / onFileCreated 显式追加到 state，
                            // 不依赖 Room Flow，所以这里屏蔽不会影响它们的实时显示。
                            if (_uiState.value.isTyping) return@collect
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
            is ChatUiEvent.SendMessage -> sendMessage(event.text, event.imageUris, hideTextInBubble = event.hideTextInBubble)
            is ChatUiEvent.SendMessageWithFiles -> sendMessageWithFiles(event.text, event.files, event.imageUris)
            is ChatUiEvent.SendVoice -> sendVoiceMessage(event.audioData)
            is ChatUiEvent.SendImage -> sendImageMessage(event.imageUri)
            is ChatUiEvent.SendEmoji -> sendEmojiMessage(event.stickerName, event.stickerDescription, event.emotionTags, event.imageUri)
            ChatUiEvent.StartRecording -> startRecording()
            ChatUiEvent.StopRecording -> stopRecording()
            ChatUiEvent.CancelRecording -> cancelRecording()
            ChatUiEvent.ToggleRole -> toggleRole()
            is ChatUiEvent.SelectRole -> selectRole(event.roleId)
            ChatUiEvent.ClearChat -> clearChat()
            ChatUiEvent.Retry -> retry()
            ChatUiEvent.DismissError -> dismissError()
            ChatUiEvent.RefreshRole -> refreshRole()
            ChatUiEvent.RefreshModelInfo -> refreshModelContextWindow()
            is ChatUiEvent.ToggleTool -> toggleTool(event.toolId)
            ChatUiEvent.ToggleToolsPanel -> toggleToolsPanel()
            ChatUiEvent.RefreshTools -> refreshTools()
            ChatUiEvent.ToggleSpeaker -> toggleSpeaker()
            ChatUiEvent.ToggleExpandMenu -> { /* Handled in Activity */ }
            ChatUiEvent.ToggleEmojiPicker -> { /* Handled in Activity */ }
            ChatUiEvent.ToggleVoiceInputMode -> toggleVoiceInputMode()
            is ChatUiEvent.QuoteMessage -> quoteMessage(event.messageId, event.sender, event.content, event.isImage, event.imageUrl, event.imageBase64)
            ChatUiEvent.RemoveQuote -> removeQuote()
            is ChatUiEvent.UpdateInputText -> updateInputText(event.text)
            ChatUiEvent.SaveDraft -> saveDraft()
            ChatUiEvent.StopGeneration -> stopGeneration()
            is ChatUiEvent.RevokeMessage -> revokeMessage(event.messageId)
            is ChatUiEvent.DeleteMessage -> deleteMessage(event.messageId)
        }
    }

    // ==================== 停止生成 ====================

    /**
     * 停止当前生成任务。
     *
     * 关键修复（与"停止按钮 / 音量键无效 / 终端残留 / 下次发送复用上次流式"相关）：
     * 1. 同步清空 [TypingStreamStore]（不要等 isTyping 边沿 collector），
     *    防止"stop→立即 send 新消息"场景下，新 TypingMessageViewHolder.bind()
     *    撞上 store 残留旧内容（TypingMessageViewHolder.bind 已有针对 Activity 重建
     *    的兼容逻辑，但 stop→restart 走的是另一条路径，store 残留更隐蔽）。
     * 2. 同步置空 [currentGenerationJob] 并设置 [AgentStopSignal.isAgentRunning] = false，
     *    防止新 sendMessage 启动前读到旧 job 引用。
     * 3. 旧 job 的真正退出由协程协作机制保证：
     *    - DefaultLLMConnector.streamComplete 在父协程 cancel 时正确抛 CancellationException
     *    - 当前 generationJob 引用被置 null，旧 job 在 backgroundScope 中跑完后自然释放
     */
    private fun stopGeneration() {
        Log.d(TAG, "stopGeneration: cancelling current generation job")
        // 1. 同步清空 typing 终端缓存：必须在 _uiState.update 之前调用，
        //    否则 isTyping=true→false collector 的 clear() 与此处清空产生竞态。
        typingStreamStore.clear(TYPING_INDICATOR_ID)
        // 2. 异步取消旧 job（不可 await，否则主线程会卡在 IO 等待上）。
        currentGenerationJob?.cancel()
        currentGenerationJob = null
        AgentStopSignal.isAgentRunning = false
        floatingLiveIslandManager.hideAll()
        // 🔧 ANR 修复：停止工具回调节流定时器 + 清空缓冲区
        toolBatchJob?.cancel()
        toolBatchJob = null
        synchronized(pendingToolStarts) { pendingToolStarts.clear() }
        synchronized(pendingToolResults) { pendingToolResults.clear() }
        _uiState.update {
            it.copy(
                isLoading = false,
                isTyping = false,
                isGeneratingImage = false,
                currentToolCalls = emptyList(),
                isWaitingForToolResults = false
            )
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

    private fun sendMessage(
        text: String,
        imageUris: List<String> = emptyList(),
        attachedFiles: List<AttachedFile> = emptyList(),
        hideTextInBubble: Boolean = false,
        fileMessages: List<ChatUiMessage> = emptyList()
    ) {
        val sessionId = _uiState.value.sessionId
        if (sessionId.isEmpty()) {
            Log.w(TAG, "Session not initialized")
            return
        }

        // 防御性重置：每次 sendMessage 启动时显式清空 typing 终端缓存，
        // 防止以下竞态：
        // 1) 上一次 stop 后，旧的 isTyping=false 边沿 collector 清空 store 的时机
        //    与本轮 isTyping=true 的"切换"之间存在极小窗口。
        // 2) 后台旧 LLM job 在 cancel 信号传播途中可能仍 emit 了少量 chunk，
        //    这些 chunk 通过 thinkingStreamBus 已被旧 TypingMessageViewHolder
        //    写入 streamLog；store 残留可能让新 ViewHolder.bind() 撞到旧内容。
        // 与 stopGeneration 里的 typingStreamStore.clear 形成"出口 + 入口"双重保险。
        typingStreamStore.clear(TYPING_INDICATOR_ID)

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

        // 文本气泡：仅当有文本或图片时创建；纯文件（无文本无图）时不建空气泡
        val userMessage = if (text.isNotBlank() || imageUris.isNotEmpty()) {
            orchestrator.createUserUiMessage(
                text = text,
                imageUris = imageUris,
                quotedMessage = quotedMessage,
                hideTextInBubble = hideTextInBubble
            )
        } else null

        // 确保文件卡片的 timestamp 始终在文本气泡之后，保证 DB 按 timestamp 排序后顺序正确
        val baseTimestamp = userMessage?.timestamp ?: System.currentTimeMillis()
        val orderedFileMessages = fileMessages.mapIndexed { index, msg ->
            msg.copy(timestamp = baseTimestamp + index + 1)
        }

        // 更新 UI（文本气泡在前，文件卡片在后）
        val newMessages = listOfNotNull(userMessage) + orderedFileMessages
        // 🔧 ANR 修复：同步维护 messageIdSet
        for (msg in newMessages) {
            messageIdSet.add(msg.id)
        }
        _uiState.update {
            it.copy(
                messages = it.messages + newMessages,
                inputText = "",
                quotedMessage = null,
                isLoading = true,
                isTyping = true
            )
        }

        val toolCallback = object : ResponseGenerator.ToolExecutionCallback {
            override fun onToolStart(toolCallId: String, toolName: String, arguments: String, serverId: String?) {
                Log.d(TAG, "Tool started: $toolName, toolCallId=$toolCallId, serverId=$serverId")
                val toolCallInfo = ToolCallInfo(
                    id = toolCallId.ifBlank { java.util.UUID.randomUUID().toString() },
                    name = toolName,
                    arguments = arguments,
                    isLoading = true
                )
                // 🔧 ANR 修复：推入节流缓冲区，由主线程定时批量合并
                synchronized(pendingToolStarts) { pendingToolStarts.add(toolCallInfo) }
                ensureToolBatchTimer()

                // 通知 MCP Apps WebView 工具开始执行（轻量操作，无需节流）
                serverId?.let { sid ->
                    try {
                        val argsMap = ARGS_GSON.fromJson(arguments, Map::class.java) as Map<String, Any?>
                        mcpAppsRenderer?.notifyToolInput(sid, argsMap)
                    } catch (e: Exception) {
                        Log.e(TAG, "Failed to parse tool arguments for notification: ${e.message}")
                    }
                }
            }

            override fun onToolResult(toolCallId: String, toolName: String, result: String, isError: Boolean, serverId: String?, invokeResult: com.example.chat.core.protocol.InvokeResult?) {
                Log.d(TAG, "Tool result: $toolName, toolCallId=$toolCallId, error=$isError, serverId=$serverId")
                // 🔧 ANR 修复：推入节流缓冲区，由主线程定时批量合并
                synchronized(pendingToolResults) {
                    pendingToolResults.add(ToolResultUpdate(toolCallId, toolName, result, isError, serverId, invokeResult))
                }
                ensureToolBatchTimer()

                // 通知 MCP Apps WebView 工具执行结果（轻量操作，无需节流）
                serverId?.let { sid ->
                    invokeResult?.let { ir ->
                        mcpAppsRenderer?.notifyToolResult(sid, ir)
                    }
                }
            }

            override fun onMcpAppReady(mcpAppUri: String, serverId: String?, serverName: String?) {
                Log.d(TAG, "MCP App ready: uri=$mcpAppUri, serverId=$serverId, serverName=$serverName")
                val mcpAppMessage = ChatUiMessage(
                    id = java.util.UUID.randomUUID().toString(),
                    sender = com.example.chat.core.memory.Sender.BOT,
                    type = "MCP_APP",
                    content = serverName ?: "",
                    timestamp = System.currentTimeMillis(),
                    mcpAppUri = mcpAppUri,
                    mcpAppServerId = serverId,
                    mcpAppToolName = serverName,
                    mcpAppTtlExpiresAt = System.currentTimeMillis() + 30 * 60 * 1000L
                )
                // 保存到数据库 + 显式追加到 state
                viewModelScope.launch {
                    orchestrator.saveMessage(mcpAppMessage, sessionId)
                    // 🔧 ANR 修复：使用 messageIdSet 去重
                    if (messageIdSet.add(mcpAppMessage.id)) {
                        _uiState.update { state ->
                            state.copy(messages = state.messages + mcpAppMessage)
                        }
                    }
                }
            }

            override fun onImageGenerated(imagePath: String) {
                Log.d(TAG, "Image generated: path=$imagePath")
                val imageMessage = ChatUiMessage(
                    id = java.util.UUID.randomUUID().toString(),
                    sender = com.example.chat.core.memory.Sender.BOT,
                    type = "IMAGE",
                    content = "图片",
                    timestamp = System.currentTimeMillis(),
                    imageUrl = imagePath,
                    intent = "IMAGE"
                )
                // 保存到数据库 + 显式追加到 state
                viewModelScope.launch {
                    orchestrator.saveMessage(imageMessage, sessionId)
                    // 🔧 ANR 修复：使用 messageIdSet 去重
                    if (messageIdSet.add(imageMessage.id)) {
                        _uiState.update { state ->
                            state.copy(messages = state.messages + imageMessage)
                        }
                    }
                }
            }

            override fun onFileCreated(filePath: String, fileName: String, fileType: String, fileSize: Long, skillId: String?) {
                val fileMessage = ChatUiMessage(
                    id = java.util.UUID.randomUUID().toString(),
                    sender = com.example.chat.core.memory.Sender.BOT,
                    type = "FILE",
                    content = fileName,
                    timestamp = System.currentTimeMillis(),
                    filePath = filePath,
                    fileName = fileName,
                    fileType = fileType,
                    fileSize = fileSize,
                    skillId = skillId,
                )
                viewModelScope.launch {
                    orchestrator.saveMessage(fileMessage, sessionId)
                    // 🔧 ANR 修复：使用 messageIdSet 去重
                    if (messageIdSet.add(fileMessage.id)) {
                        _uiState.update { state ->
                            state.copy(messages = state.messages + fileMessage)
                        }
                    }
                }
            }

        }

        // 获取当前状态用于后台处理
        val role = _uiState.value.currentRole
        val roleName = role?.name ?: "AI助手"
        val roleId = role?.id ?: ""

        // 使用后台任务执行器处理消息，确保 Activity 进入后台时任务不会被取消
        AgentStopSignal.isAgentRunning = true
        currentGenerationJob = backgroundTaskExecutor.processMessageInBackground(
            chatOrchestrator = orchestrator,
            text = text,
            imageUris = imageUris,
            attachedFiles = attachedFiles.map {
                com.example.chat.core.agent.model.AttachedFileInfo(
                    filePath = it.filePath,
                    fileName = it.fileName,
                    fileType = it.fileType,
                    fileSize = it.fileSize
                )
            },
            quotedMessage = quotedMessage,
            sessionId = sessionId,
            toolCallback = toolCallback,
            onSuccess = { response ->
                // 上下文窗口占用率：使用真实 promptTokens（Planner 峰值），而非累计消耗量
                response.metadata?.let { meta ->
                    Log.d(TAG, "contextWindowUsage: contextPromptTokens=${meta.contextPromptTokens}, " +
                            "plannerTokens=${meta.plannerTokensUsed}, executorTokens=${meta.executorTokensUsed}")
                    if (meta.contextPromptTokens > 0) {
                        _uiState.update { it.copy(orchestratorTokensUsed = meta.contextPromptTokens) }
                        preferencesStorage.orchestratorTokensUsed = meta.contextPromptTokens
                    }
                }
                // 在后台处理响应（数据库保存、通知发送）
                backgroundTaskExecutor.processBotResponseInBackground(
                    chatOrchestrator = orchestrator,
                    botEmotionManager = botEmotionManager,
                    preferencesStorage = preferencesStorage,
                    secureStorage = secureStorage,
                    response = response,
                    sessionId = sessionId,
                    roleName = roleName,
                    roleId = roleId,
                    isInForegroundSupplier = { _uiState.value.isInForeground },
                    onMessagesReady = { messages, botMessageId ->
                        // UI 更新（在主线程）
                        handleMessagesReady(messages, response, sessionId, botMessageId)
                    },
                    onComplete = {
                        AgentStopSignal.isAgentRunning = false
                        currentGenerationJob = null
                        floatingLiveIslandManager.hideAll()
                        _uiState.update {
                            it.copy(
                                isLoading = false,
                                isTyping = false,
                                isGeneratingImage = false,
                                currentToolCalls = emptyList()
                            )
                        }
                    },
                    onFailure = { error ->
                        AgentStopSignal.isAgentRunning = false
                        currentGenerationJob = null
                        floatingLiveIslandManager.hideAll()
                        val agentError: Any = if (error is AgentError || error is MediaError) {
                            error
                        } else {
                            errorClassifier.classify(error, ErrorContext.Generic)
                        }
                        _uiState.update {
                            it.copy(
                                isLoading = false,
                                isTyping = false,
                                isGeneratingImage = false,
                                uiError = errorPresenter.present(agentError, messageId = sessionId)
                            )
                        }
                    }
                )
            },
            onFailure = { error ->
                AgentStopSignal.isAgentRunning = false
                currentGenerationJob = null
                floatingLiveIslandManager.hideAll()
                val agentError: Any = if (error is AgentError || error is MediaError) {
                    error
                } else {
                    errorClassifier.classify(error, ErrorContext.Generic)
                }
                _uiState.update {
                    it.copy(
                        isLoading = false,
                        isTyping = false,
                        isGeneratingImage = false,
                        uiError = errorPresenter.present(agentError, messageId = sessionId)
                    )
                }
            }
        )

        // 在后台保存用户消息（文本气泡可能为空）+ 文件卡片消息
        userMessage?.let { backgroundTaskExecutor.saveMessageInBackground(orchestrator, it, sessionId) }
        orderedFileMessages.forEach { backgroundTaskExecutor.saveMessageInBackground(orchestrator, it, sessionId) }
    }

    /**
     * 发送带附件文件的消息：每个文件生成一张 FILE 卡片（用户侧），文件路径交给 LLM 按需读取。
     */
    private fun sendMessageWithFiles(
        text: String,
        files: List<AttachedFile>,
        imageUris: List<String>
    ) {
        val fileMessages = files.map { createFileUiMessage(it) }
        sendMessage(
            text = text,
            imageUris = imageUris,
            attachedFiles = files,
            fileMessages = fileMessages
        )
    }

    /**
     * 创建用户侧文件卡片消息（type=FILE, sender=USER）。
     */
    private fun createFileUiMessage(file: AttachedFile): ChatUiMessage = ChatUiMessage(
        id = java.util.UUID.randomUUID().toString(),
        sender = com.example.chat.core.memory.Sender.USER,
        type = "FILE",
        content = file.fileName,
        timestamp = System.currentTimeMillis(),
        filePath = file.filePath,
        fileName = file.fileName,
        fileType = file.fileType,
        fileSize = file.fileSize
    )

    /**
     * 处理消息准备好的回调（UI 更新）
     *
     * 关键：在设置 isTyping=false 的同时，将 bot 消息立即加入 _uiState.messages。
     * 如果不在此处加入，Room Flow 的异步发射会有延迟，导致 isTyping=false 时
     * messages 列表中还没有 bot 回复，用户会看到消息短暂消失。
     * Room Flow 最终也会发射同样的消息，distinctUntilChanged 会去重，不会重复。
     */
    private fun handleMessagesReady(messages: List<ChatUiMessage>, response: Response, sessionId: String, botMessageId: String) {
        // 最终回复就绪：重置全局 Agent 运行标志 + 隐藏灵动岛
        // 正常成功路径不会触发 onComplete，故在此收尾；
        // 若遗漏此行，AgentStopSignal.isAgentRunning 会残留为 true，
        // 导致用户退出再进入时 ViewModel init 错误恢复 isTyping=true，
        // loading 视频和终端意外可见。
        AgentStopSignal.isAgentRunning = false
        currentGenerationJob = null
        floatingLiveIslandManager.hideAll()

        if (messages.isEmpty()) {
            _uiState.update {
                it.copy(
                    isLoading = false,
                    isTyping = false,
                    isGeneratingImage = false,
                    currentToolCalls = emptyList()
                )
            }
            return
        }

        // 更新 Bot 情绪状态
        updateBotEmotionState()

        // 更新最终状态：同时将 bot 消息加入列表，消除 isTyping=false 与 messages 更新之间的空窗期
        _uiState.update { state ->
            // 🔧 ANR 修复：使用 messageIdSet 去重（O(1) 查找 vs 旧版 O(n) 遍历 + Set 创建）
            val newMessages = messages.filter { it.id !in messageIdSet }
            // 同步维护 messageIdSet
            for (msg in newMessages) messageIdSet.add(msg.id)
            state.copy(
                messages = state.messages + newMessages,
                isLoading = false,
                isTyping = false,
                isGeneratingImage = false,
                isWaitingForToolResults = false,
                currentToolCalls = emptyList()
            )
        }

        // TTS 播放（仅在启用且在前台时）
        if (preferencesStorage.ttsEnabled && response is Response.TextResponse && _uiState.value.isInForeground) {
            val audioLoadingMsg = messages.find { it.type == "TTS_AUDIO_LOADING" }
            if (audioLoadingMsg != null) {
                playTTS(response, sessionId, audioLoadingMsg.id)
            }
        }
    }

    /**
     * 播放 TTS
     */
    private fun playTTS(response: Response.TextResponse, sessionId: String, messageId: String) {
        viewModelScope.launch {
            val botEmotionState = _uiState.value.botEmotionState
            val voiceType = preferencesStorage.ttsVoiceName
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
                emotionScale = 4
            )
            Log.d(TAG, "TTS with emotion: mood=${botEmotionState.mood}, mappedEmotion=$emotion, voice=$voiceType")

            // 启动 TTS 音频录制会话
            val ttsSessionId = java.util.UUID.randomUUID().toString()
            ttsAudioRecorder.startSession(ttsSessionId)

            // 播放 TTS
            try {
                mediaController.speak(response.text, ttsParams)
            } catch (e: SecurityException) {
                val err = errorClassifier.classify(e, ErrorContext.Media)
                _uiState.update { it.copy(uiError = errorPresenter.present(err)) }
                return@launch
            } catch (e: Exception) {
                val err = errorClassifier.classify(e, ErrorContext.Media)
                _uiState.update { it.copy(uiError = errorPresenter.present(err)) }
                return@launch
            }

            // 等待 TTS 开始播放（最多等待 5 秒）
            withTimeoutOrNull(5000L) {
                _uiState.first { it.isSpeaking }
            }

            // 等待 TTS 完成（监听 isSpeaking 状态，最多等待 120 秒）
            withTimeoutOrNull(120_000L) {
                _uiState.first { !it.isSpeaking }
            }

            // 保存 TTS 音频文件
            val audioResult = ttsAudioRecorder.finishSession()
            Log.d(TAG, "TTS audio result: $audioResult")
            if (audioResult != null) {
                Log.d(TAG, "TTS audio saved: ${audioResult.filePath}, duration=${audioResult.durationSeconds}s")

                // 更新 TTS_AUDIO_LOADING 消息为 TTS_AUDIO 类型
                val currentMessages = _uiState.value.messages
                val messageIndex = currentMessages.indexOfFirst { it.id == messageId }

                if (messageIndex >= 0) {
                    val updatedMessage = currentMessages[messageIndex].copy(
                        type = "TTS_AUDIO",
                        audioFilePath = audioResult.filePath,
                        audioDuration = audioResult.durationSeconds,
                        isAudioLoading = false
                    )
                    val updatedMessages = currentMessages.toMutableList()
                    updatedMessages[messageIndex] = updatedMessage
                    _uiState.update { it.copy(messages = updatedMessages) }

                    // 在后台保存更新
                    backgroundTaskExecutor.saveMessageInBackground(orchestrator, updatedMessage, sessionId)
                }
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
        if (response.metadata.intent != "CHAT") {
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
            val result = try {
                mediaController.startRecording()
            } catch (e: SecurityException) {
                val err = errorClassifier.classify(e, ErrorContext.Media)
                _uiState.update { it.copy(uiError = errorPresenter.present(err)) }
                return@launch
            } catch (e: Exception) {
                val err = errorClassifier.classify(e, ErrorContext.Media)
                _uiState.update { it.copy(uiError = errorPresenter.present(err)) }
                return@launch
            }
            if (result.isFailure) {
                val e = result.exceptionOrNull() ?: RuntimeException("录音启动失败")
                val err = if (e is AgentError || e is MediaError) e else errorClassifier.classify(e, ErrorContext.Media)
                _uiState.update {
                    it.copy(uiError = errorPresenter.present(err))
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
                inputText = text,
                isVoiceInputMode = false  // 录音结束后切换回文本模式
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
            val text = try {
                mediaController.transcription.value
            } catch (e: SecurityException) {
                val err = errorClassifier.classify(e, ErrorContext.Media)
                _uiState.update {
                    it.copy(isLoading = false, uiError = errorPresenter.present(err))
                }
                return@launch
            } catch (e: Exception) {
                val err = errorClassifier.classify(e, ErrorContext.Media)
                _uiState.update {
                    it.copy(isLoading = false, uiError = errorPresenter.present(err))
                }
                return@launch
            }
            if (text.isNotEmpty()) {
                _uiState.update {
                    it.copy(inputText = text, isLoading = false)
                }
            } else {
                val err = errorClassifier.classify(
                    RuntimeException("语音识别失败"),
                    ErrorContext.Media
                )
                _uiState.update {
                    it.copy(isLoading = false, uiError = errorPresenter.present(err))
                }
            }
        }
    }

    private fun sendImageMessage(imageUri: String) {
        sendMessage("", listOf(imageUri))
    }

    /**
     * 发送表情包消息
     * 表情包走独立通道：不作为图片传递（避免触发 analyzeImage），而是将语义信息嵌入文本
     */
    private fun sendEmojiMessage(
        stickerName: String,
        stickerDescription: String,
        emotionTags: List<String>,
        imageUri: String
    ) {
        val sessionId = _uiState.value.sessionId
        if (sessionId.isEmpty()) {
            Log.w(TAG, "Session not initialized")
            return
        }

        // 防御性重置：与 sendMessage 同样的 store 清空逻辑，避免 stop→emoji send 残留
        typingStreamStore.clear(TYPING_INDICATOR_ID)

        // 构建 UI 消息：type=EMOJI，用于气泡显示
        val emojiMessage = ChatUiMessage(
            id = java.util.UUID.randomUUID().toString(),
            sender = Sender.USER,
            type = "EMOJI",
            content = stickerName,
            timestamp = System.currentTimeMillis(),
            imageUrl = "file:///android_asset/emoji/${StickerEmotionMapping.getFileName(stickerName) ?: imageUri.substringAfterLast("/")}",
            localImageUri = imageUri,
            imageUris = listOf(imageUri),  // 用于 UserMessageViewHolder 显示图片
            hideTextInBubble = true
        )

        // 更新 UI
        _uiState.update {
            it.copy(
                messages = it.messages + emojiMessage,
                isLoading = true,
                isTyping = true,
                typingMessage = "思考中...",
                inputText = "",
                currentToolCalls = emptyList(),
                isWaitingForToolResults = false
            )
        }

        // 组装表情包语义信息文本，发送给底层
        val emotionTagsStr = emotionTags.joinToString("、")
        val emojiText = buildString {
            appendLine("[用户发送了表情包: $stickerName]")
            appendLine("描述：$stickerDescription")
            appendLine("情绪标签：$emotionTagsStr")
            appendLine("这是用户在用表情包表达情绪，不需要分析图片内容，请根据表情包的语义理解用户的心情并作出回应。")
        }

        val toolCallback = object : ResponseGenerator.ToolExecutionCallback {
            override fun onToolStart(toolCallId: String, toolName: String, arguments: String, serverId: String?) {
                Log.d(TAG, "Emoji message - Tool started: $toolName, toolCallId=$toolCallId")
                val toolCallInfo = ToolCallInfo(
                    id = toolCallId.ifBlank { java.util.UUID.randomUUID().toString() },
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
                floatingLiveIslandManager.onToolStart(toolName, arguments, sessionId)
                serverId?.let { sid ->
                    try {
                        val argsMap = ARGS_GSON.fromJson(arguments, Map::class.java) as Map<String, Any?>
                        mcpAppsRenderer?.notifyToolInput(sid, argsMap)
                    } catch (e: Exception) {
                        Log.e(TAG, "Failed to parse tool arguments for notification: ${e.message}")
                    }
                }
            }

            override fun onToolResult(toolCallId: String, toolName: String, result: String, isError: Boolean, serverId: String?, invokeResult: com.example.chat.core.protocol.InvokeResult?) {
                _uiState.update { state ->
                    val updatedCalls = state.currentToolCalls.map { call ->
                        if (call.id == toolCallId || (toolCallId.isBlank() && call.name == toolName && call.isLoading)) {
                            call.copy(isLoading = false, result = result, error = if (isError) result else null, resultTimestamp = System.currentTimeMillis())
                        } else call
                    }
                    state.copy(currentToolCalls = updatedCalls, isWaitingForToolResults = updatedCalls.any { it.isLoading })
                }
                floatingLiveIslandManager.onToolResult(toolName, result, isError, sessionId)
                serverId?.let { sid -> invokeResult?.let { ir -> mcpAppsRenderer?.notifyToolResult(sid, ir) } }
            }

            override fun onMcpAppReady(mcpAppUri: String, serverId: String?, serverName: String?) {
                val mcpAppMessage = ChatUiMessage(
                    id = java.util.UUID.randomUUID().toString(),
                    sender = Sender.BOT, type = "MCP_APP", content = serverName ?: "",
                    timestamp = System.currentTimeMillis(), mcpAppUri = mcpAppUri,
                    mcpAppServerId = serverId, mcpAppToolName = serverName,
                    mcpAppTtlExpiresAt = System.currentTimeMillis() + 30 * 60 * 1000L
                )
                viewModelScope.launch {
                    orchestrator.saveMessage(mcpAppMessage, sessionId)
                    // 🔧 ANR 修复：使用 messageIdSet 去重
                    if (messageIdSet.add(mcpAppMessage.id)) {
                        _uiState.update { state ->
                            state.copy(messages = state.messages + mcpAppMessage)
                        }
                    }
                }
            }

            override fun onImageGenerated(imagePath: String) {
                val imageMessage = ChatUiMessage(
                    id = java.util.UUID.randomUUID().toString(),
                    sender = Sender.BOT, type = "IMAGE", content = "图片",
                    timestamp = System.currentTimeMillis(), imageUrl = imagePath, intent = "IMAGE"
                )
                viewModelScope.launch {
                    orchestrator.saveMessage(imageMessage, sessionId)
                    // 🔧 ANR 修复：使用 messageIdSet 去重
                    if (messageIdSet.add(imageMessage.id)) {
                        _uiState.update { state ->
                            state.copy(messages = state.messages + imageMessage)
                        }
                    }
                }
            }

            override fun onFileCreated(filePath: String, fileName: String, fileType: String, fileSize: Long, skillId: String?) {
                val fileMessage = ChatUiMessage(
                    id = java.util.UUID.randomUUID().toString(),
                    sender = Sender.BOT, type = "FILE", content = fileName,
                    timestamp = System.currentTimeMillis(), filePath = filePath,
                    fileName = fileName, fileType = fileType, fileSize = fileSize,
                    skillId = skillId,
                )
                viewModelScope.launch {
                    orchestrator.saveMessage(fileMessage, sessionId)
                    // 🔧 ANR 修复：使用 messageIdSet 去重
                    if (messageIdSet.add(fileMessage.id)) {
                        _uiState.update { state ->
                            state.copy(messages = state.messages + fileMessage)
                        }
                    }
                }
            }
        }

        val role = _uiState.value.currentRole
        val roleName = role?.name ?: "AI助手"
        val roleId = role?.id ?: ""

        // 表情包不走图片通道：imageUris 为空，语义信息嵌入 text
        AgentStopSignal.isAgentRunning = true
        currentGenerationJob = backgroundTaskExecutor.processMessageInBackground(
            chatOrchestrator = orchestrator,
            text = emojiText,
            imageUris = emptyList(),  // 表情包不作为图片传递
            attachedFiles = emptyList(),
            quotedMessage = null,
            sessionId = sessionId,
            toolCallback = toolCallback,
            onSuccess = { response ->
                response.metadata?.let { meta ->
                    if (meta.contextPromptTokens > 0) {
                        _uiState.update { it.copy(orchestratorTokensUsed = meta.contextPromptTokens) }
                        preferencesStorage.orchestratorTokensUsed = meta.contextPromptTokens
                    }
                }
                backgroundTaskExecutor.processBotResponseInBackground(
                    chatOrchestrator = orchestrator,
                    botEmotionManager = botEmotionManager,
                    preferencesStorage = preferencesStorage,
                    secureStorage = secureStorage,
                    response = response,
                    sessionId = sessionId,
                    roleName = roleName,
                    roleId = roleId,
                    isInForegroundSupplier = { _uiState.value.isInForeground },
                    onMessagesReady = { messages, botMessageId ->
                        handleMessagesReady(messages, response, sessionId, botMessageId)
                    },
                    onComplete = {
                        AgentStopSignal.isAgentRunning = false
                        currentGenerationJob = null
                        floatingLiveIslandManager.hideAll()
                        _uiState.update { it.copy(isLoading = false, isTyping = false, isGeneratingImage = false, currentToolCalls = emptyList()) }
                    },
                    onFailure = { error ->
                        AgentStopSignal.isAgentRunning = false
                        currentGenerationJob = null
                        floatingLiveIslandManager.hideAll()
                        val agentError: Any = if (error is AgentError || error is MediaError) error else errorClassifier.classify(error, ErrorContext.Generic)
                        _uiState.update { it.copy(isLoading = false, isTyping = false, isGeneratingImage = false, uiError = errorPresenter.present(agentError, messageId = sessionId)) }
                    }
                )
            },
            onFailure = { error ->
                AgentStopSignal.isAgentRunning = false
                currentGenerationJob = null
                floatingLiveIslandManager.hideAll()
                val agentError: Any = if (error is AgentError || error is MediaError) error else errorClassifier.classify(error, ErrorContext.Generic)
                _uiState.update { it.copy(isLoading = false, isTyping = false, isGeneratingImage = false, uiError = errorPresenter.present(agentError, messageId = sessionId)) }
            }
        )

        // 保存用户表情包消息
        backgroundTaskExecutor.saveMessageInBackground(orchestrator, emojiMessage, sessionId)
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
                mcpAppInterceptor.clearDedupKeys()  // 角色切换 → 清空 MCP App 去重记录
                // 🔧 ANR 修复：角色切换时清空 messageIdSet
                messageIdSet.clear()
                _uiState.update {
                    it.copy(
                        currentRole = orchestrator.getCurrentRole(),
                        sessionId = sessionId,
                        messages = emptyList()
                    )
                }

                // 角色切换后同步刷新模型上下文窗口
                refreshModelContextWindow()

                // 取消旧的消息观察，创建新的（避免重复收集器导致旧会话消息覆盖）
                messagesObserverJob?.cancel()
                messagesObserverJob = viewModelScope.launch {
                    orchestrator.observeMessages(sessionId)
                        // 🔧 ANR 修复：轻量级比较器（同 initializeSession 中的优化）
                        .distinctUntilChanged { old: List<ChatUiMessage>, new: List<ChatUiMessage> ->
                            if (old.size != new.size) return@distinctUntilChanged false
                            old.zip(new).all { (o, n) ->
                                o.id == n.id && o.type == n.type && o.content == n.content && o.isAudioLoading == n.isAudioLoading
                            }
                        }
                        .collect { messages ->
                            // 🔧 ANR 修复：同步重建 messageIdSet
                            messageIdSet.clear()
                            messageIdSet.addAll(messages.map { it.id })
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
        preferencesStorage.orchestratorTokensUsed = 0
        mcpAppInterceptor.clearDedupKeys()  // 清空 MCP App 去重记录，下次调用重新创建面板
        // 🔧 ANR 修复：清空消息时同步清空 messageIdSet
        messageIdSet.clear()
        _uiState.update {
            it.copy(messages = emptyList(), orchestratorTokensUsed = 0)
        }
    }

    private fun refreshRole() {
        _uiState.update {
            it.copy(currentRole = orchestrator.getCurrentRole())
        }
    }

    /**
     * 刷新当前模型上下文窗口信息到 UI State
     *
     * 从 PreferencesStorage 读取当前用户实际选用的 modelId 和 provider，
     * 调 ModelContextWindowMap.getContextWindow() 拿到精确/部分匹配/兜底值。
     * 用户在设置中切换模型后，SettingsActivity 会同步修改 PreferencesStorage，
     * 后续任意一次 refreshModelContextWindow()（含本方法被调用）都会反映新值。
     */
    private fun refreshModelContextWindow() {
        val modelId = preferencesStorage.currentModelId
        val provider = preferencesStorage.currentProvider
        if (modelId.isNullOrBlank() || provider.isBlank()) {
            _uiState.update { it.copy(modelId = null, provider = null, contextWindow = 0) }
            return
        }
        val contextWindow = ModelContextWindowMap.getContextWindow(modelId, provider)
        val tokensUsed = preferencesStorage.orchestratorTokensUsed
        _uiState.update {
            it.copy(modelId = modelId, provider = provider, contextWindow = contextWindow, orchestratorTokensUsed = tokensUsed)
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

    /**
     * 重新加载 MCP App UI（跳过缓存，指定实例）
     */
    fun reloadMCPAppUI(serverId: String, uiUri: String, messageId: String) {
        viewModelScope.launch {
            // 清除缓存失效状态（使用 instanceId）
            val key = mcpManager.uiCache.generateKey(serverId, uiUri, messageId)
            mcpManager.uiCache.clearExpiredState(key)
            // 强制刷新资源（使用 instanceId）
            mcpManager.refreshUIResource(serverId, uiUri, messageId)
        }
    }

    /**
     * MCP App TTL 续期（类似 Redis TTL 续期）
     * 更新消息的 mcpAppTtlExpiresAt 字段，延长 30 分钟
     * 同时持久化到数据库
     *
     * 同时更新 _uiState，确保 ViewHolder 重新绑定时能读取到新的 TTL，
     * 避免滚动后因旧 TTL 值再次触发过期蒙版覆盖已加载的 WebView。
     */
    fun renewMCPAppTtl(messageId: String) {
        val newExpiresAt = System.currentTimeMillis() + 30 * 60 * 1000L  // 续期 30 分钟
        Log.d(TAG, "renewMCPAppTtl: messageId=$messageId, newExpiresAt=$newExpiresAt")

        // 立即更新 _uiState，确保内存中的消息 TTL 与续期操作同步
        _uiState.update { state ->
            state.copy(
                messages = state.messages.map { msg ->
                    if (msg.id == messageId) msg.copy(mcpAppTtlExpiresAt = newExpiresAt) else msg
                }
            )
        }

        // 持久化到数据库（异步，不阻塞 UI）
        viewModelScope.launch {
            try {
                val sessionId = _uiState.value.sessionId
                if (sessionId.isNotBlank()) {
                    orchestrator.updateMessageTtl(messageId, newExpiresAt)
                    Log.d(TAG, "TTL persisted to database for message $messageId")
                }
            } catch (e: Exception) {
                Log.e(TAG, "Failed to persist TTL: ${e.message}")
            }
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

    /**
     * 关闭错误横幅：清空 uiError 状态，UI 端会通过 collect 自动 dismiss。
     *
     * 修复说明：早期实现只清除了已废弃的 `error: String?` 字段，导致
     * ErrorBannerView 永远停留在屏幕上——"知道了"按钮看起来无效。
     */
    private fun dismissError() {
        _uiState.update { it.copy(uiError = null) }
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

    // ==================== 撤回消息 ====================

    private fun revokeMessage(messageId: String) {
        val sessionId = _uiState.value.sessionId
        if (sessionId.isEmpty()) return

        // 校验：只能撤回用户消息
        val message = _uiState.value.messages.find { it.id == messageId }
        if (message == null || message.sender != Sender.USER) {
            Log.w(TAG, "Cannot revoke: message not found or not a user message")
            return
        }

        // 乐观更新 UI
        _uiState.update { state ->
            state.copy(
                messages = state.messages.map { msg ->
                    if (msg.id == messageId || msg.id.startsWith("${messageId}_")) {
                        msg.copy(isRevoked = true, content = "你撤回了一条消息")
                    } else msg
                }
            )
        }

        // 异步持久化 + 内存标记
        viewModelScope.launch {
            orchestrator.revokeMessage(messageId, sessionId)
        }
    }

    /**
     * 删除消息：从 UI 消息列表中移除该消息（含拆分子消息）。
     * 纯 UI 层操作，不涉及数据库/服务端持久化删除。
     */
    private fun deleteMessage(messageId: String) {
        // 🔧 ANR 修复：同步维护 messageIdSet
        messageIdSet.remove(messageId)
        _uiState.update { state ->
            state.copy(
                messages = state.messages.filterNot { msg ->
                    val matches = msg.id == messageId || msg.id.startsWith("${messageId}_")
                    if (matches) messageIdSet.remove(msg.id)
                    matches
                }
            )
        }
    }

    /**
     * 切换语音输入模式
     */
    private fun toggleVoiceInputMode() {
        _uiState.update { it.copy(isVoiceInputMode = !it.isVoiceInputMode) }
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

    /**
     * 后台 Agent 任务完成通知
     *
     * 当 Activity 重建后，旧 ViewModel 的回调（handleMessagesReady/onComplete/onFailure）
     * 更新的是旧 _uiState，新 ViewModel 无法感知。
     * 此方法由 ChatActivity 的 islandStateListener 在检测到灵动岛任务清空时调用，
     * 用于将恢复的 isTyping 状态设为 false，让 Room Flow 重新加载最新消息。
     *
     * 关键：先从 Room Flow 拉取一帧最新消息（含 bot 回复）原子写入 _uiState，
     * 再关闭 typing。否则 typing 消失瞬间 messages 列表里还没有 bot 回复，
     * 用户会看到"typing 一闪而过、bot 回复迟到"的空白期。
     */
    fun onAgentBackgroundComplete() {
        Log.d(TAG, "onAgentBackgroundComplete: Agent completed while ViewModel was recreated")
        val sessionId = _uiState.value.sessionId
        if (sessionId.isEmpty()) {
            // 无会话上下文，直接关 typing 兜底
            _uiState.update {
                it.copy(
                    isLoading = false,
                    isTyping = false,
                    isGeneratingImage = false,
                    currentToolCalls = emptyList(),
                    isWaitingForToolResults = false
                )
            }
            return
        }

        viewModelScope.launch {
            // 1) 先拉最新一帧消息（最多 1s），与 isTyping=false 原子写入
            val latestMessages = withTimeoutOrNull(1000L) {
                orchestrator.observeMessages(sessionId).first()
            } ?: emptyList()
            // 🔧 ANR 修复：同步重建 messageIdSet
            if (latestMessages.isNotEmpty()) {
                messageIdSet.clear()
                messageIdSet.addAll(latestMessages.map { it.id })
            }
            _uiState.update {
                it.copy(
                    messages = if (latestMessages.isNotEmpty()) latestMessages else it.messages,
                    isLoading = false,
                    isTyping = false,
                    isGeneratingImage = false,
                    currentToolCalls = emptyList(),
                    isWaitingForToolResults = false,
                    isInitialLoading = false
                )
            }

            // 2) 重新订阅 Room Flow，确保后续更新继续推进
            messagesObserverJob?.cancel()
            messagesObserverJob = launch {
                orchestrator.observeMessages(sessionId)
                    // 🔧 ANR 修复：轻量级比较器
                    .distinctUntilChanged { old: List<ChatUiMessage>, new: List<ChatUiMessage> ->
                        if (old.size != new.size) return@distinctUntilChanged false
                        old.zip(new).all { (o, n) ->
                            o.id == n.id && o.type == n.type && o.content == n.content && o.isAudioLoading == n.isAudioLoading
                        }
                    }
                    .collect { messages ->
                        // 🔧 ANR 修复：同步重建 messageIdSet
                        messageIdSet.clear()
                        messageIdSet.addAll(messages.map { it.id })
                        if (_uiState.value.isTyping) return@collect
                        _uiState.update {
                            it.copy(messages = messages, isInitialLoading = false)
                        }
                    }
            }
        }
    }

    override fun onCleared() {
        super.onCleared()
        mediaController.release()
        audioPlayerController.release()
        ttsAudioRecorder.cancelSession()
        // 移除 TTS 回调，防止单例 TTSService 持有对已销毁 ViewModel 的引用
        ttsService.setAudioDataCallback(null)
    }
}
