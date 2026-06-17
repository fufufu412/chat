package com.example.chat.core.media

import android.content.Context
import android.net.Uri
import android.util.Base64
import android.util.Log
import com.example.chat.core.error.MediaError
import com.example.chat.infra.asr.ASRService
import com.example.chat.infra.tts.TTSParams
import com.example.chat.infra.tts.TTSService
import com.example.chat.infra.tts.TTSState
import com.example.chat.infra.storage.PreferencesStorage
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import javax.inject.Inject
import javax.inject.Singleton

/**
 * 媒体管理器默认实现
 */
@Singleton
class DefaultMediaManager @Inject constructor(
    private val context: Context,
    private val asrService: ASRService,
    private val ttsService: TTSService,
    private val preferencesStorage: PreferencesStorage
) : MediaManager {

    companion object {
        private const val TAG = "MediaManager"
    }

    // ASR 状态
    private val _isRecording = MutableStateFlow(false)
    override val isRecording: StateFlow<Boolean> = _isRecording.asStateFlow()

    private val _transcription = MutableStateFlow("")
    override val transcription: StateFlow<String> = _transcription.asStateFlow()

    private val _asrError = MutableStateFlow<MediaError?>(null)
    override val asrError: StateFlow<MediaError?> = _asrError.asStateFlow()

    private val _recordingDuration = MutableStateFlow(0)
    override val recordingDuration: StateFlow<Int> = _recordingDuration.asStateFlow()

    // TTS 状态
    private val _isSpeaking = MutableStateFlow(false)
    override val isSpeaking: StateFlow<Boolean> = _isSpeaking.asStateFlow()

    private val _ttsEnabled = MutableStateFlow(preferencesStorage.ttsEnabled)
    override val ttsEnabled: StateFlow<Boolean> = _ttsEnabled.asStateFlow()

    private val _ttsError = MutableStateFlow<MediaError?>(null)
    override val ttsError: StateFlow<MediaError?> = _ttsError.asStateFlow()

    // 录音计时器
    private var recordingTimerJob: Job? = null
    private val ioScope = CoroutineScope(Dispatchers.IO)

    init {
        // 观察 ASR 状态
        ioScope.launch {
            asrService.isListening.collect { isListening ->
                _isRecording.value = isListening
            }
        }

        ioScope.launch {
            asrService.transcription.collect { text ->
                if (_isRecording.value) {
                    _transcription.value = text
                }
            }
        }

        ioScope.launch {
            asrService.error.collect { error ->
                _asrError.value = error
            }
        }

        // 观察 TTS 状态（仅生命周期）
        ioScope.launch {
            ttsService.state.collect { ttsState ->
                _isSpeaking.value = ttsState is TTSState.Speaking
            }
        }

        // 观察 TTS 错误（独立 typed 通道）
        ioScope.launch {
            ttsService.error.collect { error ->
                _ttsError.value = error
            }
        }
    }

    override suspend fun startRecording(): Result<Unit> {
        val result = asrService.startListening()
        if (result.isFailure) {
            // 优先保留 typed MediaError（让上游能区分"未配置"等可操作错误）
            val original = result.exceptionOrNull()
            val typed: MediaError = when (original) {
                is MediaError -> original
                else -> MediaError.Recording.Interrupted(original ?: RuntimeException("录音启动失败"))
            }
            _asrError.value = typed
            return Result.failure(typed)
        }

        // 开始计时
        recordingTimerJob?.cancel()
        recordingTimerJob = ioScope.launch {
            var duration = 0
            while (true) {
                delay(1000)
                duration++
                _recordingDuration.value = duration
            }
        }

        return Result.success(Unit)
    }

    override fun stopRecording(): String {
        recordingTimerJob?.cancel()
        recordingTimerJob = null

        // 停止录音
        ioScope.launch {
            asrService.stopListening()
        }

        // 获取识别结果
        val text = _transcription.value

        // 重置状态
        _recordingDuration.value = 0
        _transcription.value = ""

        return text
    }

    override fun cancelRecording() {
        recordingTimerJob?.cancel()
        recordingTimerJob = null

        ioScope.launch {
            asrService.stopListening()
        }

        // 清除所有录音相关状态
        _transcription.value = ""
        _recordingDuration.value = 0
    }

    override suspend fun speak(text: String, params: TTSParams): Result<Unit> {
        if (!_ttsEnabled.value) {
            return Result.success(Unit)
        }

        val voiceName = params.voiceName ?: preferencesStorage.ttsVoiceName
        val result = ttsService.speak(text, TTSParams(
            voiceName = voiceName,
            emotion = params.emotion,
            emotionScale = params.emotionScale
        ))

        if (result.isFailure) {
            Log.e(TAG, "TTS speak failed: ${result.exceptionOrNull()?.message}")
        }

        return result
    }

    override fun stopSpeaking() {
        ttsService.stop()
    }

    override fun toggleTtsEnabled() {
        val newEnabled = !_ttsEnabled.value
        preferencesStorage.ttsEnabled = newEnabled
        _ttsEnabled.value = newEnabled
    }

    override suspend fun processImageUri(uri: String): Result<String> {
        return try {
            val parsedUri = Uri.parse(uri)
            val inputStream = context.contentResolver.openInputStream(parsedUri)
            val bytes = inputStream?.readBytes()
            inputStream?.close()

            if (bytes != null) {
                val base64 = Base64.encodeToString(bytes, Base64.NO_WRAP)
                Result.success(base64)
            } else {
                Result.failure(Exception("Failed to read image bytes"))
            }
        } catch (e: Exception) {
            Log.e(TAG, "Failed to process image URI: ${e.message}")
            Result.failure(e)
        }
    }

    override fun release() {
        ttsService.release()
        asrService.release()
    }
}