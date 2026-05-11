package com.example.chat.infra.wakeword

import android.content.Context
import android.util.Log
import com.example.chat.core.wakeword.WakeWordConfig
import com.example.chat.core.wakeword.WakeWordState
import com.example.chat.infra.speaker.SherpaSpeakerService
import com.example.chat.infra.storage.SecureStorage
import com.k2fsa.sherpa.onnx.FeatureConfig
import com.k2fsa.sherpa.onnx.KeywordSpotter
import com.k2fsa.sherpa.onnx.KeywordSpotterConfig
import com.k2fsa.sherpa.onnx.KeywordSpotterResult
import com.k2fsa.sherpa.onnx.OnlineModelConfig
import com.k2fsa.sherpa.onnx.OnlineStream
import com.k2fsa.sherpa.onnx.OnlineTransducerModelConfig
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.io.File
import java.io.FileNotFoundException
import java.util.concurrent.atomic.AtomicBoolean
import javax.inject.Inject
import javax.inject.Singleton

/**
 * 基于 Sherpa-onnx 的唤醒词检测服务实现
 *
 * 使用 stream + decode 模式
 * 音频数据由外部提供（VoiceAssistantService 统一管理 AudioRecord）
 *
 * 支持声纹识别：检测到关键词后，如果开启了声纹识别，会验证说话人身份
 *
 * 线程安全：
 * - 使用 synchronized 保护 native 资源访问
 * - feedAudio 在 IO 线程调用，stopDetection 可能在主线程调用
 */
