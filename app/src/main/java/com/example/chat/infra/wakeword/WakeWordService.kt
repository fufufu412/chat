package com.example.chat.infra.wakeword

import com.example.chat.core.wakeword.WakeWordConfig
import com.example.chat.core.wakeword.WakeWordState
import kotlinx.coroutines.flow.StateFlow

/**
 * 唤醒词检测服务接口
 */
interface WakeWordService {
    /**
     * 当前检测状态
     */
    val state: StateFlow<WakeWordState>

    /**
     * 是否正在运行
     */
    val isRunning: StateFlow<Boolean>

    /**
     * 启动唤醒词检测
     */
    suspend fun startDetection(): Result<Unit>

    /**
     * 停止唤醒词检测
     */
    fun stopDetection()

    /**
     * 喂入音频数据进行检测
     * 由外部统一管理 AudioRecord 时调用
     */
    fun feedAudio(samples: ShortArray, length: Int)

    /**
     * 更新唤醒词配置列表
     */
    fun updateConfigs(configs: List<WakeWordConfig>)

    /**
     * 释放资源
     */
    fun release()
}