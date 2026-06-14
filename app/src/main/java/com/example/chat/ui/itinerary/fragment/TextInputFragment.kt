package com.example.chat.ui.itinerary.fragment

import android.Manifest
import android.annotation.SuppressLint
import android.content.pm.PackageManager
import android.os.Bundle
import android.view.MotionEvent
import android.view.View
import android.widget.ImageView
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.ui.platform.ComposeView
import androidx.core.content.ContextCompat
import androidx.fragment.app.Fragment
import androidx.lifecycle.lifecycleScope
import com.example.chat.R
import com.example.chat.core.error.ErrorPresenter
import com.example.chat.infra.asr.ASRService
import com.example.chat.ui.common.UiNotifier
import com.example.chat.ui.components.VoiceRecordingOverlay
import com.example.chat.ui.itinerary.ItineraryActivity
import com.google.android.material.button.MaterialButton
import com.google.android.material.snackbar.Snackbar
import com.google.android.material.textfield.TextInputEditText
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import javax.inject.Inject

/**
 * Text Input Fragment - 支持长按语音输入（类似微信）
 */
@AndroidEntryPoint
class TextInputFragment : Fragment(R.layout.fragment_itinerary_text_input) {

    @Inject
    lateinit var asrService: ASRService

    @Inject
    lateinit var errorPresenter: ErrorPresenter

    private var isRecording = false
    private var recordingStartTime = 0L

    // UI 组件
    private lateinit var btnVoiceInput: View
    private lateinit var iconMic: ImageView
    private lateinit var iconRecording: ImageView
    private lateinit var voiceRecordingComposeView: ComposeView
    private lateinit var editItinerary: TextInputEditText

    // 录音浮层状态
    private var isVoiceRecordingVisible = false
    private var voiceRecordingDuration = 0
    private var voiceTranscriptionText = ""
    private var recordingDurationJob: Job? = null

    private val permissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { isGranted ->
        if (isGranted) {
            startRecording()
        } else {
            UiNotifier.error(requireView(), "需要麦克风权限才能使用语音输入")
        }
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)

        val activity = requireActivity() as ItineraryActivity

        // 初始化 UI 组件
        editItinerary = view.findViewById(R.id.editItinerary)
        btnVoiceInput = view.findViewById(R.id.btnVoiceInput)
        iconMic = view.findViewById(R.id.iconMic)
        iconRecording = view.findViewById(R.id.iconRecording)
        voiceRecordingComposeView = view.findViewById(R.id.voiceRecordingComposeView)

        // 解析按钮点击
        view.findViewById<MaterialButton>(R.id.btnParse)
            .setOnClickListener {
                val text = editItinerary.text?.toString() ?: ""
                activity.parseItinerary(text)
            }

        // 麦克风按钮 - 长按录音
        btnVoiceInput.setOnTouchListener { _, event ->
            when (event.action) {
                MotionEvent.ACTION_DOWN -> {
                    checkPermissionAndStartRecording()
                    true
                }
                MotionEvent.ACTION_UP -> {
                    // 松手停止并识别
                    stopRecording()
                    true
                }
                MotionEvent.ACTION_CANCEL -> {
                    cancelRecording()
                    true
                }
                else -> false
            }
        }

        // 监听 ASR 结果 - 实时更新浮层显示
        viewLifecycleOwner.lifecycleScope.launch {
            asrService.transcription.collect { text ->
                if (isRecording && text.isNotEmpty()) {
                    voiceTranscriptionText = text
                    updateComposeOverlay()
                }
            }
        }

        // 监听 ASR 错误
        viewLifecycleOwner.lifecycleScope.launch {
            asrService.error.collect { error ->
                if (error != null) {
                    // 路由到 ErrorPresenter 得到 userMessage（typed → 友好文案）
                    UiNotifier.error(view, errorPresenter.present(error).userMessage)
                    hideRecordingOverlay()
                }
            }
        }

        // 监听录音状态
        viewLifecycleOwner.lifecycleScope.launch {
            asrService.isListening.collect { listening ->
                if (!listening && isRecording) {
                    // ASR 自动停止（例如识别完成）
                    hideRecordingOverlay()
                }
            }
        }
    }

    private fun checkPermissionAndStartRecording() {
        if (PackageManager.PERMISSION_GRANTED ==
            ContextCompat.checkSelfPermission(
                requireContext(),
                Manifest.permission.RECORD_AUDIO
            )
        ) {
            startRecording()
        } else {
            permissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
        }
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun startRecording() {
        isRecording = true
        recordingStartTime = System.currentTimeMillis()

        // 更新 UI
        showRecordingOverlay()

        // 开始录音
        viewLifecycleOwner.lifecycleScope.launch {
            asrService.startListening()
        }

        // 开始计时
        recordingDurationJob?.cancel()
        recordingDurationJob = viewLifecycleOwner.lifecycleScope.launch {
            var duration = 0
            while (isActive) {
                delay(1000)
                duration++
                voiceRecordingDuration = duration
                updateComposeOverlay()
            }
        }
    }

    private fun stopRecording() {
        if (!isRecording) return

        val duration = System.currentTimeMillis() - recordingStartTime
        if (duration < 500) {
            // 录音时间太短，取消
            cancelRecording()
            return
        }

        isRecording = false
        recordingDurationJob?.cancel()
        recordingDurationJob = null
        hideRecordingOverlay()

        // 停止录音，等待识别结果
        asrService.stopListening()

        // 将识别结果注入输入框
        viewLifecycleOwner.lifecycleScope.launch {
            delay(300) // 等待识别结果
            val text = asrService.transcription.value
            if (text.isNotEmpty()) {
                val currentText = editItinerary.text?.toString() ?: ""
                val newText = if (currentText.isEmpty()) text else "$currentText $text"
                editItinerary.setText(newText)
                editItinerary.setSelection(newText.length)
            }
        }
    }

    private fun cancelRecording() {
        if (!isRecording) return

        isRecording = false
        recordingDurationJob?.cancel()
        recordingDurationJob = null
        hideRecordingOverlay()

        // 取消录音，不使用识别结果
        asrService.stopListening()

        view?.let {
            UiNotifier.info(it, "已取消语音输入")
        }
    }

    private fun showRecordingOverlay() {
        // 更新麦克风按钮状态
        iconMic.visibility = View.GONE
        iconRecording.visibility = View.VISIBLE

        // 重置状态
        isVoiceRecordingVisible = true
        voiceRecordingDuration = 0
        voiceTranscriptionText = ""

        // 显示 Compose 浮层
        voiceRecordingComposeView.visibility = View.VISIBLE
        updateComposeOverlay()
    }

    private fun hideRecordingOverlay() {
        // 更新麦克风按钮状态
        iconMic.visibility = View.VISIBLE
        iconRecording.visibility = View.GONE

        // 隐藏 Compose 浮层
        isVoiceRecordingVisible = false
        voiceRecordingDuration = 0
        voiceTranscriptionText = ""
        updateComposeOverlay()
        voiceRecordingComposeView.visibility = View.GONE
    }

    private fun updateComposeOverlay() {
        voiceRecordingComposeView.setContent {
            VoiceRecordingOverlay(
                isVisible = isVoiceRecordingVisible,
                duration = voiceRecordingDuration,
                transcriptionText = voiceTranscriptionText
            )
        }
    }

    override fun onDestroyView() {
        super.onDestroyView()
        if (isRecording) {
            asrService.stopListening()
        }
        recordingDurationJob?.cancel()
        recordingDurationJob = null
    }
}