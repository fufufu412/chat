package com.example.chat.infra.asr

import android.content.Context
import android.content.Intent
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.os.Build
import android.os.Bundle
import android.os.ResultReceiver
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import com.example.chat.core.error.MediaError
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Automatic Speech Recognition service interface
 *
 * 错误通道统一为 [MediaError]，与 TTS 对齐；上层（MediaManager / ChatViewModel）
 * 不再做"字符串 → 类型"的猜测分类。
 */
interface ASRService {
    val isListening: StateFlow<Boolean>
    val transcription: StateFlow<String>
    val error: StateFlow<MediaError?>

    suspend fun startListening(): Result<Unit>
    fun stopListening()
    fun release()
}

/**
 * Android ASR Service using built-in SpeechRecognizer
 * Supports both online (cloud) and offline recognition
 */
@Singleton
class AndroidASRService @Inject constructor(
    private val context: Context
) : ASRService {

    private val _isListening = MutableStateFlow(false)
    override val isListening: StateFlow<Boolean> = _isListening.asStateFlow()

    private val _transcription = MutableStateFlow("")
    override val transcription: StateFlow<String> = _transcription.asStateFlow()

    private val _error = MutableStateFlow<MediaError?>(null)
    override val error: StateFlow<MediaError?> = _error.asStateFlow()

    private val scope = CoroutineScope(Dispatchers.IO + SupervisorJob())
    private var speechRecognizer: SpeechRecognizer? = null
    private var audioRecord: AudioRecord? = null
    private var recordingJob: Job? = null

    private val sampleRate = 16000
    private val channelConfig = AudioFormat.CHANNEL_IN_MONO
    private val audioFormat = AudioFormat.ENCODING_PCM_16BIT

    init {
        initSpeechRecognizer()
    }

    private fun initSpeechRecognizer() {
        if (SpeechRecognizer.isRecognitionAvailable(context)) {
            speechRecognizer = SpeechRecognizer.createSpeechRecognizer(context)
            speechRecognizer?.setRecognitionListener(object : RecognitionListener {
                override fun onReadyForSpeech(params: Bundle?) {
                    _isListening.value = true
                }

                override fun onBeginningOfSpeech() {}

                override fun onRmsChanged(rmsdB: Float) {}

                override fun onBufferReceived(buffer: ByteArray?) {}

                override fun onEndOfSpeech() {
                    _isListening.value = false
                }

                override fun onError(error: Int) {
                    _error.value = when (error) {
                        SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS ->
                            MediaError.Recording.PermissionDenied()
                        SpeechRecognizer.ERROR_AUDIO ->
                            MediaError.Recording.NoMic()
                        SpeechRecognizer.ERROR_NETWORK,
                        SpeechRecognizer.ERROR_NETWORK_TIMEOUT,
                        SpeechRecognizer.ERROR_SERVER ->
                            MediaError.ASR.NetworkFailed()
                        SpeechRecognizer.ERROR_NO_MATCH,
                        SpeechRecognizer.ERROR_SPEECH_TIMEOUT ->
                            MediaError.ASR.NoSpeech()
                        else ->
                            MediaError.Recording.Interrupted(RuntimeException("ASR error code=$error"))
                    }
                    _isListening.value = false
                }

                override fun onResults(results: Bundle?) {
                    val matches = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                    val text = matches?.firstOrNull() ?: ""
                    _transcription.value = text
                    _isListening.value = false
                }

                override fun onPartialResults(partialResults: Bundle?) {
                    val matches = partialResults?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                    val text = matches?.firstOrNull() ?: ""
                    if (text.isNotEmpty()) {
                        _transcription.value = text
                    }
                }

                override fun onEvent(eventType: Int, params: Bundle?) {}
            })
        } else {
            _error.value = MediaError.ASR.NoSpeech()
        }
    }

    override suspend fun startListening(): Result<Unit> = withContext(Dispatchers.IO) {
        if (_isListening.value) {
            return@withContext Result.success(Unit)
        }

        try {
            _error.value = null
            _transcription.value = ""

            if (speechRecognizer == null) {
                initSpeechRecognizer()
                if (speechRecognizer == null) {
                    val err = MediaError.ASR.NoSpeech()
                    _error.value = err
                    return@withContext Result.failure(err)
                }
            }

            val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
                putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                putExtra(RecognizerIntent.EXTRA_LANGUAGE, "zh-CN")
                putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
                putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 1)
            }

            speechRecognizer?.startListening(intent)
            _isListening.value = true

            Result.success(Unit)
        } catch (e: SecurityException) {
            val err = MediaError.Recording.PermissionDenied(e)
            _error.value = err
            _isListening.value = false
            Result.failure(err)
        } catch (e: Exception) {
            val err = MediaError.Recording.Interrupted(e)
            _error.value = err
            _isListening.value = false
            Result.failure(err)
        }
    }

    override fun stopListening() {
        try {
            recordingJob?.cancel()
            recordingJob = null

            speechRecognizer?.stopListening()
            speechRecognizer?.cancel()
            _isListening.value = false
        } catch (e: Exception) {
            // Ignore cleanup errors
        }
    }

    override fun release() {
        stopListening()
        try {
            speechRecognizer?.destroy()
            speechRecognizer = null
        } catch (e: Exception) {
            // Ignore cleanup errors
        }
        scope.cancel()
    }

    /**
     * Convert 16-bit PCM to WAV format
     */
    private fun convertToWav(pcmData: ByteArray): ByteArray {
        val headerSize = 44
        val totalSize = headerSize + pcmData.size
        val buffer = java.nio.ByteBuffer.allocate(totalSize).order(java.nio.ByteOrder.LITTLE_ENDIAN)

        // RIFF header
        buffer.put("RIFF".toByteArray())
        buffer.putInt(totalSize - 8)
        buffer.put("WAVE".toByteArray())

        // fmt subchunk
        buffer.put("fmt ".toByteArray())
        buffer.putInt(16)
        buffer.putShort(1)
        buffer.putShort(1)
        buffer.putInt(sampleRate)
        buffer.putInt(sampleRate * 2)
        buffer.putShort(2)
        buffer.putShort(16)

        // data subchunk
        buffer.put("data".toByteArray())
        buffer.putInt(pcmData.size)
        buffer.put(pcmData)

        return buffer.array()
    }
}
