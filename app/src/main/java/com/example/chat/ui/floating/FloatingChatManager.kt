package com.example.chat.ui.floating

import android.content.Context
import android.util.Log
import android.view.Gravity
import android.view.LayoutInflater
import android.view.MotionEvent
import android.view.View
import android.view.ViewTreeObserver
import android.view.WindowManager
import android.view.inputmethod.EditorInfo
import android.widget.EditText
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.core.view.isVisible
import androidx.core.widget.doAfterTextChanged
import androidx.lifecycle.ProcessLifecycleOwner
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import coil.load
import coil.transform.CircleCropTransformation
import com.example.chat.R
import com.example.chat.ui.floating.model.FloatingChatUiState
import com.example.chat.ui.floating.model.FloatingChatMessage
import com.example.chat.ui.floating.model.FloatingChatEvent
import com.example.chat.ui.floating.model.FloatingToolCallInfo
import com.example.chat.ui.floating.model.AiStatus
import com.example.chat.ui.floating.model.TimelineItem
import com.example.chat.ui.floating.model.ToolCallStatus
import com.example.chat.ui.floating.adapter.SidebarAdapter
import com.example.chat.ui.floating.adapter.TimelineAdapter
import com.example.chat.ui.floating.animation.FloatingChatAnimations
import com.example.chat.ui.floating.auth.DeviceControlAuthActivity
import com.example.chat.ui.floating.auth.ScreenCaptureAuthActivity
import com.example.chat.core.chat.ChatCoordinator
import com.example.chat.core.media.MediaManager
import com.example.chat.core.memory.SlidingWindowMemory
import com.example.chat.core.protocol.MCPManager
import com.example.chat.core.response.Response
import com.example.chat.core.response.ResponseGenerator
import com.example.chat.core.role.BotRole
import com.example.chat.core.role.RoleManager
import com.example.chat.core.wakeword.WakeWordConfig
import com.example.chat.infra.localtool.core.LocalToolCenter
import com.example.chat.infra.storage.PreferencesStorage
import com.example.chat.infra.storage.SecureStorage
import com.example.chat.infra.service.capture.ScreenCaptureService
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
 * 悬浮窗聊天管理器
 *
 * 职责：
 * - 管理悬浮窗聊天 UI
 * - 复用 ChatCoordinator 处理消息
 * - 复用 MediaManager 处理 ASR/TTS
 * - 对话历史保存在内存中（不持久化）
 */
