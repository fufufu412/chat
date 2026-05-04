package com.example.chat.infra.service

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.PixelFormat
import android.media.AudioFormat as AndroidAudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.os.Binder
import android.os.Build
import android.os.IBinder
import android.util.Log
import android.view.Gravity
import android.view.LayoutInflater
import android.view.View
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.TextView
import androidx.core.app.NotificationCompat
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.ProcessLifecycleOwner
import com.example.chat.R
import com.example.chat.core.role.RoleManager
import com.example.chat.core.wakeword.WakeWordConfig
import com.example.chat.core.wakeword.WakeWordState
import com.example.chat.infra.realtime.*
import com.example.chat.infra.wakeword.WakeWordService
import com.example.chat.ui.chat.ChatActivity
import com.example.chat.infra.storage.SecureStorage
import com.google.gson.Gson
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.concurrent.atomic.AtomicBoolean
import javax.inject.Inject

/**
 * 语音助手悬浮窗服务
 *
 * 功能：
 * 1. 后台监听唤醒词（只在应用进入后台时）
 * 2. 唤醒后显示悬浮窗
 * 3. 在悬浮窗中进行实时语音对话
 *
 * 关键点：
 * - 使用 startForegroundService() 启动后，必须在 5 秒内调用 startForeground()
 * - 否则系统会认为服务启动失败，导致 ANR 或崩溃
 */
@AndroidEntryPoint
class VoiceAssistantService : Service() {

    companion object {
        const val TAG = "VoiceAssistantService"

        const val CHANNEL_ID = "voice_assistant_service"
        const val NOTIFICATION_ID = 10003

        const val ACTION_START = "com.example.chat.action.START_VOICE_ASSISTANT"
        const val ACTION_STOP = "com.example.chat.action.STOP_VOICE_ASSISTANT"
        const val ACTION_HIDE_FLOATING = "com.example.chat.action.HIDE_FLOATING"

        const val EXTRA_WAKE_WORD_CONFIG = "wake_word_config"

        // 录音参数
        private const val SAMPLE_RATE = 16000
        private const val CHANNEL_CONFIG = AndroidAudioFormat.CHANNEL_IN_MONO
        private const val AUDIO_FORMAT = AndroidAudioFormat.ENCODING_PCM_16BIT

        fun start(context: Context) {
            val intent = Intent(context, VoiceAssistantService::class.java).apply {
                action = ACTION_START
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                context.startForegroundService(intent)
            } else {
                context.startService(intent)
            }
        }

        fun stop(context: Context) {
            val intent = Intent(context, VoiceAssistantService::class.java).apply {
                action = ACTION_STOP
            }
            context.startService(intent)
        }

        fun hideFloating(context: Context) {
            val intent = Intent(context, VoiceAssistantService::class.java).apply {
                action = ACTION_HIDE_FLOATING
            }
            context.startService(intent)
        }
    }

    @Inject
    lateinit var wakeWordService: WakeWordService

    @Inject
    lateinit var realtimeVoiceService: RealtimeVoiceService

    @Inject
    lateinit var roleManager: RoleManager