@Singleton
class SherpaWakeWordService @Inject constructor(
    private val context: Context,
    private val secureStorage: SecureStorage,
    private val speakerService: SherpaSpeakerService
) : WakeWordService {

    companion object {
        private const val TAG = "SherpaWakeWord"
        private const val SAMPLE_RATE = 16000

        // 声纹识别音频缓冲区大小（3秒音频 = 16000 * 3）
        private const val SPEAKER_AUDIO_BUFFER_SIZE = SAMPLE_RATE * 3
    }

    private val _state = MutableStateFlow<WakeWordState>(WakeWordState.Idle)
    override val state: StateFlow<WakeWordState> = _state.asStateFlow()

    private val _isRunning = MutableStateFlow(false)
    override val isRunning: StateFlow<Boolean> = _isRunning.asStateFlow()

    private var configs: List<WakeWordConfig> = emptyList()
    private var modelManager: SherpaModelManager = SherpaModelManager(context)

    // Sherpa-onnx KeywordSpotter（native 资源，需要线程安全保护）
    @Volatile
    private var keywordSpotter: KeywordSpotter? = null
    @Volatile
    private var keywordStream: OnlineStream? = null

    // 同步锁，保护 native 资源访问
    private val nativeLock = Any()

    // 解码节流
    @Volatile
    private var lastDecodeTime = 0L
    @Volatile
    private var cooldownUntil = 0L

    // 声纹识别音频缓冲区（环形缓冲区）
    private val speakerAudioBuffer = ShortArray(SPEAKER_AUDIO_BUFFER_SIZE)
    @Volatile
    private var speakerBufferWritePos = 0
    @Volatile
    private var speakerBufferValidSize = 0

    // 是否正在处理音频（用于防止重入）
    private val isProcessingAudio = AtomicBoolean(false)

    /**
     * 初始化检测器（不启动录音，只初始化模型）
     */
    override suspend fun startDetection(): Result<Unit> {
        Log.i(TAG, "startDetection: 初始化唤醒词检测器")

        if (_isRunning.value) {
            Log.w(TAG, "检测器已在运行")
            return Result.success(Unit)
        }

        try {
            // 获取配置
            val savedConfigs = secureStorage.getWakeWordConfigs()
            if (savedConfigs.isEmpty()) {
                return Result.failure(IllegalStateException("没有配置唤醒词"))
            }

            val enabledConfigs = savedConfigs.filter { it.enabled }
            if (enabledConfigs.isEmpty()) {
                return Result.failure(IllegalStateException("没有启用的唤醒词"))
            }

            updateConfigs(savedConfigs)

            // 准备模型
            _state.value = WakeWordState.Loading("正在加载模型...")

            val modelDir = modelManager.prepareModel()
            if (modelDir == null) {
                _state.value = WakeWordState.Error("模型文件不存在")
                return Result.failure(IllegalStateException("模型文件不存在"))
            }

            // 初始化 KeywordSpotter
            val initResult = initializeKeywordSpotter(modelDir, enabledConfigs)
            if (initResult.isFailure) {
                _state.value = WakeWordState.Error(initResult.exceptionOrNull()?.message ?: "初始化失败")
                return initResult
            }

            _isRunning.value = true
            _state.value = WakeWordState.Listening

            Log.i(TAG, "唤醒词检测器初始化成功")
            Result.success(Unit)
        } catch (e: Exception) {
            Log.e(TAG, "初始化失败", e)
            _state.value = WakeWordState.Error(e.message ?: "初始化失败")
            Result.failure(e)
        }

        return Result.success(Unit)
    }

    /**
     * 初始化 Sherpa-onnx KeywordSpotter
     */
    private fun initializeKeywordSpotter(modelDir: File, configs: List<WakeWordConfig>): Result<Unit> {
        return try {
            val keywordsFile = modelManager.getKeywordsFile()

            // 模型文件路径
            val encoderPath = File(modelDir, "encoder-epoch-12-avg-2-chunk-16-left-64.onnx").absolutePath
            val decoderPath = File(modelDir, "decoder-epoch-12-avg-2-chunk-16-left-64.onnx").absolutePath
            val joinerPath = File(modelDir, "joiner-epoch-12-avg-2-chunk-16-left-64.onnx").absolutePath
            val tokensPath = File(modelDir, "tokens.txt").absolutePath

            Log.d(TAG, "模型路径: encoder=$encoderPath")
            Log.d(TAG, "关键词文件: ${keywordsFile.absolutePath}")

            // 检查文件
            if (!File(encoderPath).exists()) return Result.failure(FileNotFoundException("encoder 不存在"))
            if (!File(decoderPath).exists()) return Result.failure(FileNotFoundException("decoder 不存在"))
            if (!File(joinerPath).exists()) return Result.failure(FileNotFoundException("joiner 不存在"))
            if (!File(tokensPath).exists()) return Result.failure(FileNotFoundException("tokens 不存在"))
            if (!keywordsFile.exists()) return Result.failure(FileNotFoundException("keywords 不存在"))

            // FeatureConfig
            val featConfig = FeatureConfig(
                sampleRate = SAMPLE_RATE,
                featureDim = 80,
                dither = 0.0f
            )

            // OnlineTransducerModelConfig
            val transducerConfig = OnlineTransducerModelConfig(
                encoder = encoderPath,
                decoder = decoderPath,
                joiner = joinerPath
            )

            // OnlineModelConfig
            val modelConfig = OnlineModelConfig()
            modelConfig.transducer = transducerConfig
            modelConfig.tokens = tokensPath
            modelConfig.numThreads = 2
            modelConfig.debug = true
            modelConfig.provider = "cpu"
            modelConfig.modelType = "zipformer2"

            // 计算平均灵敏度（多个配置时取平均值）
            val avgSensitivity = if (configs.isNotEmpty()) {
                configs.map { it.sensitivity }.average().toFloat()
            } else {
                0.5f
            }

            // 根据灵敏度计算检测参数
            // sensitivity 越高 → 越容易触发
            // keywordsScore: 1.0 ~ 2.5 (灵敏度越高，得分加成越大)
            // keywordsThreshold: 0.3 ~ 0.1 (灵敏度越高，阈值越低)
            val keywordsScore = 1.0f + avgSensitivity * 1.5f
            val keywordsThreshold = 0.3f - avgSensitivity * 0.2f

            // KeywordSpotterConfig
            val kwsConfig = KeywordSpotterConfig(
                featConfig = featConfig,
                modelConfig = modelConfig,
                maxActivePaths = 4,
                keywordsFile = keywordsFile.absolutePath,
                keywordsScore = keywordsScore,
                keywordsThreshold = keywordsThreshold,
                numTrailingBlanks = 2
            )

            Log.i(TAG, "关键词配置: sensitivity=$avgSensitivity, score=$keywordsScore, threshold=$keywordsThreshold, file=${keywordsFile.absolutePath}")
            Log.i(TAG, "用户启用的关键词: ${configs.map { it.keyword }}")

            // 创建 KeywordSpotter
            keywordSpotter = KeywordSpotter(
                assetManager = null,
                config = kwsConfig
            )

            // 创建音频流
            keywordStream = keywordSpotter?.createStream("")

            if (keywordStream == null) {
                return Result.failure(IllegalStateException("创建 OnlineStream 失败"))
            }

            Log.i(TAG, "KeywordSpotter 初始化成功")
            Result.success(Unit)
        } catch (e: Exception) {
            Log.e(TAG, "KeywordSpotter 初始化失败", e)
            Result.failure(e)
        }
    }

    /**
     * 喂入音频数据进行检测
     * 由 VoiceAssistantService 调用
     *
     * 同时将音频存入环形缓冲区，用于声纹识别
     *
     * 线程安全：使用 synchronized 保护 native 资源访问
     */
    override fun feedAudio(samples: ShortArray, length: Int) {
        if (!_isRunning.value) {
            return
        }

        // 防止重入：如果正在处理上一批音频，跳过
        if (!isProcessingAudio.compareAndSet(false, true)) {
            return
        }

        try {
            // 将音频存入环形缓冲区（用于声纹识别）
            storeAudioForSpeakerVerification(samples, length)

            // 使用同步锁保护 native 资源访问
            synchronized(nativeLock) {
                val stream = keywordStream ?: return
                val spotter = keywordSpotter ?: return

                // 再次检查运行状态（可能在等待锁时被停止）
                if (!_isRunning.value) {
                    return
                }

                // ShortArray -> FloatArray
                val floatSamples = FloatArray(length)
                for (i in 0 until length) {
                    floatSamples[i] = samples[i] / 32768.0f
                }

                // 喂入音频
                stream.acceptWaveform(floatSamples, SAMPLE_RATE)

                // 冷却期：检测后 1 秒内不检测
                val now = System.currentTimeMillis()
                if (now < cooldownUntil) {
                    return
                }

                // 持续解码直到没有更多数据
                while (spotter.isReady(stream) && _isRunning.value) {
                    spotter.decode(stream)

                    val result: KeywordSpotterResult = spotter.getResult(stream)
                    val keyword = result.keyword

                    Log.d(TAG, "解码结果: keyword='$keyword'")

                    if (keyword.isNotEmpty()) {
                        Log.i(TAG, "检测到关键词: '$keyword'")

                        // 匹配配置
                        val matchedConfig = findMatchingConfig(keyword)
                        if (matchedConfig != null) {
                            Log.i(TAG, "唤醒词匹配: '${matchedConfig.keyword}'")

                            // 检查是否需要声纹验证
                            val speakerVerificationEnabled = secureStorage.speakerVerificationEnabled
                            if (speakerVerificationEnabled) {
                                Log.i(TAG, "声纹识别已开启，开始验证说话人")

                                // 获取缓冲的音频进行声纹验证
                                val bufferedAudio = getBufferedAudioForSpeakerVerification()
                                if (bufferedAudio != null && bufferedAudio.size >= SAMPLE_RATE) {
                                    // 至少需要 1 秒音频
                                    val verifyUserId = secureStorage.speakerVerificationUserId
                                    val verifyResult = speakerService.verifyFromAudio(bufferedAudio, verifyUserId)

                                    Log.i(TAG, "声纹验证结果: isMatch=${verifyResult.isMatch}, " +
                                        "matchedName=${verifyResult.matchedName}, similarity=${verifyResult.similarity}")

                                    if (verifyResult.isMatch) {
                                        Log.i(TAG, "声纹验证通过: ${verifyResult.matchedName}")
                                        _state.value = WakeWordState.Detected(matchedConfig)
                                    } else {
                                        Log.w(TAG, "声纹验证失败，忽略唤醒词")
                                        // 不触发唤醒词，继续检测
                                    }
                                } else {
                                    Log.w(TAG, "缓冲音频不足，无法进行声纹验证，忽略唤醒词")
                                }
                            } else {
                                // 声纹识别未开启，直接触发
                                _state.value = WakeWordState.Detected(matchedConfig)
                            }

                            // 重置流
                            try {
                                spotter.reset(stream)
                            } catch (e: Exception) {
                                Log.w(TAG, "reset stream failed: ${e.message}")
                            }

                            // 清空音频缓冲区
                            clearSpeakerAudioBuffer()

                            // 冷却 1 秒，防止连续触发
                            cooldownUntil = now + 1000
                            break
                        } else {
                            Log.d(TAG, "关键词未匹配配置: '$keyword'")
                        }
                    }
                }
            }
        } catch (e: Exception) {
            Log.e(TAG, "音频处理错误", e)
        } finally {
            isProcessingAudio.set(false)
        }
    }

    /**
     * 将音频存入环形缓冲区（用于声纹识别）
     */
    private fun storeAudioForSpeakerVerification(samples: ShortArray, length: Int) {
        for (i in 0 until length) {
            speakerAudioBuffer[speakerBufferWritePos] = samples[i]
            speakerBufferWritePos = (speakerBufferWritePos + 1) % SPEAKER_AUDIO_BUFFER_SIZE
            if (speakerBufferValidSize < SPEAKER_AUDIO_BUFFER_SIZE) {
                speakerBufferValidSize++
            }
        }
    }

    /**
     * 获取缓冲的音频数据（用于声纹识别）
     * 返回最近 3 秒的音频
     */
    private fun getBufferedAudioForSpeakerVerification(): ShortArray? {
        if (speakerBufferValidSize < SAMPLE_RATE) {
            // 至少需要 1 秒音频
            return null
        }

        val result = ShortArray(speakerBufferValidSize)
        val readPos = if (speakerBufferValidSize < SPEAKER_AUDIO_BUFFER_SIZE) {
            0
        } else {
            speakerBufferWritePos // 环形缓冲区已满，从写入位置开始读取
        }

        for (i in 0 until speakerBufferValidSize) {
            result[i] = speakerAudioBuffer[(readPos + i) % SPEAKER_AUDIO_BUFFER_SIZE]
        }

        return result
    }

    /**
     * 清空音频缓冲区
     */
    private fun clearSpeakerAudioBuffer() {
        speakerBufferWritePos = 0
        speakerBufferValidSize = 0
    }

    /**
     * 查找匹配的唤醒词配置
     */
    private fun findMatchingConfig(detectedKeyword: String): WakeWordConfig? {
        Log.d(TAG, "findMatchingConfig: detected='$detectedKeyword', configs=${configs.map { it.keyword }}")

        // 精确匹配
        val exactMatch = configs.find { it.enabled && it.keyword == detectedKeyword }
        if (exactMatch != null) {
            Log.d(TAG, "精确匹配: ${exactMatch.keyword}")
            return exactMatch
        }

        // 提取中文部分（模型可能返回 "拼音@中文" 格式）
        if (detectedKeyword.contains("@")) {
            val chinesePart = detectedKeyword.substringAfter("@")
            Log.d(TAG, "提取中文部分: $chinesePart")
            val match = configs.find { it.enabled && it.keyword == chinesePart }
            if (match != null) {
                Log.d(TAG, "中文匹配: ${match.keyword}")
                return match
            }
        }

        Log.d(TAG, "未找到匹配")
        return null
    }

    override fun stopDetection() {
        Log.i(TAG, "停止唤醒词检测")

        // 先标记停止，防止新的音频处理进入
        _isRunning.value = false

        // 使用同步锁保护 native 资源释放
        synchronized(nativeLock) {
            keywordStream?.release()
            keywordStream = null
        }

        // 清空音频缓冲区
        clearSpeakerAudioBuffer()

        _state.value = WakeWordState.Idle
    }

    override fun updateConfigs(configs: List<WakeWordConfig>) {
        this.configs = configs.filter { it.enabled }
    }

    override fun release() {
        Log.i(TAG, "release")
        stopDetection()

        // 使用同步锁保护 native 资源释放
        synchronized(nativeLock) {
            keywordSpotter?.release()
            keywordSpotter = null
        }
    }
}
