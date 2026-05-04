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
import android.widget.LinearLayout
import android.widget.TextView
import androidx.cardview.widget.CardView
import androidx.core.app.NotificationCompat
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.ProcessLifecycleOwner
import com.example.chat.R
import com.example.chat.core.role.RoleManager
import com.example.chat.core.wakeword.WakeWordConfig
import com.example.chat.core.wakeword.WakeWordState
import com.example.chat.infra.realtime.*
import com.example.chat.infra.wakeword.SherpaWakeWordService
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
 * 核心架构：
 * - 统一管理 AudioRecord（只有一个录音实例）
 * - 音频数据分发给：唤醒词检测 + 实时语音发送
 * - 后台运行时进行唤醒词检测
 * - 前台运行时停止检测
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
            context.startForegroundService(intent)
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
    lateinit var wakeWordService: SherpaWakeWordService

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

    // 统一的 AudioRecord
    private var audioRecord: AudioRecord? = null
    private var recordingJob: Job? = null

    // 悬浮窗是否显示
    private val _isFloatingVisible = MutableStateFlow(false)
    val isFloatingVisible: StateFlow<Boolean> = _isFloatingVisible.asStateFlow()

    // 应用是否在前台
    private val isAppInForeground = AtomicBoolean(true)

    // 服务是否已准备好
    private val isReadyToDetect = AtomicBoolean(false)

    // 是否正在录音
    private val isRecording = AtomicBoolean(false)

    // 是否在对话中（悬浮窗显示时）
    private val isInConversation = AtomicBoolean(false)

    // 生命周期观察者
    private val lifecycleObserver = object : DefaultLifecycleObserver {
        override fun onStop(owner: LifecycleOwner) {
            Log.i(TAG, "应用进入后台")
            isAppInForeground.set(false)

            // 后台时开始唤醒词检测
            if (isReadyToDetect.get() && !isInConversation.get()) {
                startWakeWordDetection()
            }
        }

        override fun onStart(owner: LifecycleOwner) {
            Log.i(TAG, "应用进入前台")
            isAppInForeground.set(true)

            // 前台时停止唤醒词检测
            if (!isInConversation.get()) {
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

        isAppInForeground.set(
            ProcessLifecycleOwner.get().lifecycle.currentState.isAtLeast(
                androidx.lifecycle.Lifecycle.State.STARTED
            )
        )

        createNotificationChannel()
        observeWakeWordState()
        observeRealtimeState()

        ProcessLifecycleOwner.get().lifecycle.addObserver(lifecycleObserver)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        Log.i(TAG, "onStartCommand: action=${intent?.action}")

        when (intent?.action) {
            ACTION_START -> {
                // 必须立即调用 startForeground()
                startForegroundWithNotification()

                isReadyToDetect.set(true)

                // 初始化唤醒词检测器
                serviceScope.launch {
                    wakeWordService.startDetection()
                }

                // 后台时开始检测
                if (!isAppInForeground.get()) {
                    startWakeWordDetection()
                }
            }
            ACTION_STOP -> {
                isReadyToDetect.set(false)
                stopRecording()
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
                val configJson = intent?.getStringExtra(EXTRA_WAKE_WORD_CONFIG)
                if (configJson != null) {
                    val config = Gson().fromJson(configJson, WakeWordConfig::class.java)
                    showFloatingWindow(config)
                    startRealtimeVoice(config)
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
        stopRecording()
        wakeWordService.release()
        realtimeVoiceService.release()
        super.onDestroy()
    }

    private fun startForegroundWithNotification() {
        val notification = createNotification()

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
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
        if (isRecording.get()) {
            Log.w(TAG, "录音已在运行")
            return
        }

        Log.i(TAG, "开始唤醒词检测录音")
        startUnifiedRecording(forWakeWord = true)
    }

    /**
     * 停止唤醒词检测
     */
    private fun stopWakeWordDetection() {
        Log.i(TAG, "停止唤醒词检测")
        wakeWordService.stopDetection()
        if (!isInConversation.get()) {
            stopRecording()
        }
    }

    /**
     * 统一录音入口
     * @param forWakeWord 是否用于唤醒词检测
     */
    private fun startUnifiedRecording(forWakeWord: Boolean = false) {
        if (isRecording.get()) {
            Log.w(TAG, "录音已在运行")
            return
        }

        val bufferSize = AudioRecord.getMinBufferSize(SAMPLE_RATE, CHANNEL_CONFIG, AUDIO_FORMAT)
        val actualBufferSize = maxOf(bufferSize * 2, 1024)

        try {
            audioRecord = AudioRecord(
                MediaRecorder.AudioSource.MIC,
                SAMPLE_RATE,
                CHANNEL_CONFIG,
                AUDIO_FORMAT,
                actualBufferSize
            )

            if (audioRecord?.state != AudioRecord.STATE_INITIALIZED) {
                Log.e(TAG, "AudioRecord 初始化失败")
                return
            }

            audioRecord?.startRecording()
            isRecording.set(true)

            Log.i(TAG, "AudioRecord 开始录音")

            recordingJob = serviceScope.launch(Dispatchers.IO) {
                val buffer = ShortArray(actualBufferSize / 2)
                var sendCount = 0
                var feedCount = 0
                Log.i(TAG, "录音循环开始, isInConversation=${isInConversation.get()}")

                while (isActive && audioRecord?.recordingState == AudioRecord.RECORDSTATE_RECORDING) {
                    val readCount = audioRecord?.read(buffer, 0, buffer.size) ?: -1

                    if (readCount > 0) {
                        // 1. 喂给唤醒词检测（如果不在对话中且在后台）
                        val shouldFeedWakeWord = !isInConversation.get() && !isAppInForeground.get()
                        if (shouldFeedWakeWord) {
                            wakeWordService.feedAudio(buffer, readCount)
                            feedCount++
                            if (feedCount % 100 == 0) {
                                Log.d(TAG, "已喂入唤醒词检测: $feedCount 次")
                            }
                        }

                        // 2. 发送给实时语音服务（如果在对话中）
                        if (isInConversation.get()) {
                            val byteBuffer = ByteArray(readCount * 2)
                            for (i in 0 until readCount) {
                                byteBuffer[i * 2] = (buffer[i].toInt() and 0xFF).toByte()
                                byteBuffer[i * 2 + 1] = (buffer[i].toInt() shr 8).toByte()
                            }
                            realtimeVoiceService.sendAudio(byteBuffer)
                            sendCount++
                            if (sendCount % 50 == 0) {
                                Log.d(TAG, "已发送音频包: $sendCount")
                            }
                        }
                    }
                }

                Log.i(TAG, "录音循环结束, isActive=$isActive, recordingState=${audioRecord?.recordingState}")
            }
        } catch (e: SecurityException) {
            Log.e(TAG, "缺少录音权限", e)
        } catch (e: Exception) {
            Log.e(TAG, "录音启动失败", e)
        }
    }

    /**
     * 停止录音
     */
    private fun stopRecording() {
        if (!isRecording.get()) return

        Log.i(TAG, "停止录音")
        recordingJob?.cancel()
        recordingJob = null

        audioRecord?.stop()
        audioRecord?.release()
        audioRecord = null

        isRecording.set(false)
    }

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

    private fun observeWakeWordState() {
        serviceScope.launch {
            wakeWordService.state.collect { state ->
                Log.d(TAG, "唤醒词状态: $state")
                when (state) {
                    is WakeWordState.Detected -> {
                        Log.i(TAG, "检测到唤醒词: ${state.config.keyword}")

                        // 停止唤醒词检测，进入对话模式
                        wakeWordService.stopDetection()

                        // 显示悬浮窗并开始对话
                        showFloatingWindow(state.config)
                        startRealtimeVoice(state.config)
                    }
                    is WakeWordState.Error -> {
                        Log.e(TAG, "唤醒词错误: ${state.message}")
                    }
                    else -> {}
                }
            }
        }
    }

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

    private fun showFloatingWindow(config: WakeWordConfig) {
        if (_isFloatingVisible.value) return

        windowManager = getSystemService(WindowManager::class.java)

        // 小圆形悬浮球，居中显示
        val layoutParams = WindowManager.LayoutParams(
            100,  // 宽度 100dp
            100,  // 高度 100dp
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
            } else {
                WindowManager.LayoutParams.TYPE_PHONE
            },
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT
        ).apply {
            // 居中显示
            gravity = Gravity.CENTER
        }

        floatingView = createFloatingView(config)
        windowManager?.addView(floatingView, layoutParams)

        _isFloatingVisible.value = true
        currentConfig = config
        isInConversation.set(true)

        // 立即展开面板
        expandFloatingPanel()
    }

    private fun createFloatingView(config: WakeWordConfig): View {
        val inflater = LayoutInflater.from(this)
        val view = inflater.inflate(R.layout.floating_voice_assistant, null)

        // 设置标题
        view.findViewById<TextView>(R.id.textTitle)?.text = "MIKU"
        view.findViewById<TextView>(R.id.textStatus)?.text = "正在连接..."

        // 悬浮球点击展开/收起
        view.findViewById<FrameLayout>(R.id.orbContainer)?.setOnClickListener {
            toggleFloatingPanel()
        }

        // 关闭按钮
        view.findViewById<FrameLayout>(R.id.btnClose)?.setOnClickListener {
            hideFloatingWindow()
            realtimeVoiceService.disconnect()
        }

        // 打断按钮
        view.findViewById<FrameLayout>(R.id.btnInterrupt)?.setOnClickListener {
            realtimeVoiceService.interrupt()
        }

        // 初始化波形视图状态
        view.findViewById<com.example.chat.ui.widget.MikuWaveView>(R.id.waveView)?.apply {
            setState(com.example.chat.ui.widget.MikuWaveView.WaveState.IDLE)
        }

        // 初始化悬浮球状态
        view.findViewById<com.example.chat.ui.widget.MikuOrbView>(R.id.orbView)?.apply {
            setState(com.example.chat.ui.widget.MikuOrbView.OrbState.IDLE)
        }

        return view
    }

    private var isPanelExpanded = false

    private fun toggleFloatingPanel() {
        if (isPanelExpanded) {
            collapseFloatingPanel()
        } else {
            expandFloatingPanel()
        }
    }

    private fun expandFloatingPanel() {
        floatingView?.let { view ->
            isPanelExpanded = true

            // 更新窗口大小
            val newParams = WindowManager.LayoutParams(
                300,  // 展开宽度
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
                gravity = Gravity.CENTER
            }

            windowManager?.updateViewLayout(view, newParams)

            // 显示卡片面板
            view.findViewById<androidx.cardview.widget.CardView>(R.id.cardPanel)?.visibility = View.VISIBLE
            view.findViewById<FrameLayout>(R.id.orbContainer)?.visibility = View.GONE

            // 动画效果
            view.findViewById<androidx.cardview.widget.CardView>(R.id.cardPanel)?.apply {
                animate()
                    .scaleX(1f)
                    .scaleY(1f)
                    .alpha(1f)
                    .setDuration(200)
                    .start()
            }
        }
    }

    private fun collapseFloatingPanel() {
        floatingView?.let { view ->
            isPanelExpanded = false

            // 更新窗口大小
            val newParams = WindowManager.LayoutParams(
                100,
                100,
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
                } else {
                    WindowManager.LayoutParams.TYPE_PHONE
                },
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                    WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
                PixelFormat.TRANSLUCENT
            ).apply {
                gravity = Gravity.CENTER
            }

            // 隐藏卡片面板
            view.findViewById<androidx.cardview.widget.CardView>(R.id.cardPanel)?.visibility = View.GONE
            view.findViewById<FrameLayout>(R.id.orbContainer)?.visibility = View.VISIBLE

            windowManager?.updateViewLayout(view, newParams)
        }
    }

    private fun hideFloatingWindow() {
        if (!_isFloatingVisible.value) return

        floatingView?.let {
            windowManager?.removeViewImmediate(it)
        }
        floatingView = null
        _isFloatingVisible.value = false
        isInConversation.set(false)

        // 对话结束后，如果在后台，重新开始唤醒词检测
        if (!isAppInForeground.get() && isReadyToDetect.get()) {
            serviceScope.launch {
                wakeWordService.startDetection()
                startUnifiedRecording(forWakeWord = true)
            }
        }
    }

    private fun startRealtimeVoice(config: WakeWordConfig) {
        Log.i(TAG, "startRealtimeVoice: 开始实时语音对话")
        serviceScope.launch {
            val role = roleManager.getRole(config.roleId)
            if (role == null) {
                Log.e(TAG, "角色不存在: ${config.roleId}")
                updateFloatingError("角色不存在")
                return@launch
            }

            Log.i(TAG, "角色: ${role.name}, prompt=${role.promptTemplate.take(50)}...")

            val voiceConfig = RealtimeVoiceConfig(
                modelId = "doubao-realtime-voice-v1",
                voiceId = config.voiceId,
                systemPrompt = role.promptTemplate,
                vadMode = "server_vad"
            )

            Log.i(TAG, "连接实时语音服务...")
            val result = realtimeVoiceService.connect(voiceConfig)
            if (result.isFailure) {
                Log.e(TAG, "连接失败: ${result.exceptionOrNull()?.message}")
                updateFloatingError(result.exceptionOrNull()?.message ?: "连接失败")
                return@launch
            }

            Log.i(TAG, "连接成功, isRecording=${isRecording.get()}")

            // 录音已在统一循环中，无需再启动
            // 确保录音正在运行
            if (!isRecording.get()) {
                Log.i(TAG, "录音未运行，启动录音")
                startUnifiedRecording(forWakeWord = false)
            } else {
                Log.i(TAG, "录音已在运行，继续使用")
            }
        }
    }

    private fun updateFloatingState(state: RealtimeState) {
        floatingView?.let { view ->
            val statusText = view.findViewById<TextView>(R.id.textStatus)
            val interruptBtn = view.findViewById<FrameLayout>(R.id.btnInterrupt)
            val textHint = view.findViewById<TextView>(R.id.textHint)
            val waveView = view.findViewById<com.example.chat.ui.widget.MikuWaveView>(R.id.waveView)
            val orbView = view.findViewById<com.example.chat.ui.widget.MikuOrbView>(R.id.orbView)

            when (state) {
                RealtimeState.Idle -> {
                    statusText?.text = "准备就绪"
                    interruptBtn?.visibility = View.GONE
                    textHint?.text = "点击开始对话"
                    textHint?.visibility = View.VISIBLE
                    waveView?.setState(com.example.chat.ui.widget.MikuWaveView.WaveState.IDLE)
                    orbView?.setState(com.example.chat.ui.widget.MikuOrbView.OrbState.IDLE)
                }
                RealtimeState.Connected -> {
                    statusText?.text = "正在聆听"
                    interruptBtn?.visibility = View.GONE
                    textHint?.text = "请说出你的问题"
                    textHint?.visibility = View.VISIBLE
                    waveView?.setState(com.example.chat.ui.widget.MikuWaveView.WaveState.LISTENING)
                    orbView?.setState(com.example.chat.ui.widget.MikuOrbView.OrbState.LISTENING)
                }
                RealtimeState.UserSpeaking -> {
                    statusText?.text = "正在聆听"
                    textHint?.visibility = View.GONE
                    waveView?.setState(com.example.chat.ui.widget.MikuWaveView.WaveState.LISTENING)
                    orbView?.setState(com.example.chat.ui.widget.MikuOrbView.OrbState.LISTENING)
                }
                RealtimeState.AssistantSpeaking -> {
                    statusText?.text = "正在回复"
                    interruptBtn?.visibility = View.VISIBLE
                    textHint?.visibility = View.GONE
                    waveView?.setState(com.example.chat.ui.widget.MikuWaveView.WaveState.SPEAKING)
                    orbView?.setState(com.example.chat.ui.widget.MikuOrbView.OrbState.SPEAKING)
                }
                is RealtimeState.Error -> {
                    statusText?.text = "出错了"
                    textHint?.text = state.message
                    textHint?.visibility = View.VISIBLE
                    waveView?.setState(com.example.chat.ui.widget.MikuWaveView.WaveState.IDLE)
                    orbView?.setState(com.example.chat.ui.widget.MikuOrbView.OrbState.ERROR)
                }
                else -> {}
            }
        }
    }

    private fun updateFloatingASRText(text: String) {
        floatingView?.let { view ->
            val userInput = view.findViewById<TextView>(R.id.textUserInput)
            userInput?.text = text
            userInput?.visibility = if (text.isNotEmpty()) View.VISIBLE else View.GONE
        }
    }

    private fun updateFloatingChatText(text: String) {
        floatingView?.let { view ->
            val replyText = view.findViewById<TextView>(R.id.textAssistantReply)
            replyText?.text = text
            replyText?.visibility = if (text.isNotEmpty()) View.VISIBLE else View.GONE
        }
    }

    private fun updateFloatingError(message: String) {
        floatingView?.let { view ->
            view.findViewById<TextView>(R.id.textStatus)?.text = "出错了"
            view.findViewById<TextView>(R.id.textHint)?.text = message
            view.findViewById<TextView>(R.id.textHint)?.visibility = View.VISIBLE
            view.findViewById<com.example.chat.ui.widget.MikuWaveView>(R.id.waveView)
                ?.setState(com.example.chat.ui.widget.MikuWaveView.WaveState.IDLE)
            view.findViewById<com.example.chat.ui.widget.MikuOrbView>(R.id.orbView)
                ?.setState(com.example.chat.ui.widget.MikuOrbView.OrbState.ERROR)
        }
    }
}
