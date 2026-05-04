package com.example.chat.infra.vad

import kotlinx.coroutines.flow.StateFlow

/**
 * VAD (Voice Activity Detection) 服务接口
 *
 * 用于检测音频中是否包含人声，过滤静音和噪声
 */
interface VadService {

    /**
     * 当前状态
     */
    val state: StateFlow<VadState>

    /**
     * 是否正在运行
     */
    val isRunning: StateFlow<Boolean>

    /**
     * 启动 VAD 检测
     */
    suspend fun start(): Result<Unit>

    /**
     * 停止 VAD 检测
     */
    fun stop()

    /**
     * 喂入音频数据进行检测
     * @param samples 音频采样数据 (16-bit PCM)
     * @param length 有效数据长度
     * @return 是否检测到语音
     */
    fun feedAudio(samples: ShortArray, length: Int): VadResult

    /**
     * 释放资源
     */
    fun release()
}

/**
 * VAD 检测状态
 */
sealed class VadState {
    /** 空闲状态 */
    data object Idle : VadState()

    /** 正在加载模型 */
    data class Loading(val message: String = "正在加载 VAD 模型...") : VadState()

    /** 正在检测 */
    data object Detecting : VadState()

    /** 检测到语音 */
    data object SpeechDetected : VadState()

    /** 错误状态 */
    data class Error(val message: String) : VadState()
}

/**
 * VAD 检测结果
 */
data class VadResult(
    /** 是否为语音 */
    val isSpeech: Boolean,

    /** 语音概率 (0.0 - 1.0) */
    val probability: Float = 0f,

    /** 语音开始时间戳 (毫秒) */
    val speechStartTime: Long? = null,

    /** 语音结束时间戳 (毫秒) */
    val speechEndTime: Long? = null
)
