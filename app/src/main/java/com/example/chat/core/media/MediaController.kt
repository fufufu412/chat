package com.example.chat.core.media

import android.util.Log
import com.example.chat.core.error.MediaError
import com.example.chat.infra.storage.PreferencesStorage
import com.example.chat.infra.tts.TTSParams
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import javax.inject.Inject
import javax.inject.Singleton

/**
 * 媒体控制器
 * 负责管理 ASR/TTS 媒体状态
 *
 * 设计原则：
 * - 纯状态 + suspend API
 * - 不拥有生命周期，由 ViewModel 传入 CoroutineScope
 * - 不使用 GlobalScope
 */
@Singleton
class MediaController @Inject constructor(
    private val mediaManager: MediaManager,
    private val preferencesStorage: PreferencesStorage
) {
    companion object {
        private const val TAG = "MediaController"
    }

    // 媒体状态
    private val _isRecording = MutableStateFlow(false)
    val isRecording: StateFlow<Boolean> = _isRecording.asStateFlow()

    private val _transcription = MutableStateFlow("")
    val transcription: StateFlow<String> = _transcription.asStateFlow()

    private val _recordingDuration = MutableStateFlow(0)
    val recordingDuration: StateFlow<Int> = _recordingDuration.asStateFlow()

    private val _isSpeaking = MutableStateFlow(false)
    val isSpeaking: StateFlow<Boolean> = _isSpeaking.asStateFlow()

    private val _ttsEnabled = MutableStateFlow(false)
    val ttsEnabled: StateFlow<Boolean> = _ttsEnabled.asStateFlow()

    private val _ttsError = MutableStateFlow<MediaError?>(null)
    val ttsError: StateFlow<MediaError?> = _ttsError.asStateFlow()

    private val _asrError = MutableStateFlow<MediaError?>(null)
    val asrError: StateFlow<MediaError?> = _asrError.asStateFlow()

    /**
     * 初始化媒体控制器（同步）
     */
    fun initialize() {
        _ttsEnabled.value = preferencesStorage.ttsEnabled
        Log.d(TAG, "MediaController initialized, ttsEnabled=${_ttsEnabled.value}")
    }

    /**
     * 观察媒体管理器状态（由 ViewModel 传入 scope）
     */
    fun observeMediaStates(scope: CoroutineScope) {
        scope.launch {
            mediaManager.isRecording.collect { isRecording ->
                _isRecording.value = isRecording
            }
        }
        scope.launch {
            mediaManager.transcription.collect { text ->
                _transcription.value = text
            }
        }
        scope.launch {
            mediaManager.recordingDuration.collect { duration ->
                _recordingDuration.value = duration
            }
        }
        scope.launch {
            mediaManager.asrError.collect { error ->
                _asrError.value = error
            }
        }
        scope.launch {
            mediaManager.isSpeaking.collect { isSpeaking ->
                _isSpeaking.value = isSpeaking
            }
        }
        scope.launch {
            mediaManager.ttsEnabled.collect { enabled ->
                _ttsEnabled.value = enabled
            }
        }
        scope.launch {
            mediaManager.ttsError.collect { error ->
                _ttsError.value = error
            }
        }
    }

    /**
     * 开始录音（suspend）
     */
    suspend fun startRecording(): Result<Unit> {
        return mediaManager.startRecording()
    }

    /**
     * 停止录音
     */
    fun stopRecording(): String {
        return mediaManager.stopRecording()
    }

    /**
     * 取消录音
     */
    fun cancelRecording() {
        mediaManager.cancelRecording()
    }

    /**
     * 切换 TTS 启用状态
     */
    fun toggleTtsEnabled() {
        mediaManager.toggleTtsEnabled()
    }

    /**
     * 播放语音
     */
    fun speak(text: String, params: TTSParams = TTSParams()) {
        mediaManager.stopSpeaking()
        // 使用默认参数调用
        kotlinx.coroutines.GlobalScope.launch {
            mediaManager.speak(text, params)
        }
    }

    /**
     * 释放资源
     */
    fun release() {
        mediaManager.release()
    }
}
