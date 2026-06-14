package com.example.chat.ui.voicecall

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.media.AudioFormat as AndroidAudioFormat
import android.media.AudioManager
import android.media.AudioRecord
import android.media.MediaPlayer
import android.media.MediaRecorder
import android.os.Bundle
import android.util.Log
import android.view.View
import android.view.animation.Animation
import android.view.animation.ScaleAnimation
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.annotation.RequiresPermission
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import coil.load
import com.example.chat.R
import com.example.chat.core.memory.Sender
import com.example.chat.core.message.MessageManager
import com.example.chat.core.role.BotRole
import com.example.chat.core.session.SessionManager
import com.example.chat.databinding.ActivityVoiceCallBinding
import com.example.chat.infra.realtime.DoubaoRealtimeVoiceService
import com.example.chat.infra.realtime.RealtimeState
import com.example.chat.infra.realtime.RealtimeVoiceConfig
import com.example.chat.infra.storage.SecureStorage
import com.example.chat.ui.chat.ChatUiMessage
import com.example.chat.ui.chat.VoiceCallCaller
import com.example.chat.ui.chat.VoiceCallMetadata
import com.example.chat.ui.chat.VoiceCallStatus
import com.example.chat.ui.common.UiNotifier
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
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

        // 官方推荐：20ms 一包发送
        private const val FRAME_SIZE_SAMPLES = 320
        private const val FRAME_SIZE_BYTES = FRAME_SIZE_SAMPLES * 2
    }

    private lateinit var binding: ActivityVoiceCallBinding

    @Inject
    lateinit var sessionManager: SessionManager

    @Inject
    lateinit var realtimeVoiceService: DoubaoRealtimeVoiceService

    @Inject
    lateinit var secureStorage: SecureStorage

    @Inject
    lateinit var messageManager: MessageManager

    private var currentRole: BotRole? = null

    // 音频录制
    private var audioRecord: AudioRecord? = null
    private var isRecording = false
    private var recordingJob: Job? = null

    // 通话计时
    private var durationSeconds = 0
    private var durationJob: Job? = null

    // 是否连接成功（接听）
    private var wasConnected = false

    // UI 动画
    private var ringAnimation: ScaleAnimation? = null

    // 状态
    private var isMuted = false
    private var isSpeakerOn = false

    // 唤醒提示音播放器
    private var wakeSoundPlayer: MediaPlayer? = null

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
            UiNotifier.error(findViewById(android.R.id.content), "角色信息获取失败")
            finish()
            return
        }

        setupUI()
        observeState()

        // 播放唤醒提示音
        playWakeSound()

        // 开始连接
        startVoiceCall()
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
                binding.imageBackground.load(avatarFile) {
                    crossfade(true)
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
        lifecycleScope.launch(Dispatchers.Main) {
            realtimeVoiceService.state.collect { state ->
                updateUIForState(state)
            }
        }
    }

    private fun updateUIForState(state: RealtimeState) {
        when (state) {
            RealtimeState.Idle -> {
                binding.textCallStatus.text = "通话结束"
                binding.loadingOverlay.visibility = View.GONE
                stopDurationTimer()
                stopAvatarAnimation()
            }
            RealtimeState.Connecting -> {
                binding.textCallStatus.text = "正在连接..."
                binding.loadingOverlay.visibility = View.VISIBLE
            }
            RealtimeState.Connected -> {
                binding.textCallStatus.text = "已连接"
                binding.loadingOverlay.visibility = View.GONE
                wasConnected = true  // 标记已接听
                startDurationTimer()
                startAvatarAnimation()
            }
            RealtimeState.UserSpeaking -> {
                binding.textCallStatus.text = "正在聆听..."
                binding.loadingOverlay.visibility = View.GONE
            }
            RealtimeState.AssistantSpeaking -> {
                binding.textCallStatus.text = "正在回复..."
                binding.loadingOverlay.visibility = View.GONE
            }
            is RealtimeState.Error -> {
                binding.textCallStatus.text = "连接失败"
                binding.loadingOverlay.visibility = View.GONE
                UiNotifier.error(findViewById(android.R.id.content), state.message)
            }
        }
    }

    private fun startVoiceCall() {
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO)
            != PackageManager.PERMISSION_GRANTED) {
            UiNotifier.error(findViewById(android.R.id.content), "需要麦克风权限")
            finish()
            return
        }

        val voiceConfig = secureStorage.getRealtimeVoiceConfig()
        if (voiceConfig == null) {
            UiNotifier.warning(findViewById(android.R.id.content), "请先配置实时语音服务")
            finish()
            return
        }

        val role = currentRole ?: return

        val config = RealtimeVoiceConfig(
            voiceId = getVoiceIdForRole(role),
            systemPrompt = role.promptTemplate.ifEmpty { "你是一个有帮助的AI助手。" }
        )

        lifecycleScope.launch {
            val result = realtimeVoiceService.connect(config)
            if (result.isSuccess) {
                var waitCount = 0
                while (realtimeVoiceService.state.value != RealtimeState.Connected && waitCount < 50) {
                    delay(100)
                    waitCount++
                }

                if (realtimeVoiceService.state.value == RealtimeState.Connected) {
                    startRecording()
                } else {
                    UiNotifier.error(this@VoiceCallActivity.findViewById(android.R.id.content), "连接超时")
                    finish()
                }
            } else {
                UiNotifier.error(
                    this@VoiceCallActivity.findViewById(android.R.id.content),
                    "连接失败: ${result.exceptionOrNull()?.message}"
                )
                finish()
            }
        }
    }

    private fun getVoiceIdForRole(role: BotRole): String {
        return secureStorage.getRoleRealtimeVoice(role.id)
    }

    /**
     * 开始录音
     */
    @RequiresPermission(Manifest.permission.RECORD_AUDIO)
    private fun startRecording() {
        val bufferSize = maxOf(
            FRAME_SIZE_BYTES * 4,
            AudioRecord.getMinBufferSize(SAMPLE_RATE, CHANNEL_CONFIG, AUDIO_FORMAT)
        )

        try {
            audioRecord = AudioRecord(
                MediaRecorder.AudioSource.MIC,
                SAMPLE_RATE,
                CHANNEL_CONFIG,
                AUDIO_FORMAT,
                bufferSize * 2
            )

            if (audioRecord?.state != AudioRecord.STATE_INITIALIZED) {
                Log.e(TAG, "AudioRecord 初始化失败")
                return
            }

            audioRecord?.startRecording()
            isRecording = true

            recordingJob = lifecycleScope.launch(Dispatchers.IO) {
                val frameBuffer = ByteArray(FRAME_SIZE_BYTES)

                while (isActive && isRecording) {
                    val bytesRead = audioRecord?.read(frameBuffer, 0, FRAME_SIZE_BYTES) ?: -1
                    if (bytesRead == FRAME_SIZE_BYTES) {
                        // AI 说话时不发送音频
                        val state = realtimeVoiceService.state.value
                        if (state == RealtimeState.AssistantSpeaking || isMuted) {
                            continue
                        }
                        realtimeVoiceService.sendAudio(frameBuffer.copyOf())
                    }
                }
            }
        } catch (e: Exception) {
            Log.e(TAG, "录音启动失败: ${e.message}")
        }
    }

    private fun stopRecording() {
        isRecording = false
        recordingJob?.cancel()
        recordingJob = null

        try {
            audioRecord?.stop()
            audioRecord?.release()
        } catch (e: Exception) {
            // 忽略
        }
        audioRecord = null
    }

    private fun startDurationTimer() {
        if (durationJob != null) return

        durationSeconds = 0
        binding.textDuration.visibility = View.VISIBLE
        updateDurationDisplay()

        durationJob = lifecycleScope.launch(Dispatchers.Main) {
            while (isActive) {
                delay(1000)
                durationSeconds++
                updateDurationDisplay()
            }
        }
    }

    private fun stopDurationTimer() {
        durationJob?.cancel()
        durationJob = null
    }

    private fun updateDurationDisplay() {
        val minutes = durationSeconds / 60
        val seconds = durationSeconds % 60
        binding.textDuration.text = String.format("%02d:%02d", minutes, seconds)
    }

    private fun startAvatarAnimation() {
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

    private fun stopAvatarAnimation() {
        binding.avatarRing1.clearAnimation()
        binding.avatarRing2.clearAnimation()
    }

    private fun toggleMute() {
        isMuted = !isMuted
        binding.btnMute.setImageResource(
            if (isMuted) R.drawable.ic_mic_off else R.drawable.ic_mic
        )
        binding.btnMuteContainer.alpha = if (isMuted) 0.5f else 1f
    }

    private fun toggleSpeaker() {
        isSpeakerOn = !isSpeakerOn
        binding.btnSpeaker.setImageResource(
            if (isSpeakerOn) R.drawable.ic_speaker else R.drawable.ic_speaker_off
        )
        binding.btnSpeakerContainer.alpha = if (isSpeakerOn) 1f else 0.5f

        val audioManager = getSystemService(Context.AUDIO_SERVICE) as AudioManager
        audioManager.mode = AudioManager.MODE_IN_COMMUNICATION
        audioManager.isSpeakerphoneOn = isSpeakerOn
    }

    private fun endCall() {
        binding.textCallStatus.text = "通话结束"
        binding.textDuration.visibility = View.GONE

        stopRecording()
        stopDurationTimer()
        stopAvatarAnimation()
        realtimeVoiceService.disconnect()

        // 保存通话记录到数据库
        saveVoiceCallRecord()

        lifecycleScope.launch {
            delay(500)
            finish()
        }
    }

    /**
     * 保存语音通话记录到数据库
     */
    private fun saveVoiceCallRecord() {
        val sessionId = sessionManager.currentSessionId.value
        if (sessionId.isEmpty()) {
            Log.w(TAG, "Session ID 为空，跳过保存通话记录")
            return
        }

        val messageId = "call_${System.currentTimeMillis()}"
        val callEndTime = System.currentTimeMillis()

        // 根据连接状态判断：
        // - wasConnected = true: 已接听，显示通话时长
        // - wasConnected = false: 未接听（连接失败或用户在连接前挂断）
        val status = if (wasConnected) {
            VoiceCallStatus.COMPLETED
        } else {
            VoiceCallStatus.MISSED
        }

        // 格式化通话内容
        val content = when (status) {
            VoiceCallStatus.COMPLETED -> {
                val minutes = durationSeconds / 60
                val seconds = durationSeconds % 60
                if (minutes > 0) "通话 ${minutes}分${seconds}秒"
                else "通话 ${seconds}秒"
            }
            VoiceCallStatus.CANCELLED -> "已取消"
            VoiceCallStatus.MISSED -> "未接听"
        }

        val message = ChatUiMessage(
            id = messageId,
            sender = Sender.USER,  // 用户发起通话
            type = "VOICE_CALL",
            content = content,
            timestamp = callEndTime,
            voiceCallMetadata = VoiceCallMetadata(
                durationSeconds = durationSeconds,
                status = status,
                caller = VoiceCallCaller.USER
            )
        )

        lifecycleScope.launch(Dispatchers.IO) {
            try {
                messageManager.saveMessage(message, sessionId)
                Log.i(TAG, "通话记录已保存: duration=${durationSeconds}s, status=$status")
            } catch (e: Exception) {
                Log.e(TAG, "保存通话记录失败: ${e.message}")
            }
        }
    }

    override fun onDestroy() {
        super.onDestroy()
        stopRecording()
        stopDurationTimer()
        stopAvatarAnimation()

        // 释放提示音播放器
        wakeSoundPlayer?.release()
        wakeSoundPlayer = null

        if (realtimeVoiceService.state.value != RealtimeState.Idle) {
            realtimeVoiceService.disconnect()
        }
    }
}
