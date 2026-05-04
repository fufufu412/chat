package com.example.chat.ui.voicecall

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.media.AudioFormat as AndroidAudioFormat
import android.media.AudioManager
import android.media.AudioRecord
import android.media.MediaRecorder
import android.os.Bundle
import android.util.Log
import android.view.View
import android.view.animation.Animation
import android.view.animation.ScaleAnimation
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.view.isVisible
import androidx.lifecycle.lifecycleScope
import coil.load
import com.example.chat.R
import com.example.chat.core.role.BotRole
import com.example.chat.core.session.SessionManager
import com.example.chat.databinding.ActivityVoiceCallBinding
import com.example.chat.infra.realtime.DoubaoRealtimeVoiceService
import com.example.chat.infra.realtime.RealtimeState
import com.example.chat.infra.realtime.RealtimeVoiceConfig
import com.example.chat.infra.storage.SecureStorage
import com.example.chat.infra.vad.SherpaVadService
import com.example.chat.infra.vad.VadResult
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.io.File
import javax.inject.Inject

/**
 * 语音通话界面
 * 类似于手机版豆包的打电话功能
 */
@AndroidEntryPoint
class VoiceCallActivity : AppCompatActivity() {

    companion object {
        private const val TAG = "VoiceCallActivity"
        const val EXTRA_ROLE_ID = "role_id"

        // 音频录制参数
        private const val SAMPLE_RATE = 16000
        private const val CHANNEL_CONFIG = AndroidAudioFormat.CHANNEL_IN_MONO
        private const val AUDIO_FORMAT = AndroidAudioFormat.ENCODING_PCM_16BIT
    }

    private lateinit var binding: ActivityVoiceCallBinding

    @Inject
    lateinit var sessionManager: SessionManager

    @Inject
    lateinit var realtimeVoiceService: DoubaoRealtimeVoiceService

    @Inject
    lateinit var secureStorage: SecureStorage

    @Inject
    lateinit var vadService: SherpaVadService

    private var currentRole: BotRole? = null

    // 音频录制
    private var audioRecord: AudioRecord? = null
    private var isRecording = false
    private var recordingJob: Job? = null

    // 录音暂停状态（AI 回复时暂停）
    private var isRecordingPaused = false

    // VAD 相关
    private var vadInitialized = false
    private var vadBuffer = ShortArray(0)
    private var vadBufferPos = 0

    // 静音包发送计时（避免服务器超时）
    private var lastAudioSentTime = 0L
    private val keepAliveIntervalMs = 3000L // 每 3 秒发送一个静音包保持连接

    // 通话计时
    private var durationSeconds = 0
    private var durationJob: Job? = null

    // UI 动画
    private var ringAnimation: ScaleAnimation? = null

    // 状态
    private var isMuted = false
    private var isSpeakerOn = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityVoiceCallBinding.inflate(layoutInflater)
        setContentView(binding.root)

        // 获取角色信息
        val roleId = intent.getStringExtra(EXTRA_ROLE_ID)
        currentRole = if (roleId != null) {
            sessionManager.listRoles().find { it.id == roleId }
                ?: sessionManager.listOfficialAccounts().find { it.id == roleId }
        } else {
            sessionManager.getCurrentRole()
        }

        if (currentRole == null) {
            Toast.makeText(this, "角色信息获取失败", Toast.LENGTH_SHORT).show()
            finish()
            return
        }

        setupUI()
        observeState()