    @Inject
    lateinit var secureStorage: SecureStorage

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main)

    private var windowManager: WindowManager? = null
    private var floatingView: View? = null
    private var currentConfig: WakeWordConfig? = null

    private var audioRecord: AudioRecord? = null
    private var recordingJob: Job? = null

    // 悬浮窗是否显示
    private val _isFloatingVisible = MutableStateFlow(false)
    val isFloatingVisible: StateFlow<Boolean> = _isFloatingVisible.asStateFlow()

    // 应用是否在前台（线程安全）
    private val isAppInForeground = AtomicBoolean(true)

    // 服务是否已准备好启动检测（线程安全）
    private val isReadyToDetect = AtomicBoolean(false)

    // 是否正在运行唤醒词检测（线程安全）
    private val isDetecting = AtomicBoolean(false)

    // 生命周期观察者
    private val lifecycleObserver = object : DefaultLifecycleObserver {
        override fun onStop(owner: LifecycleOwner) {
            Log.i(TAG, "应用进入后台")
            isAppInForeground.set(false)

            // 应用进入后台时，开始唤醒词检测
            if (isReadyToDetect.get() && !isDetecting.get()) {
                Log.i(TAG, "开始唤醒词检测")
                startWakeWordDetection()
            }
        }

        override fun onStart(owner: LifecycleOwner) {
            Log.i(TAG, "应用进入前台")
            isAppInForeground.set(true)

            // 应用回到前台时，停止唤醒词检测
            if (isDetecting.get()) {
                Log.i(TAG, "停止唤醒词检测")
                stopWakeWordDetection()
            }

            // 隐藏悬浮窗
            if (_isFloatingVisible.value) {
                hideFloatingWindow()
                realtimeVoiceService.disconnect()
            }
        }
    }

    override fun onCreate() {
        super.onCreate()
        Log.i(TAG, "onCreate: 服务创建")

        // 初始化时检查应用是否在前台
        isAppInForeground.set(
            ProcessLifecycleOwner.get().lifecycle.currentState.isAtLeast(
                androidx.lifecycle.Lifecycle.State.STARTED
            )
        )
        Log.i(TAG, "初始状态: isAppInForeground=${isAppInForeground.get()}")

        createNotificationChannel()
        observeWakeWordState()
        observeRealtimeState()

        // 注册生命周期观察者
        ProcessLifecycleOwner.get().lifecycle.addObserver(lifecycleObserver)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        Log.i(TAG, "onStartCommand: action=${intent?.action}, isAppInForeground=${isAppInForeground.get()}")

        when (intent?.action) {
            ACTION_START -> {
                Log.i(TAG, "ACTION_START: 准备启动语音助手")

                // 关键：必须在 5 秒内调用 startForeground()，否则会 ANR
                // 无论应用在前台还是后台，都要立即调用
                startForegroundWithNotification()

                isReadyToDetect.set(true)

                // 只有在应用已经在后台时才启动检测
                if (!isAppInForeground.get()) {
                    Log.i(TAG, "应用已在后台，立即开始唤醒词检测")
                    startWakeWordDetection()
                } else {
                    Log.i(TAG, "应用在前台，等待进入后台后开始检测")
                }
            }
            ACTION_STOP -> {
                Log.i(TAG, "ACTION_STOP: 停止语音助手")
                isReadyToDetect.set(false)
                stopWakeWordDetection()
                hideFloatingWindow()
                realtimeVoiceService.disconnect()
                stopForeground(STOP_FOREGROUND_REMOVE)
                stopSelf()
            }
            ACTION_HIDE_FLOATING -> {
                hideFloatingWindow()
                realtimeVoiceService.disconnect()
            }
            else -> {
                // 从外部启动并指定唤醒词配置
                val configJson = intent?.getStringExtra(EXTRA_WAKE_WORD_CONFIG)
                if (configJson != null) {
                    val config = Gson().fromJson(configJson, WakeWordConfig::class.java)
                    showFloatingWindow(config)
                }
            }
        }
        return START_STICKY
    }

    override fun onBind(intent: Intent?): IBinder? = VoiceAssistantBinder()

    inner class VoiceAssistantBinder : Binder() {
        fun getService(): VoiceAssistantService = this@VoiceAssistantService
    }

    override fun onDestroy() {
        Log.i(TAG, "onDestroy: 服务销毁")
        ProcessLifecycleOwner.get().lifecycle.removeObserver(lifecycleObserver)
        serviceScope.cancel()
        hideFloatingWindow()
        stopWakeWordDetection()
        wakeWordService.release()
        realtimeVoiceService.release()
        super.onDestroy()
    }

    /**
     * 启动前台服务（带通知）
     * 必须在 startForegroundService() 后 5 秒内调用
     */
    private fun startForegroundWithNotification() {
        val notification = createNotification()

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            // Android 14+: 使用 MICROPHONE 类型
            startForeground(
                NOTIFICATION_ID,
                notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
            )
        } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            // Android 10+: 需要指定类型
            @Suppress("DEPRECATION")
            startForeground(
                NOTIFICATION_ID,
                notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
            )
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }
        Log.i(TAG, "前台服务已启动")
    }

    /**
     * 启动唤醒词检测
     */
    private fun startWakeWordDetection() {
        if (isDetecting.get()) {
            Log.w(TAG, "唤醒词检测已在运行")
            return
        }

        isDetecting.set(true)
        serviceScope.launch {
            Log.i(TAG, "开始唤醒词检测")
            val result = wakeWordService.startDetection()
            Log.i(TAG, "唤醒词检测结果: $result")
            if (result.isFailure) {
                isDetecting.set(false)
                Log.e(TAG, "唤醒词检测启动失败", result.exceptionOrNull())
            }
        }
    }

    /**
     * 停止唤醒词检测
     */
    private fun stopWakeWordDetection() {
        if (!isDetecting.get()) {
            return
        }
        Log.i(TAG, "停止唤醒词检测")
        wakeWordService.stopDetection()
        isDetecting.set(false)
    }

    /**
     * 创建通知渠道
     */
    private fun createNotificationChannel() {
        val channel = NotificationChannel(
            CHANNEL_ID,
            "语音助手服务",
            NotificationManager.IMPORTANCE_LOW
        ).apply {
            description = "后台监听语音唤醒词"
            setShowBadge(false)
        }
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(channel)
    }

    /**
     * 创建前台通知
     */
    private fun createNotification(): Notification {
        val pendingIntent = PendingIntent.getActivity(
            this,
            0,
            Intent(this, ChatActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )

        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle("语音助手已开启")
            .setContentText("说出唤醒词即可开始对话")
            .setSmallIcon(R.drawable.ic_mic)
            .setContentIntent(pendingIntent)
            .setOngoing(true)
            .build()
    }

    /**
     * 监听唤醒词状态
     */
    private fun observeWakeWordState() {
        serviceScope.launch {
            wakeWordService.state.collect { state ->
                Log.d(TAG, "唤醒词状态: $state")
                when (state) {
                    is WakeWordState.Detected -> {
                        // 检测到唤醒词，显示悬浮窗并开始对话
                        Log.i(TAG, "检测到唤醒词: ${state.config.keyword}")
                        showFloatingWindow(state.config)
                        startRealtimeVoice(state.config)
                    }
                    is WakeWordState.Error -> {
                        Log.e(TAG, "唤醒词错误: ${state.message}")
                        updateFloatingError(state.message)
                    }
                    else -> {}
                }
            }
        }
    }

    /**
     * 监听实时语音状态
     */
    private fun observeRealtimeState() {
        serviceScope.launch {
            realtimeVoiceService.state.collect { state ->
                updateFloatingState(state)
            }
        }

        serviceScope.launch {
            realtimeVoiceService.asrText.collect { text ->
                updateFloatingASRText(text)
            }
        }

        serviceScope.launch {
            realtimeVoiceService.chatText.collect { text ->
                updateFloatingChatText(text)
            }
        }
    }

    /**
     * 显示悬浮窗
     */
    private fun showFloatingWindow(config: WakeWordConfig) {
        if (_isFloatingVisible.value) return

        windowManager = getSystemService(WindowManager::class.java)

        val layoutParams = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
            } else {
                WindowManager.LayoutParams.TYPE_PHONE
            },
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
            y = 100 // 距离顶部 100px
        }

        floatingView = createFloatingView(config)
        windowManager?.addView(floatingView, layoutParams)

        _isFloatingVisible.value = true
        currentConfig = config
    }

    /**
     * 创建悬浮窗视图
     */
    private fun createFloatingView(config: WakeWordConfig): View {
        val inflater = LayoutInflater.from(this)
        val view = inflater.inflate(R.layout.floating_voice_assistant, null)

        // 设置角色信息
        view.findViewById<TextView>(R.id.textRoleName)?.text = config.roleName

        // 设置关闭按钮
        view.findViewById<ImageView>(R.id.btnClose)?.setOnClickListener {
            hideFloatingWindow()
            realtimeVoiceService.disconnect()
        }

        // 设置打断按钮
        view.findViewById<ImageView>(R.id.fabInterrupt)?.setOnClickListener {
            realtimeVoiceService.interrupt()
        }

        return view
    }

    /**
     * 隐藏悬浮窗
     */
    private fun hideFloatingWindow() {
        if (!_isFloatingVisible.value) return

        floatingView?.let {
            windowManager?.removeViewImmediate(it)
        }
        floatingView = null
        _isFloatingVisible.value = false

        stopRecording()
    }

    /**
     * 启动实时语音对话
     */
    private fun startRealtimeVoice(config: WakeWordConfig) {
        serviceScope.launch {
            // 获取角色信息
            val role = roleManager.getRole(config.roleId)
            if (role == null) {
                updateFloatingError("角色不存在")
                return@launch
            }

            // 配置实时语音
            val voiceConfig = RealtimeVoiceConfig(
                modelId = "doubao-realtime-voice-v1",
                voiceId = config.voiceId,
                systemPrompt = role.promptTemplate,
                vadMode = "server_vad"
            )

            // 连接 WebSocket
            val result = realtimeVoiceService.connect(voiceConfig)
            if (result.isFailure) {
                updateFloatingError(result.exceptionOrNull()?.message ?: "连接失败")
                return@launch
            }

            // 开始录音并发送
            startRecordingAndSend()
        }
    }

    /**
     * 开始录音并发送音频流
     */
    private fun startRecordingAndSend() {
        val bufferSize = AudioRecord.getMinBufferSize(SAMPLE_RATE, CHANNEL_CONFIG, AUDIO_FORMAT)
        val actualBufferSize = bufferSize * 2

        audioRecord = AudioRecord(
            MediaRecorder.AudioSource.MIC,
            SAMPLE_RATE,
            CHANNEL_CONFIG,
            AUDIO_FORMAT,
            actualBufferSize
        )

        if (audioRecord?.state != AudioRecord.STATE_INITIALIZED) {
            return
        }

        audioRecord?.startRecording()

        recordingJob = serviceScope.launch(Dispatchers.IO) {
            val buffer = ByteArray(actualBufferSize)

            while (isActive && audioRecord?.recordingState == AudioRecord.RECORDSTATE_RECORDING) {
                val readCount = audioRecord?.read(buffer, 0, buffer.size) ?: -1
                if (readCount > 0) {
                    realtimeVoiceService.sendAudio(buffer.copyOf(readCount))
                }
            }
        }
    }

    /**
     * 停止录音
     */
    private fun stopRecording() {
        recordingJob?.cancel()
        recordingJob = null

        audioRecord?.stop()
        audioRecord?.release()
        audioRecord = null
    }

    // ==================== 悬浮窗更新方法 ====================

    private fun updateFloatingState(state: RealtimeState) {
        floatingView?.let { view ->
            val statusText = view.findViewById<TextView>(R.id.textStatus)
            val waveView = view.findViewById<FrameLayout>(R.id.waveContainer)
            val interruptBtn = view.findViewById<ImageView>(R.id.fabInterrupt)

            when (state) {
                RealtimeState.Connected -> {
                    statusText?.text = "正在听您说话..."
                    interruptBtn?.visibility = View.GONE
                }
                RealtimeState.UserSpeaking -> {
                    statusText?.text = "正在听您说话..."
                    waveView?.visibility = View.VISIBLE
                }
                RealtimeState.AssistantSpeaking -> {
                    statusText?.text = "正在回复..."
                    interruptBtn?.visibility = View.VISIBLE
                }
                is RealtimeState.Error -> {
                    statusText?.text = "错误: ${state.message}"
                }
                else -> {}
            }
        }
    }

    private fun updateFloatingASRText(text: String) {
        floatingView?.findViewById<TextView>(R.id.textUserInput)?.text = text
    }

    private fun updateFloatingChatText(text: String) {
        floatingView?.let { view ->
            val replyText = view.findViewById<TextView>(R.id.textAssistantReply)
            replyText?.text = text
            replyText?.visibility = if (text.isNotEmpty()) View.VISIBLE else View.GONE
        }
    }

    private fun updateFloatingError(message: String) {
        floatingView?.findViewById<TextView>(R.id.textStatus)?.text = "错误: $message"
    }
}
