package com.example.chat.ui.floating

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.util.Log
import android.view.View
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageButton
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.core.content.ContextCompat
import com.example.chat.R
import com.example.chat.ui.floating.model.FloatingChatUiState
import com.example.chat.ui.floating.animation.FloatingChatAnimations
import com.example.chat.core.media.MediaManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * 语音输入管理器
 */
class VoiceInputManager(
    private val context: Context,
    private val mediaManager: MediaManager,
    private val scope: kotlinx.coroutines.CoroutineScope,
    private val getFloatingView: () -> View?,
    private val updateWindowFocusable: (Boolean) -> Unit,
    private val updateSendButtonState: () -> Unit,
    private val updateFloatingUI: () -> Unit
) {
    companion object {
        private const val TAG = "VoiceInputManager"
    }

    // 录音状态（可能在协程中读写，需要 volatile 保证可见性）
    @Volatile
    private var isRecording = false

    // 语音输入模式
    private var isVoiceInputMode = false

    private val _state = MutableStateFlow(VoiceInputState())
    val state: StateFlow<VoiceInputState> = _state.asStateFlow()

    /**
     * 切换语音输入模式
     */
    fun toggleVoiceInputMode() {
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
        getFloatingView()?.let { view ->
            // 隐藏输入框，显示语音输入容器
            view.findViewById<EditText>(R.id.editTextInput)?.visibility = View.GONE
            view.findViewById<FrameLayout>(R.id.voiceInputContainer)?.visibility = View.VISIBLE

            // 切换按钮图标为键盘
            view.findViewById<ImageButton>(R.id.btnVoice)?.setImageResource(R.drawable.ic_keyboard)

            // 显示提示文字
            view.findViewById<TextView>(R.id.textVoiceHint)?.text = "长按开始录音"
            view.findViewById<TextView>(R.id.textVoiceHint)?.visibility = View.VISIBLE
            view.findViewById<LinearLayout>(R.id.recordingAnimationContainer)?.visibility = View.GONE
            view.findViewById<TextView>(R.id.textLiveTranscription)?.visibility = View.GONE
        }
    }

    /**
     * 切换到文本输入模式
     */
    fun switchToTextInputMode(text: String = "") {
        isVoiceInputMode = false

        // 如果正在录音，先停止
        if (isRecording) {
            stopRecording()
        }

        getFloatingView()?.let { view ->
            // 显示输入框，隐藏语音输入容器
            view.findViewById<EditText>(R.id.editTextInput)?.visibility = View.VISIBLE
            view.findViewById<FrameLayout>(R.id.voiceInputContainer)?.visibility = View.GONE

            // 切换按钮图标为麦克风
            view.findViewById<ImageButton>(R.id.btnVoice)?.setImageResource(R.drawable.ic_mic)

            // 如果有识别结果，填充到输入框
            if (text.isNotBlank()) {
                view.findViewById<EditText>(R.id.editTextInput)?.setText(text)
            }

            // 确保窗口可以获取焦点，允许输入框编辑
            updateWindowFocusable(false)
        }
    }

    /**
     * 处理语音输入容器的触摸事件
     */
    fun handleVoiceInputTouch(event: android.view.MotionEvent): Boolean {
        if (!isVoiceInputMode) return false

        when (event.action) {
            android.view.MotionEvent.ACTION_DOWN -> {
                getFloatingView()?.findViewById<TextView>(R.id.textVoiceHint)?.text = "松开结束录音"
                startRecording()
                return true
            }
            android.view.MotionEvent.ACTION_UP, android.view.MotionEvent.ACTION_CANCEL -> {
                getFloatingView()?.findViewById<TextView>(R.id.textVoiceHint)?.text = "长按开始录音"
                stopRecording()
                return true
            }
        }
        return false
    }

    /**
     * 开始录音
     */
    private fun startRecording() {
        if (isRecording) return

        // 检查录音权限
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO)
            != PackageManager.PERMISSION_GRANTED) {
            Toast.makeText(context, "需要麦克风权限", Toast.LENGTH_SHORT).show()
            return
        }

        Log.i(TAG, "开始录音")
        isRecording = true

        // 更新 UI
        getFloatingView()?.let { view ->
            view.findViewById<TextView>(R.id.textVoiceHint)?.visibility = View.GONE
            view.findViewById<LinearLayout>(R.id.recordingAnimationContainer)?.visibility = View.VISIBLE
            view.findViewById<TextView>(R.id.textLiveTranscription)?.visibility = View.GONE
        }

        // 启动录音动画
        getFloatingView()?.let { FloatingChatAnimations.startRecordingAnimation(it) }

        scope.launch {
            val result = mediaManager.startRecording()
            if (result.isFailure) {
                Log.e(TAG, "录音启动失败", result.exceptionOrNull())
                _state.update { it.copy(error = result.exceptionOrNull()?.message ?: "录音启动失败") }
                isRecording = false
                getFloatingView()?.let { FloatingChatAnimations.stopRecordingAnimation(it) }
                withContext(Dispatchers.Main) {
                    getFloatingView()?.let { view ->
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
        getFloatingView()?.let { FloatingChatAnimations.stopRecordingAnimation(it) }

        // 更新 UI
        getFloatingView()?.let { view ->
            view.findViewById<TextView>(R.id.textVoiceHint)?.text = "长按开始录音"
            view.findViewById<TextView>(R.id.textVoiceHint)?.visibility = View.VISIBLE
            view.findViewById<LinearLayout>(R.id.recordingAnimationContainer)?.visibility = View.GONE
        }

        // 停止录音并断开 ASR 连接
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
     * 是否处于语音输入模式
     */
    fun isVoiceMode(): Boolean = isVoiceInputMode

    /**
     * 是否正在录音
     */
    fun isCurrentlyRecording(): Boolean = isRecording

    /**
     * 观察媒体状态
     */
    fun observeMediaStates(uiState: MutableStateFlow<FloatingChatUiState>) {
        scope.launch {
            mediaManager.isRecording.collect { recording ->
                uiState.update { it.copy(isRecording = recording) }
                updateFloatingUI()
            }
        }

        scope.launch {
            mediaManager.transcription.collect { text ->
                if (uiState.value.isRecording && text.isNotBlank()) {
                    uiState.update { it.copy(liveTranscription = text) }
                    // 更新实时转写显示
                    getFloatingView()?.let { view ->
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
                uiState.update { it.copy(recordingDuration = duration) }
            }
        }

        scope.launch {
            mediaManager.isSpeaking.collect { speaking ->
                uiState.update { it.copy(isSpeaking = speaking) }
                updateFloatingUI()
            }
        }

        scope.launch {
            mediaManager.ttsEnabled.collect { enabled ->
                uiState.update { it.copy(ttsEnabled = enabled) }
            }
        }
    }
}

/**
 * 语音输入状态
 */
data class VoiceInputState(
    val error: String? = null
)