@Singleton
class FloatingChatManager @Inject constructor(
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
        private const val TAG = "FloatingChatManager"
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

    // 是否显示中
    private val _isVisible = MutableStateFlow(false)
    val isVisible: StateFlow<Boolean> = _isVisible.asStateFlow()

    // 是否最小化
    private var isMinimized = false

    // 窗口焦点监听器
    private var windowFocusListener: ViewTreeObserver.OnWindowFocusChangeListener? = null

    // 时间线适配器
    private var timelineAdapter: TimelineAdapter? = null

    // 子管理器
    private var voiceInputManager: VoiceInputManager? = null
    private var imagePickerManager: ImagePickerManager? = null
    private var sidebarManager: SidebarManager? = null
    private var minimizedViewManager: MinimizedViewManager? = null
    private var screenShareManager: ScreenShareManager? = null

    init {
        // 观察媒体状态
        observeMediaStates()
    }

    /**
     * 设置设备控制授权回调
     */
    private fun setupLocalToolCenter() {
        val androidToolCenter = LocalToolCenter.getInstance(appContext)
        androidToolCenter.setAuthorizationCallback { operation, targetPackage, onResult ->
            // 检查本地工具是否开启
            if (!preferencesStorage.localToolEnabled) {
                Toast.makeText(appContext, "本地工具功能未开启，请在设置中开启", Toast.LENGTH_SHORT).show()
                onResult(false)
                return@setAuthorizationCallback
            }

            // 通过透明 Activity 显示授权对话框
            DeviceControlAuthActivity.start(appContext, operation, targetPackage, onResult)
        }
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
        setupLocalToolCenter()

        // 加载 MCP 服务器
        val savedServers = secureStorage.getMCPServers()
        mcpManager.loadServers(savedServers)
        scope.launch {
            mcpManager.connectAllEnabled()
        }

        // 创建并显示悬浮窗
        windowManager = context.getSystemService(Context.WINDOW_SERVICE) as WindowManager

        // 获取屏幕尺寸，悬浮窗高度固定为屏幕的50%
        val displayMetrics = appContext.resources.displayMetrics
        val screenHeight = displayMetrics.heightPixels
        val floatingHeight = (screenHeight * 0.5f).toInt()

        val horizontalMargin = (displayMetrics.widthPixels * 0.025f).toInt()

        val layoutParams = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            floatingHeight,  // 直接设置固定高度
            if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.O) {
                WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
            } else {
                @Suppress("DEPRECATION")
                WindowManager.LayoutParams.TYPE_PHONE
            },
            // 默认状态：不获取焦点，允许外部触摸穿透
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            android.graphics.PixelFormat.TRANSLUCENT
        ).apply {
            // 悬浮窗靠左显示，左右留出等宽间距（最大宽度95%屏幕，左右各2.5%）
            gravity = Gravity.TOP or Gravity.START
            x = horizontalMargin
            y = 48 // 顶部留出状态栏空间
        }

        floatingView = createFloatingView(context, floatingHeight)
        windowManager?.addView(floatingView, layoutParams)

        // 初始化子管理器
        initSubManagers()

        // 添加窗口焦点监听：失去焦点时恢复 FLAG_NOT_FOCUSABLE
        windowFocusListener = ViewTreeObserver.OnWindowFocusChangeListener { hasFocus ->
            if (!hasFocus) {
                Log.d(TAG, "悬浮窗失去焦点，恢复 FLAG_NOT_FOCUSABLE")
                // 清除输入框焦点
                floatingView?.findViewById<EditText>(R.id.editTextInput)?.clearFocus()
                // 恢复 FLAG_NOT_FOCUSABLE 标志
                updateWindowFocusable(true)
            }
        }
        floatingView?.viewTreeObserver?.addOnWindowFocusChangeListener(windowFocusListener)

        _isVisible.value = true

        // 入场动画
        FloatingChatAnimations.animateEnter(floatingView!!)
    }

    /**
     * 初始化子管理器
     */
    private fun initSubManagers() {
        // 语音输入管理器
        voiceInputManager = VoiceInputManager(
            context = appContext,
            mediaManager = mediaManager,
            scope = scope,
            getFloatingView = { floatingView },
            updateWindowFocusable = { updateWindowFocusable(it) },
            updateSendButtonState = { updateSendButtonState() },
            updateFloatingUI = { updateFloatingUI() }
        )

        // 图片选择管理器
        imagePickerManager = ImagePickerManager(
            context = appContext,
            scope = scope,
            getFloatingView = { floatingView },
            updateFloatingUI = { updateFloatingUI() },
            updateSendButtonState = { updateSendButtonState() }
        )

        // 侧边栏管理器
        sidebarManager = SidebarManager(
            context = appContext,
            getFloatingView = { floatingView },
            getTimelineAdapter = { timelineAdapter }
        )
        floatingView?.let { sidebarManager?.init(it, _uiState) }

        // 最小化视图管理器
        minimizedViewManager = MinimizedViewManager(
            context = appContext,
            windowManager = windowManager!!,
            onRestore = { restore() }
        )

        // 屏幕共享管理器
        screenShareManager = ScreenShareManager(
            context = appContext,
            onUpdateUI = {
                _uiState.update { it.copy(isScreenSharing = ScreenCaptureService.isRunning()) }
                updateFloatingUI()
            },
            getFloatingView = { floatingView },
            setPendingImage = { uri ->
                imagePickerManager?.setPendingImage(uri, _uiState)
            }
        )

        // 观察媒体状态
        voiceInputManager?.observeMediaStates(_uiState)
    }

    /**
     * 更新窗口的可聚焦状态
     * @param notFocusable true 时窗口不获取焦点（默认状态，允许外部触摸穿透）
     *                     false 时窗口可获取焦点（输入框需要输入法时）
     */
    private fun updateWindowFocusable(notFocusable: Boolean) {
        floatingView?.let { view ->
            val currentParams = view.layoutParams as? WindowManager.LayoutParams
            if (currentParams != null) {
                val newFlags = if (notFocusable) {
                    // 默认状态：不获取焦点，允许外部触摸穿透
                    WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                        WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
                        WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN
                } else {
                    // 输入状态：可获取焦点，支持输入法
                    WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
                        WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN
                }
                if (currentParams.flags != newFlags) {
                    currentParams.flags = newFlags
                    windowManager?.updateViewLayout(view, currentParams)
                    Log.d(TAG, "更新窗口标志: notFocusable=$notFocusable")
                }
            }
        }
    }

    /**
     * 隐藏悬浮窗
     */
    fun hide() {
        if (!_isVisible.value) return

        Log.i(TAG, "隐藏悬浮窗")

        // 移除窗口焦点监听器
        windowFocusListener?.let { listener ->
            floatingView?.viewTreeObserver?.removeOnWindowFocusChangeListener(listener)
        }
        windowFocusListener = null

        // 先移除最小化视图
        if (isMinimized) {
            minimizedViewManager?.hide()
            isMinimized = false
        }

        FloatingChatAnimations.animateExit(floatingView!!) {
            windowManager?.removeViewImmediate(floatingView)
            floatingView = null
            _isVisible.value = false

            // 停止 TTS
            mediaManager.stopSpeaking()

            // 清空对话历史
            if (sessionId.isNotEmpty()) {
                slidingWindowMemory.forget(sessionId)
            }

            // 重置状态
            _uiState.value = FloatingChatUiState()
            currentConfig = null
            currentRole = null
            sessionId = ""

            // 清理子管理器
            voiceInputManager = null
            imagePickerManager = null
            sidebarManager = null
            minimizedViewManager = null
            screenShareManager = null

            // 通知 VoiceAssistantService 悬浮窗已关闭
            VoiceAssistantService.notifyFloatingChatHidden(appContext)
        }
    }

    /**
     * 最小化悬浮窗 - 显示头像气泡
     */
    private fun minimize() {
        if (isMinimized || floatingView == null) return

        Log.i(TAG, "最小化悬浮窗")

        // 隐藏主悬浮窗
        floatingView?.visibility = View.INVISIBLE

        // 显示最小化视图
        minimizedViewManager?.show(currentRole)

        isMinimized = true
    }

    /**
     * 恢复悬浮窗
     */
    private fun restore() {
        if (!isMinimized || floatingView == null) return

        Log.i(TAG, "恢复悬浮窗")

        // 隐藏最小化视图
        minimizedViewManager?.hide()

        // 显示主悬浮窗
        floatingView?.visibility = View.VISIBLE
        FloatingChatAnimations.animateEnter(floatingView!!)

        isMinimized = false
    }

    /**
     * 创建悬浮窗视图
     */
    private fun createFloatingView(context: Context, floatingHeight: Int): View {
        val inflater = LayoutInflater.from(context)
        val view = inflater.inflate(R.layout.floating_chat, null)

        // 设置角色信息
        currentRole?.let { role ->
            view.findViewById<TextView>(R.id.textRoleName)?.text = role.name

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
        // 输入框焦点监听：动态切换窗口标志以支持输入法
        editTextInput?.setOnFocusChangeListener { _, hasFocus ->
            updateWindowFocusable(!hasFocus) // 输入框获取焦点时，让窗口可获取焦点
        }

        // 缩放拖拽手柄
        setupResizeHandle(view)

        // 发送按钮
        view.findViewById<ImageButton>(R.id.btnSend)?.setOnClickListener {
            sendMessage()
        }

        // 语音/键盘切换按钮
        view.findViewById<ImageButton>(R.id.btnVoice)?.setOnClickListener {
            voiceInputManager?.toggleVoiceInputMode()
        }

        // 语音输入容器 - 长按录音，松开停止
        view.findViewById<android.widget.FrameLayout>(R.id.voiceInputContainer)?.setOnTouchListener { _, event ->
            voiceInputManager?.handleVoiceInputTouch(event) ?: false
        }

        // TTS 开关
        view.findViewById<ImageButton>(R.id.btnSpeaker)?.setOnClickListener {
            toggleSpeaker()
        }

        // 关闭按钮
        view.findViewById<ImageButton>(R.id.btnClose)?.setOnClickListener {
            hide()
        }

        // 最小化按钮
        view.findViewById<ImageButton>(R.id.btnMinimize)?.setOnClickListener {
            minimize()
        }

        // 打断按钮
        view.findViewById<ImageButton>(R.id.btnInterrupt)?.setOnClickListener {
            mediaManager.stopSpeaking()
        }

        // 图片选择按钮
        view.findViewById<ImageButton>(R.id.btnSelectImage)?.setOnClickListener {
            imagePickerManager?.launchImagePicker(_uiState)
        }

        // 拍照按钮
        view.findViewById<ImageButton>(R.id.btnCamera)?.setOnClickListener {
            imagePickerManager?.launchCamera(_uiState)
        }

        // 屏幕共享按钮
        view.findViewById<ImageButton>(R.id.btnScreenShare)?.setOnClickListener {
            screenShareManager?.toggleScreenShare(_uiState.value.isScreenSharing)
        }

        // 截屏按钮
        view.findViewById<ImageButton>(R.id.btnScreenshot)?.setOnClickListener {
            screenShareManager?.captureScreen(_uiState.value.isScreenSharing, scope)
        }

        // 停止共享按钮
        view.findViewById<ImageButton>(R.id.btnStopShare)?.setOnClickListener {
            screenShareManager?.toggleScreenShare(true) // true 表示当前正在共享，停止它
        }

        // 删除图片按钮
        view.findViewById<android.widget.FrameLayout>(R.id.btnRemoveImage)?.setOnClickListener {
            imagePickerManager?.clearPendingImage(_uiState)
        }

        // 初始化时间线 RecyclerView
        val recyclerTimeline = view.findViewById<RecyclerView>(R.id.recyclerTimeline)
        timelineAdapter = TimelineAdapter()
        recyclerTimeline?.layoutManager = LinearLayoutManager(context)
        recyclerTimeline?.adapter = timelineAdapter

        // 设置卡片拖动监听
        setupDraggableCard(view)

        // 初始化状态
        updateUI(view, _uiState.value)

        return view
    }

    /**
     * 设置卡片拖动功能
     */
    private fun setupDraggableCard(view: View) {
        val headerBar = view.findViewById<View>(R.id.headerBar)
        var isDragging = false
        var dragStartY = 0f
        var initialY = 0

        headerBar?.setOnTouchListener { v, event ->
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
     * 设置缩放拖拽手柄
     * 拖拽手柄可上下左右拖动来调整悬浮窗尺寸
     */
    @android.annotation.SuppressLint("ClickableViewAccessibility")
    private fun setupResizeHandle(view: View) {
        val resizeHandle = view.findViewById<View>(R.id.btnResizeHandle)
        if (resizeHandle == null) return

        val density = appContext.resources.displayMetrics.density
        val screenWidth = appContext.resources.displayMetrics.widthPixels
        val screenHeight = appContext.resources.displayMetrics.heightPixels
        val minWidth = (200 * density).toInt()
        val maxWidth = (screenWidth * 0.95f).toInt()
        val minHeight = (250 * density).toInt()
        val maxHeight = (screenHeight * 0.85f).toInt()
        var lastX = 0f
        var lastY = 0f
        // 记录实际像素宽度，避免 MATCH_PARENT(-1) 导致首次缩放跳变
        var actualWidth = 0
        var actualHeight = 0

        resizeHandle.setOnTouchListener { _, event ->
            when (event.action) {
                MotionEvent.ACTION_DOWN -> {
                    lastX = event.rawX
                    lastY = event.rawY
                    // 首次拖拽时，用视图实际测量宽度替代 MATCH_PARENT
                    floatingView?.let { fv ->
                        val params = fv.layoutParams as? WindowManager.LayoutParams
                        if (params != null && (actualWidth == 0 || actualHeight == 0)) {
                            actualWidth = if (params.width == WindowManager.LayoutParams.MATCH_PARENT) {
                                fv.measuredWidth.coerceAtLeast(minWidth)
                            } else {
                                params.width
                            }
                            actualHeight = if (params.height == WindowManager.LayoutParams.MATCH_PARENT) {
                                fv.measuredHeight.coerceAtLeast(minHeight)
                            } else {
                                params.height
                            }
                        }
                    }
                    // 拖拽开始：按钮放大 + 高亮反馈
                    resizeHandle.animate()
                        .scaleX(1.2f)
                        .scaleY(1.2f)
                        .alpha(1f)
                        .setDuration(150)
                        .start()
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = (event.rawX - lastX).toInt()
                    val dy = (event.rawY - lastY).toInt()
                    lastX = event.rawX
                    lastY = event.rawY

                    floatingView?.let { fv ->
                        val params = fv.layoutParams as? WindowManager.LayoutParams
                        if (params != null) {
                            // 使用实际像素宽度计算，而非 params.width（可能是 MATCH_PARENT=-1）
                            val currentWidth = if (params.width == WindowManager.LayoutParams.MATCH_PARENT) actualWidth else params.width
                            val currentHeight = if (params.height == WindowManager.LayoutParams.MATCH_PARENT) actualHeight else params.height
                            val newWidth = (currentWidth + dx).coerceIn(minWidth, maxWidth)
                            val newHeight = (currentHeight + dy).coerceIn(minHeight, maxHeight)
                            if (newWidth != currentWidth || newHeight != currentHeight) {
                                actualWidth = newWidth
                                actualHeight = newHeight
                                params.width = newWidth
                                params.height = newHeight
                                windowManager?.updateViewLayout(fv, params)
                                Log.d(TAG, "缩放悬浮窗: width=$newWidth, height=$newHeight, dx=$dx, dy=$dy")
                            }
                        }
                    }
                    true
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    // 拖拽结束：按钮缩回 + 弹性动画
                    resizeHandle.animate()
                        .scaleX(1f)
                        .scaleY(1f)
                        .alpha(0.4f)
                        .setDuration(300)
                        .setInterpolator(android.view.animation.OvershootInterpolator(2f))
                        .start()
                    true
                }
                else -> false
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
        imagePickerManager?.clearPendingImage(_uiState)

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
                isTyping = true,
                aiStatus = AiStatus.THINKING,
                timelineItems = it.timelineItems + userTimelineItem + thinkingItem
            )
        }
        updateFloatingUI()

        scope.launch {
            // 创建工具执行回调
            val toolCallback = object : ResponseGenerator.ToolExecutionCallback {
                override fun onToolStart(toolName: String, arguments: String, serverId: String?) {
                    Log.d(TAG, "Tool started: $toolName, serverId=$serverId")

                    // 添加工具调用日志，保留思考指示器
                    val toolCallItem = TimelineItem.ToolCallLog(
                        id = "tool_${System.currentTimeMillis()}_$toolName",
                        timestamp = System.currentTimeMillis(),
                        toolName = toolName,
                        arguments = parseArgumentsToMap(arguments),
                        status = ToolCallStatus.RUNNING
                    )

                    _uiState.update { state ->
                        state.copy(
                            timelineItems = state.timelineItems + toolCallItem,
                            aiStatus = AiStatus.EXECUTING
                        )
                    }
                    updateFloatingUI()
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
                    updateFloatingUI()
                }
            }

            // 调用 ChatCoordinator 处理消息
            // 悬浮窗聊天：跳过情感分析和记忆检索，不保存日志
            val imageUris = if (imageUri != null) listOf(imageUri) else emptyList()
            val result = chatCoordinator.processUserMessage(
                text = text,
                imageUris = imageUris,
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
                        isTyping = false,
                        aiStatus = AiStatus.IDLE,
                        error = error.message
                    )
                }
                updateFloatingUI()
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
                // 移除思考指示器，添加 AI 消息到时间线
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
                        isTyping = false,
                        aiStatus = AiStatus.IDLE,
                        currentToolCalls = emptyList()
                    )
                }
                updateFloatingUI()

                // TTS 播放
                if (_uiState.value.ttsEnabled && response.text.isNotBlank()) {
                    mediaManager.speak(response.text)
                }
            }
            is Response.ImageResponse -> {
                val assistantItem = TimelineItem.AssistantMessage(
                    id = UUID.randomUUID().toString(),
                    timestamp = System.currentTimeMillis(),
                    content = "[图片]"
                )

                _uiState.update { state ->
                    val filteredItems = state.timelineItems.filterNot { it is TimelineItem.ThinkingIndicator }
                    state.copy(
                        timelineItems = filteredItems + assistantItem,
                        isLoading = false,
                        isTyping = false,
                        aiStatus = AiStatus.IDLE,
                        currentToolCalls = emptyList()
                    )
                }
                updateFloatingUI()
            }
            is Response.ErrorResponse -> {
                _uiState.update { state ->
                    val filteredItems = state.timelineItems.filterNot { it is TimelineItem.ThinkingIndicator }
                    state.copy(
                        timelineItems = filteredItems,
                        isLoading = false,
                        isTyping = false,
                        aiStatus = AiStatus.IDLE,
                        error = response.message,
                        currentToolCalls = emptyList()
                    )
                }
                updateFloatingUI()
            }
            else -> {
                _uiState.update {
                    it.copy(
                        isLoading = false,
                        isTyping = false,
                        aiStatus = AiStatus.IDLE
                    )
                }
                updateFloatingUI()
            }
        }
    }

    /**
     * 切换 TTS
     */
    private fun toggleSpeaker() {
        mediaManager.toggleTtsEnabled()
        _uiState.update { it.copy(ttsEnabled = mediaManager.ttsEnabled.value) }
        updateFloatingUI()
    }

    /**
     * 观察媒体状态
     */
    private fun observeMediaStates() {
        // 媒体状态观察已移至 VoiceInputManager
    }

    /**
     * 更新悬浮窗 UI
     */
    private fun updateFloatingUI() {
        floatingView?.let { view ->
            updateUI(view, _uiState.value)
        }
    }

    /**
     * 更新 UI 状态 - 使用时间线架构
     */
    private fun updateUI(view: View, state: FloatingChatUiState) {
        // 更新时间线
        val items = state.timelineItems
        timelineAdapter?.submitList(items)

        // 更新侧边栏
        sidebarManager?.updateSidebar(items)

        // 控制时间线可见性：只有有内容时才显示
        view.findViewById<RecyclerView>(R.id.recyclerTimeline)?.let { recyclerView ->
            recyclerView.visibility = if (items.isNotEmpty()) View.VISIBLE else View.GONE

            // 滚动到底部
            if (items.isNotEmpty()) {
                recyclerView.post {
                    recyclerView.smoothScrollToPosition(items.size)
                }
            }
        }

        // 输入框
        val editTextInput = view.findViewById<EditText>(R.id.editTextInput)
        if (!state.isRecording && state.inputText.isNotEmpty()) {
            editTextInput?.setText(state.inputText)
        }

        // 发送按钮状态
        updateSendButtonState()

        // TTS 按钮 - 使用 alpha 表示状态
        val btnSpeaker = view.findViewById<ImageButton>(R.id.btnSpeaker)
        if (state.ttsEnabled && !state.isSpeaking) {
            btnSpeaker?.alpha = 1f
            btnSpeaker?.setImageResource(R.drawable.ic_speaker)
        } else {
            btnSpeaker?.alpha = 0.5f
            btnSpeaker?.setImageResource(R.drawable.ic_speaker_off)
        }

        // 打断按钮
        view.findViewById<ImageButton>(R.id.btnInterrupt)?.isVisible = state.isSpeaking

        // 语音/键盘按钮图标 - 根据当前模式显示
        val btnVoice = view.findViewById<ImageButton>(R.id.btnVoice)
        if (voiceInputManager?.isVoiceMode() == true) {
            btnVoice?.setImageResource(R.drawable.ic_keyboard)
        } else {
            btnVoice?.setImageResource(R.drawable.ic_mic)
        }

        // 工具栏中的屏幕共享控制区域
        val btnScreenShare = view.findViewById<ImageButton>(R.id.btnScreenShare)
        val screenShareControls = view.findViewById<LinearLayout>(R.id.screenShareControls)

        if (state.isScreenSharing) {
            // 屏幕共享中：隐藏屏幕共享按钮，显示控制区域（截屏+停止共享）
            btnScreenShare?.visibility = View.GONE
            screenShareControls?.visibility = View.VISIBLE
        } else {
            // 未共享：显示屏幕共享按钮，隐藏控制区域
            btnScreenShare?.visibility = View.VISIBLE
            screenShareControls?.visibility = View.GONE
        }

        // 思考状态 - 头像呼吸动画
        val isThinking = state.isLoading || state.isTyping
        if (isThinking) {
            FloatingChatAnimations.startThinkingAnimation(view)
        } else {
            FloatingChatAnimations.stopThinkingAnimation(view)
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
}
