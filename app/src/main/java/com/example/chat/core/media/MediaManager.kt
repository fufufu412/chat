package com.example.chat.core.media

import com.example.chat.core.error.MediaError
import com.example.chat.infra.tts.TTSParams
import kotlinx.coroutines.flow.StateFlow

/**
 * 媒体管理器接口
 * 职责：ASR录音、TTS语音合成、录音状态管理
 */
interface MediaManager {
    // ASR 状态流
    val isRecording: StateFlow<Boolean>
    val transcription: StateFlow<String>
    val asrError: StateFlow<MediaError?>
    val recordingDuration: StateFlow<Int>

    // TTS 状态流
    val isSpeaking: StateFlow<Boolean>
    val ttsEnabled: StateFlow<Boolean>
    val ttsError: StateFlow<MediaError?>

    // ASR 操作
    suspend fun startRecording(): Result<Unit>
    fun stopRecording(): String  // 返回识别结果
    fun cancelRecording()

    // TTS 操作
    suspend fun speak(text: String, params: TTSParams = TTSParams()): Result<Unit>
    fun stopSpeaking()
    fun toggleTtsEnabled()

    // 图片处理
    suspend fun processImageUri(uri: String): Result<String>  // 返回 Base64

    // 生命周期
    fun release()
}