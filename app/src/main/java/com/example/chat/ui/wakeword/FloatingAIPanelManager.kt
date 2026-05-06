package com.example.chat.ui.wakeword

import android.Manifest
import android.animation.ValueAnimator
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.PixelFormat
import android.net.Uri
import android.util.Log
import android.view.Gravity
import android.view.LayoutInflater
import android.view.MotionEvent
import android.view.View
import android.view.ViewTreeObserver
import android.view.WindowManager
import android.view.inputmethod.EditorInfo
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.core.content.ContextCompat
import androidx.core.net.toUri
import androidx.core.view.isVisible
import androidx.core.widget.doAfterTextChanged
import androidx.lifecycle.ProcessLifecycleOwner
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import coil.load
import coil.transform.CircleCropTransformation
import com.example.chat.R
import com.example.chat.core.chat.ChatCoordinator
import com.example.chat.core.media.MediaManager
import com.example.chat.core.memory.Sender
import com.example.chat.core.memory.SlidingWindowMemory
import com.example.chat.core.protocol.MCPManager
import com.example.chat.core.response.Response
import com.example.chat.core.response.ResponseGenerator
import com.example.chat.core.role.BotRole
import com.example.chat.core.role.RoleManager
import com.example.chat.core.wakeword.WakeWordConfig
import com.example.chat.infra.androidtool.AndroidToolCenter
import com.example.chat.infra.storage.PreferencesStorage
import com.example.chat.infra.storage.SecureStorage
import com.example.chat.infra.service.ScreenCaptureService
import com.example.chat.infra.service.VoiceAssistantService
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton

