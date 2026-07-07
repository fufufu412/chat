package com.example.chat.ui.chat.voice

import android.view.View
import androidx.compose.runtime.Composable
import androidx.compose.ui.platform.ComposeView
import com.example.chat.ui.components.VoiceRecordingOverlay

/**
 * 语音录制 Overlay 状态管理委托。
 *
 * 单一职责：
 * - 维护录音 Overlay 的 3 个状态字段（可见性、时长、实时转录文字）
 * - 驱动 ComposeView 的 setContent 刷新
 * - 暴露 show/hide 给 Activity 调用
 * - 暴露 updateFromState 给 updateUI 调用
 *
 * 注意：不持有录音权限或 AudioRecord 实例，只负责 Overlay 视觉状态。
 */
class VoiceRecordingController(
    private val composeView: ComposeView
) {

    /** Overlay 当前是否可见 */
    private var isVisible: Boolean = false

    /** 录音时长（秒） */
    private var duration: Int = 0

    /** 实时语音识别文字 */
    private var transcriptionText: String = ""

    /**
     * 初始化 ComposeView 的内容。
     * 在 Activity.onCreate 中调用，确保 Compose 内容已设置。
     */
    fun setup() {
        composeView.setContent {
            VoiceRecordingOverlay(
                isVisible = isVisible,
                duration = duration,
                transcriptionText = transcriptionText
            )
        }
    }

    /**
     * 显示或隐藏录音 Overlay。
     *
     * @param show true 时显示；false 时隐藏并重置 duration 和 transcriptionText
     */
    fun showOverlay(show: Boolean) {
        isVisible = show
        if (!show) {
            duration = 0
            transcriptionText = ""
        }
        composeView.visibility = if (show) View.VISIBLE else View.GONE
        updateComposeContent()
    }

    /**
     * 从 ChatUiState 同步录音状态并刷新 Compose。
     * 由 Activity.updateUI 调用，仅在 isRecording 时更新 duration 和 transcription。
     *
     * @param recordingDuration 录音时长（秒）
     * @param liveTranscription 实时语音识别文字
     */
    fun updateFromState(recordingDuration: Int, liveTranscription: String) {
        duration = recordingDuration
        transcriptionText = liveTranscription
        updateComposeContent()
    }

    private fun updateComposeContent() {
        composeView.setContent {
            VoiceRecordingOverlay(
                isVisible = isVisible,
                duration = duration,
                transcriptionText = transcriptionText
            )
        }
    }
}
