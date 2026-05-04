package com.example.chat.infra.vad

import android.content.Context
import android.util.Log
import com.k2fsa.sherpa.onnx.Vad
import com.k2fsa.sherpa.onnx.VadModelConfig
import com.k2fsa.sherpa.onnx.SileroVadModelConfig
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import javax.inject.Inject
import javax.inject.Singleton

/**
 * 基于 Sherpa-onnx Silero VAD 的实现
 *
 * 使用 Silero VAD 模型进行语音活动检测
 * 模型文件: silero_vad.onnx (约 1MB)
 */
@Singleton
class SherpaVadService @Inject constructor(
    private val context: Context
) : VadService {

    companion object {
        private const val TAG = "SherpaVadService"
        private const val SAMPLE_RATE = 16000

        // 模型文件名
        private const val MODEL_DIR_NAME = "sherpa-onnx-vad"
        private const val MODEL_FILE_NAME = "silero_vad.onnx"

        // VAD 参数 (参考 sherpa-onnx 官方推荐值)
        private const val DEFAULT_THRESHOLD = 0.5f
        private const val MIN_SPEECH_DURATION = 0.25f  // 最小语音时长 (秒) - 唤醒词通常很短
        private const val MIN_SILENCE_DURATION = 0.25f  // 最小静音时长 (秒) - 快速响应语音结束
        private const val WINDOW_SIZE = 512  // 窗口大小 (样本数, 约32ms)
    }

    private val _state = MutableStateFlow<VadState>(VadState.Idle)
    override val state: StateFlow<VadState> = _state.asStateFlow()

    private val _isRunning = MutableStateFlow(false)
    override val isRunning: StateFlow<Boolean> = _isRunning.asStateFlow()

    private var vad: Vad? = null
    private var lastSpeechTime = 0L
    private var lastSilenceTime = 0L
    private var isInSpeech = false

    override suspend fun start(): Result<Unit> {
        Log.i(TAG, "start: 初始化 VAD 检测器")

        if (_isRunning.value) {
            Log.w(TAG, "VAD 已在运行")
            return Result.success(Unit)
        }

        return try {
            _state.value = VadState.Loading()

            // 准备模型
            val modelPath = prepareModel()
            if (modelPath == null) {
                _state.value = VadState.Error("VAD 模型文件不存在")
                return Result.failure(IllegalStateException("VAD 模型文件不存在"))
            }

            // 创建 VAD 配置
            val vadConfig = VadModelConfig(
                sileroVadModelConfig = SileroVadModelConfig(
                    model = modelPath,
                    threshold = DEFAULT_THRESHOLD,
                    minSpeechDuration = MIN_SPEECH_DURATION,
                    minSilenceDuration = MIN_SILENCE_DURATION,
                    windowSize = WINDOW_SIZE
                ),
                sampleRate = SAMPLE_RATE,
                numThreads = 2,
                provider = "cpu"
            )

            // 创建 VAD 实例
            vad = Vad(assetManager = null, config = vadConfig)

            _isRunning.value = true
            _state.value = VadState.Detecting

            Log.i(TAG, "VAD 初始化成功")
            Result.success(Unit)
        } catch (e: Exception) {
            Log.e(TAG, "VAD 初始化失败", e)
            _state.value = VadState.Error(e.message ?: "初始化失败")
            Result.failure(e)
        }
    }

    override fun stop() {
        Log.i(TAG, "停止 VAD 检测")
        vad?.flush()
        _isRunning.value = false
        _state.value = VadState.Idle
        isInSpeech = false
    }

    override fun feedAudio(samples: ShortArray, length: Int): VadResult {
        if (!_isRunning.value || vad == null) {
            return VadResult(isSpeech = false)
        }

        try {
            // ShortArray -> FloatArray
            val floatSamples = FloatArray(length)
            for (i in 0 until length) {
                floatSamples[i] = samples[i] / 32768.0f
            }

            // 喂入音频
            vad!!.acceptWaveform(floatSamples)

            // 检测是否有语音段
            val isSpeech = vad!!.isSpeechDetected()
            val now = System.currentTimeMillis()

            // 更新状态
            if (isSpeech) {
                if (!isInSpeech) {
                    // 语音开始
                    isInSpeech = true
                    lastSpeechTime = now
                    _state.value = VadState.SpeechDetected
                    Log.d(TAG, "检测到语音开始")
                }
                return VadResult(
                    isSpeech = true,
                    probability = 1.0f,
                    speechStartTime = lastSpeechTime
                )
            } else {
                if (isInSpeech) {
                    // 语音结束
                    lastSilenceTime = now
                    isInSpeech = false
                    _state.value = VadState.Detecting
                    Log.d(TAG, "检测到语音结束")
                    return VadResult(
                        isSpeech = false,
                        speechEndTime = lastSilenceTime
                    )
                }
                return VadResult(isSpeech = false)
            }
        } catch (e: Exception) {
            Log.e(TAG, "VAD 检测错误", e)
            return VadResult(isSpeech = false)
        }
    }

    override fun release() {
        Log.i(TAG, "release")
        stop()
        vad = null
    }

    /**
     * 准备模型文件
     */
    private fun prepareModel(): String? {
        val modelDir = File(context.filesDir, MODEL_DIR_NAME)
        val modelFile = File(modelDir, MODEL_FILE_NAME)

        // 如果模型已存在
        if (modelFile.exists()) {
            Log.i(TAG, "VAD 模型已存在: ${modelFile.absolutePath}")
            return modelFile.absolutePath
        }

        // 从 assets 复制
        try {
            if (!modelDir.exists()) {
                modelDir.mkdirs()
            }

            val assetPath = "$MODEL_DIR_NAME/$MODEL_FILE_NAME"
            context.assets.open(assetPath).use { input ->
                FileOutputStream(modelFile).use { output ->
                    input.copyTo(output)
                }
            }

            Log.i(TAG, "VAD 模型复制成功: ${modelFile.absolutePath}")
            return modelFile.absolutePath
        } catch (e: IOException) {
            Log.e(TAG, "VAD 模型复制失败: ${e.message}")
            // 尝试直接从 assets 路径加载
            return try {
                val assetPath = "$MODEL_DIR_NAME/$MODEL_FILE_NAME"
                context.assets.open(assetPath).close()
                Log.i(TAG, "尝试直接从 assets 加载")
                null  // 返回 null，让 sherpa-onnx 尝试从 assets 加载
            } catch (e2: Exception) {
                Log.e(TAG, "assets 中也不存在 VAD 模型")
                null
            }
        }
    }

    /**
     * 重置 VAD 状态
     */
    fun reset() {
        vad?.flush()
        isInSpeech = false
        _state.value = VadState.Detecting
    }
}
