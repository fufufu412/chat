package com.example.chat.ui.wakeword

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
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
import com.example.chat.infra.androidtool.AndroidToolCenter
import com.example.chat.infra.androidtool.DangerousOperation
import com.example.chat.infra.storage.PreferencesStorage
import com.example.chat.infra.storage.SecureStorage
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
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
        if (text.isEmpty()) return

        Log.i(TAG, "发送消息: $text")

        // 清空输入框
        floatingView?.findViewById<EditText>(R.id.editTextInput)?.text?.clear()

        // 添加用户消息到 UI
        val userMessage = FloatingChatMessage(
            id = UUID.randomUUID().toString(),
            sender = Sender.USER,
            content = text,
            timestamp = System.currentTimeMillis()
        )
        _uiState.update {
            it.copy(
                messages = it.messages + userMessage,
                isLoading = true,
                isTyping = true,
                typingMessage = "思考中...",
                inputText = ""
            )
        }
        updateFloatingUI()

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

            // 调用 ChatCoordinator 处理消息
            // 悬浮窗聊天：跳过情感分析和记忆检索，不保存日志
            val result = chatCoordinator.processUserMessage(
                text = text,
                imageUri = null,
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
            val canSend = hasText
            val btnSend = view.findViewById<FrameLayout>(R.id.btnSend)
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
}
