package com.example.chat.ui.chat.adapter

import android.annotation.SuppressLint
import android.util.Log
import android.view.View
import androidx.core.view.isVisible
import androidx.recyclerview.widget.RecyclerView
import coil.load
import com.example.chat.R
import com.example.chat.databinding.ItemMessageVoiceBinding
import com.example.chat.ui.chat.ChatUiMessage
import com.example.chat.ui.chat.player.AudioPlayerController
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.io.File

/**
 * TTS 语音消息 ViewHolder
 */
class VoiceMessageViewHolder(
    private val binding: ItemMessageVoiceBinding,
    private val audioPlayerController: AudioPlayerController?,
    private val onBotMessageDoubleClick: ((String) -> Unit)? = null,
    private val onMessageLongClick: ((ChatUiMessage, View) -> Unit)? = null
) : RecyclerView.ViewHolder(binding.root) {

    init {
        AvatarClipHelper.applyRoundedRectClip(binding.imageBotAvatar)
    }

    companion object {
        // 当前显示文本覆盖层的 ViewHolder 引用
        @SuppressLint("StaticFieldLeak")
        private var currentTextOverlayHolder: VoiceMessageViewHolder? = null

        // LOADING 状态最大等待时长（10 分钟）—— 超过则自动停止计时器
        // 防止 TTS 失败/未配置等异常路径下消息永久停留在 LOADING
        private const val MAX_LOADING_DURATION_MS = 10L * 60L * 1000L

        /**
         * 关闭当前显示的文本覆盖层
         */
        fun hideCurrentTextOverlay() {
            currentTextOverlayHolder?.let { holder ->
                holder.binding.textOverlay.isVisible = false
                holder.binding.root.setOnClickListener(null)
                currentTextOverlayHolder = null
            }
        }
    }

    private var waveAnimationJob: Job? = null
    private var stateCollectionJob: Job? = null
    private var timerJob: Job? = null  // 计时器 + 动画
    private var scope = CoroutineScope(
        Dispatchers.Main + SupervisorJob()
    )

    // 双击检测
    private val doubleClickDetector = DoubleClickDetector()
    private var currentMessage: ChatUiMessage? = null

    /**
     * 音频状态增量更新：仅更新加载/播放状态，不重载头像/布局。
     * 用于 PAYLOAD_AUDIO_CHANGED 场景。
     */
    fun updateAudioState(message: ChatUiMessage) {
        currentMessage = message
        val audioPath = message.audioFilePath

        if (message.type == "TTS_AUDIO_LOADING" || message.isAudioLoading) {
            binding.voiceContainer.isEnabled = false
            startTimerWithAnimation(message.timestamp)
        } else if (audioPath != null) {
            binding.voiceContainer.isEnabled = true
            binding.textDuration.text = formatDuration(message.audioDuration)
            stopTimerAndAnimation()
            binding.voiceContainer.setOnClickListener {
                audioPlayerController?.togglePlay(audioPath, message.id)
            }
            binding.voiceContainer.setOnLongClickListener {
                currentMessage?.let { msg -> onMessageLongClick?.invoke(msg, binding.voiceContainer) }
                true
            }
        } else {
            binding.textDuration.text = formatDuration(message.audioDuration)
            stopTimerAndAnimation()
        }
    }

    fun bind(message: ChatUiMessage, showTimestamp: Boolean, botAvatarPath: String?) {
        val audioPath = message.audioFilePath
        currentMessage = message

        // 调试日志：跟踪 bind 调用
        Log.d("VoiceMessageViewHolder", "bind: id=${message.id}, type=${message.type}, isAudioLoading=${message.isAudioLoading}, audioPath=$audioPath")

        // 先停止之前的动画和计时器，避免状态混乱
        stopTimerAndAnimation()

        // 重置状态：确保文本覆盖层默认隐藏
        binding.textOverlay.isVisible = false
        binding.root.setOnClickListener(null)

        // 时间戳
        binding.textTime.isVisible = showTimestamp
        if (showTimestamp) {
            binding.textTime.text = formatTimestampStatic(message.timestamp)
        }

        // Bot 头像
        if (botAvatarPath != null) {
            val avatarFile = File(botAvatarPath)
            if (avatarFile.exists()) {
                binding.imageBotAvatar.load(avatarFile) {
                    crossfade(true)
                    placeholder(R.drawable.icon)
                    error(R.drawable.icon)
                }
                binding.imageBotAvatar.isVisible = true
            } else {
                binding.imageBotAvatar.isVisible = false
            }
        } else {
            binding.imageBotAvatar.isVisible = false
        }

        // 双击头像显示日志
        binding.imageBotAvatar.setOnClickListener {
            if (doubleClickDetector.isDoubleClick(message.id)) {
                // 使用 logMessageId（如果存在）来查询日志，否则使用 message.id
                val logId = message.logMessageId ?: message.id
                Log.d("ChatMessageAdapter", "VoiceMessage avatar double click triggered for message: ${message.id}, using logId: $logId")
                onBotMessageDoubleClick?.invoke(logId)
            }
        }

        // 时长显示
        val duration = message.audioDuration

        // 加载状态（TTS_AUDIO_LOADING 或 isAudioLoading=true）- 显示计时器 + 动画
        if (message.type == "TTS_AUDIO_LOADING" || message.isAudioLoading) {
            binding.voiceContainer.isEnabled = false
            // 启动计时器和动画（合并为一个协程，同步工作）
            startTimerWithAnimation(message.timestamp)
        } else if (audioPath != null) {
            binding.voiceContainer.isEnabled = true
            binding.textDuration.text = formatDuration(duration)
            stopTimerAndAnimation()  // 停止计时器和动画

            // 点击播放/暂停
            binding.voiceContainer.setOnClickListener {
                audioPlayerController?.togglePlay(audioPath, message.id)
            }

            // 长按显示上下文菜单
            binding.voiceContainer.setOnLongClickListener {
                currentMessage?.let { msg -> onMessageLongClick?.invoke(msg, binding.voiceContainer) }
                true
            }
        } else {
            binding.textDuration.text = formatDuration(duration)
            stopTimerAndAnimation()  // 停止计时器和动画
        }

        // 长按整条消息显示上下文菜单（与 voiceContainer 长按一致）
        binding.root.setOnLongClickListener {
            onMessageLongClick?.invoke(message, binding.voiceContainer)
            true
        }

        // 观察播放状态
        audioPlayerController?.getState(message.id)?.let { stateFlow ->
            // 取消之前的收集任务，避免重复收集
            stateCollectionJob?.cancel()
            stateCollectionJob = scope.launch {
                stateFlow.collect { state ->
                    if (state.isPlaying) {
                        startWaveAnimation()
                    } else {
                        stopWaveAnimation()
                    }
                }
            }
        }
    }

    @SuppressLint("DefaultLocale")
    private fun formatDuration(seconds: Int): String {
        val minutes = seconds / 60
        val secs = seconds % 60
        return String.format("%02d:%02d", minutes, secs)
    }

    private fun startWaveAnimation() {
        waveAnimationJob?.cancel()
        waveAnimationJob = scope.launch {
            var index = 0
            while (true) {
                binding.wave1.alpha = if (index == 0) 1.0f else 0.4f
                binding.wave2.alpha = if (index == 1) 1.0f else 0.6f
                binding.wave3.alpha = if (index == 2) 1.0f else 0.8f
                index = (index + 1) % 3
                delay(200)
            }
        }
    }

    private fun stopWaveAnimation() {
        waveAnimationJob?.cancel()
        waveAnimationJob = null
        binding.wave1.alpha = 0.6f
        binding.wave2.alpha = 0.8f
        binding.wave3.alpha = 1.0f
    }

    /**
     * 启动计时器和动画（同步工作）
     */
    private fun startTimerWithAnimation(startTimestamp: Long) {
        Log.d("VoiceMessageViewHolder", "startTimerWithAnimation: cancelling existing timerJob=${timerJob?.isActive}")
        timerJob?.cancel()
        timerJob = scope.launch {
            Log.d("VoiceMessageViewHolder", "timerJob started")
            var waveIndex = 0
            val maxElapsedMs = MAX_LOADING_DURATION_MS
            while (true) {
                val elapsedMs = System.currentTimeMillis() - startTimestamp
                // 防御：若消息因 TTS 失败/未配置等原因卡在 LOADING 状态，
                // 超过最大等待时间后停止计时器，避免声波动画与秒表永远运行
                if (elapsedMs > maxElapsedMs) {
                    Log.w("VoiceMessageViewHolder", "timerJob exceeded max duration, stopping")
                    stopTimerAndAnimation()
                    return@launch
                }
                // 更新计时器
                val elapsedSeconds = (elapsedMs / 1000).toInt()
                binding.textDuration.text = formatDuration(elapsedSeconds)

                // 更新声波动画（三个声波依次闪烁）
                binding.wave1.alpha = if (waveIndex == 0) 1.0f else 0.4f
                binding.wave2.alpha = if (waveIndex == 1) 1.0f else 0.6f
                binding.wave3.alpha = if (waveIndex == 2) 1.0f else 0.8f
                waveIndex = (waveIndex + 1) % 3

                delay(333)  // 约 3 次动画/秒，与计时器同步
            }
        }
    }

    /**
     * 停止计时器和动画
     */
    private fun stopTimerAndAnimation() {
        Log.d("VoiceMessageViewHolder", "stopTimerAndAnimation: timerJob=${timerJob?.isActive}")
        timerJob?.cancel()
        timerJob = null
        // 恢复声波默认状态
        binding.wave1.alpha = 0.6f
        binding.wave2.alpha = 0.8f
        binding.wave3.alpha = 1.0f
    }

    private fun showTextOverlay(text: String) {
        // 关闭之前显示的覆盖层
        currentTextOverlayHolder?.let { holder ->
            holder.binding.textOverlay.isVisible = false
            holder.binding.root.setOnClickListener(null)
        }

        // 显示当前覆盖层
        binding.textContent.text = text
        binding.textOverlay.isVisible = true
        currentTextOverlayHolder = this

        binding.root.setOnClickListener {
            binding.textOverlay.isVisible = false
            binding.root.setOnClickListener(null)
            currentTextOverlayHolder = null
        }
    }

    fun unbind() {
        waveAnimationJob?.cancel()
        waveAnimationJob = null
        stateCollectionJob?.cancel()
        stateCollectionJob = null
        timerJob?.cancel()
        timerJob = null
        // 取消整个 scope，防止协程泄漏（包括任何未被单独追踪的子协程）
        scope.cancel()
        scope = CoroutineScope(Dispatchers.Main + SupervisorJob())
        // 清除点击监听器，避免内存泄漏
        binding.root.setOnClickListener(null)
        binding.voiceContainer.setOnClickListener(null)
        binding.voiceContainer.setOnLongClickListener(null)
        binding.imageBotAvatar.setOnClickListener(null)
        // 清除静态引用，防止已回收的 ViewHolder 被持有
        if (currentTextOverlayHolder === this) {
            currentTextOverlayHolder = null
        }
        currentMessage = null
    }
}
