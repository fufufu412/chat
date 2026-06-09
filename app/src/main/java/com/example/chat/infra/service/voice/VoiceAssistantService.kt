package com.example.chat.infra.service.voice

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.media.AudioFormat as AndroidAudioFormat
import android.media.AudioRecord
import android.media.MediaPlayer
import android.media.MediaRecorder
import android.os.Binder
import android.os.Build
import android.os.IBinder
import android.util.Log
import androidx.annotation.RequiresApi
import androidx.core.app.NotificationCompat
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.ProcessLifecycleOwner
import com.example.chat.R
import com.example.chat.core.wakeword.WakeWordState
import com.example.chat.infra.speaker.SherpaSpeakerService
import com.example.chat.infra.wakeword.SherpaWakeWordService
import com.example.chat.ui.chat.ChatActivity
import com.example.chat.ui.floating.FloatingChatManager
import com.example.chat.core.role.RoleManager
import com.example.chat.core.wakeword.WakeWordConfig
import com.example.chat.infra.storage.PreferencesStorage
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.*
import java.util.concurrent.atomic.AtomicBoolean
import javax.inject.Inject

/**
 * 语音助手服务
 *
 * 核心架构：
 * - 统一管理 AudioRecord（只有一个录音实例）
 * - 音频数据分发给：唤醒词检测
 * - 后台运行时进行唤醒词检测
 * - 前台运行时停止检测
 */
@AndroidEntryPoint
class VoiceAssistantService : Service() {

    companion object {
        private const val TAG = "VoiceAssistantService"
        private const val CHANNEL_ID_SILENT = "voice_assistant_silent"
        private const val CHANNEL_ID_VISIBLE = "voice_assistant_visible"
        private const val NOTIFICATION_ID = 10003

        const val ACTION_START = "com.example.chat.action.START_VOICE_ASSISTANT"
        const val ACTION_STOP = "com.example.chat.action.STOP_VOICE_ASSISTANT"
        const val ACTION_PRELOAD = "com.example.chat.action.PRELOAD_VOICE_ASSISTANT"
        const val ACTION_FLOATING_CHAT_HIDDEN = "com.example.chat.action.FLOATING_CHAT_HIDDEN"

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

        /**
         * 通知悬浮窗已关闭
         */
        fun notifyFloatingChatHidden(context: Context) {
            val intent = Intent(context, VoiceAssistantService::class.java).apply {
                action = ACTION_FLOATING_CHAT_HIDDEN
            }
            context.startService(intent)
        }
    }

    @Inject
    lateinit var wakeWordService: SherpaWakeWordService

    @Inject
    lateinit var speakerService: SherpaSpeakerService

    @Inject
    lateinit var floatingChatManager: FloatingChatManager

    @Inject
    lateinit var preferencesStorage: PreferencesStorage

