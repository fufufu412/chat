package com.example.chat.infra.wakeword

import android.content.Context
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import com.example.chat.core.wakeword.WakeWordConfig
import com.example.chat.core.wakeword.WakeWordState
import com.example.chat.infra.storage.SecureStorage
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import javax.inject.Inject
import javax.inject.Singleton

/**
 * 基于 Sherpa-onnx 的唤醒词检测服务实现
 *
 * 注意：此实现为框架代码，需要集成 Sherpa-onnx Android SDK 后才能完整工作
 * Sherpa-onnx SDK 地址：https://github.com/k2-fsa/sherpa-onnx
 */
@Singleton
class SherpaWakeWordService @Inject constructor(
    private val context: Context,
    private val secureStorage: SecureStorage
) : WakeWordService {

    companion object {
        private const val TAG = "SherpaWakeWord"
        private const val SAMPLE_RATE = 16000
        private const val CHANNEL_CONFIG = AudioFormat.CHANNEL_IN_MONO
        private const val AUDIO_FORMAT = AudioFormat.ENCODING_PCM_16BIT
    }

    private val _state = MutableStateFlow<WakeWordState>(WakeWordState.Idle)
    override val state: StateFlow<WakeWordState> = _state.asStateFlow()

    private val _isRunning = MutableStateFlow(false)
    override val isRunning: StateFlow<Boolean> = _isRunning.asStateFlow()

    private var audioRecord: AudioRecord? = null
    private var recordingJob: Job? = null
    private val scope = CoroutineScope(Dispatchers.IO + SupervisorJob())

    private var configs: List<WakeWordConfig> = emptyList()

    // Sherpa KeywordSpotter (需要集成 Sherpa-onnx SDK)
    // private var keywordSpotter: KeywordSpotter? = null

    override suspend fun startDetection(): Result<Unit> = withContext(Dispatchers.IO) {
        if (_isRunning.value) {
            return@withContext Result.success(Unit)
        }

        try {
            // 检查是否有配置的唤醒词
            val savedConfigs = secureStorage.getWakeWordConfigs()
            if (savedConfigs.isEmpty()) {
                return@withContext Result.failure(IllegalStateException("没有配置唤醒词"))
            }
            updateConfigs(savedConfigs)

            // 初始化 Sherpa KeywordSpotter
            initializeKeywordSpotter()

            // 开始录音循环
            startRecordingLoop()

            _isRunning.value = true
            _state.value = WakeWordState.Listening

            Result.success(Unit)
        } catch (e: Exception) {
            _state.value = WakeWordState.Error(e.message ?: "启动失败")
            Result.failure(e)
        }
    }

    /**
     * 初始化 Sherpa-onnx KeywordSpotter
     *
     * 实际实现需要：
     * 1. 从 assets 复制模型文件到本地
     * 2. 创建 KeywordSpotterConfig
     * 3. 根据配置的唤醒词生成 keywords.txt
     */
    private fun initializeKeywordSpotter() {
        // TODO: 集成 Sherpa-onnx SDK
        // 模型文件：sherpa-onnx-kws-zipformer-wenetspeech-3.3M-2024-01-01

        /*
        val modelDir = copyModelAssets()
        val keywordsFile = generateKeywordsFile()

        val config = KeywordSpotterConfig(
            encoder = "$modelDir/encoder-epoch-12-avg-2-chunk-16-left-64.onnx",
            decoder = "$modelDir/decoder-epoch-12-avg-2-chunk-16.onnx",
            joiner = "$modelDir/joiner-epoch-12-avg-2-chunk-16.onnx",
            tokens = "$modelDir/tokens.txt",
            keywords = keywordsFile
        )

        keywordSpotter = KeywordSpotter.create(config)
        */
    }

    /**
     * 生成自定义关键词文件
     */
    private fun generateKeywordsFile(): String {
        val keywords = configs.filter { it.enabled }.map { it.keyword }
        val file = context.filesDir.resolve("custom_keywords.txt")
        file.writeText(keywords.joinToString("\n"))
        return file.absolutePath
    }

    /**
     * 开始录音循环
     */
    private fun startRecordingLoop() {
        val bufferSize = AudioRecord.getMinBufferSize(SAMPLE_RATE, CHANNEL_CONFIG, AUDIO_FORMAT)
        val actualBufferSize = bufferSize * 2

        audioRecord = AudioRecord(
            MediaRecorder.AudioSource.MIC,
            SAMPLE_RATE,
            CHANNEL_CONFIG,
            AUDIO_FORMAT,
            actualBufferSize
        )

        if (audioRecord?.state != AudioRecord.STATE_INITIALIZED) {
            throw IllegalStateException("AudioRecord 初始化失败")
        }

        audioRecord?.startRecording()

        recordingJob = scope.launch {
            val buffer = ShortArray(actualBufferSize / 2)

            while (_isRunning.value && isActive) {
                val readCount = audioRecord?.read(buffer, 0, buffer.size) ?: -1
                if (readCount > 0) {
                    // 检测关键词
                    detectKeyword(buffer, readCount)
                }
            }
        }
    }

    /**
     * 使用 Sherpa-onnx 检测关键词
     */
    private fun detectKeyword(samples: ShortArray, length: Int) {
        // TODO: 集成 Sherpa-onnx SDK
        /*
        val result = keywordSpotter?.detect(samples, length)
        if (result != null && result.isDetected) {
            val keyword = result.keyword
            val matchedConfig = configs.find { it.keyword == keyword && it.enabled }
            if (matchedConfig != null) {
                _state.value = WakeWordState.Detected(matchedConfig)
            }
        }
        */

        // 模拟检测（用于开发测试）
        // 实际使用时移除此代码
    }

    override fun stopDetection() {
        recordingJob?.cancel()
        recordingJob = null

        audioRecord?.stop()
        audioRecord?.release()
        audioRecord = null

        _isRunning.value = false
        _state.value = WakeWordState.Idle
    }

    override fun updateConfigs(configs: List<WakeWordConfig>) {
        this.configs = configs.filter { it.enabled }

        // 如果正在运行，需要重新初始化 KeywordSpotter
        if (_isRunning.value) {
            stopDetection()
            scope.launch {
                initializeKeywordSpotter()
                startRecordingLoop()
                _isRunning.value = true
                _state.value = WakeWordState.Listening
            }
        }
    }

    override fun release() {
        stopDetection()
        // keywordSpotter?.release()
        // keywordSpotter = null
        scope.cancel()
    }
}