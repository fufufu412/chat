package com.example.chat.infra.tts

import android.content.Context
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.speech.tts.Voice
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import java.util.*
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Text-to-Speech service interface
 */
interface TTSService {
    val isInitialized: StateFlow<Boolean>
    val state: StateFlow<TTSState>
    suspend fun speak(text: String, params: TTSParams = TTSParams()): Result<Unit>
    fun stop()
    fun release()

    /**
     * 设置音频数据回调（用于录音保存）
     * 回调会在每次收到音频数据时触发
     */
    fun setAudioDataCallback(callback: ((ByteArray) -> Unit)?) {}
}

/**
 * TTS parameters
 */
data class TTSParams(
    val language: String = "zh-CN",
    val pitch: Float = 1.0f,
    val speechRate: Float = 1.0f,
    val voiceName: String? = null,
    val emotion: String? = null,        // TTS情感参数，如 "happy", "sad", "angry" 等
    val emotionScale: Int? = null       // 情感强度，范围1-5，默认为4
)

/**
 * Android TTS Service implementation
 */
@Singleton
class AndroidTTSService @Inject constructor(
    private val context: Context
) : TTSService {

    private var tts: TextToSpeech? = null
    private var isReady = false
    private var availableVoices: List<Voice> = emptyList()

    private val _isInitialized = MutableStateFlow(false)
    override val isInitialized: StateFlow<Boolean> = _isInitialized.asStateFlow()

    private val scope = CoroutineScope(Dispatchers.Main + SupervisorJob())
    private var currentJob: Job? = null

    init {
        initialize()
    }

    private fun initialize() {
        tts = TextToSpeech(context) { status ->
            if (status == TextToSpeech.SUCCESS) {
                isReady = true
                _isInitialized.value = true
                tts?.language = Locale.CHINA

                // Store available voices
                availableVoices = tts?.voices?.toList() ?: emptyList()
            }
        }

        tts?.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
            override fun onStart(utteranceId: String?) {}

            override fun onDone(utteranceId: String?) {
                scope.launch {
                    _state.emit(TTSState.Idle)
                }
            }

            @Deprecated("Deprecated in Java")
            override fun onError(utteranceId: String?) {
                scope.launch {
                    _state.emit(TTSState.Error("TTS error"))
                }
            }

            override fun onError(utteranceId: String?, errorCode: Int) {
                scope.launch {
                    _state.emit(TTSState.Error("TTS error: $errorCode"))
                }
            }
        })
    }

    private val _state = MutableStateFlow<TTSState>(TTSState.Idle)
    override val state: StateFlow<TTSState> = _state.asStateFlow()

    override suspend fun speak(text: String, params: TTSParams): Result<Unit> {
        return withContext(Dispatchers.Main) {
            if (!isReady) {
                return@withContext Result.failure(IllegalStateException("TTS not ready"))
            }

            try {
                _state.emit(TTSState.Speaking)

                currentJob?.cancel()

                val utteranceId = UUID.randomUUID().toString()

                tts?.apply {
                    setPitch(params.pitch)
                    setSpeechRate(params.speechRate)

                    // Try to set voice if specified in params
                    if (params.voiceName != null) {
                        val voice = availableVoices.find { it.name == params.voiceName }
                        if (voice != null) {
                            setVoice(voice)
                        } else {
                            language = Locale.forLanguageTag(params.language)
                        }
                    } else {
                        language = Locale.forLanguageTag(params.language)
                    }
                }

                tts?.speak(text, TextToSpeech.QUEUE_FLUSH, null, utteranceId)

                Result.success(Unit)
            } catch (e: Exception) {
                _state.emit(TTSState.Error(e.message ?: "Unknown error"))
                Result.failure(e)
            }
        }
    }

    override fun stop() {
        currentJob?.cancel()
        tts?.stop()
        scope.launch {
            _state.emit(TTSState.Idle)
        }
    }

    override fun release() {
        stop()
        tts?.shutdown()
        tts = null
        isReady = false
        _isInitialized.value = false
        scope.cancel()
    }
}

/**
 * TTS State
 */
sealed class TTSState {
    data object Idle : TTSState()
    data object Speaking : TTSState()
    data class Error(val message: String) : TTSState()
}
