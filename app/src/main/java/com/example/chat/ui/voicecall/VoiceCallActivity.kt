package com.example.chat.ui.voicecall

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.media.AudioFormat as AndroidAudioFormat
import android.media.AudioManager
import android.media.AudioRecord
import android.media.MediaRecorder
import android.os.Bundle
import android.util.Log
import android.view.Gravity
import android.view.View
import android.view.animation.Animation
import android.view.animation.ScaleAnimation
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.annotation.RequiresPermission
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

    private var currentRole: BotRole? = null

    // 音频录制
    private var audioRecord: AudioRecord? = null
    private var isRecording = false
    private var recordingJob: Job? = null

    // 通话计时
    private var durationSeconds = 0
    private var durationJob: Job? = null

    // UI 动画
    private var ringAnimation: ScaleAnimation? = null

    // 状态
    private var isMuted = false
    private var isSpeakerOn = false

    // 对话消息
    private var lastUserMessage: TextView? = null
    private var lastAiMessage: TextView? = null
    private var currentAsrText = ""
    private var currentChatText = ""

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
        Log.i(TAG, "observeState: 开始观察状态")

        lifecycleScope.launch(Dispatchers.Main) {
            realtimeVoiceService.state.collect { state ->
                Log.i(TAG, "State: $state")
                updateUIForState(state)
            }
        }

        lifecycleScope.launch(Dispatchers.Main) {
            realtimeVoiceService.asrText.collect { text ->
                updateAsrMessage(text)
            }
        }

        lifecycleScope.launch(Dispatchers.Main) {
            realtimeVoiceService.chatText.collect { text ->
                updateChatMessage(text)
            }
        }
    }

    private fun updateUIForState(state: RealtimeState) {
        Log.i(TAG, "updateUIForState: $state")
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
                startDurationTimer()
                startAvatarAnimation()
            }
            RealtimeState.UserSpeaking -> {
                binding.textCallStatus.text = "正在说话..."
                binding.loadingOverlay.visibility = View.GONE
            }
            RealtimeState.AssistantSpeaking -> {
                binding.textCallStatus.text = "正在回复..."
                binding.loadingOverlay.visibility = View.GONE
            }
            is RealtimeState.Error -> {
                binding.textCallStatus.text = "连接失败: ${state.message}"
                binding.loadingOverlay.visibility = View.GONE
                Toast.makeText(this, state.message, Toast.LENGTH_SHORT).show()
            }
        }
    }

    /**
     * 更新用户消息（ASR识别的文字）
     */
    private fun updateAsrMessage(text: String) {
        if (text == currentAsrText) return
        currentAsrText = text

        if (text.isEmpty()) {
            // ASR 清空时，准备接收新的用户消息
            return
        }

        runOnUiThread {
            // 如果没有用户消息或者上一个用户消息已完成，创建新的
            if (lastUserMessage == null || lastAiMessage != null) {
                lastUserMessage = addMessageBubble(text, isUser = true)
                lastAiMessage = null
            } else {
                // 更新现有用户消息
                lastUserMessage?.text = text
            }
        }
    }

    /**
     * 更新AI消息
     */
    private fun updateChatMessage(text: String) {
        if (text == currentChatText) return
        currentChatText = text

        runOnUiThread {
            if (text.isEmpty()) return@runOnUiThread

            // 如果没有AI消息，创建新的
            if (lastAiMessage == null) {
                lastAiMessage = addMessageBubble(text, isUser = false)
            } else {
                // 更新现有AI消息
                lastAiMessage?.text = text
            }
        }
    }

    /**
     * 添加消息气泡
     */
    private fun addMessageBubble(text: String, isUser: Boolean): TextView {
        val textView = TextView(this).apply {
            this.text = text
            textSize = 15f
            setTextColor(Color.WHITE)
            setPadding(32, 24, 32, 24)
            maxWidth = (resources.displayMetrics.widthPixels * 0.8).toInt()

            // 设置背景
            val bg = GradientDrawable().apply {
                cornerRadius = 48f
                setColor(if (isUser) 0x40FFFFFF.toInt() else 0x664285F4.toInt())
            }
            background = bg
        }

        val params = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.WRAP_CONTENT,
            LinearLayout.LayoutParams.WRAP_CONTENT
        ).apply {
            gravity = if (isUser) Gravity.END else Gravity.START
            topMargin = 16
        }

        binding.conversationContainer.addView(textView, params)

        // 滚动到底部
        binding.conversationContainer.post {
            (binding.conversationContainer.parent as? android.widget.ScrollView)?.fullScroll(View.FOCUS_DOWN)
        }

        return textView
    }

    private fun startVoiceCall() {
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO)
            != PackageManager.PERMISSION_GRANTED) {
            Toast.makeText(this, "需要麦克风权限", Toast.LENGTH_SHORT).show()
            finish()
            return
        }

        val voiceConfig = secureStorage.getRealtimeVoiceConfig()
        if (voiceConfig == null) {
            Toast.makeText(this, "请先配置实时语音服务", Toast.LENGTH_SHORT).show()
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
                    Log.i(TAG, "连接成功，开始录音")
                    startRecording()
                } else {
                    Log.w(TAG, "等待连接超时")
                }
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

    private fun getVoiceIdForRole(role: BotRole): String {
        return secureStorage.getRoleRealtimeVoice(role.id)
    }

    /**
     * 开始录音 - 使用 VAD 检测语音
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

                Log.i(TAG, "录音开始")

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

                Log.i(TAG, "录音结束")
            }

            Log.i(TAG, "Recording started")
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
            Log.e(TAG, "停止录音错误: ${e.message}")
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

        lifecycleScope.launch {
            delay(500)
            finish()
        }
    }

    override fun onDestroy() {
        super.onDestroy()
        stopRecording()
        stopDurationTimer()
        stopAvatarAnimation()

        if (realtimeVoiceService.state.value != RealtimeState.Idle) {
            realtimeVoiceService.disconnect()
        }
    }
}