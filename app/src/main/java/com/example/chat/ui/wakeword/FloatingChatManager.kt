package com.example.chat.ui.wakeword

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.PixelFormat
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.Image
import android.media.ImageReader
import android.media.MediaScannerConnection
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.util.DisplayMetrics
import android.util.Log
import android.view.Gravity
import android.view.LayoutInflater
import android.view.View
import android.view.WindowManager
import android.view.animation.Animation
import android.view.animation.ScaleAnimation
import android.view.inputmethod.EditorInfo
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.core.content.ContextCompat
import androidx.core.view.isVisible
import androidx.core.widget.doAfterTextChanged
import androidx.lifecycle.ProcessLifecycleOwner
import androidx.lifecycle.lifecycleScope
import coil.load
import coil.transform.CircleCropTransformation
import com.example.chat.R
import com.example.chat.core.chat.ChatCoordinator
import com.example.chat.core.emotion.manager.BotEmotionManager
import com.example.chat.core.media.MediaManager
import com.example.chat.core.memory.Sender
import com.example.chat.core.memory.SlidingWindowMemory
import com.example.chat.core.protocol.MCPManager
import com.example.chat.core.response.Response
import com.example.chat.core.response.ResponseGenerator
import com.example.chat.core.role.BotRole
import com.example.chat.core.role.RoleManager
import com.example.chat.core.wakeword.WakeWordConfig
import com.example.chat.infra.storage.PreferencesStorage
import com.example.chat.infra.storage.SecureStorage
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import java.text.SimpleDateFormat
import java.util.Base64
import java.util.Date
import java.util.Locale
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
    private val botEmotionManager: BotEmotionManager,
    private val slidingWindowMemory: SlidingWindowMemory,
    private val preferencesStorage: PreferencesStorage,
    private val secureStorage: SecureStorage
) {
    companion object {
        private const val TAG = "FloatingChatManager"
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

    // 截屏状态
    private var isScreenshotMode = false

    // 原始窗口 Y 位置
    private var originalWindowY = 0
    private var isWindowMovedUp = false

    // MediaProjection 相关
    private var mediaProjectionManager: MediaProjectionManager? = null
    private var mediaProjection: MediaProjection? = null
    private var virtualDisplay: VirtualDisplay? = null
    private var imageReader: ImageReader? = null
    private var screenWidth = 0
    private var screenHeight = 0
    private var screenDensity = 0

    // 截屏回调
    private var screenshotCallback: ((Intent, Int) -> Unit)? = null

    init {
        // 观察媒体状态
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

        // 加载 MCP 服务器
        val savedServers = secureStorage.getMCPServers()
        mcpManager.loadServers(savedServers)
        scope.launch {
            mcpManager.connectAllEnabled()
        }

        // 创建并显示悬浮窗
        windowManager = context.getSystemService(Context.WINDOW_SERVICE) as WindowManager

        // 初始化 MediaProjectionManager
        mediaProjectionManager = context.getSystemService(Context.MEDIA_PROJECTION_SERVICE) as? MediaProjectionManager
        val metrics = DisplayMetrics()
        windowManager?.defaultDisplay?.getMetrics(metrics)
        screenWidth = metrics.widthPixels
        screenHeight = metrics.heightPixels
        screenDensity = metrics.densityDpi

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
            gravity = Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL
            y = 0
        }

        floatingView = createFloatingView(context)
        windowManager?.addView(floatingView, layoutParams)

        _isVisible.value = true

        // 入场动画
        animateEnter()
    }

    /**
     * 将悬浮窗上移固定 300dp
     */
    private fun moveWindowUp() {
        if (isWindowMovedUp) return

        floatingView?.let { view ->
            val currentParams = view.layoutParams as? WindowManager.LayoutParams
            if (currentParams != null) {
                // 保存原始位置
                originalWindowY = currentParams.y

                // 计算 300dp 对应的像素值
                val density = appContext.resources.displayMetrics.density
                val offsetPx = (300 * density).toInt()

                currentParams.y = offsetPx
                windowManager?.updateViewLayout(view, currentParams)
                isWindowMovedUp = true
                Log.d(TAG, "悬浮窗上移 300dp: originalY=$originalWindowY, newY=${currentParams.y}")
            }
        }
    }

    /**
     * 恢复悬浮窗原始位置
     */
    private fun restoreWindowPosition() {
        if (!isWindowMovedUp) return

        floatingView?.let { view ->
            val currentParams = view.layoutParams as? WindowManager.LayoutParams
            if (currentParams != null) {
                currentParams.y = originalWindowY
                windowManager?.updateViewLayout(view, currentParams)
                isWindowMovedUp = false
                Log.d(TAG, "悬浮窗恢复原位: y=${currentParams.y}")
            }
        }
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

        // 恢复窗口位置
        restoreWindowPosition()

        // 取消待发送的截图
        cancelScreenshot()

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
            isWindowMovedUp = false
            originalWindowY = 0
        }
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
            if (hasFocus) {
                // 输入框获取焦点时上移悬浮窗
                moveWindowUp()
            } else {
                // 输入框失去焦点时恢复悬浮窗位置（点击空白处）
                restoreWindowPosition()
            }
        }
        // 点击输入框时上移悬浮窗
        editTextInput?.setOnClickListener {
            moveWindowUp()
        }

        // 发送按钮
        view.findViewById<FrameLayout>(R.id.btnSend)?.setOnClickListener {
            sendMessage()
        }

        // 语音/键盘切换按钮 - 点击切换模式
        view.findViewById<FrameLayout>(R.id.btnVoice)?.setOnClickListener {
            toggleVoiceInputMode()
        }

        // 语音输入容器 - 点击开始/停止录音
        view.findViewById<FrameLayout>(R.id.voiceInputContainer)?.setOnClickListener {
            if (isVoiceInputMode) {
                if (isRecording) stopRecording() else startRecording()
            }
        }

        // TTS 开关
        view.findViewById<FrameLayout>(R.id.btnSpeaker)?.setOnClickListener {
            toggleSpeaker()
        }

        // 关闭按钮
        view.findViewById<FrameLayout>(R.id.btnClose)?.setOnClickListener {
            hide()
        }

        // 截屏按钮
        view.findViewById<FrameLayout>(R.id.btnScreenshot)?.setOnClickListener {
            takeScreenshotAndShowPreview()
        }

        // 打断按钮
        view.findViewById<FrameLayout>(R.id.btnInterrupt)?.setOnClickListener {
            mediaManager.stopSpeaking()
        }

        // 初始化状态
        updateUI(view, _uiState.value)

        return view
    }

    /**
     * 发送消息
     */
    private fun sendMessage() {
        val text = _uiState.value.inputText.trim()
        // 允许有待发送的截图时发送
        if (text.isEmpty() && _uiState.value.pendingImageUri == null) return

        Log.i(TAG, "发送消息: $text")

        // 恢复悬浮窗位置
        restoreWindowPosition()

        // 清空输入框
        floatingView?.findViewById<EditText>(R.id.editTextInput)?.text?.clear()

        // 获取待发送的截图
        val pendingImage = _uiState.value.pendingImageUri

        // 添加用户消息到 UI
        val userMessage = FloatingChatMessage(
            id = UUID.randomUUID().toString(),
            sender = Sender.USER,
            content = if (pendingImage != null) "[图片] $text" else text,
            timestamp = System.currentTimeMillis()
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

        // 隐藏截图预览
        floatingView?.findViewById<FrameLayout>(R.id.screenshotPreviewContainer)?.visibility = View.GONE

        scope.launch {
            // 创建工具执行回调
            val toolCallback = object : ResponseGenerator.ToolExecutionCallback {
                override fun onToolStart(toolName: String, arguments: String) {
                    Log.d(TAG, "Tool started: $toolName")
                    _uiState.update { state ->
                        state.copy(typingMessage = "正在调用 $toolName...")
                    }
                    updateFloatingUI()
                }

                override fun onToolResult(toolName: String, result: String, isError: Boolean) {
                    Log.d(TAG, "Tool result: $toolName, error=$isError")
                }
            }

            // 如果有待发送的截图，转换为 base64
            val imageBase64: String? = if (pendingImage != null) {
                convertImageToBase64(pendingImage)
            } else null

            // 调用 ChatCoordinator 处理消息
            // 悬浮窗聊天：跳过情感分析和记忆检索，不保存日志
            val result = chatCoordinator.processUserMessage(
                text = text,
                imageUri = imageBase64,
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
     * 将图片转换为 base64 编码
     */
    private fun convertImageToBase64(imagePath: String): String? {
        return try {
            val file = File(imagePath)
            if (!file.exists()) {
                Log.e(TAG, "图片文件不存在: $imagePath")
                return null
            }

            val bytes = file.readBytes()
            Base64.getEncoder().encodeToString(bytes).also {
                Log.d(TAG, "图片转换为 base64 成功，大小: ${bytes.size} bytes")
            }
        } catch (e: Exception) {
            Log.e(TAG, "图片转换为 base64 失败", e)
            null
        }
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
                        responseText = response.text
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
                        isTyping = false
                    )
                }
                updateFloatingUI()
            }
            is Response.ErrorResponse -> {
                _uiState.update {
                    it.copy(
                        isLoading = false,
                        isTyping = false,
                        error = response.message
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
            view.findViewById<TextView>(R.id.textVoiceHint)?.visibility = View.VISIBLE
            view.findViewById<LinearLayout>(R.id.recordingAnimationContainer)?.visibility = View.GONE
        }

        val text = mediaManager.stopRecording()
        Log.i(TAG, "识别结果: $text")

        if (text.isNotBlank()) {
            // 切换到文本模式并发送
            switchToTextInputMode(text)
            sendMessage()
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
            view.findViewById<ImageView>(R.id.imageVoice)?.setImageResource(R.drawable.ic_keyboard)

            // 显示提示文字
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
            view.findViewById<ImageView>(R.id.imageVoice)?.setImageResource(R.drawable.ic_mic)

            // 如果有识别结果，填充到输入框
            if (text.isNotBlank()) {
                view.findViewById<EditText>(R.id.editTextInput)?.setText(text)
            }
        }
    }

    /**
     * 设置截屏回调（由外部 Activity 调用）
     */
    fun setScreenshotCallback(callback: (Intent, Int) -> Unit) {
        screenshotCallback = callback
    }

    /**
     * 请求截屏权限
     */
    fun requestScreenshotPermission(resultCode: Int, data: Intent) {
        startMediaProjection(resultCode, data)
    }

    /**
     * 截屏并显示预览
     * 使用 MediaProjection API 实现全局截屏
     */
    private fun takeScreenshotAndShowPreview() {
        Log.i(TAG, "开始截屏流程")

        // 使用 MediaProjection API 请求截屏权限
        val intent = mediaProjectionManager?.createScreenCaptureIntent()
        if (intent != null && screenshotCallback != null) {
            // 通过回调让外部 Activity 处理权限请求
            screenshotCallback?.invoke(intent, 0)
        } else {
            // 如果没有回调，使用旧的方式（仅截取当前 Activity）
            takeLocalScreenshot()
        }
    }

    /**
     * 使用 MediaProjection 开始截屏
     */
    private fun startMediaProjection(resultCode: Int, data: Intent) {
        mediaProjection = mediaProjectionManager?.getMediaProjection(resultCode, data)

        if (mediaProjection == null) {
            Log.e(TAG, "无法创建 MediaProjection")
            Toast.makeText(appContext, "截屏权限被拒绝", Toast.LENGTH_SHORT).show()
            return
        }

        // 创建 ImageReader
        imageReader = ImageReader.newInstance(screenWidth, screenHeight, PixelFormat.RGBA_8888, 2)

        // 创建 VirtualDisplay
        virtualDisplay = mediaProjection?.createVirtualDisplay(
            "ScreenCapture",
            screenWidth, screenHeight, screenDensity,
            DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,
            imageReader?.surface,
            null, null
        )

        // 设置 ImageReader 监听
        imageReader?.setOnImageAvailableListener({ reader ->
            val image: Image? = reader.acquireLatestImage()
            if (image != null) {
                val bitmap = imageToBitmap(image)
                image.close()

                if (bitmap != null) {
                    scope.launch {
                        val file = saveScreenshot(bitmap)
                        if (file != null) {
                            withContext(Dispatchers.Main) {
                                stopMediaProjection()
                                showScreenshotPreview(file.absolutePath)
                            }
                        } else {
                            withContext(Dispatchers.Main) {
                                stopMediaProjection()
                                Toast.makeText(appContext, "截图保存失败", Toast.LENGTH_SHORT).show()
                            }
                        }
                    }
                }
            }
        }, null)
    }

    /**
     * 将 Image 转换为 Bitmap
     */
    private fun imageToBitmap(image: Image): Bitmap? {
        return try {
            val planes = image.planes
            val buffer = planes[0].buffer
            val pixelStride = planes[0].pixelStride
            val rowStride = planes[0].rowStride
            val rowPadding = rowStride - pixelStride * screenWidth

            // 创建包含 padding 的 bitmap
            val bitmap = Bitmap.createBitmap(
                screenWidth + rowPadding / pixelStride,
                screenHeight, Bitmap.Config.ARGB_8888
            )
            bitmap.copyPixelsFromBuffer(buffer)

            // 裁剪掉 padding
            val finalBitmap = Bitmap.createBitmap(bitmap, 0, 0, screenWidth, screenHeight)
            bitmap.recycle()
            finalBitmap
        } catch (e: Exception) {
            Log.e(TAG, "Image 转 Bitmap 失败", e)
            null
        }
    }

    /**
     * 停止 MediaProjection
     */
    private fun stopMediaProjection() {
        virtualDisplay?.release()
        virtualDisplay = null
        imageReader?.setOnImageAvailableListener(null, null)
        imageReader = null
        mediaProjection?.stop()
        mediaProjection = null
    }

    /**
     * 本地截屏（仅截取当前 Activity，作为备选方案）
     */
    private fun takeLocalScreenshot() {
        isScreenshotMode = true
        floatingView?.visibility = View.INVISIBLE

        scope.launch {
            delay(150)

            try {
                val bitmap = captureActivityScreen()
                if (bitmap != null) {
                    val file = saveScreenshot(bitmap)
                    withContext(Dispatchers.Main) {
                        floatingView?.visibility = View.VISIBLE
                        isScreenshotMode = false
                        if (file != null) {
                            showScreenshotPreview(file.absolutePath)
                        } else {
                            Toast.makeText(appContext, "截图保存失败", Toast.LENGTH_SHORT).show()
                        }
                    }
                } else {
                    withContext(Dispatchers.Main) {
                        floatingView?.visibility = View.VISIBLE
                        isScreenshotMode = false
                        Toast.makeText(appContext, "截图失败", Toast.LENGTH_SHORT).show()
                    }
                }
            } catch (e: Exception) {
                Log.e(TAG, "截屏失败", e)
                withContext(Dispatchers.Main) {
                    floatingView?.visibility = View.VISIBLE
                    isScreenshotMode = false
                    Toast.makeText(appContext, "截屏失败: ${e.message}", Toast.LENGTH_SHORT).show()
                }
            }
        }
    }

    /**
     * 显示截图预览
     */
    private fun showScreenshotPreview(imagePath: String) {
        Log.i(TAG, "显示截图预览: $imagePath")

        // 更新状态
        _uiState.update {
            it.copy(pendingImageUri = imagePath)
        }

        // 显示预览图片
        floatingView?.let { view ->
            val previewContainer = view.findViewById<View>(R.id.screenshotPreviewContainer)
            val previewImage = view.findViewById<ImageView>(R.id.imageScreenshotPreview)

            if (previewContainer != null && previewImage != null) {
                // 加载图片预览
                val file = File(imagePath)
                if (file.exists()) {
                    previewImage.load(file) {
                        placeholder(R.drawable.default_avatar)
                        error(R.drawable.default_avatar)
                    }
                }
                previewContainer.visibility = View.VISIBLE
            }

            // 设置取消截图按钮
            view.findViewById<View>(R.id.btnCancelScreenshot)?.setOnClickListener {
                cancelScreenshot()
            }
        }

        // 更新发送按钮状态
        updateSendButtonState()
    }

    /**
     * 取消截图
     */
    private fun cancelScreenshot() {
        Log.i(TAG, "取消截图")

        _uiState.update {
            it.copy(pendingImageUri = null)
        }

        floatingView?.findViewById<FrameLayout>(R.id.screenshotPreviewContainer)?.visibility = View.GONE
    }

    /**
     * 截取 Activity 屏幕
     * 使用 DecorView 的 DrawingCache 方式
     */
    private fun captureActivityScreen(): Bitmap? {
        return try {
            // 获取当前 Activity
            val activity = getCurrentActivity()
            if (activity == null) {
                Log.w(TAG, "无法获取当前 Activity")
                return null
            }

            val decorView = activity.window.decorView
            decorView.isDrawingCacheEnabled = true
            decorView.buildDrawingCache()

            val width = decorView.width
            val height = decorView.height

            if (width <= 0 || height <= 0) {
                Log.w(TAG, "DecorView 尺寸无效: width=$width, height=$height")
                return null
            }

            // 从 DrawingCache 获取 Bitmap
            val bitmap = Bitmap.createBitmap(decorView.drawingCache)
            decorView.isDrawingCacheEnabled = false
            decorView.destroyDrawingCache()

            Log.i(TAG, "截屏成功: ${bitmap.width}x${bitmap.height}")
            bitmap
        } catch (e: Exception) {
            Log.e(TAG, "截取 Activity 屏幕失败", e)
            null
        }
    }

    /**
     * 获取当前 Activity
     */
    private fun getCurrentActivity(): android.app.Activity? {
        return try {
            val activityThread = Class.forName("android.app.ActivityThread")
            val currentActivityThread = activityThread.getMethod("currentActivityThread").invoke(null)
            val mActivities = activityThread.getDeclaredField("mActivities")
            mActivities.isAccessible = true
            @Suppress("UNCHECKED_CAST")
            val activities = mActivities.get(currentActivityThread) as? Map<Any, Any>
            val firstActivity = activities?.values?.firstOrNull()
            if (firstActivity != null) {
                val activityField = firstActivity.javaClass.getDeclaredField("activity")
                activityField.isAccessible = true
                activityField.get(firstActivity) as? android.app.Activity
            } else null
        } catch (e: Exception) {
            Log.w(TAG, "无法获取当前 Activity", e)
            null
        }
    }

    /**
     * 保存截图到临时文件
     */
    private fun saveScreenshot(bitmap: Bitmap): File? {
        return try {
            val dateFormat = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.getDefault())
            val fileName = "screenshot_${dateFormat.format(Date())}.png"
            val cacheDir = File(appContext.cacheDir, "screenshots")
            if (!cacheDir.exists()) {
                cacheDir.mkdirs()
            }
            val file = File(cacheDir, fileName)

            FileOutputStream(file).use { out ->
                bitmap.compress(Bitmap.CompressFormat.PNG, 100, out)
            }

            // 扫描文件使其可见
            MediaScannerConnection.scanFile(
                appContext,
                arrayOf(file.absolutePath),
                arrayOf("image/png"),
                null
            )

            file
        } catch (e: Exception) {
            Log.e(TAG, "保存截图失败", e)
            null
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
        // 状态文字
        val textStatus = view.findViewById<TextView>(R.id.textStatus)
        textStatus?.text = when {
            state.isTyping -> state.typingMessage
            state.isSpeaking -> "正在播放..."
            state.isRecording -> "正在聆听..."
            else -> "准备就绪"
        }

        // 响应文本
        val textResponse = view.findViewById<TextView>(R.id.textResponse)
        val lastBotMessage = state.messages.lastOrNull { it.sender == Sender.BOT }
        textResponse?.text = lastBotMessage?.content ?: ""
        textResponse?.isVisible = lastBotMessage != null

        // 输入框
        val editTextInput = view.findViewById<EditText>(R.id.editTextInput)
        if (!state.isRecording && state.inputText.isNotEmpty()) {
            editTextInput?.setText(state.inputText)
        }

        // 发送按钮状态
        updateSendButtonState()

        // TTS 按钮
        val btnSpeaker = view.findViewById<ImageView>(R.id.imageSpeaker)
        btnSpeaker?.setImageResource(
            if (state.ttsEnabled && !state.isSpeaking) R.drawable.ic_speaker
            else R.drawable.ic_speaker_off
        )

        // 打断按钮
        view.findViewById<FrameLayout>(R.id.btnInterrupt)?.isVisible = state.isSpeaking

        // 语音/键盘按钮图标 - 根据当前模式显示
        val imageVoice = view.findViewById<ImageView>(R.id.imageVoice)
        if (isVoiceInputMode) {
            imageVoice?.setImageResource(R.drawable.ic_keyboard)
        } else {
            imageVoice?.setImageResource(R.drawable.ic_mic)
        }

        // 加载指示器
        val progressLoading = view.findViewById<View>(R.id.progressLoading)
        progressLoading?.isVisible = state.isLoading

        // 错误处理
        state.error?.let { error ->
            textResponse?.text = "错误: $error"
            textResponse?.isVisible = true
            _uiState.update { it.copy(error = null) }
        }
    }

    /**
     * 更新发送按钮状态
     */
    private fun updateSendButtonState() {
        floatingView?.let { view ->
            val hasText = _uiState.value.inputText.isNotBlank()
            val hasPendingImage = _uiState.value.pendingImageUri != null
            val canSend = hasText || hasPendingImage
            val btnSend = view.findViewById<FrameLayout>(R.id.btnSend)
            btnSend?.isEnabled = canSend
            btnSend?.alpha = if (canSend) 1f else 0.5f
        }
    }

    /**
     * 入场动画
     */
    private fun animateEnter() {
        floatingView?.let { view ->
            view.translationY = 200f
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
     * 退出动画
     */
    private fun animateExit(onEnd: () -> Unit) {
        floatingView?.let { view ->
            view.animate()
                .translationY(200f)
                .alpha(0f)
                .setDuration(200)
                .setInterpolator(android.view.animation.AccelerateInterpolator(1.5f))
                .withEndAction(onEnd)
                .start()
        } ?: onEnd()
    }
}
