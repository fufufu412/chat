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
import android.view.animation.Animation
import android.view.animation.ScaleAnimation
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
import androidx.core.graphics.toColorInt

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

    // 最小化视图位置缓存（持久化位置）
    private var cachedMinimizedX: Int? = null
    private var cachedMinimizedY: Int? = null

    // 拖动相关
    private var lastTouchX = 0f
    private var lastTouchY = 0f
    private var initialX = 0
    private var initialY = 0

    // 图片选择回调
    private var imagePickerCallback: ((Uri?) -> Unit)? = null

    // 窗口焦点监听器
    private var windowFocusListener: ViewTreeObserver.OnWindowFocusChangeListener? = null

    init {
        // 观察媒体状态
        observeMediaStates()
    }

    /**
     * 设置设备控制授权回调
     */
    private fun setupAndroidToolCenter() {
        val androidToolCenter = AndroidToolCenter.getInstance(appContext)
        androidToolCenter.setAuthorizationCallback { operation, targetPackage, onResult ->
            // 检查设备控制是否开启
            if (!preferencesStorage.deviceControlEnabled) {
                Toast.makeText(appContext, "设备控制功能未开启，请在设置中开启", Toast.LENGTH_SHORT).show()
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
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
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
            // 悬浮窗显示在顶部，避免与底部授权按钮重叠
            gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
            y = 48 // 顶部留出状态栏空间
        }

        floatingView = createFloatingView(context)
        windowManager?.addView(floatingView, layoutParams)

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
        animateEnter()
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

        // 创建最小化头像视图
        createMinimizedView()

        isMinimized = true
    }

    /**
     * 创建最小化头像视图
     */
    private fun createMinimizedView() {
        val inflater = LayoutInflater.from(appContext)
        minimizedView = inflater.inflate(R.layout.floating_chat_minimized, null)

        // 加载角色头像
        currentRole?.let { role ->
            val avatarView = minimizedView?.findViewById<ImageView>(R.id.imageAvatar)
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

        // 设置触摸监听 - 点击恢复，拖动移动
        minimizedView?.setOnTouchListener { v, event ->
            handleMinimizedTouch(v, event)
        }

        // 获取屏幕尺寸
        val displayMetrics = appContext.resources.displayMetrics
        val screenWidth = displayMetrics.widthPixels
        val screenHeight = displayMetrics.heightPixels

        // 创建布局参数 - 可拖动的小窗口
        minimizedLayoutParams = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.LEFT
            // 使用缓存的位置，如果没有缓存则使用默认位置
            x = cachedMinimizedX ?: (screenWidth - 80)
            y = cachedMinimizedY ?: (screenHeight / 2 - 32)
        }

        windowManager?.addView(minimizedView, minimizedLayoutParams)

        // 入场动画
        animateMinimizedEnter()
    }

    /**
     * 处理最小化视图的触摸事件
     */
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

                // 保存当前位置到缓存
                minimizedLayoutParams?.let { params ->
                    cachedMinimizedX = params.x
                    cachedMinimizedY = params.y
                }

                // 如果移动距离很小，视为点击，恢复悬浮窗
                if (deltaX < 15 && deltaY < 15) {
                    Log.d(TAG, "点击头像，恢复悬浮窗")
                    restore()
                }
                return true
            }
        }
        return false
    }

    /**
     * 恢复悬浮窗
     */
    private fun restore() {
        if (!isMinimized || floatingView == null) return

        Log.i(TAG, "恢复悬浮窗")

        // 保存当前位置到缓存（在移除视图之前）
        minimizedLayoutParams?.let { params ->
            cachedMinimizedX = params.x
            cachedMinimizedY = params.y
            Log.d(TAG, "保存最小化位置: x=${params.x}, y=${params.y}")
        }

        // 移除最小化视图
        minimizedView?.let {
            animateMinimizedExit {
                windowManager?.removeViewImmediate(it)
            }
        }
        minimizedView = null

        // 显示主悬浮窗
        floatingView?.visibility = View.VISIBLE
        animateEnter()

        isMinimized = false
    }

    /**
     * 最小化视图入场动画
     */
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
                .setInterpolator(android.view.animation.DecelerateInterpolator())
                .start()
        }
    }

    /**
     * 最小化视图退出动画
     */
    private fun animateMinimizedExit(onEnd: () -> Unit) {
        minimizedView?.let { view ->
            view.animate()
                .scaleX(0.5f)
                .scaleY(0.5f)
                .alpha(0f)
                .setDuration(150)
                .setInterpolator(android.view.animation.AccelerateInterpolator())
                .withEndAction(onEnd)
                .start()
        } ?: onEnd()
    }

    /**
     * 创建悬浮窗视图
     */
    private fun createFloatingView(context: Context): View {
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

        // 发送按钮
        view.findViewById<ImageButton>(R.id.btnSend)?.setOnClickListener {
            sendMessage()
        }

        // 语音/键盘切换按钮 - 点击切换模式
        view.findViewById<ImageButton>(R.id.btnVoice)?.setOnClickListener {
            toggleVoiceInputMode()
        }

        // 语音输入容器 - 长按录音，松开停止
        view.findViewById<FrameLayout>(R.id.voiceInputContainer)?.setOnTouchListener { v, event ->
            if (isVoiceInputMode) {
                when (event.action) {
                    MotionEvent.ACTION_DOWN -> {
                        // 更新提示文字
                        v.findViewById<TextView>(R.id.textVoiceHint)?.text = "松开结束录音"
                        startRecording()
                        true
                    }
                    MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                        // 恢复提示文字
                        v.findViewById<TextView>(R.id.textVoiceHint)?.text = "长按开始录音"
                        stopRecording()
                        true
                    }
                    else -> false
                }
            } else {
                false
            }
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

        // 停止共享按钮
        view.findViewById<ImageButton>(R.id.btnStopShare)?.setOnClickListener {
            stopScreenShare()
        }

        // 删除图片按钮
        view.findViewById<FrameLayout>(R.id.btnRemoveImage)?.setOnClickListener {
            clearPendingImage()
        }

        // 复制响应文本按钮
        view.findViewById<ImageButton>(R.id.btnCopyResponse)?.setOnClickListener {
            copyResponseText()
        }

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
        val cardMain = view.findViewById<View>(R.id.cardMain)
        var isDragging = false
        var dragStartY = 0f
        var initialY = 0

        cardMain?.setOnTouchListener { v, event ->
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
                        // 如果不是拖动，传递给子视图处理点击
                        v.performClick()
                    }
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
        clearPendingImage()

        // 添加用户消息到 UI
        val userMessage = FloatingChatMessage(
            id = UUID.randomUUID().toString(),
            sender = Sender.USER,
            content = text,
            timestamp = System.currentTimeMillis(),
            localImageUri = imageUri
        )
        _uiState.update {
            it.copy(
                messages = it.messages + userMessage,
                isLoading = true,
                isTyping = true,
                typingMessage = "思考中...",
                inputText = "",
                pendingImageUri = null
            )
        }
        updateFloatingUI()

        scope.launch {
            // 创建工具执行回调
            val toolCallback = object : ResponseGenerator.ToolExecutionCallback {
                override fun onToolStart(toolName: String, arguments: String) {
                    Log.d(TAG, "Tool started: $toolName")
                    val toolCallInfo = FloatingToolCallInfo(
                        id = UUID.randomUUID().toString(),
                        name = toolName,
                        arguments = arguments,
                        isLoading = true
                    )
                    _uiState.update { state ->
                        state.copy(
                            currentToolCalls = state.currentToolCalls + toolCallInfo,
                            typingMessage = "正在调用 $toolName..."
                        )
                    }
                    updateFloatingUI()
                }

                override fun onToolResult(toolName: String, result: String, isError: Boolean) {
                    Log.d(TAG, "Tool result: $toolName, error=$isError")
                    _uiState.update { state ->
                        val updatedCalls = state.currentToolCalls.map { call ->
                            if (call.name == toolName && call.isLoading) {
                                call.copy(
                                    isLoading = false,
                                    result = result,
                                    error = if (isError) result else null
                                )
                            } else call
                        }
                        state.copy(currentToolCalls = updatedCalls)
                    }
                    updateFloatingUI()
                }
            }

            // 调用 ChatCoordinator 处理消息
            // 悬浮窗聊天：跳过情感分析和记忆检索，不保存日志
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
                        isTyping = false,
                        error = error.message
                    )
                }
                updateFloatingUI()
            }
        }
    }

    /**
     * 启动图片选择器
     */
    private fun launchImagePicker() {
        Log.i(TAG, "启动图片选择器")
        // 使用 DeviceControlAuthActivity 作为透明 Activity 来启动图片选择器
        DeviceControlAuthActivity.startImagePicker(appContext) { uri ->
            if (uri != null) {
                Log.i(TAG, "图片选择成功: $uri")
                // 获取持久化权限
                try {
                    appContext.contentResolver.takePersistableUriPermission(
                        uri,
                        Intent.FLAG_GRANT_READ_URI_PERMISSION
                    )
                } catch (e: Exception) {
                    Log.w(TAG, "无法获取持久化权限: ${e.message}")
                }
                // 设置待发送图片
                setPendingImage(uri.toString())
            }
        }
    }

    /**
     * 设置待发送图片
     */
    private fun setPendingImage(imageUri: String) {
        _uiState.update { it.copy(pendingImageUri = imageUri) }
        updateFloatingUI()

        // 显示图片预览
        floatingView?.let { view ->
            val imagePreviewContainer = view.findViewById<FrameLayout>(R.id.imagePreviewContainer)
            val imagePreview = view.findViewById<ImageView>(R.id.imagePreview)

            imagePreview?.load(imageUri.toUri()) {
                crossfade(true)
                placeholder(R.drawable.pixel_placeholder)
            }
            imagePreviewContainer?.visibility = View.VISIBLE
        }

        updateSendButtonState()
    }

    /**
     * 清除待发送图片
     */
    private fun clearPendingImage() {
        _uiState.update { it.copy(pendingImageUri = null) }

        // 隐藏图片预览
        floatingView?.let { view ->
            val imagePreviewContainer = view.findViewById<FrameLayout>(R.id.imagePreviewContainer)
            val imagePreview = view.findViewById<ImageView>(R.id.imagePreview)

            imagePreview?.setImageDrawable(null)
            imagePreviewContainer?.visibility = View.GONE
        }

        updateSendButtonState()
    }

    /**
     * 切换屏幕共享状态
     */
    private fun toggleScreenShare() {
        if (_uiState.value.isScreenSharing) {
            // 停止屏幕共享
            stopScreenShare()
        } else {
            // 开始屏幕共享
            startScreenShare()
        }
    }

    /**
     * 开始屏幕共享
     */
    private fun startScreenShare() {
        Log.i(TAG, "开始屏幕共享")

        // 通过透明 Activity 请求授权
        ScreenCaptureAuthActivity.startScreenCapture(appContext) { success ->
            if (success) {
                Log.i(TAG, "屏幕共享授权成功")
                _uiState.update { it.copy(isScreenSharing = true) }
                updateFloatingUI()

                // 设置服务状态回调
                ScreenCaptureService.setServiceStateCallback { running ->
                    _uiState.update { it.copy(isScreenSharing = running) }
                    updateFloatingUI()
                }

                Toast.makeText(appContext, "屏幕共享已开启", Toast.LENGTH_SHORT).show()
            } else {
                Log.w(TAG, "屏幕共享授权失败")
                Toast.makeText(appContext, "屏幕共享授权失败", Toast.LENGTH_SHORT).show()
            }
        }
    }

    /**
     * 停止屏幕共享
     */
    private fun stopScreenShare() {
        Log.i(TAG, "停止屏幕共享")

        ScreenCaptureService.stop(appContext)
        ScreenCaptureService.clearCallbacks()

        _uiState.update { it.copy(isScreenSharing = false) }
        updateFloatingUI()

        Toast.makeText(appContext, "屏幕共享已关闭", Toast.LENGTH_SHORT).show()
    }

    /**
     * 截取屏幕并添加到图片预览
     */
    private fun captureScreen() {
        if (!_uiState.value.isScreenSharing) {
            Toast.makeText(appContext, "请先开启屏幕共享", Toast.LENGTH_SHORT).show()
            return
        }

        Log.i(TAG, "截取屏幕")

        // 截屏前隐藏悬浮窗，避免截入悬浮窗
        floatingView?.visibility = View.INVISIBLE

        // 延迟一帧后再截屏，确保悬浮窗已隐藏
        floatingView?.postDelayed({
            ScreenCaptureService.captureScreen(appContext) { bitmap ->
                // 恢复悬浮窗显示
                floatingView?.visibility = View.VISIBLE

                if (bitmap != null) {
                    Log.i(TAG, "截屏成功")

                    // 保存截图到临时文件
                    scope.launch(Dispatchers.IO) {
                        try {
                            val tempFile = File(
                                appContext.cacheDir,
                                "screenshot_${System.currentTimeMillis()}.png"
                            )

                            val outputStream = java.io.FileOutputStream(tempFile)
                            bitmap.compress(Bitmap.CompressFormat.PNG, 90, outputStream)
                            outputStream.close()

                            val uri = Uri.fromFile(tempFile)

                            withContext(Dispatchers.Main) {
                                // 设置为待发送图片
                                setPendingImage(uri.toString())
                                Toast.makeText(appContext, "截图已添加到预览", Toast.LENGTH_SHORT).show()
                            }
                        } catch (e: Exception) {
                            Log.e(TAG, "保存截图失败", e)
                            withContext(Dispatchers.Main) {
                                Toast.makeText(appContext, "保存截图失败", Toast.LENGTH_SHORT).show()
                            }
                        }
                    }
                } else {
                    Log.e(TAG, "截屏失败")
                    Toast.makeText(appContext, "截屏失败", Toast.LENGTH_SHORT).show()
                }
            }
        }, 100)
    }

    /**
     * 处理响应
     */
    private suspend fun handleResponse(response: Response) {
        Log.d(TAG, "收到响应: ${response::class.simpleName}")

        when (response) {
            is Response.TextResponse -> {
                // 添加 Bot 消息到 UI
                val botMessage = FloatingChatMessage(
                    id = UUID.randomUUID().toString(),
                    sender = Sender.BOT,
                    content = response.text,
                    timestamp = System.currentTimeMillis(),
                    intent = response.metadata.intent
                )
                _uiState.update {
                    it.copy(
                        messages = it.messages + botMessage,
                        isLoading = false,
                        isTyping = false,
                        responseText = response.text,
                        currentToolCalls = emptyList(),
                        currentIntent = null
                    )
                }
                updateFloatingUI()

                // TTS 播放
                if (_uiState.value.ttsEnabled && response.text.isNotBlank()) {
                    mediaManager.speak(response.text)
                }
            }
            is Response.ImageResponse -> {
                val botMessage = FloatingChatMessage(
                    id = UUID.randomUUID().toString(),
                    sender = Sender.BOT,
                    content = "[图片]",
                    timestamp = System.currentTimeMillis(),
                    intent = response.metadata.intent
                )
                _uiState.update {
                    it.copy(
                        messages = it.messages + botMessage,
                        isLoading = false,
                        isTyping = false,
                        currentToolCalls = emptyList(),
                        currentIntent = null
                    )
                }
                updateFloatingUI()
            }
            is Response.ErrorResponse -> {
                _uiState.update {
                    it.copy(
                        isLoading = false,
                        isTyping = false,
                        error = response.message,
                        currentToolCalls = emptyList(),
                        currentIntent = null
                    )
                }
                updateFloatingUI()
            }
            else -> {
                _uiState.update {
                    it.copy(
                        isLoading = false,
                        isTyping = false
                    )
                }
                updateFloatingUI()
            }
        }
    }

    /**
     * 开始录音
     */
    private fun startRecording() {
        if (isRecording) return

        // 检查录音权限
        if (ContextCompat.checkSelfPermission(appContext, Manifest.permission.RECORD_AUDIO)
            != PackageManager.PERMISSION_GRANTED) {
            Toast.makeText(appContext, "需要麦克风权限", Toast.LENGTH_SHORT).show()
            return
        }

        Log.i(TAG, "开始录音")
        isRecording = true

        // 更新 UI
        floatingView?.let { view ->
            view.findViewById<TextView>(R.id.textVoiceHint)?.visibility = View.GONE
            view.findViewById<LinearLayout>(R.id.recordingAnimationContainer)?.visibility = View.VISIBLE
            view.findViewById<TextView>(R.id.textLiveTranscription)?.visibility = View.GONE
        }

        // 启动录音动画
        startRecordingAnimation()

        scope.launch {
            val result = mediaManager.startRecording()
            if (result.isFailure) {
                Log.e(TAG, "录音启动失败", result.exceptionOrNull())
                _uiState.update { it.copy(error = result.exceptionOrNull()?.message ?: "录音启动失败") }
                isRecording = false
                stopRecordingAnimation()
                withContext(Dispatchers.Main) {
                    floatingView?.let { view ->
                        view.findViewById<TextView>(R.id.textVoiceHint)?.visibility = View.VISIBLE
                        view.findViewById<LinearLayout>(R.id.recordingAnimationContainer)?.visibility = View.GONE
                    }
                }
            }
        }
    }

    /**
     * 停止录音
     */
    private fun stopRecording() {
        if (!isRecording) return

        Log.i(TAG, "停止录音")
        isRecording = false

        // 停止录音动画
        stopRecordingAnimation()

        // 更新 UI
        floatingView?.let { view ->
            view.findViewById<TextView>(R.id.textVoiceHint)?.text = "长按开始录音"
            view.findViewById<TextView>(R.id.textVoiceHint)?.visibility = View.VISIBLE
            view.findViewById<LinearLayout>(R.id.recordingAnimationContainer)?.visibility = View.GONE
        }

        // 停止录音并断开 ASR 连接
        val text = mediaManager.stopRecording()
        Log.i(TAG, "识别结果: $text")

        if (text.isNotBlank()) {
            // 切换到文本模式，填充到输入框，但不自动发送
            switchToTextInputMode(text)
            // 更新发送按钮状态
            updateSendButtonState()
        }
    }

    /**
     * 启动录音动画
     */
    private fun startRecordingAnimation() {
        floatingView?.let { view ->
            val waves = listOf(
                view.findViewById<View>(R.id.wave1),
                view.findViewById<View>(R.id.wave2),
                view.findViewById<View>(R.id.wave3),
                view.findViewById<View>(R.id.wave4),
                view.findViewById<View>(R.id.wave5)
            )

            waves.forEachIndexed { index, wave ->
                wave?.let {
                    val animation = ScaleAnimation(
                        1f, 1f, 0.5f, 1.5f,
                        Animation.RELATIVE_TO_SELF, 0.5f,
                        Animation.RELATIVE_TO_SELF, 0.5f
                    )
                    animation.duration = 300
                    animation.repeatCount = Animation.INFINITE
                    animation.repeatMode = Animation.REVERSE
                    animation.startOffset = index * 50L
                    it.startAnimation(animation)
                }
            }
        }
    }

    /**
     * 停止录音动画
     */
    private fun stopRecordingAnimation() {
        floatingView?.let { view ->
            val waves = listOf(
                view.findViewById<View>(R.id.wave1),
                view.findViewById<View>(R.id.wave2),
                view.findViewById<View>(R.id.wave3),
                view.findViewById<View>(R.id.wave4),
                view.findViewById<View>(R.id.wave5)
            )
            waves.forEach { it?.clearAnimation() }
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
     * 切换语音输入模式
     */
    private fun toggleVoiceInputMode() {
        if (isVoiceInputMode) {
            switchToTextInputMode()
        } else {
            switchToVoiceInputMode()
        }
    }

    /**
     * 切换到语音输入模式
     */
    private fun switchToVoiceInputMode() {
        isVoiceInputMode = true
        floatingView?.let { view ->
            // 隐藏输入框，显示语音输入容器
            view.findViewById<EditText>(R.id.editTextInput)?.visibility = View.GONE
            view.findViewById<FrameLayout>(R.id.voiceInputContainer)?.visibility = View.VISIBLE

            // 切换按钮图标为键盘
            view.findViewById<ImageButton>(R.id.btnVoice)?.setImageResource(R.drawable.ic_keyboard)

            // 显示提示文字
            view.findViewById<TextView>(R.id.textVoiceHint)?.text = "长按开始录音"
            view.findViewById<TextView>(R.id.textVoiceHint)?.visibility = View.VISIBLE
            view.findViewById<LinearLayout>(R.id.recordingAnimationContainer)?.visibility = View.GONE
            view.findViewById<TextView>(R.id.textLiveTranscription)?.visibility = View.GONE
        }
    }

    /**
     * 切换到文本输入模式
     */
    private fun switchToTextInputMode(text: String = "") {
        isVoiceInputMode = false

        // 如果正在录音，先停止
        if (isRecording) {
            stopRecording()
        }

        floatingView?.let { view ->
            // 显示输入框，隐藏语音输入容器
            view.findViewById<EditText>(R.id.editTextInput)?.visibility = View.VISIBLE
            view.findViewById<FrameLayout>(R.id.voiceInputContainer)?.visibility = View.GONE

            // 切换按钮图标为麦克风
            view.findViewById<ImageButton>(R.id.btnVoice)?.setImageResource(R.drawable.ic_mic)

            // 如果有识别结果，填充到输入框
            if (text.isNotBlank()) {
                view.findViewById<EditText>(R.id.editTextInput)?.setText(text)
            }

            // 确保窗口可以获取焦点，允许输入框编辑
            updateWindowFocusable(false)
        }
    }

    /**
     * 观察媒体状态
     */
    private fun observeMediaStates() {
        scope.launch {
            mediaManager.isRecording.collect { recording ->
                _uiState.update { it.copy(isRecording = recording) }
                updateFloatingUI()
            }
        }

        scope.launch {
            mediaManager.transcription.collect { text ->
                if (_uiState.value.isRecording && text.isNotBlank()) {
                    _uiState.update { it.copy(liveTranscription = text) }
                    // 更新实时转写显示
                    floatingView?.let { view ->
                        val textLiveTranscription = view.findViewById<TextView>(R.id.textLiveTranscription)
                        textLiveTranscription?.text = text
                        textLiveTranscription?.visibility = View.VISIBLE
                        view.findViewById<LinearLayout>(R.id.recordingAnimationContainer)?.visibility = View.GONE
                    }
                }
            }
        }

        scope.launch {
            mediaManager.recordingDuration.collect { duration ->
                _uiState.update { it.copy(recordingDuration = duration) }
            }
        }

        scope.launch {
            mediaManager.isSpeaking.collect { speaking ->
                _uiState.update { it.copy(isSpeaking = speaking) }
                updateFloatingUI()
            }
        }

        scope.launch {
            mediaManager.ttsEnabled.collect { enabled ->
                _uiState.update { it.copy(ttsEnabled = enabled) }
            }
        }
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
     * 更新 UI 状态
     */
    private fun updateUI(view: View, state: FloatingChatUiState) {
        // 响应文本 - 常驻显示
        val textResponse = view.findViewById<TextView>(R.id.textResponse)
        val thinkingContainer = view.findViewById<LinearLayout>(R.id.thinkingContainer)
        val toolCallsContainer = view.findViewById<LinearLayout>(R.id.toolCallsContainer)
        val thinkingPulse = view.findViewById<View>(R.id.thinkingPulse)
        val lastBotMessage = state.messages.lastOrNull { it.sender == Sender.BOT }

        // 显示文本内容（没有消息时显示空白）
        textResponse?.text = lastBotMessage?.content ?: ""

        // 思考状态
        val isThinking = state.isLoading || state.isTyping

        if (isThinking || state.currentToolCalls.isNotEmpty()) {
            thinkingContainer?.visibility = View.VISIBLE

            // 显示思考脉冲动画
            if (isThinking) {
                startThinkingPulseAnimation(thinkingPulse)
            } else {
                stopThinkingPulseAnimation(thinkingPulse)
            }

            // 显示工具调用卡片
            if (state.currentToolCalls.isNotEmpty()) {
                toolCallsContainer?.visibility = View.VISIBLE
                updateToolCallsUI(toolCallsContainer, state.currentToolCalls)
            } else {
                toolCallsContainer?.visibility = View.GONE
                toolCallsContainer?.removeAllViews()
            }
        } else {
            thinkingContainer?.visibility = View.GONE
            stopThinkingPulseAnimation(thinkingPulse)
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
        if (isVoiceInputMode) {
            btnVoice?.setImageResource(R.drawable.ic_keyboard)
        } else {
            btnVoice?.setImageResource(R.drawable.ic_mic)
        }

        // 屏幕共享控制区域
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
        if (isThinking) {
            startThinkingAnimation(view)
        } else {
            stopThinkingAnimation(view)
        }

        // 错误处理
        state.error?.let { error ->
            textResponse?.text = "错误: $error"
            _uiState.update { it.copy(error = null) }
        }
    }

    /**
     * 启动思考脉冲动画
     */
    private var thinkingPulseAnimator: ValueAnimator? = null

    private fun startThinkingPulseAnimation(pulseView: View?) {
        if (pulseView == null) return

        if (thinkingPulseAnimator == null) {
            thinkingPulseAnimator = ValueAnimator.ofFloat(0.5f, 1.2f).apply {
                duration = 600
                repeatCount = ValueAnimator.INFINITE
                repeatMode = ValueAnimator.REVERSE
                interpolator = android.view.animation.AccelerateDecelerateInterpolator()
                addUpdateListener { animator ->
                    val scale = animator.animatedValue as Float
                    pulseView.scaleX = scale
                    pulseView.scaleY = scale
                    pulseView.alpha = 0.5f + (scale - 0.5f) * 0.5f
                }
            }
        }
        thinkingPulseAnimator?.start()
    }

    /**
     * 停止思考脉冲动画
     */
    private fun stopThinkingPulseAnimation(pulseView: View?) {
        thinkingPulseAnimator?.cancel()
        thinkingPulseAnimator = null
        pulseView?.scaleX = 1f
        pulseView?.scaleY = 1f
        pulseView?.alpha = 1f
    }

    /**
     * 更新工具调用 UI
     */
    private fun updateToolCallsUI(container: LinearLayout?, toolCalls: List<FloatingToolCallInfo>) {
        if (container == null) return

        container.removeAllViews()

        toolCalls.forEach { toolCall ->
            val toolView = createToolCallView(container, toolCall)
            container.addView(toolView)
        }
    }

    /**
     * 创建工具调用视图 - 美观卡片样式
     */
    private fun createToolCallView(container: LinearLayout, toolCall: FloatingToolCallInfo): View {
        val context = container.context

        return LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, 6, 0, 6)

            // 工具卡片容器
            val cardContainer = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setBackgroundResource(R.drawable.tool_call_card_bg)
                setPadding(12, 10, 12, 10)

                // 左侧状态区域
                val statusArea = LinearLayout(context).apply {
                    orientation = LinearLayout.VERTICAL
                    gravity = Gravity.CENTER
                    layoutParams = LinearLayout.LayoutParams(36, 36).apply {
                        marginEnd = 12
                    }

                    // 状态圆环
                    val statusRing = FrameLayout(context).apply {
                        layoutParams = LinearLayout.LayoutParams(28, 28)
                    }

                    // 外圈
                    val outerCircle = View(context).apply {
                        layoutParams = FrameLayout.LayoutParams(28, 28)
                        setBackgroundResource(R.drawable.tool_status_ring)
                        backgroundTintList = android.content.res.ColorStateList.valueOf(
                            when {
                                toolCall.isLoading -> "#6366F1".toColorInt()
                                toolCall.error != null -> "#EF4444".toColorInt()
                                else -> "#10B981".toColorInt()
                            }
                        )
                    }
                    statusRing.addView(outerCircle)

                    // 内圈/动画点
                    val innerDot = View(context).apply {
                        layoutParams = FrameLayout.LayoutParams(10, 10, Gravity.CENTER)
                        setBackgroundResource(R.drawable.miku_btn_circle)
                        backgroundTintList = android.content.res.ColorStateList.valueOf(
                            when {
                                toolCall.isLoading -> "#6366F1".toColorInt()
                                toolCall.error != null -> "#EF4444".toColorInt()
                                else -> "#10B981".toColorInt()
                            }
                        )
                    }
                    statusRing.addView(innerDot)

                    // 如果正在加载，添加脉冲动画
                    if (toolCall.isLoading) {
                        innerDot.post {
                            val pulseAnim = ValueAnimator.ofFloat(1f, 1.3f, 1f).apply {
                                duration = 800
                                repeatCount = ValueAnimator.INFINITE
                                interpolator = android.view.animation.AccelerateDecelerateInterpolator()
                                addUpdateListener { anim ->
                                    val scale = anim.animatedValue as Float
                                    innerDot.scaleX = scale
                                    innerDot.scaleY = scale
                                }
                            }
                            pulseAnim.start()
                            innerDot.setTag(android.R.id.tag_transition_group, pulseAnim)
                        }
                    }

                    addView(statusRing)
                }
                addView(statusArea)

                // 右侧内容区域
                val contentArea = LinearLayout(context).apply {
                    orientation = LinearLayout.VERTICAL
                    layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)

                    // 工具名称
                    val nameView = TextView(context).apply {
                        text = formatToolName(toolCall.name)
                        textSize = 14f
                        setTextColor("#1F2937".toColorInt())
                        setTypeface(null, android.graphics.Typeface.BOLD)
                    }
                    addView(nameView)

                    // 参数摘要（如果有）
                    if (toolCall.arguments.isNotBlank()) {
                        val parsedArgs = parseArgumentsToSummary(toolCall.arguments)
                        if (parsedArgs.isNotBlank()) {
                            val argsView = TextView(context).apply {
                                text = parsedArgs
                                textSize = 12f
                                setTextColor("#6B7280".toColorInt())
                                setPadding(0, 2, 0, 0)
                            }
                            addView(argsView)
                        }
                    }

                    // 结果摘要（如果有且已完成）
                    if (toolCall.result != null && !toolCall.isLoading) {
                        val resultSummary = formatResultSummary(toolCall.result, toolCall.error != null)
                        val resultView = TextView(context).apply {
                            text = resultSummary
                            textSize = 12f
                            setTextColor(if (toolCall.error != null) "#EF4444".toColorInt() else "#059669".toColorInt())
                            setPadding(0, 4, 0, 0)
                        }
                        addView(resultView)
                    }
                }
                addView(contentArea)

                // 右侧状态文字
                val statusText = TextView(context).apply {
                    text = when {
                        toolCall.isLoading -> "执行中"
                        toolCall.error != null -> "失败"
                        else -> "完成"
                    }
                    textSize = 11f
                    setTextColor(
                        when {
                            toolCall.isLoading -> "#6366F1".toColorInt()
                            toolCall.error != null -> "#EF4444".toColorInt()
                            else -> "#10B981".toColorInt()
                        }
                    )
                    layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT)
                }
                addView(statusText)
            }
            addView(cardContainer)
        }
    }

    /**
     * 解析参数为简短摘要
     */
    private fun parseArgumentsToSummary(arguments: String): String {
        if (arguments.isBlank()) return ""
        return try {
            val json = JSONObject(arguments)
            val keys = json.keys()
            val parts = mutableListOf<String>()
            var count = 0
            while (keys.hasNext() && count < 3) {
                val key = keys.next()
                val value = json.get(key)
                val displayValue = when (value) {
                    is String -> if (value.length > 20) value.take(20) + ".." else value
                    is Number -> value.toString()
                    is Boolean -> if (value) "是" else "否"
                    else -> ""
                }
                if (displayValue.isNotBlank()) {
                    parts.add(displayValue)
                    count++
                }
            }
            parts.joinToString(" · ")
        } catch (e: Exception) {
            ""
        }
    }

    /**
     * 格式化结果摘要
     */
    private fun formatResultSummary(result: String, isError: Boolean): String {
        if (result.isBlank()) return ""
        val prefix = if (isError) "错误: " else ""
        val text = if (result.length > 60) result.take(60) + "..." else result
        return prefix + text
    }

    /**
     * 格式化工具名称为可读格式
     */
    private fun formatToolName(name: String): String {
        return when {
            name.contains("_") -> name.split("_").joinToString(" ") { word ->
                word.replaceFirstChar { if (it.isLowerCase()) it.titlecase() else it.toString() }
            }
            name.all { it.isUpperCase() || it == '_' } -> name.lowercase().split("_").joinToString(" ") { word ->
                word.replaceFirstChar { if (it.isLowerCase()) it.titlecase() else it.toString() }
            }
            else -> name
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
     * 入场动画 - 从顶部滑入
     */
    private fun animateEnter() {
        floatingView?.let { view ->
            view.translationY = -200f
            view.alpha = 0f
            view.animate()
                .translationY(0f)
                .alpha(1f)
                .setDuration(300)
                .setInterpolator(android.view.animation.DecelerateInterpolator(2f))
                .start()
        }
    }

    /**
     * 退出动画 - 向上滑出
     */
    private fun animateExit(onEnd: () -> Unit) {
        floatingView?.let { view ->
            view.animate()
                .translationY(-200f)
                .alpha(0f)
                .setDuration(200)
                .setInterpolator(android.view.animation.AccelerateInterpolator(1.5f))
                .withEndAction(onEnd)
                .start()
        } ?: onEnd()
    }

    /**
     * 启动思考动画 - 头像呼吸效果
     */
    private fun startThinkingAnimation(view: View) {
        // 头像呼吸动画
        val avatar = view.findViewById<ImageView>(R.id.imageAvatar)
        avatar?.let {
            if (it.animation == null) {
                // 缩放呼吸效果
                val scaleAnimation = ScaleAnimation(
                    1f, 1.1f, 1f, 1.1f,
                    Animation.RELATIVE_TO_SELF, 0.5f,
                    Animation.RELATIVE_TO_SELF, 0.5f
                )
                scaleAnimation.duration = 1000
                scaleAnimation.repeatCount = Animation.INFINITE
                scaleAnimation.repeatMode = Animation.REVERSE
                scaleAnimation.interpolator = android.view.animation.AccelerateDecelerateInterpolator()
                it.startAnimation(scaleAnimation)
            }
        }
    }

    /**
     * 停止思考动画
     */
    private fun stopThinkingAnimation(view: View) {
        // 停止头像呼吸动画
        view.findViewById<ImageView>(R.id.imageAvatar)?.clearAnimation()
    }

    /**
     * 复制响应文本到剪贴板
     */
    private fun copyResponseText() {
        val lastBotMessage = _uiState.value.messages.lastOrNull { it.sender == Sender.BOT }
        val text = lastBotMessage?.content

        if (text.isNullOrBlank()) {
            Toast.makeText(appContext, "没有可复制的内容", Toast.LENGTH_SHORT).show()
            return
        }

        val clipboardManager = appContext.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        val clip = ClipData.newPlainText("AI回复", text)
        clipboardManager.setPrimaryClip(clip)

        Toast.makeText(appContext, "已复制到剪贴板", Toast.LENGTH_SHORT).show()
    }
}
