package com.example.chat.infra.speaker

import kotlinx.coroutines.flow.StateFlow

/**
 * 说话人识别服务接口
 *
 * 用于提取声纹特征和验证说话人身份
 */
interface SpeakerService {

    /**
     * 当前状态
     */
    val state: StateFlow<SpeakerState>

    /**
     * 是否正在运行
     */
    val isRunning: StateFlow<Boolean>

    /**
     * 已注册的说话人列表
     */
    val registeredSpeakers: StateFlow<List<SpeakerProfile>>

    /**
     * 启动服务
     */
    suspend fun start(): Result<Unit>

    /**
     * 停止服务
     */
    fun stop()

    /**
     * 从音频中提取声纹 embedding
     * @param samples 音频采样数据 (16-bit PCM, 16kHz)
     * @return embedding 向量，失败返回 null
     */
    fun extractEmbedding(samples: ShortArray): FloatArray?

    /**
     * 注册说话人
     * @param userId 用户 ID
     * @param name 用户名称
     * @param samples 音频采样数据 (用于提取声纹)
     * @return 是否成功
     */
    fun registerSpeaker(userId: String, name: String, samples: ShortArray): Result<SpeakerProfile>

    /**
     * 删除说话人
     * @param userId 用户 ID
     */
    fun removeSpeaker(userId: String)

    /**
     * 更新说话人名称
     * @param userId 用户 ID
     * @param newName 新名称
     */
    fun updateSpeakerName(userId: String, newName: String)

    /**
     * 验证说话人
     * @param embedding 待验证的 embedding
     * @param userId 指定的用户 ID，为 null 则与所有已注册用户比对
     * @return 验证结果
     */
    fun verifySpeaker(embedding: FloatArray, userId: String? = null): SpeakerVerifyResult

    /**
     * 从音频验证说话人
     * @param samples 音频采样数据
     * @param userId 指定的用户 ID
     * @return 验证结果
     */
    fun verifyFromAudio(samples: ShortArray, userId: String? = null): SpeakerVerifyResult

    /**
     * 释放资源
     */
    fun release()
}

/**
 * 说话人识别状态
 */
sealed class SpeakerState {
    /** 空闲状态 */
    data object Idle : SpeakerState()

    /** 正在加载模型 */
    data class Loading(val message: String = "正在加载声纹模型...") : SpeakerState()

    /** 就绪 */
    data object Ready : SpeakerState()

    /** 正在提取声纹 */
    data object Extracting : SpeakerState()

    /** 错误状态 */
    data class Error(val message: String) : SpeakerState()
}

/**
 * 说话人档案
 */
data class SpeakerProfile(
    /** 用户 ID */
    val userId: String,

    /** 用户名称 */
    val name: String,

    /** 声纹 embedding 向量 */
    val embedding: FloatArray,

    /** 注册时间 */
    val registeredAt: Long = System.currentTimeMillis()
) {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (javaClass != other?.javaClass) return false
        other as SpeakerProfile
        return userId == other.userId
    }

    override fun hashCode(): Int = userId.hashCode()
}

/**
 * 说话人验证结果
 */
data class SpeakerVerifyResult(
    /** 是否匹配 */
    val isMatch: Boolean,

    /** 匹配的用户 ID (如果匹配) */
    val matchedUserId: String? = null,

    /** 匹配的用户名称 */
    val matchedName: String? = null,

    /** 相似度分数 (0.0 - 1.0) */
    val similarity: Float = 0f,

    /** 阈值 */
    val threshold: Float = DEFAULT_THRESHOLD
) {
    companion object {
        const val DEFAULT_THRESHOLD = 0.7f
    }
}