        // 开始连接
        startVoiceCall()
    }

    private fun setupUI() {
        val role = currentRole ?: return

        // 设置角色信息
        binding.textRoleName.text = role.name

        // 设置头像
        val avatarPath = role.avatar
        if (avatarPath != null) {
            val avatarFile = File(avatarPath)
            if (avatarFile.exists()) {
                binding.imageAvatar.load(avatarFile) {
                    crossfade(true)
                    placeholder(R.drawable.ic_bot_avatar)
                    error(R.drawable.ic_bot_avatar)
                }
                // 设置模糊背景
                binding.imageBackground.load(avatarFile) {
                    crossfade(true)
                    transformations(
                        coil.transform.RoundedCornersTransformation(0f)
                    )
                }
            } else {
                binding.imageAvatar.setImageResource(R.drawable.ic_bot_avatar)
                binding.imageBackground.setImageResource(R.drawable.ic_bot_avatar)
            }
        } else {
            binding.imageAvatar.setImageResource(R.drawable.ic_bot_avatar)
            binding.imageBackground.setImageResource(R.drawable.ic_bot_avatar)
        }

        // 挂断按钮
        binding.btnEndCall.setOnClickListener {
            endCall()
        }

        // 静音按钮
        binding.btnMute.setOnClickListener {
            toggleMute()
        }

        // 免提按钮
        binding.btnSpeaker.setOnClickListener {
            toggleSpeaker()
        }

        // 返回键处理
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                endCall()
            }
        })
    }

    private fun observeState() {
        lifecycleScope.launch {
            realtimeVoiceService.state.collectLatest { state ->
                Log.d(TAG, "State changed: $state")
                updateUIForState(state)
            }
        }

        lifecycleScope.launch {
            realtimeVoiceService.asrText.collectLatest { text ->
                binding.textAsrContent.text = text
                binding.textAsrContent.isVisible = text.isNotEmpty()
            }
        }

        lifecycleScope.launch {
            realtimeVoiceService.chatText.collectLatest { text ->
                binding.textChatContent.text = text
                binding.textChatContent.isVisible = text.isNotEmpty()
            }
        }
    }

    private fun updateUIForState(state: RealtimeState) {
        when (state) {
            is RealtimeState.Idle -> {
                binding.textCallStatus.text = "通话结束"
                binding.loadingOverlay.visibility = View.GONE
                stopDurationTimer()
            }
            is RealtimeState.Connecting -> {
                binding.textCallStatus.text = "正在连接..."
                binding.loadingOverlay.visibility = View.VISIBLE
            }
            is RealtimeState.Connected -> {
                binding.textCallStatus.text = "已连接"
                binding.loadingOverlay.visibility = View.GONE
                startDurationTimer()
                startAvatarAnimation()
                // AI 回复结束，恢复录音
                resumeRecordingIfNeeded()
            }
            is RealtimeState.UserSpeaking -> {
                binding.textCallStatus.text = "正在说话..."
                binding.loadingOverlay.visibility = View.GONE
            }
            is RealtimeState.AssistantSpeaking -> {
                binding.textCallStatus.text = "正在回复..."
                binding.loadingOverlay.visibility = View.GONE
                // AI 正在回复，暂停录音避免打断
                pauseRecordingForAI()
            }
            is RealtimeState.Error -> {
                binding.textCallStatus.text = "连接失败: ${state.message}"
                binding.loadingOverlay.visibility = View.GONE
                Toast.makeText(this, state.message, Toast.LENGTH_SHORT).show()
            }
        }
    }

    private fun startVoiceCall() {
        // 检查权限
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO)
            != PackageManager.PERMISSION_GRANTED) {
            Toast.makeText(this, "需要麦克风权限", Toast.LENGTH_SHORT).show()
            finish()
            return
        }

        // 检查实时语音配置
        val voiceConfig = secureStorage.getRealtimeVoiceConfig()
        if (voiceConfig == null) {
            Toast.makeText(this, "请先配置实时语音服务", Toast.LENGTH_SHORT).show()
            finish()
            return
        }

        val role = currentRole ?: return

        // 构建实时语音配置
        val config = RealtimeVoiceConfig(
            voiceId = getVoiceIdForRole(role),
            systemPrompt = role.promptTemplate.ifEmpty { "你是一个有帮助的AI助手。" }
        )

        lifecycleScope.launch {
            // 先初始化 VAD
            val vadResult = vadService.start()
            if (vadResult.isSuccess) {
                vadInitialized = true
                vadBuffer = ShortArray(512) // VAD 窗口大小
                vadBufferPos = 0
                Log.i(TAG, "VAD 初始化成功")
            } else {
                Log.w(TAG, "VAD 初始化失败，将发送所有音频")
                vadInitialized = false
            }

            val result = realtimeVoiceService.connect(config)
            if (result.isSuccess) {
                // 开始录音
                startRecording()
            } else {
                Toast.makeText(
                    this@VoiceCallActivity,
                    "连接失败: ${result.exceptionOrNull()?.message}",
                    Toast.LENGTH_SHORT
                ).show()
                finish()
            }
        }
    }

    /**
     * 获取角色的音色配置
     */
    private fun getVoiceIdForRole(role: BotRole): String {
        // 获取角色级别的实时语音音色配置（O版本音色）
        return secureStorage.getRoleRealtimeVoice(role.id)
    }

    /**
     * 开始录音
     */
    private fun startRecording() {
        val bufferSize = AudioRecord.getMinBufferSize(SAMPLE_RATE, CHANNEL_CONFIG, AUDIO_FORMAT)
        if (bufferSize == AudioRecord.ERROR_BAD_VALUE || bufferSize == AudioRecord.ERROR) {
            Log.e(TAG, "Invalid buffer size")
            return
        }

        try {
            audioRecord = AudioRecord(
                MediaRecorder.AudioSource.MIC,
                SAMPLE_RATE,
                CHANNEL_CONFIG,
                AUDIO_FORMAT,
                bufferSize * 2
            )

            if (audioRecord?.state != AudioRecord.STATE_INITIALIZED) {
                Log.e(TAG, "AudioRecord not initialized")
                return
            }

            audioRecord?.startRecording()
            isRecording = true

            recordingJob = lifecycleScope.launch {
                val buffer = ByteArray(bufferSize)
                val shortBuffer = ShortArray(bufferSize / 2)
                lastAudioSentTime = System.currentTimeMillis()

                while (isActive && isRecording) {
                    // AI 回复时暂停发送音频
                    if (isRecordingPaused) {
                        delay(50) // 短暂等待
                        continue
                    }

                    val bytesRead = audioRecord?.read(buffer, 0, bufferSize) ?: -1
                    if (bytesRead > 0) {
                        val now = System.currentTimeMillis()

                        // 使用 VAD 检测语音
                        if (vadInitialized) {
                            // 将 byte 转换为 short
                            val shortCount = bytesRead / 2
                            for (i in 0 until shortCount) {
                                shortBuffer[i] = ((buffer[i * 2 + 1].toInt() shl 8) or (buffer[i * 2].toInt() and 0xFF)).toShort()
                            }

                            // 喂入 VAD
                            val vadResult = vadService.feedAudio(shortBuffer, shortCount)

                            // 检测到语音时发送音频
                            if (vadResult.isSpeech) {
                                val audioData = buffer.copyOf(bytesRead)
                                realtimeVoiceService.sendAudio(audioData)
                                lastAudioSentTime = now
                            } else {
                                // 没有检测到语音，但需要定期发送静音包保持连接
                                if (now - lastAudioSentTime > keepAliveIntervalMs) {
                                    val audioData = buffer.copyOf(bytesRead)
                                    realtimeVoiceService.sendAudio(audioData)
                                    lastAudioSentTime = now
                                    Log.d(TAG, "发送静音包保持连接")
                                }
                            }
                        } else {
                            // VAD 未初始化，直接发送所有音频
                            val audioData = buffer.copyOf(bytesRead)
                            realtimeVoiceService.sendAudio(audioData)
                            lastAudioSentTime = now
                        }
                    }
                }
            }

            Log.i(TAG, "Recording started with VAD: $vadInitialized")
        } catch (e: SecurityException) {
            Log.e(TAG, "Security exception: ${e.message}")
        } catch (e: Exception) {
            Log.e(TAG, "Failed to start recording: ${e.message}")
        }
    }

    /**
     * 停止录音
     */
    private fun stopRecording() {
        isRecording = false
        recordingJob?.cancel()
        recordingJob = null

        try {
            audioRecord?.stop()
            audioRecord?.release()
        } catch (e: Exception) {
            Log.e(TAG, "Error stopping recording: ${e.message}")
        }
        audioRecord = null
    }

    /**
     * AI 回复时暂停录音，避免打断
     */
    private fun pauseRecordingForAI() {
        if (isRecording && !isRecordingPaused && !isMuted) {
            isRecordingPaused = true
            Log.i(TAG, "暂停录音 - AI 正在回复")
        }
    }

    /**
     * AI 回复结束后恢复录音
     */
    private fun resumeRecordingIfNeeded() {
        if (isRecordingPaused) {
            isRecordingPaused = false
            Log.i(TAG, "恢复录音 - AI 回复结束")
        }
    }

    /**
     * 开始通话计时
     */
    private fun startDurationTimer() {
        // 淡入动画
        binding.textDuration.visibility = View.VISIBLE
        binding.textDuration.alpha = 0f
        binding.textDuration.animate()
            .alpha(1f)
            .setDuration(300)
            .start()

        durationSeconds = 0
        updateDurationDisplay()

        durationJob = lifecycleScope.launch {
            while (isActive) {
                delay(1000)
                durationSeconds++
                updateDurationDisplay()
            }
        }
    }

    /**
     * 停止通话计时
     */
    private fun stopDurationTimer() {
        durationJob?.cancel()
        durationJob = null
    }

    /**
     * 更新通话时长显示
     */
    private fun updateDurationDisplay() {
        val minutes = durationSeconds / 60
        val seconds = durationSeconds % 60
        val timeText = String.format("%02d:%02d", minutes, seconds)
        binding.textDuration.text = timeText
    }

    /**
     * 开始头像动画
     */
    private fun startAvatarAnimation() {
        // 呼吸动画效果
        ringAnimation = ScaleAnimation(
            1f, 1.1f, 1f, 1.1f,
            Animation.RELATIVE_TO_SELF, 0.5f,
            Animation.RELATIVE_TO_SELF, 0.5f
        ).apply {
            duration = 1500
            repeatCount = Animation.INFINITE
            repeatMode = Animation.REVERSE
        }
        binding.avatarRing1.startAnimation(ringAnimation)

        // 第二个圈延迟动画
        val ringAnimation2 = ScaleAnimation(
            1f, 1.15f, 1f, 1.15f,
            Animation.RELATIVE_TO_SELF, 0.5f,
            Animation.RELATIVE_TO_SELF, 0.5f
        ).apply {
            duration = 1800
            repeatCount = Animation.INFINITE
            repeatMode = Animation.REVERSE
            startOffset = 300
        }
        binding.avatarRing2.startAnimation(ringAnimation2)
    }

    /**
     * 停止头像动画
     */
    private fun stopAvatarAnimation() {
        binding.avatarRing1.clearAnimation()
        binding.avatarRing2.clearAnimation()
    }

    /**
     * 切换静音
     */
    private fun toggleMute() {
        isMuted = !isMuted
        binding.btnMute.setImageResource(
            if (isMuted) R.drawable.ic_mic_off else R.drawable.ic_mic
        )
        binding.btnMuteContainer.alpha = if (isMuted) 0.5f else 1f

        // 静音时不发送音频
        if (isMuted) {
            stopRecording()
        } else {
            if (ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO)
                == PackageManager.PERMISSION_GRANTED) {
                startRecording()
            }
        }
    }

    /**
     * 切换免提
     */
    private fun toggleSpeaker() {
        isSpeakerOn = !isSpeakerOn

        // 切换图标显示
        binding.btnSpeaker.setImageResource(
            if (isSpeakerOn) R.drawable.ic_speaker else R.drawable.ic_speaker_off
        )
        binding.btnSpeakerContainer.alpha = if (isSpeakerOn) 1f else 0.5f

        val audioManager = getSystemService(Context.AUDIO_SERVICE) as AudioManager
        audioManager.mode = AudioManager.MODE_IN_COMMUNICATION
        audioManager.isSpeakerphoneOn = isSpeakerOn

        Log.i(TAG, "免提模式: $isSpeakerOn")
    }

    /**
     * 结束通话
     */
    private fun endCall() {
        // 更新状态显示
        binding.textCallStatus.text = "通话结束"
        binding.textDuration.visibility = View.GONE

        // 停止所有服务
        stopRecording()
        stopDurationTimer()
        stopAvatarAnimation()

        // 断开连接
        realtimeVoiceService.disconnect()

        // 播放挂断涟漪动画
        playEndCallAnimation()

        lifecycleScope.launch {
            delay(600) // 等待动画完成
            finish()
        }
    }

    /**
     * 播放挂断动画
     */
    private fun playEndCallAnimation() {
        // 涟漪扩散动画
        binding.endCallRipple.animate()
            .alpha(0.5f)
            .scaleX(1.5f)
            .scaleY(1.5f)
            .setDuration(200)
            .withEndAction {
                binding.endCallRipple.animate()
                    .alpha(0f)
                    .scaleX(1f)
                    .scaleY(1f)
                    .setDuration(200)
                    .start()
            }
            .start()

        // 按钮缩放动画
        binding.btnEndCall.animate()
            .scaleX(0.9f)
            .scaleY(0.9f)
            .setDuration(100)
            .withEndAction {
                binding.btnEndCall.animate()
                    .scaleX(1f)
                    .scaleY(1f)
                    .setDuration(100)
                    .start()
            }
            .start()
    }

    override fun onDestroy() {
        super.onDestroy()
        stopRecording()
        stopDurationTimer()
        stopAvatarAnimation()

        // 释放 VAD 资源
        if (vadInitialized) {
            vadService.stop()
            vadInitialized = false
        }

        // 确保释放资源
        if (realtimeVoiceService.state.value != RealtimeState.Idle) {
            realtimeVoiceService.disconnect()
        }
    }
}