/**
 * 极简风格 AI 执行面板管理器
 *
 * 特点：
 * - 终端风格的时间线渲染
 * - 无卡片设计
 * - 工具调用日志样式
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
    private val secureStorage: SecureStorage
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

    // 录音状态
    private var isRecording = false

    // 语音输入模式
    private var isVoiceInputMode = false

    // 是否显示中
    private val _isVisible = MutableStateFlow(false)
    val isVisible: StateFlow<Boolean> = _isVisible.asStateFlow()

    // 是否最小化
    private var isMinimized = false
    private var minimizedView: View? = null
    private var minimizedLayoutParams: WindowManager.LayoutParams? = null

    // 最小化视图位置缓存
    private var cachedMinimizedX: Int? = null
    private var cachedMinimizedY: Int? = null

    // 拖动相关
    private var lastTouchX = 0f
    private var lastTouchY = 0f
    private var initialX = 0
    private var initialY = 0

    // 时间线适配器
    private var timelineAdapter: TimelineAdapter? = null

    // 窗口焦点监听器
    private var windowFocusListener: ViewTreeObserver.OnWindowFocusChangeListener? = null

    init {
        observeMediaStates()
    }

    /**
     * 显示悬浮窗
     */
    fun show(context: Context, config: WakeWordConfig) {
        if (_isVisible.value) return

        Log.i(TAG, "显示悬浮窗: keyword=${config.keyword}, roleId=${config.roleId}")

        currentConfig = config
        currentRole = roleManager.getRole(config.roleId)

        if (currentRole == null) {
            Log.e(TAG, "角色不存在: ${config.roleId}")
            return
        }

        // 创建临时 sessionId
        sessionId = "floating_${config.roleId}_${System.currentTimeMillis()}"

        // 清空之前的对话历史
        slidingWindowMemory.forget(sessionId)

        // 初始化 UI 状态
        _uiState.value = FloatingChatUiState(
            ttsEnabled = preferencesStorage.ttsEnabled
        )

        // 设置设备控制授权回调
        setupAndroidToolCenter()

        // 加载 MCP 服务器
        val savedServers = secureStorage.getMCPServers()
        mcpManager.loadServers(savedServers)
        scope.launch {
            mcpManager.connectAllEnabled()
        }

        // 创建并显示悬浮窗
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

        // 添加窗口焦点监听
        windowFocusListener = ViewTreeObserver.OnWindowFocusChangeListener { hasFocus ->
            if (!hasFocus) {
                Log.d(TAG, "悬浮窗失去焦点，恢复 FLAG_NOT_FOCUSABLE")
                floatingView?.findViewById<EditText>(R.id.editTextInput)?.clearFocus()
                updateWindowFocusable(true)
            }
        }
        floatingView?.viewTreeObserver?.addOnWindowFocusChangeListener(windowFocusListener)

        _isVisible.value = true

        // 入场动画
        animateEnter()
    }

    /**
     * 创建悬浮窗视图
     */
    private fun createFloatingView(context: Context): View {
        val inflater = LayoutInflater.from(context)
        val view = inflater.inflate(R.layout.floating_ai_panel, null)

        // 设置角色信息
        currentRole?.let { role ->
            view.findViewById<TextView>(R.id.textName)?.text = role.name

            // 加载头像
            val avatarView = view.findViewById<ImageView>(R.id.imageAvatar)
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

        // 初始化时间线
        val recyclerTimeline = view.findViewById<RecyclerView>(R.id.recyclerTimeline)
        timelineAdapter = TimelineAdapter()
        recyclerTimeline?.layoutManager = LinearLayoutManager(context)
        recyclerTimeline?.adapter = timelineAdapter

        // 输入框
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
        editTextInput?.setOnFocusChangeListener { _, hasFocus ->
            updateWindowFocusable(!hasFocus)
        }

        // 发送按钮
        view.findViewById<ImageButton>(R.id.btnSend)?.setOnClickListener {
            sendMessage()
        }

        // 语音按钮
        view.findViewById<ImageButton>(R.id.btnVoice)?.setOnClickListener {
            toggleVoiceInputMode()
        }

        // 添加按钮（图片选择）
        view.findViewById<ImageButton>(R.id.btnAdd)?.setOnClickListener {
            launchImagePicker()
        }

        // 屏幕共享按钮
        view.findViewById<ImageButton>(R.id.btnScreenShare)?.setOnClickListener {
            toggleScreenShare()
        }

        // 截屏按钮
        view.findViewById<ImageButton>(R.id.btnScreenshot)?.setOnClickListener {
            captureScreen()
        }

        // 关闭按钮
        view.findViewById<ImageButton>(R.id.btnClose)?.setOnClickListener {
            hide()
        }

        // 最小化按钮
        view.findViewById<ImageButton>(R.id.btnMinimize)?.setOnClickListener {
            minimize()
        }

        // 删除图片按钮
        view.findViewById<FrameLayout>(R.id.imagePreviewContainer)?.setOnClickListener {
            clearPendingImage()
        }

        // 设置拖动
        setupDraggable(view)

        return view
    }

    /**
     * 设置拖动功能
     */
    private fun setupDraggable(view: View) {
        val topBar = view.findViewById<View>(R.id.topBar)
        var isDragging = false
        var dragStartY = 0f
        var initialY = 0

        topBar?.setOnTouchListener { v, event ->
            when (event.action) {
                MotionEvent.ACTION_DOWN -> {
                    isDragging = false
                    dragStartY = event.rawY
                    initialY = (floatingView?.layoutParams as? WindowManager.LayoutParams)?.y ?: 0
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    val deltaY = (event.rawY - dragStartY).toInt()
                    if (Math.abs(deltaY) > 10) {
                        isDragging = true
                    }
                    if (isDragging) {
                        floatingView?.let { fv ->
                            val params = fv.layoutParams as? WindowManager.LayoutParams
                            if (params != null) {
                                params.y = initialY + deltaY
                                windowManager?.updateViewLayout(fv, params)
                            }
                        }
                    }
                    true
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    if (!isDragging) {
                        v.performClick()
                    }
                    true
                }
                else -> false
            }
        }
    }

    /**
     * 更新窗口的可聚焦状态
     */
    private fun updateWindowFocusable(notFocusable: Boolean) {
        floatingView?.let { view ->
            val currentParams = view.layoutParams as? WindowManager.LayoutParams
            if (currentParams != null) {
                val newFlags = if (notFocusable) {
                    WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                        WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
                        WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN
                } else {
                    WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
                        WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN
                }
                if (currentParams.flags != newFlags) {
                    currentParams.flags = newFlags
                    windowManager?.updateViewLayout(view, currentParams)
                }
            }
        }
    }

    /**
     * 发送消息
     */
    private fun sendMessage() {
        val text = _uiState.value.inputText.trim()
        val imageUri = _uiState.value.pendingImageUri

        if (text.isEmpty() && imageUri == null) return

        Log.i(TAG, "发送消息: text=$text, imageUri=$imageUri")

        // 清空输入框和图片预览
        floatingView?.findViewById<EditText>(R.id.editTextInput)?.text?.clear()
        clearPendingImage()

        // 添加用户消息到时间线
        val userTimelineItem = TimelineItem.UserMessage(
            id = UUID.randomUUID().toString(),
            timestamp = System.currentTimeMillis(),
            content = text,
            imageUrl = imageUri
        )

        // 添加思考指示器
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
            // 创建工具执行回调
            val toolCallback = object : ResponseGenerator.ToolExecutionCallback {
                override fun onToolStart(toolName: String, arguments: String) {
                    Log.d(TAG, "Tool started: $toolName")

                    // 移除思考指示器，添加工具调用日志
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

                override fun onToolResult(toolName: String, result: String, isError: Boolean) {
                    Log.d(TAG, "Tool result: $toolName, error=$isError")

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

            // 调用 ChatCoordinator 处理消息
            val result = chatCoordinator.processUserMessage(
                text = text,
                imageUri = imageUri,
                sessionId = sessionId,
                toolExecutionCallback = toolCallback,
                skipExtraProcessing = true,
                saveLog = false
            )

            result.onSuccess { response ->
                handleResponse(response)
            }.onFailure { error ->
                Log.e(TAG, "消息处理失败", error)
                _uiState.update {
                    it.copy(
                        isLoading = false,
                        aiStatus = AiStatus.IDLE,
                        error = error.message
                    )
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
                // 移除思考指示器，添加 AI 消息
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

                // TTS 播放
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
                    it.copy(
                        isLoading = false,
                        aiStatus = AiStatus.IDLE
                    )
                }
                updateTimelineUI()
            }
        }
    }

    /**
     * 更新时间线 UI
     */
    private fun updateTimelineUI() {
        val items = _uiState.value.timelineItems
        timelineAdapter?.submitList(items)

        // 控制时间线可见性：只有有内容时才显示
        floatingView?.findViewById<RecyclerView>(R.id.recyclerTimeline)?.let { recyclerView ->
            recyclerView.visibility = if (items.isNotEmpty()) View.VISIBLE else View.GONE

            // 滚动到底部
            if (items.isNotEmpty()) {
                recyclerView.post {
                    recyclerView.smoothScrollToPosition(items.size)
                }
            }
        }

        // 更新状态文字
        floatingView?.findViewById<TextView>(R.id.textStatus)?.let { statusView ->
            val status = _uiState.value.aiStatus
            statusView.text = when (status) {
                AiStatus.IDLE -> "在线"
                AiStatus.THINKING -> "思考中..."
                AiStatus.EXECUTING -> "执行中..."
            }
            val color = when (status) {
                AiStatus.IDLE -> "#10B981"
                AiStatus.THINKING -> "#8B9DC3"  // 莫兰迪蓝
                AiStatus.EXECUTING -> "#B8A99A"  // 莫兰迪棕
            }
            statusView.setTextColor(android.graphics.Color.parseColor(color))
        }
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

    /**
     * 切换语音输入模式
     */
    private fun toggleVoiceInputMode() {
        if (isVoiceInputMode) {
            switchToTextInputMode()
        } else {
            switchToVoiceInputMode()
        }
    }

    private fun switchToVoiceInputMode() {
        isVoiceInputMode = true
        floatingView?.let { view ->
            view.findViewById<EditText>(R.id.editTextInput)?.visibility = View.GONE
            // TODO: 显示语音输入 UI
        }
    }

    private fun switchToTextInputMode(text: String = "") {
        isVoiceInputMode = false
        floatingView?.let { view ->
            view.findViewById<EditText>(R.id.editTextInput)?.visibility = View.VISIBLE
            if (text.isNotBlank()) {
                view.findViewById<EditText>(R.id.editTextInput)?.setText(text)
            }
            updateWindowFocusable(false)
        }
    }

    /**
     * 启动图片选择器
     */
    private fun launchImagePicker() {
        DeviceControlAuthActivity.startImagePicker(appContext) { uri ->
            if (uri != null) {
                try {
                    appContext.contentResolver.takePersistableUriPermission(
                        uri,
                        Intent.FLAG_GRANT_READ_URI_PERMISSION
                    )
                } catch (e: Exception) {
                    Log.w(TAG, "无法获取持久化权限: ${e.message}")
                }
                setPendingImage(uri.toString())
            }
        }
    }

    private fun setPendingImage(imageUri: String) {
        _uiState.update { it.copy(pendingImageUri = imageUri) }

        floatingView?.let { view ->
            val imagePreviewContainer = view.findViewById<FrameLayout>(R.id.imagePreviewContainer)
            val imagePreview = view.findViewById<ImageView>(R.id.imagePreview)

            imagePreview?.load(imageUri.toUri()) {
                crossfade(true)
            }
            imagePreviewContainer?.visibility = View.VISIBLE
        }

        updateSendButtonState()
    }

    private fun clearPendingImage() {
        _uiState.update { it.copy(pendingImageUri = null) }

        floatingView?.let { view ->
            val imagePreviewContainer = view.findViewById<FrameLayout>(R.id.imagePreviewContainer)
            val imagePreview = view.findViewById<ImageView>(R.id.imagePreview)

            imagePreview?.setImageDrawable(null)
            imagePreviewContainer?.visibility = View.GONE
        }

        updateSendButtonState()
    }

    /**
     * 屏幕共享相关
     */
    private fun toggleScreenShare() {
        if (_uiState.value.isScreenSharing) {
            stopScreenShare()
        } else {
            startScreenShare()
        }
    }

    private fun startScreenShare() {
        ScreenCaptureAuthActivity.startScreenCapture(appContext) { success ->
            if (success) {
                _uiState.update { it.copy(isScreenSharing = true) }
                updateScreenShareUI()
                Toast.makeText(appContext, "屏幕共享已开启", Toast.LENGTH_SHORT).show()
            }
        }
    }

    private fun stopScreenShare() {
        ScreenCaptureService.stop(appContext)
        _uiState.update { it.copy(isScreenSharing = false) }
        updateScreenShareUI()
    }

    private fun captureScreen() {
        if (!_uiState.value.isScreenSharing) {
            Toast.makeText(appContext, "请先开启屏幕共享", Toast.LENGTH_SHORT).show()
            return
        }

        floatingView?.visibility = View.INVISIBLE
        floatingView?.postDelayed({
            ScreenCaptureService.captureScreen(appContext) { bitmap ->
                floatingView?.visibility = View.VISIBLE

                if (bitmap != null) {
                    scope.launch(Dispatchers.IO) {
                        try {
                            val tempFile = File(
                                appContext.cacheDir,
                                "screenshot_${System.currentTimeMillis()}.png"
                            )
                            val outputStream = java.io.FileOutputStream(tempFile)
                            bitmap.compress(Bitmap.CompressFormat.PNG, 90, outputStream)
                            outputStream.close()

                            withContext(Dispatchers.Main) {
                                setPendingImage(Uri.fromFile(tempFile).toString())
                            }
                        } catch (e: Exception) {
                            Log.e(TAG, "保存截图失败", e)
                        }
                    }
                }
            }
        }, 100)
    }

    private fun updateScreenShareUI() {
        floatingView?.let { view ->
            val btnScreenShare = view.findViewById<ImageButton>(R.id.btnScreenShare)
            val btnScreenshot = view.findViewById<ImageButton>(R.id.btnScreenshot)

            if (_uiState.value.isScreenSharing) {
                btnScreenShare?.visibility = View.GONE
                btnScreenshot?.visibility = View.VISIBLE
            } else {
                btnScreenShare?.visibility = View.VISIBLE
                btnScreenshot?.visibility = View.GONE
            }
        }
    }

    /**
     * 设置设备控制授权回调
     */
    private fun setupAndroidToolCenter() {
        val androidToolCenter = AndroidToolCenter.getInstance(appContext)
        androidToolCenter.setAuthorizationCallback { operation, targetPackage, onResult ->
            if (!preferencesStorage.deviceControlEnabled) {
                Toast.makeText(appContext, "设备控制功能未开启，请在设置中开启", Toast.LENGTH_SHORT).show()
                onResult(false)
                return@setAuthorizationCallback
            }
            DeviceControlAuthActivity.start(appContext, operation, targetPackage, onResult)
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

    /**
     * 最小化
     */
    private fun minimize() {
        if (isMinimized || floatingView == null) return

        floatingView?.visibility = View.INVISIBLE
        createMinimizedView()
        isMinimized = true
    }

    private fun createMinimizedView() {
        val inflater = LayoutInflater.from(appContext)
        minimizedView = inflater.inflate(R.layout.floating_chat_minimized, null)

        currentRole?.let { role ->
            val avatarView = minimizedView?.findViewById<ImageView>(R.id.imageAvatar)
            if (!role.avatar.isNullOrBlank()) {
                val avatarFile = File(appContext.filesDir, role.avatar)
                if (avatarFile.exists()) {
                    avatarView?.load(avatarFile) {
                        transformations(CircleCropTransformation())
                    }
                } else {
                    avatarView?.load(role.avatar) {
                        transformations(CircleCropTransformation())
                    }
                }
            }
        }

        minimizedView?.setOnTouchListener { v, event ->
            handleMinimizedTouch(v, event)
        }

        val displayMetrics = appContext.resources.displayMetrics
        val screenWidth = displayMetrics.widthPixels
        val screenHeight = displayMetrics.heightPixels

        minimizedLayoutParams = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.LEFT
            x = cachedMinimizedX ?: (screenWidth - 80)
            y = cachedMinimizedY ?: (screenHeight / 2 - 32)
        }

        windowManager?.addView(minimizedView, minimizedLayoutParams)
        animateMinimizedEnter()
    }

    private fun handleMinimizedTouch(v: View, event: MotionEvent): Boolean {
        when (event.action) {
            MotionEvent.ACTION_DOWN -> {
                lastTouchX = event.rawX
                lastTouchY = event.rawY
                initialX = minimizedLayoutParams?.x ?: 0
                initialY = minimizedLayoutParams?.y ?: 0
                return true
            }
            MotionEvent.ACTION_MOVE -> {
                val deltaX = (event.rawX - lastTouchX).toInt()
                val deltaY = (event.rawY - lastTouchY).toInt()

                minimizedLayoutParams?.let { params ->
                    params.x = initialX + deltaX
                    params.y = initialY + deltaY
                    windowManager?.updateViewLayout(minimizedView, params)
                }
                return true
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                val deltaX = Math.abs(event.rawX - lastTouchX).toInt()
                val deltaY = Math.abs(event.rawY - lastTouchY).toInt()

                minimizedLayoutParams?.let { params ->
                    cachedMinimizedX = params.x
                    cachedMinimizedY = params.y
                }

                if (deltaX < 15 && deltaY < 15) {
                    restore()
                }
                return true
            }
        }
        return false
    }

    private fun restore() {
        if (!isMinimized || floatingView == null) return

        minimizedLayoutParams?.let { params ->
            cachedMinimizedX = params.x
            cachedMinimizedY = params.y
        }

        minimizedView?.let {
            animateMinimizedExit {
                windowManager?.removeViewImmediate(it)
            }
        }
        minimizedView = null

        floatingView?.visibility = View.VISIBLE
        animateEnter()

        isMinimized = false
    }

    private fun animateMinimizedEnter() {
        minimizedView?.let { view ->
            view.scaleX = 0.5f
            view.scaleY = 0.5f
            view.alpha = 0f
            view.animate()
                .scaleX(1f)
                .scaleY(1f)
                .alpha(1f)
                .setDuration(200)
                .start()
        }
    }

    private fun animateMinimizedExit(onEnd: () -> Unit) {
        minimizedView?.let { view ->
            view.animate()
                .scaleX(0.5f)
                .scaleY(0.5f)
                .alpha(0f)
                .setDuration(150)
                .withEndAction(onEnd)
                .start()
        } ?: onEnd()
    }

    /**
     * 隐藏悬浮窗
     */
    fun hide() {
        if (!_isVisible.value) return

        windowFocusListener?.let { listener ->
            floatingView?.viewTreeObserver?.removeOnWindowFocusChangeListener(listener)
        }
        windowFocusListener = null

        if (isMinimized) {
            minimizedView?.let {
                windowManager?.removeViewImmediate(it)
            }
            minimizedView = null
            isMinimized = false
        }

        animateExit {
            floatingView?.let {
                windowManager?.removeViewImmediate(it)
            }
            floatingView = null
            _isVisible.value = false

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

    private fun animateEnter() {
        floatingView?.let { view ->
            view.translationY = -200f
            view.alpha = 0f
            view.animate()
                .translationY(0f)
                .alpha(1f)
                .setDuration(300)
                .start()
        }
    }

    private fun animateExit(onEnd: () -> Unit) {
        floatingView?.let { view ->
            view.animate()
                .translationY(-200f)
                .alpha(0f)
                .setDuration(200)
                .withEndAction(onEnd)
                .start()
        } ?: onEnd()
    }
}
