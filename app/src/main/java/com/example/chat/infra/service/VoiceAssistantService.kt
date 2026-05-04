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
import com.example.chat.infra.vad.SherpaVadService
import com.example.chat.infra.vad.VadResult
import com.example.chat.infra.vad.VadState
import com.example.chat.infra.speaker.SherpaSpeakerService
import com.example.chat.infra.speaker.SpeakerVerifyResult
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

        const val CHANNEL_ID_SILENT = "voice_assistant_silent"
        const val CHANNEL_ID_VISIBLE = "voice_assistant_visible"
        const val NOTIFICATION_ID = 10003

        const val ACTION_START = "com.example.chat.action.START_VOICE_ASSISTANT"
        const val ACTION_STOP = "com.example.chat.action.STOP_VOICE_ASSISTANT"
        const val ACTION_PRELOAD = "com.example.chat.action.PRELOAD_VOICE_ASSISTANT"
        const val ACTION_HIDE_FLOATING = "com.example.chat.action.HIDE_FLOATING"

        const val EXTRA_WAKE_WORD_CONFIG = "wake_word_config"

        // 录音参数
        private const val SAMPLE_RATE = 16000
        private const val CHANNEL_CONFIG = AndroidAudioFormat.CHANNEL_IN_MONO
        private const val AUDIO_FORMAT = AndroidAudioFormat.ENCODING_PCM_16BIT

        /**
         * 启动语音助手服务（前台服务，开始检测）
         */
        fun start(context: Context) {
            val intent = Intent(context, VoiceAssistantService::class.java).apply {
                action = ACTION_START
            }
            context.startForegroundService(intent)
        }

        /**
         * 预加载模型（启动前台服务，加载模型但不开始录音）
         * 用于在 SplashActivity 中预加载，加快后续响应速度
         * 必须使用前台服务才能保持服务存活
         */
        fun preload(context: Context) {
            val intent = Intent(context, VoiceAssistantService::class.java).apply {
                action = ACTION_PRELOAD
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
    lateinit var vadService: SherpaVadService

    @Inject
    lateinit var speakerService: SherpaSpeakerService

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

    // 标记服务是否正在启动（防止生命周期回调干扰）
    private val isServiceStarting = AtomicBoolean(false)

    // 生命周期观察者
    private val lifecycleObserver = object : DefaultLifecycleObserver {
        override fun onStop(owner: LifecycleOwner) {
            Log.i(TAG, "应用进入后台")
            isAppInForeground.set(false)

            // 更新通知为唤醒提示
            updateNotification()

            // 后台时开始唤醒词检测
            if (isReadyToDetect.get() && !isInConversation.get()) {
                startWakeWordDetection()
            }
        }

        override fun onStart(owner: LifecycleOwner) {
            Log.i(TAG, "应用进入前台")
            isAppInForeground.set(true)

            // 更新通知为静默状态
            updateNotification()

            // 如果服务正在启动，跳过这次回调，避免干扰初始化
            if (isServiceStarting.get()) {
                Log.i(TAG, "服务正在启动，跳过停止检测")
                return
            }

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
            ACTION_PRELOAD -> {
                // 预加载模式：启动前台服务并加载模型，但不开始录音
                Log.i(TAG, "预加载唤醒词模型")

                // 必须立即调用 startForeground()，否则 Android 8.0+ 会抛出异常
                startForegroundWithNotification()

                serviceScope.launch {
                    // 预加载 VAD 服务
                    vadService.start()

                    // 预加载说话人识别服务
                    speakerService.start()

                    // 预加载唤醒词检测器
                    wakeWordService.startDetection()

                    // 预加载完成后，标记为准备好状态
                    isReadyToDetect.set(true)
                    Log.i(TAG, "唤醒词模型预加载完成，isReadyToDetect=true")
                }
            }
            ACTION_START -> {
                // 标记服务正在启动，防止生命周期回调干扰
                isServiceStarting.set(true)

                // 必须立即调用 startForeground()
                startForegroundWithNotification()

                isReadyToDetect.set(true)

                // 初始化唤醒词检测器
                serviceScope.launch {
                    // 初始化 VAD 服务
                    vadService.start()

                    // 初始化说话人识别服务
                    speakerService.start()

                    // 初始化唤醒词检测器
                    wakeWordService.startDetection()

                    // 初始化完成后，重置启动标志
                    isServiceStarting.set(false)

                    // 如果当前在后台，开始录音检测
                    if (!isAppInForeground.get()) {
                        Log.i(TAG, "服务启动时在后台，开始唤醒词检测")
                        startWakeWordDetection()
                    } else {
                        Log.i(TAG, "服务启动时在前台，不开始唤醒词检测")
                    }
                }
            }
            ACTION_STOP -> {
                isServiceStarting.set(false)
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
        vadService.release()
        speakerService.release()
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
     * 更新通知内容（根据前后台状态）
     */
    private fun updateNotification() {
        val notificationManager = getSystemService(NotificationManager::class.java)
        notificationManager.notify(NOTIFICATION_ID, createNotification())
    }

    /**
     * 启动唤醒词检测
     */
    private fun startWakeWordDetection() {
        if (isRecording.get()) {
            Log.w(TAG, "录音已在运行")
            return
        }

        Log.i(TAG, "开始唤醒词检测")

        // 先确保检测器已初始化，再启动录音
        serviceScope.launch {
            // 检查检测器是否已运行
            if (!wakeWordService.isRunning.value) {
                Log.i(TAG, "检测器未运行，先初始化")
                val result = wakeWordService.startDetection()
                if (result.isFailure) {
                    Log.e(TAG, "检测器初始化失败: ${result.exceptionOrNull()?.message}")
                    return@launch
                }
                Log.i(TAG, "检测器初始化完成，isRunning=${wakeWordService.isRunning.value}")
            }

            // 检测器已准备好，启动录音
            Log.i(TAG, "开始唤醒词检测录音")
            startUnifiedRecording(forWakeWord = true)
        }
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
                var vadCount = 0
                var kwsCount = 0

                // VAD 状态跟踪
                var lastVadSpeech = false
                var speechBuffer = mutableListOf<ShortArray>()
                var speechTotalLength = 0
                var isProcessingKws = false  // 正在处理 KWS，防止 VAD 覆盖

                // KWS 最小窗口大小：约 1 秒音频（16000 样本）
                val kwsMinWindowSamples = 16000
                // 最小语音长度：约 0.2 秒（3200 样本）
                val minSpeechSamples = 3200

                Log.i(TAG, "录音循环开始, isInConversation=${isInConversation.get()}")

                while (isActive && audioRecord?.recordingState == AudioRecord.RECORDSTATE_RECORDING) {
                    val readCount = audioRecord?.read(buffer, 0, buffer.size) ?: -1

                    if (readCount > 0) {
                        // 1. 唤醒词检测（如果不在对话中且在后台）
                        val shouldFeedWakeWord = !isInConversation.get() && !isAppInForeground.get()
                        if (shouldFeedWakeWord && !isProcessingKws) {
                            // 先进行 VAD 检测
                            val vadResult = vadService.feedAudio(buffer, readCount)
                            vadCount++

                            if (vadResult.isSpeech) {
                                // 检测到语音，收集音频
                                if (!lastVadSpeech) {
                                    // 语音开始，清空缓冲区
                                    speechBuffer.clear()
                                    speechTotalLength = 0
                                    Log.d(TAG, "VAD: 语音开始")
                                }
                                val copy = buffer.copyOf(readCount)
                                speechBuffer.add(copy)
                                speechTotalLength += readCount

                                lastVadSpeech = true
                            } else {
                                // 静音
                                if (lastVadSpeech) {
                                    // 语音结束，处理收集的音频
                                    Log.d(TAG, "VAD: 语音结束, 收集样本: $speechTotalLength")

                                    if (speechTotalLength >= minSpeechSamples) {
                                        // 设置处理标志，防止 VAD 覆盖
                                        isProcessingKws = true

                                        // 补足到 KWS 窗口大小
                                        if (speechTotalLength < kwsMinWindowSamples) {
                                            val paddingSamples = kwsMinWindowSamples - speechTotalLength
                                            val padding = ShortArray(paddingSamples) // 全零
                                            speechBuffer.add(padding)
                                            speechTotalLength += paddingSamples
                                            Log.d(TAG, "补足空白帧: $paddingSamples 样本")
                                        }

                                        // 喂给关键词检测器
                                        for (chunk in speechBuffer) {
                                            wakeWordService.feedAudio(chunk, chunk.size)
                                        }
                                        kwsCount++
                                        Log.d(TAG, "KWS 喂入: $speechTotalLength 样本, 第 $kwsCount 次")

                                        // 处理完成，清除标志
                                        isProcessingKws = false
                                    }

                                    // 清空缓冲区
                                    speechBuffer.clear()
                                    speechTotalLength = 0
                                }
                                lastVadSpeech = false
                            }

                            if (vadCount % 100 == 0) {
                                Log.d(TAG, "VAD: $vadCount 次, KWS: $kwsCount 次")
                            }
                        }

                        // 2. 发送给实时语音服务（如果在对话中且 AI 未在说话）
                        // AI 说话时不发送音频，避免误打断
                        val voiceState = realtimeVoiceService.state.value
                        val shouldSendToVoice = isInConversation.get() &&
                            voiceState != RealtimeState.AssistantSpeaking

                        if (shouldSendToVoice) {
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
        val nm = getSystemService(NotificationManager::class.java)

        // 静默通知渠道（前台时使用，不显示状态栏图标）
        val silentChannel = NotificationChannel(
            CHANNEL_ID_SILENT,
            "语音助手服务（静默）",
            NotificationManager.IMPORTANCE_MIN
        ).apply {
            description = "前台服务保活"
            setShowBadge(false)
            enableLights(false)
            enableVibration(false)
            setSound(null, null)
        }
        nm.createNotificationChannel(silentChannel)

        // 可见通知渠道（后台时使用，显示唤醒提示）
        val visibleChannel = NotificationChannel(
            CHANNEL_ID_VISIBLE,
            "语音助手服务",
            NotificationManager.IMPORTANCE_LOW
        ).apply {
            description = "后台监听语音唤醒词"
            setShowBadge(false)
        }
        nm.createNotificationChannel(visibleChannel)
    }

    private fun createNotification(): Notification {
        val pendingIntent = PendingIntent.getActivity(
            this,
            0,
            Intent(this, ChatActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )

        // 前台时使用静默通知，后台时显示唤醒提示
        return if (isAppInForeground.get()) {
            // 静默通知 - 不显示状态栏图标
            NotificationCompat.Builder(this, CHANNEL_ID_SILENT)
                .setContentTitle("语音助手")
                .setSmallIcon(R.drawable.ic_mic)
                .setContentIntent(pendingIntent)
                .setOngoing(true)
                .setPriority(NotificationCompat.PRIORITY_MIN)
                .setSilent(true)
                .build()
        } else {
            // 可见通知 - 显示唤醒提示
            NotificationCompat.Builder(this, CHANNEL_ID_VISIBLE)
                .setContentTitle("语音助手已开启")
                .setContentText("说出唤醒词即可开始对话")
                .setSmallIcon(R.drawable.ic_mic)
                .setContentIntent(pendingIntent)
                .setOngoing(true)
                .setPriority(NotificationCompat.PRIORITY_LOW)
                .build()
        }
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

        // 底部停靠的卡片悬浮窗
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
            gravity = Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL
            y = 0
        }

        floatingView = createFloatingView(config)
        windowManager?.addView(floatingView, layoutParams)

        _isFloatingVisible.value = true
        currentConfig = config
        isInConversation.set(true)

        // 入场动画
        animateEnter()
    }

    private fun createFloatingView(config: WakeWordConfig): View {
        val inflater = LayoutInflater.from(this)
        val view = inflater.inflate(R.layout.floating_voice_assistant, null)

        // 初始状态
        view.findViewById<TextView>(R.id.textStatus)?.text = "正在连接..."

        // 关闭按钮
        view.findViewById<FrameLayout>(R.id.btnClose)?.setOnClickListener {
            animateExit {
                hideFloatingWindow()
                realtimeVoiceService.disconnect()
            }
        }

        // 打断按钮
        view.findViewById<FrameLayout>(R.id.btnInterrupt)?.setOnClickListener {
            realtimeVoiceService.interrupt()
        }

        // 点击悬浮球打断 AI 回复
        view.findViewById<FrameLayout>(R.id.orbContainer)?.setOnClickListener {
            val currentState = realtimeVoiceService.state.value
            if (currentState == RealtimeState.AssistantSpeaking) {
                Log.i(TAG, "用户点击悬浮球打断 AI 回复")
                realtimeVoiceService.interrupt()
            }
        }

        // 初始化悬浮球
        view.findViewById<com.example.chat.ui.widget.MikuOrbView>(R.id.orbView)?.setState(
            com.example.chat.ui.widget.MikuOrbView.OrbState.IDLE
        )

        return view
    }

    /**
     * 入场动画 - 从底部滑入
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
     * 退出动画 - 滑出底部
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
            val orbView = view.findViewById<com.example.chat.ui.widget.MikuOrbView>(R.id.orbView)
            val textContainer = view.findViewById<LinearLayout>(R.id.textContainer)

            when (state) {
                RealtimeState.Idle -> {
                    statusText?.text = "准备就绪"
                    interruptBtn?.visibility = View.GONE
                    textContainer?.visibility = View.GONE
                    orbView?.setState(com.example.chat.ui.widget.MikuOrbView.OrbState.IDLE)
                }
                RealtimeState.Connected -> {
                    statusText?.text = "正在聆听"
                    interruptBtn?.visibility = View.GONE
                    textContainer?.visibility = View.VISIBLE
                    orbView?.setState(com.example.chat.ui.widget.MikuOrbView.OrbState.LISTENING)
                }
                RealtimeState.UserSpeaking -> {
                    statusText?.text = "正在聆听"
                    textContainer?.visibility = View.VISIBLE
                    orbView?.setState(com.example.chat.ui.widget.MikuOrbView.OrbState.LISTENING)
                }
                RealtimeState.AssistantSpeaking -> {
                    statusText?.text = "正在回复"
                    interruptBtn?.visibility = View.VISIBLE
                    textContainer?.visibility = View.VISIBLE
                    orbView?.setState(com.example.chat.ui.widget.MikuOrbView.OrbState.SPEAKING)
                }
                is RealtimeState.Error -> {
                    statusText?.text = "出错了"
                    textContainer?.visibility = View.VISIBLE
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
            view.findViewById<com.example.chat.ui.widget.MikuOrbView>(R.id.orbView)
                ?.setState(com.example.chat.ui.widget.MikuOrbView.OrbState.ERROR)
            // 显示错误信息在用户输入区域
            val userInput = view.findViewById<TextView>(R.id.textUserInput)
            userInput?.text = message
            userInput?.visibility = View.VISIBLE
        }
    }
}
