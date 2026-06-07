package com.example.chat.ui.floating

import android.content.Context
import android.graphics.PixelFormat
import android.util.Log
import android.view.Gravity
import android.view.LayoutInflater
import android.view.View
import android.view.ViewTreeObserver
import android.view.WindowManager
import android.view.inputmethod.EditorInfo
import android.widget.EditText
import android.widget.ImageButton
import androidx.core.widget.doAfterTextChanged
import androidx.lifecycle.ProcessLifecycleOwner
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.RecyclerView
import coil.load
import coil.transform.CircleCropTransformation
import com.example.chat.R
import com.example.chat.ui.floating.model.FloatingChatUiState
import com.example.chat.ui.floating.model.AiStatus
import com.example.chat.ui.floating.model.TimelineItem
import com.example.chat.ui.floating.model.ToolCallStatus
import com.example.chat.ui.floating.submanagers.PanelAnimations
import com.example.chat.ui.floating.submanagers.PanelDragManager
import com.example.chat.ui.floating.submanagers.PanelImagePickerManager
import com.example.chat.ui.floating.submanagers.PanelMinimizedManager
import com.example.chat.ui.floating.submanagers.PanelScreenShareManager
import com.example.chat.ui.floating.submanagers.PanelTimelineManager
import com.example.chat.ui.floating.submanagers.PanelVoiceInputManager
import com.example.chat.ui.floating.auth.DeviceControlAuthActivity
import com.example.chat.core.chat.ChatCoordinator
import com.example.chat.core.media.MediaManager
import com.example.chat.core.memory.SlidingWindowMemory
import com.example.chat.core.protocol.MCPManager
import com.example.chat.core.response.Response
import com.example.chat.core.response.ResponseGenerator
import com.example.chat.core.role.BotRole
import com.example.chat.core.role.RoleManager
import com.example.chat.core.wakeword.WakeWordConfig
import com.example.chat.infra.cli.core.LocalToolCenter
import com.example.chat.infra.storage.PreferencesStorage
import com.example.chat.infra.storage.SecureStorage
import com.example.chat.infra.service.voice.VoiceAssistantService
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import org.json.JSONObject
import java.io.File
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton

/**
 * 极简风格 AI 执行面板管理器
 *
 * 职责：
 * - 管理悬浮窗生命周期
 * - 协调各子管理器
 * - 消息发送和响应处理
 *
 * 子管理器负责具体功能：
 * - PanelTimelineManager: 时间线渲染
 * - PanelDragManager: 拖动和焦点
 * - PanelVoiceInputManager: 语音输入
 * - PanelImagePickerManager: 图片选择
 * - PanelScreenShareManager: 屏幕共享
 * - PanelMinimizedManager: 最小化视图
 * - PanelAnimations: 动画
 */
