package com.example.chat.ui.floating.submanagers

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.view.View
import android.widget.ImageButton
import android.widget.Toast
import androidx.core.content.ContextCompat
import com.example.chat.R
import com.example.chat.core.media.MediaManager
import kotlinx.coroutines.flow.MutableStateFlow

/**
 * AI 面板语音输入管理器
 *
 * 负责：
 * - 语音输入模式切换
 * - 录音状态管理
 */
class PanelVoiceInputManager(
    private val context: Context,
    private val mediaManager: MediaManager,
    private val getFloatingView: () -> View?,
    private val updateSendButtonState: () -> Unit
) {
    companion object {
        private const val TAG = "PanelVoiceInputManager"
    }

    // 录音状态
    private var isRecording = false

    // 语音输入模式
    private var isVoiceInputMode = false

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
            view.findViewById<View>(R.id.editTextInput)?.visibility = View.GONE
        }
    }

    /**
     * 切换到文本输入模式
     */
    fun switchToTextInputMode(text: String = "") {
        isVoiceInputMode = false
        isRecording = false

        getFloatingView()?.let { view ->
            view.findViewById<View>(R.id.editTextInput)?.visibility = View.VISIBLE
            if (text.isNotBlank()) {
                view.findViewById<android.widget.EditText>(R.id.editTextInput)?.setText(text)
            }
        }
    }

    /**
     * 处理语音按钮点击
     */
    fun handleVoiceButtonClick(): Boolean {
        if (!isVoiceInputMode) {
            // 检查权限
            if (ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO)
                != PackageManager.PERMISSION_GRANTED) {
                Toast.makeText(context, "需要麦克风权限", Toast.LENGTH_SHORT).show()
                return false
            }
            toggleVoiceInputMode()
            return true
        }
        return false
    }

    /**
     * 是否处于语音输入模式
     */
    fun isVoiceMode(): Boolean = isVoiceInputMode

    /**
     * 是否正在录音
     */
    fun isCurrentlyRecording(): Boolean = isRecording
}