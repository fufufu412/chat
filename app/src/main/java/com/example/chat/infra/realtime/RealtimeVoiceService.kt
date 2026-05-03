package com.example.chat.infra.realtime

import kotlinx.coroutines.flow.StateFlow

/**
 * 实时语音服务接口
 * 提供端到端的语音对话能力（ASR + LLM + TTS 一体化）
 */
interface RealtimeVoiceService {
    /**
     * 当前连接状态
     */
    val state: StateFlow<RealtimeState>

    /**
     * ASR 识别文本（用户说的话）
     */
    val asrText: StateFlow<String>

    /**
     * Chat 回复文本（AI 的回复）
     */
    val chatText: StateFlow<String>

    /**
     * 连接到实时语音服务
     * @param config 会话配置
     */
    suspend fun connect(config: RealtimeVoiceConfig): Result<Unit>

    /**
     * 发送音频数据
     * @param audioData PCM 16kHz 单声道音频数据
     */
    fun sendAudio(audioData: ByteArray)

    /**
     * 停止发送音频（告知服务端用户说完了）
     */
    fun stopSending()

    /**
     * 打断当前 AI 回复
     */
    fun interrupt()

    /**
     * 断开连接
     */
    fun disconnect()

    /**
     * 释放资源
     */
    fun release()
}