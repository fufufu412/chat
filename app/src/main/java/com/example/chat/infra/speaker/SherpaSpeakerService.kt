package com.example.chat.infra.speaker

import android.content.Context
import android.util.Log
import com.example.chat.infra.storage.SecureStorage
import com.google.gson.Gson
import com.k2fsa.sherpa.onnx.SpeakerEmbeddingExtractor
import com.k2fsa.sherpa.onnx.SpeakerEmbeddingExtractorConfig
import com.k2fsa.sherpa.onnx.OnlineStream
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import javax.inject.Inject
import javax.inject.Singleton

/**
 * 基于 Sherpa-onnx 3DSpeaker 的说话人识别实现
 *
 * 使用 3DSpeaker 模型提取声纹 embedding
 * 模型文件: 3dspeaker_speech_campplus_sv_zh_en_16k.onnx (约 20MB)
 */
@Singleton
class SherpaSpeakerService @Inject constructor(
    private val context: Context,
    private val secureStorage: SecureStorage
) : SpeakerService {

    companion object {
        private const val TAG = "SherpaSpeakerService"
        private const val SAMPLE_RATE = 16000

        // 模型文件名
        private const val MODEL_DIR_NAME = "sherpa-onnx-speaker"
        private const val MODEL_FILE_NAME = "3dspeaker_speech_campplus_sv_zh-cn_16k-common.onnx"

        // Embedding 维度
        private const val EMBEDDING_DIM = 192

        // 最小音频长度 (样本数) - 至少 1 秒
        private const val MIN_AUDIO_LENGTH = SAMPLE_RATE
    }

    private val _state = MutableStateFlow<SpeakerState>(SpeakerState.Idle)
    override val state: StateFlow<SpeakerState> = _state.asStateFlow()

    private val _isRunning = MutableStateFlow(false)
    override val isRunning: StateFlow<Boolean> = _isRunning.asStateFlow()

    private val _registeredSpeakers = MutableStateFlow<List<SpeakerProfile>>(emptyList())
    override val registeredSpeakers: StateFlow<List<SpeakerProfile>> = _registeredSpeakers.asStateFlow()

    private var extractor: SpeakerEmbeddingExtractor? = null

    init {
        // 加载已注册的说话人
        loadRegisteredSpeakers()
    }

    override suspend fun start(): Result<Unit> {
        Log.i(TAG, "start: 初始化说话人识别服务")

        if (_isRunning.value) {
            Log.w(TAG, "服务已在运行")
            return Result.success(Unit)
        }

        return try {
            _state.value = SpeakerState.Loading()

            // 准备模型
            val modelPath = prepareModel()
            if (modelPath == null) {
                _state.value = SpeakerState.Error("声纹模型文件不存在")
                return Result.failure(IllegalStateException("声纹模型文件不存在"))
            }

            // 创建配置
            val config = SpeakerEmbeddingExtractorConfig(
                model = modelPath,
                numThreads = 2,
                provider = "cpu"
            )

            // 创建提取器
            extractor = SpeakerEmbeddingExtractor(assetManager = null, config = config)

            _isRunning.value = true
            _state.value = SpeakerState.Ready

            Log.i(TAG, "说话人识别服务初始化成功")
            Result.success(Unit)
        } catch (e: Exception) {
            Log.e(TAG, "说话人识别服务初始化失败", e)
            _state.value = SpeakerState.Error(e.message ?: "初始化失败")
            Result.failure(e)
        }
    }

    override fun stop() {
        Log.i(TAG, "停止说话人识别服务")
        _isRunning.value = false
        _state.value = SpeakerState.Idle
    }

    override fun extractEmbedding(samples: ShortArray): FloatArray? {
        if (!_isRunning.value || extractor == null) {
            Log.w(TAG, "服务未运行")
            return null
        }

        if (samples.size < MIN_AUDIO_LENGTH) {
            Log.w(TAG, "音频太短: ${samples.size} < $MIN_AUDIO_LENGTH")
            return null
        }

        var stream: OnlineStream? = null
        return try {
            _state.value = SpeakerState.Extracting

            // ShortArray -> FloatArray
            val floatSamples = FloatArray(samples.size)
            for (i in samples.indices) {
                floatSamples[i] = samples[i] / 32768.0f
            }

            // 创建音频流
            stream = extractor!!.createStream()

            // 喂入音频
            stream.acceptWaveform(floatSamples, SAMPLE_RATE)

            // 标记输入结束
            stream.inputFinished()

            // 检查是否准备好
            if (!extractor!!.isReady(stream)) {
                Log.w(TAG, "提取器未准备好")
                _state.value = SpeakerState.Ready
                return null
            }

            // 提取 embedding
            val embedding = extractor!!.compute(stream)

            _state.value = SpeakerState.Ready

            Log.d(TAG, "提取 embedding 成功, 维度: ${embedding.size}")
            embedding
        } catch (e: Exception) {
            Log.e(TAG, "提取 embedding 失败", e)
            _state.value = SpeakerState.Ready
            null
        } finally {
            stream?.release()
        }
    }

    override fun registerSpeaker(userId: String, name: String, samples: ShortArray): Result<SpeakerProfile> {
        Log.i(TAG, "注册说话人: userId=$userId, name=$name")

        val embedding = extractEmbedding(samples)
        if (embedding == null) {
            return Result.failure(IllegalStateException("无法提取声纹特征"))
        }

        val profile = SpeakerProfile(
            userId = userId,
            name = name,
            embedding = embedding,
            registeredAt = System.currentTimeMillis()
        )

        // 添加到列表 (更新或新增)
        val currentList = _registeredSpeakers.value.toMutableList()
        val existingIndex = currentList.indexOfFirst { it.userId == userId }
        if (existingIndex >= 0) {
            currentList[existingIndex] = profile
        } else {
            currentList.add(profile)
        }
        _registeredSpeakers.value = currentList

        // 持久化存储
        saveRegisteredSpeakers()

        Log.i(TAG, "说话人注册成功: $name")
        return Result.success(profile)
    }

    override fun removeSpeaker(userId: String) {
        Log.i(TAG, "删除说话人: $userId")

        val currentList = _registeredSpeakers.value.filter { it.userId != userId }
        _registeredSpeakers.value = currentList

        saveRegisteredSpeakers()
    }

    override fun verifySpeaker(embedding: FloatArray, userId: String?): SpeakerVerifyResult {
        val speakers = _registeredSpeakers.value

        if (speakers.isEmpty()) {
            return SpeakerVerifyResult(isMatch = false)
        }

        // 如果指定了 userId，只与该用户比对
        if (userId != null) {
            val targetSpeaker = speakers.find { it.userId == userId }
            if (targetSpeaker == null) {
                return SpeakerVerifyResult(isMatch = false)
            }

            val similarity = cosineSimilarity(embedding, targetSpeaker.embedding)
            val isMatch = similarity >= SpeakerVerifyResult.DEFAULT_THRESHOLD

            return SpeakerVerifyResult(
                isMatch = isMatch,
                matchedUserId = if (isMatch) userId else null,
                matchedName = if (isMatch) targetSpeaker.name else null,
                similarity = similarity
            )
        }

        // 否则与所有已注册用户比对
        var maxSimilarity = 0f
        var matchedSpeaker: SpeakerProfile? = null

        for (speaker in speakers) {
            val similarity = cosineSimilarity(embedding, speaker.embedding)
            if (similarity > maxSimilarity) {
                maxSimilarity = similarity
                matchedSpeaker = speaker
            }
        }

        val isMatch = maxSimilarity >= SpeakerVerifyResult.DEFAULT_THRESHOLD

        return SpeakerVerifyResult(
            isMatch = isMatch,
            matchedUserId = if (isMatch) matchedSpeaker?.userId else null,
            matchedName = if (isMatch) matchedSpeaker?.name else null,
            similarity = maxSimilarity
        )
    }

    override fun verifyFromAudio(samples: ShortArray, userId: String?): SpeakerVerifyResult {
        val embedding = extractEmbedding(samples)
        if (embedding == null) {
            return SpeakerVerifyResult(isMatch = false)
        }
        return verifySpeaker(embedding, userId)
    }

    override fun release() {
        Log.i(TAG, "release")
        stop()
        extractor = null
    }

    /**
     * 计算余弦相似度
     */
    private fun cosineSimilarity(a: FloatArray, b: FloatArray): Float {
        if (a.size != b.size) return 0f

        var dot = 0f
        var normA = 0f
        var normB = 0f

        for (i in a.indices) {
            dot += a[i] * b[i]
            normA += a[i] * a[i]
            normB += b[i] * b[i]
        }

        val denominator = kotlin.math.sqrt(normA) * kotlin.math.sqrt(normB)
        if (denominator < 1e-10f) return 0f

        return dot / denominator
    }

    /**
     * 准备模型文件
     */
    private fun prepareModel(): String? {
        val modelDir = File(context.filesDir, MODEL_DIR_NAME)
        val modelFile = File(modelDir, MODEL_FILE_NAME)

        // 如果模型已存在
        if (modelFile.exists()) {
            Log.i(TAG, "声纹模型已存在: ${modelFile.absolutePath}")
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

            Log.i(TAG, "声纹模型复制成功: ${modelFile.absolutePath}")
            return modelFile.absolutePath
        } catch (e: IOException) {
            Log.e(TAG, "声纹模型复制失败: ${e.message}")
            return null
        }
    }

    /**
     * 加载已注册的说话人
     */
    private fun loadRegisteredSpeakers() {
        // 从 SecureStorage 加载 (不包含 embedding，需要重新提取)
        // 这里先加载元数据，实际 embedding 需要用户重新录入
        val json = secureStorage.getRegisteredSpeakersJson()
        if (json.isNullOrBlank()) {
            _registeredSpeakers.value = emptyList()
            return
        }

        try {
            // 只加载元数据，embedding 设为空数组占位
            val metadataList = Gson().fromJson(json, Array<SpeakerMetadata>::class.java)
            _registeredSpeakers.value = metadataList.map {
                SpeakerProfile(
                    userId = it.userId,
                    name = it.name,
                    embedding = FloatArray(EMBEDDING_DIM), // 占位，需要重新录入
                    registeredAt = it.registeredAt
                )
            }
            Log.i(TAG, "加载已注册说话人: ${_registeredSpeakers.value.size} 个")
        } catch (e: Exception) {
            Log.e(TAG, "加载已注册说话人失败", e)
            _registeredSpeakers.value = emptyList()
        }
    }

    /**
     * 保存已注册的说话人
     */
    private fun saveRegisteredSpeakers() {
        val metadataList = _registeredSpeakers.value.map {
            SpeakerMetadata(
                userId = it.userId,
                name = it.name,
                registeredAt = it.registeredAt,
                embedding = it.embedding
            )
        }
        val json = Gson().toJson(metadataList)
        secureStorage.saveRegisteredSpeakersJson(json)
        Log.i(TAG, "保存已注册说话人: ${metadataList.size} 个")
    }

    /**
     * 说话人元数据 (用于持久化)
     */
    private data class SpeakerMetadata(
        val userId: String,
        val name: String,
        val registeredAt: Long,
        val embedding: FloatArray
    )
}