@Singleton
class FloatingAIPanelManager @Inject constructor(
    @ApplicationContext private val appContext: Context,
    private val chatCoordinator: ChatCoordinator,
    private val mediaManager: MediaManager,
    private val roleManager: RoleManager,
    private val mcpManager: MCPManager,
    private val slidingWindowMemory: SlidingWindowMemory,
    private val preferencesStorage: PreferencesStorage,
    private val secureStorage: SecureStorage,
    private val llmProviderFactory: com.example.chat.infra.llm.LLMProviderFactory
) {
    companion object {
        private const val TAG = "FloatingAIPanel"
        const val REQUEST_CODE_IMAGE_PICKER = 1001
    }

    private val lifecycleOwner
        get() = ProcessLifecycleOwner.get()

    private val _uiState = MutableStateFlow(FloatingChatUiState())
    val uiState: StateFlow<FloatingChatUiState> = _uiState.asStateFlow()

    private var windowManager: WindowManager? = null
    private var floatingView: View? = null
    private var currentConfig: WakeWordConfig? = null
    private var currentRole: BotRole? = null
    private var sessionId: String = ""

    private val scope get() = lifecycleOwner.lifecycleScope

    // 窗口焦点监听器
    private var windowFocusListener: ViewTreeObserver.OnWindowFocusChangeListener? = null

    // ==================== 子管理器 ====================
    private lateinit var timelineManager: PanelTimelineManager
    private lateinit var dragManager: PanelDragManager
    private lateinit var voiceInputManager: PanelVoiceInputManager
    private lateinit var imagePickerManager: PanelImagePickerManager
    private lateinit var screenShareManager: PanelScreenShareManager
    private lateinit var minimizedManager: PanelMinimizedManager

    init {
        observeMediaStates()
    }

    // ==================== 显示/隐藏 ====================

    /**
     * 显示悬浮窗
     */
    fun show(context: Context, config: WakeWordConfig) {
        if (_uiState.value.isVisible) return

        Log.i(TAG, "显示悬浮窗: keyword=${config.keyword}, roleId=${config.roleId}")

        currentConfig = config
        currentRole = roleManager.getRole(config.roleId)

        if (currentRole == null) {
            Log.e(TAG, "角色不存在: ${config.roleId}")
            return
        }

        sessionId = "floating_${config.roleId}_${System.currentTimeMillis()}"
        slidingWindowMemory.forget(sessionId)

        _uiState.value = FloatingChatUiState(ttsEnabled = preferencesStorage.ttsEnabled)

        setupLocalToolCenter()
        loadMCPServers()

        createAndShowWindow(context)
        initSubManagers()

        _uiState.update { it.copy(isVisible = true) }
        PanelAnimations.animateEnter(floatingView!!)
    }

    /**
     * 创建并显示窗口
     */
    private fun createAndShowWindow(context: Context) {
        windowManager = context.getSystemService(Context.WINDOW_SERVICE) as WindowManager

        val layoutParams = WindowManager.LayoutParams(
            320,
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
            y = 48
        }

        floatingView = createFloatingView(context)
        windowManager?.addView(floatingView, layoutParams)

        setupWindowFocusListener()
    }

    /**
     * 初始化子管理器
     */
    private fun initSubManagers() {
        timelineManager = PanelTimelineManager(
            getFloatingView = { floatingView },
            getUiState = { _uiState.value }
        )

        dragManager = PanelDragManager(
            getFloatingView = { floatingView },
            getWindowManager = { windowManager },
            onFocusChanged = { /* 可扩展：处理焦点变化 */ }
        )

        voiceInputManager = PanelVoiceInputManager(
            context = appContext,
            mediaManager = mediaManager,
            getFloatingView = { floatingView },
            updateSendButtonState = { updateSendButtonState() }
        )

        imagePickerManager = PanelImagePickerManager(
            context = appContext,
            scope = scope,
            getFloatingView = { floatingView },
            updateSendButtonState = { updateSendButtonState() }
        )

        screenShareManager = PanelScreenShareManager(
            context = appContext,
            scope = scope,
            getFloatingView = { floatingView },
            setPendingImage = { uri -> setPendingImage(uri) }
        )

        minimizedManager = PanelMinimizedManager(
            context = appContext,
            getWindowManager = { windowManager },
            onRestore = { restore() }
        )

        // 初始化时间线
        val recyclerTimeline = floatingView?.findViewById<RecyclerView>(R.id.recyclerTimeline)
        timelineManager.initTimeline(recyclerTimeline)

        // 设置拖动
        val topBar = floatingView?.findViewById<View>(R.id.topBar)
        dragManager.setupDraggable(topBar)

        // 设置输入框焦点监听
        val editText = floatingView?.findViewById<EditText>(R.id.editTextInput)
        dragManager.setupInputFocusListener(editText)
    }

    /**
     * 设置窗口焦点监听
     */
    private fun setupWindowFocusListener() {
        windowFocusListener = ViewTreeObserver.OnWindowFocusChangeListener { hasFocus ->
            if (!hasFocus) {
                Log.d(TAG, "悬浮窗失去焦点，恢复 FLAG_NOT_FOCUSABLE")
                dragManager.clearInputFocus()
                dragManager.updateWindowFocusable(true)
            }
        }
        floatingView?.viewTreeObserver?.addOnWindowFocusChangeListener(windowFocusListener)
    }

    /**
     * 创建悬浮窗视图
     */
    private fun createFloatingView(context: Context): View {
        val inflater = LayoutInflater.from(context)
        val view = inflater.inflate(R.layout.floating_ai_panel, null)

        setupRoleInfo(view)
        setupInputArea(view)
        setupButtons(view)

        return view
    }

    /**
     * 设置角色信息
     */
    private fun setupRoleInfo(view: View) {
        currentRole?.let { role ->
            view.findViewById<android.widget.TextView>(R.id.textName)?.text = role.name

            val avatarView = view.findViewById<android.widget.ImageView>(R.id.imageAvatar)
            loadAvatar(avatarView, role)
        }
    }

    /**
     * 加载头像
     */
    private fun loadAvatar(avatarView: android.widget.ImageView?, role: BotRole) {
        if (!role.avatar.isNullOrBlank()) {
            val avatarFile = File(appContext.filesDir, role.avatar)
            if (avatarFile.exists()) {
                avatarView?.load(avatarFile) {
                    transformations(CircleCropTransformation())
                    placeholder(R.drawable.default_avatar)
                    error(R.drawable.default_avatar)
                }
            } else {
                avatarView?.load(role.avatar) {
                    transformations(CircleCropTransformation())
                    placeholder(R.drawable.default_avatar)
                    error(R.drawable.default_avatar)
                }
            }
        } else {
            avatarView?.setImageResource(R.drawable.default_avatar)
        }
    }

    /**
     * 设置输入区域
     */
    private fun setupInputArea(view: View) {
        val editTextInput = view.findViewById<EditText>(R.id.editTextInput)
        editTextInput?.doAfterTextChanged { text ->
            _uiState.update { it.copy(inputText = text?.toString() ?: "") }
            updateSendButtonState()
        }
        editTextInput?.setOnEditorActionListener { _, actionId, _ ->
            if (actionId == EditorInfo.IME_ACTION_SEND) {
                sendMessage()
                true
            } else false
        }
    }

    /**
     * 设置按钮点击
     */
    private fun setupButtons(view: View) {
        view.findViewById<ImageButton>(R.id.btnSend)?.setOnClickListener { sendMessage() }
        view.findViewById<ImageButton>(R.id.btnVoice)?.setOnClickListener { toggleVoiceInputMode() }
        view.findViewById<ImageButton>(R.id.btnAdd)?.setOnClickListener { imagePickerManager.launchImagePicker() }
        view.findViewById<ImageButton>(R.id.btnScreenShare)?.setOnClickListener { screenShareManager.toggleScreenShare() }
        view.findViewById<ImageButton>(R.id.btnScreenshot)?.setOnClickListener { screenShareManager.captureScreen() }
        view.findViewById<ImageButton>(R.id.btnClose)?.setOnClickListener { hide() }
        view.findViewById<ImageButton>(R.id.btnMinimize)?.setOnClickListener { minimize() }
        view.findViewById<android.widget.FrameLayout>(R.id.imagePreviewContainer)?.setOnClickListener { clearPendingImage() }
    }

    // ==================== 消息处理 ====================

    /**
     * 发送消息
     */
    private fun sendMessage() {
        val text = _uiState.value.inputText.trim()
        val imageUri = _uiState.value.pendingImageUri

        if (text.isEmpty() && imageUri == null) return

        Log.i(TAG, "发送消息: text=$text, imageUri=$imageUri")

        floatingView?.findViewById<EditText>(R.id.editTextInput)?.text?.clear()
        clearPendingImage()

        val userTimelineItem = TimelineItem.UserMessage(
            id = UUID.randomUUID().toString(),
            timestamp = System.currentTimeMillis(),
            content = text,
            imageUrl = imageUri
        )

        val thinkingItem = TimelineItem.ThinkingIndicator(
            id = "thinking_${System.currentTimeMillis()}",
            timestamp = System.currentTimeMillis(),
            message = "思考中..."
        )

        _uiState.update {
            it.copy(
                inputText = "",
                pendingImageUri = null,
                isLoading = true,
                aiStatus = AiStatus.THINKING,
                timelineItems = it.timelineItems + userTimelineItem + thinkingItem
            )
        }
        updateTimelineUI()

        scope.launch {
            val toolCallback = createToolCallback()
            val imageUris = if (imageUri != null) listOf(imageUri) else emptyList()
            val result = chatCoordinator.processUserMessage(
                text = text,
                imageUris = imageUris,
                sessionId = sessionId,
                toolExecutionCallback = toolCallback,
                skipExtraProcessing = true,
                saveLog = false
            )

            result.onSuccess { response -> handleResponse(response) }
                .onFailure { error -> handleError(error) }
        }
    }

    /**
     * 创建工具执行回调
     */
    private fun createToolCallback(): ResponseGenerator.ToolExecutionCallback {
        return object : ResponseGenerator.ToolExecutionCallback {
            override fun onToolStart(toolName: String, arguments: String, serverId: String?) {
                Log.d(TAG, "Tool started: $toolName, serverId=$serverId")

                val toolCallItem = TimelineItem.ToolCallLog(
                    id = "tool_${System.currentTimeMillis()}_$toolName",
                    timestamp = System.currentTimeMillis(),
                    toolName = toolName,
                    arguments = parseArgumentsToMap(arguments),
                    status = ToolCallStatus.RUNNING
                )

                _uiState.update { state ->
                    val filteredItems = state.timelineItems.filterNot { it is TimelineItem.ThinkingIndicator }
                    state.copy(
                        timelineItems = filteredItems + toolCallItem,
                        aiStatus = AiStatus.EXECUTING
                    )
                }
                updateTimelineUI()
            }

            override fun onToolResult(toolName: String, result: String, isError: Boolean, serverId: String?, invokeResult: com.example.chat.core.protocol.InvokeResult?) {
                Log.d(TAG, "Tool result: $toolName, error=$isError, serverId=$serverId")

                _uiState.update { state ->
                    val updatedItems = state.timelineItems.map { item ->
                        if (item is TimelineItem.ToolCallLog && item.toolName == toolName && item.status == ToolCallStatus.RUNNING) {
                            item.copy(
                                status = if (isError) ToolCallStatus.ERROR else ToolCallStatus.SUCCESS,
                                result = result,
                                durationMs = System.currentTimeMillis() - item.timestamp
                            )
                        } else item
                    }
                    state.copy(timelineItems = updatedItems)
                }
                updateTimelineUI()
            }
        }
    }

    /**
     * 解析参数为 Map
     */
    private fun parseArgumentsToMap(arguments: String): Map<String, String> {
        if (arguments.isBlank()) return emptyMap()
        return try {
            val json = JSONObject(arguments)
            val map = mutableMapOf<String, String>()
            json.keys().forEach { key ->
                val value = json.get(key)
                map[key] = when (value) {
                    is String -> value
                    else -> value.toString()
                }
            }
            map
        } catch (e: Exception) {
            emptyMap()
        }
    }

    /**
     * 处理响应
     */
    private suspend fun handleResponse(response: Response) {
        Log.d(TAG, "收到响应: ${response::class.simpleName}")

        when (response) {
            is Response.TextResponse -> {
                val assistantItem = TimelineItem.AssistantMessage(
                    id = UUID.randomUUID().toString(),
                    timestamp = System.currentTimeMillis(),
                    content = response.text
                )

                _uiState.update { state ->
                    val filteredItems = state.timelineItems.filterNot { it is TimelineItem.ThinkingIndicator }
                    state.copy(
                        timelineItems = filteredItems + assistantItem,
                        isLoading = false,
                        aiStatus = AiStatus.IDLE
                    )
                }
                updateTimelineUI()

                if (_uiState.value.ttsEnabled && response.text.isNotBlank()) {
                    mediaManager.speak(response.text)
                }
            }
            is Response.ErrorResponse -> {
                _uiState.update { state ->
                    val filteredItems = state.timelineItems.filterNot { it is TimelineItem.ThinkingIndicator }
                    state.copy(
                        timelineItems = filteredItems,
                        isLoading = false,
                        aiStatus = AiStatus.IDLE,
                        error = response.message
                    )
                }
                updateTimelineUI()
            }
            else -> {
                _uiState.update {
                    it.copy(isLoading = false, aiStatus = AiStatus.IDLE)
                }
                updateTimelineUI()
            }
        }
    }

    /**
     * 处理错误
     */
    private fun handleError(error: Throwable) {
        Log.e(TAG, "消息处理失败", error)
        _uiState.update {
            it.copy(isLoading = false, aiStatus = AiStatus.IDLE, error = error.message)
        }
        updateTimelineUI()
    }

    // ==================== UI 更新 ====================

    /**
     * 更新时间线 UI
     */
    private fun updateTimelineUI() {
        val items = _uiState.value.timelineItems
        timelineManager.updateTimeline(items)
        timelineManager.updateStatusView(_uiState.value)
        timelineManager.updateThinkingAnimation(_uiState.value.isLoading || _uiState.value.isTyping)
    }

    /**
     * 更新发送按钮状态
     */
    private fun updateSendButtonState() {
        floatingView?.let { view ->
            val hasText = _uiState.value.inputText.isNotBlank()
            val hasImage = _uiState.value.pendingImageUri != null
            val canSend = hasText || hasImage
            val btnSend = view.findViewById<ImageButton>(R.id.btnSend)
            btnSend?.isEnabled = canSend
            btnSend?.alpha = if (canSend) 1f else 0.5f
        }
    }

    // ==================== 语音输入 ====================

    /**
     * 切换语音输入模式
     */
    private fun toggleVoiceInputMode() {
        voiceInputManager.toggleVoiceInputMode()
    }

    // ==================== 图片选择 ====================

    /**
     * 设置待发送图片
     */
    private fun setPendingImage(imageUri: String) {
        _uiState.update { it.copy(pendingImageUri = imageUri) }
        imagePickerManager.setPendingImage(imageUri)
    }

    /**
     * 清除待发送图片
     */
    private fun clearPendingImage() {
        _uiState.update { it.copy(pendingImageUri = null) }
        imagePickerManager.clearPendingImage()
    }

    // ==================== 最小化/恢复 ====================

    /**
     * 最小化
     */
    private fun minimize() {
        if (floatingView == null) return

        floatingView?.visibility = View.INVISIBLE
        minimizedManager.show(currentRole)
    }

    /**
     * 恢复
     */
    private fun restore() {
        minimizedManager.hide()
        floatingView?.visibility = View.VISIBLE
        PanelAnimations.animateEnter(floatingView!!)
    }

    // ==================== 隐藏 ====================

    /**
     * 隐藏悬浮窗
     */
    fun hide() {
        if (!_uiState.value.isVisible) return

        windowFocusListener?.let { listener ->
            floatingView?.viewTreeObserver?.removeOnWindowFocusChangeListener(listener)
        }
        windowFocusListener = null

        minimizedManager.hide()

        PanelAnimations.animateExit(floatingView!!) {
            floatingView?.let { windowManager?.removeViewImmediate(it) }
            floatingView = null
            _uiState.update { it.copy(isVisible = false) }

            mediaManager.stopSpeaking()

            if (sessionId.isNotEmpty()) {
                slidingWindowMemory.forget(sessionId)
            }

            _uiState.value = FloatingChatUiState()
            currentConfig = null
            currentRole = null
            sessionId = ""

            VoiceAssistantService.notifyFloatingChatHidden(appContext)
        }
    }

    // ==================== 辅助方法 ====================

    /**
     * 设置本地工具中心授权回调
     */
    private fun setupLocalToolCenter() {
        val androidToolCenter = LocalToolCenter.getInstance(appContext, llmProviderFactory)
        androidToolCenter.setAuthorizationCallback { operation, targetPackage, onResult ->
            if (!preferencesStorage.localToolEnabled) {
                android.widget.Toast.makeText(
                    appContext,
                    "本地工具功能未开启，请在设置中开启",
                    android.widget.Toast.LENGTH_SHORT
                ).show()
                onResult(false)
                return@setAuthorizationCallback
            }
            DeviceControlAuthActivity.start(appContext, operation, targetPackage, onResult)
        }
    }

    /**
     * 加载 MCP 服务器
     */
    private fun loadMCPServers() {
        val savedServers = secureStorage.getMCPServers()
        mcpManager.loadServers(savedServers)
        scope.launch {
            mcpManager.connectAllEnabled()
        }
    }

    /**
     * 观察媒体状态
     */
    private fun observeMediaStates() {
        scope.launch {
            mediaManager.ttsEnabled.collect { enabled ->
                _uiState.update { it.copy(ttsEnabled = enabled) }
            }
        }
    }
}