    @Inject
    lateinit var roleManager: RoleManager

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main)

    // 统一的 AudioRecord
    private var audioRecord: AudioRecord? = null
    private var recordingJob: Job? = null

    // 是否正在录音
    private val isRecording = AtomicBoolean(false)

    // 应用是否在前台
    private val isAppInForeground = AtomicBoolean(true)

    // 悬浮窗是否可见
    private val isFloatingChatVisible = AtomicBoolean(false)

    // 服务是否已准备好
    private val isReadyToDetect = AtomicBoolean(false)

    // 标记服务是否正在启动（防止生命周期回调干扰）
    private val isServiceStarting = AtomicBoolean(false)

    // 唤醒提示音播放器
    private var wakeSoundPlayer: MediaPlayer? = null

    // 生命周期观察者
    private val lifecycleObserver = object : DefaultLifecycleObserver {
        override fun onStop(owner: LifecycleOwner) {
            Log.i(TAG, "应用进入后台")
            isAppInForeground.set(false)

            // 更新通知为唤醒提示
            updateNotification()

            // 后台自动唤醒悬浮窗
            if (preferencesStorage.floatingAutoWakeEnabled && !isFloatingChatVisible.get()) {
                autoWakeFloatingChat()
            }

            // 后台时开始唤醒词检测（如果悬浮窗不可见）
            if (isReadyToDetect.get() && !isFloatingChatVisible.get()) {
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
            stopWakeWordDetection()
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

        ProcessLifecycleOwner.get().lifecycle.addObserver(lifecycleObserver)
    }

    @RequiresApi(Build.VERSION_CODES.R)
    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        Log.i(TAG, "onStartCommand: action=${intent?.action}")

        when (intent?.action) {
            ACTION_PRELOAD -> {
                // 预加载模式：启动前台服务并加载模型，但不开始录音
                Log.i(TAG, "预加载唤醒词模型")

                // 必须立即调用 startForeground()，否则 Android 8.0+ 会抛出异常
                startForegroundWithNotification()

                serviceScope.launch {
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
                stopForeground(STOP_FOREGROUND_REMOVE)
                stopSelf()
            }
            ACTION_FLOATING_CHAT_HIDDEN -> {
                // 悬浮窗关闭，重新开始唤醒词检测
                onFloatingChatHidden()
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
        // 先停 AudioRecord 释放 read() 阻塞，再 cancel scope
        stopRecording()
        serviceScope.cancel()
        wakeWordService.release()
        speakerService.release()
        // 释放唤醒提示音播放器
        wakeSoundPlayer?.release()
        wakeSoundPlayer = null
        super.onDestroy()
    }

    @RequiresApi(Build.VERSION_CODES.R)
    private fun startForegroundWithNotification() {
        val notification = createNotification()

        startForeground(
            NOTIFICATION_ID,
            notification,
            ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
        )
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
            startUnifiedRecording()
        }
    }

    /**
     * 停止唤醒词检测
     */
    private fun stopWakeWordDetection() {
        Log.i(TAG, "停止唤醒词检测")
        wakeWordService.stopDetection()
        stopRecording()
    }

    /**
     * 统一录音入口
     */
    private fun startUnifiedRecording() {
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
                var kwsCount = 0

                Log.i(TAG, "录音循环开始")

                while (isActive && audioRecord?.recordingState == AudioRecord.RECORDSTATE_RECORDING) {
                    val readCount = audioRecord?.read(buffer, 0, buffer.size) ?: -1

                    if (readCount > 0) {
                        // 唤醒词检测（如果在后台）
                        if (!isAppInForeground.get()) {
                            wakeWordService.feedAudio(buffer, readCount)
                            kwsCount++
                            if (kwsCount % 50 == 0) {
                                Log.d(TAG, "KWS 喂入: $kwsCount 次")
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

        // 先停止 AudioRecord（解除 read() 阻塞），再取消协程，最后释放资源
        try {
            audioRecord?.stop()
        } catch (e: IllegalStateException) {
            Log.w(TAG, "AudioRecord.stop() 异常: ${e.message}")
        }
        audioRecord?.release()
        audioRecord = null

        recordingJob?.cancel()
        recordingJob = null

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
                .setSmallIcon(R.drawable.ic_notification)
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
                .setSmallIcon(R.drawable.ic_notification)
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

                        // 播放唤醒提示音
                        playWakeSound()

                        // 停止唤醒词检测
                        wakeWordService.stopDetection()
                        stopRecording()

                        // 标记悬浮窗可见
                        isFloatingChatVisible.set(true)

                        // 显示悬浮窗聊天界面
                        floatingChatManager.show(this@VoiceAssistantService, state.config)
                    }
                    is WakeWordState.Error -> {
                        Log.e(TAG, "唤醒词错误: ${state.message}")
                    }
                    else -> {}
                }
            }
        }
    }

    /**
     * 播放唤醒提示音
     */
    private fun playWakeSound() {
        try {
            wakeSoundPlayer = MediaPlayer.create(this, R.raw.reminder).apply {
                setOnCompletionListener { mp ->
                    mp.release()
                    wakeSoundPlayer = null
                }
                start()
            }
        } catch (e: Exception) {
            Log.e(TAG, "播放唤醒提示音失败: ${e.message}")
        }
    }

    /**
     * 后台自动唤醒悬浮窗
     */
    private fun autoWakeFloatingChat() {
        val activeRole = roleManager.getActiveRole() ?: return
        val config = WakeWordConfig(
            keyword = "自动唤醒",
            roleId = activeRole.id,
            roleName = activeRole.name,
            roleAvatar = activeRole.avatar
        )
        isFloatingChatVisible.set(true)
        floatingChatManager.show(this@VoiceAssistantService, config)
        Log.i(TAG, "后台自动唤醒悬浮窗: roleId=${activeRole.id}")
    }

    /**
     * 悬浮窗关闭回调
     * 当悬浮窗关闭时调用，重新开始唤醒词检测
     */
    fun onFloatingChatHidden() {
        Log.i(TAG, "悬浮窗已关闭")
        isFloatingChatVisible.set(false)

        // 如果应用在后台且服务已准备好，重新开始唤醒词检测
        if (!isAppInForeground.get() && isReadyToDetect.get()) {
            Log.i(TAG, "重新开始唤醒词检测")
            startWakeWordDetection()
        }
    }
}