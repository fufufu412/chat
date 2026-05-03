package com.example.chat.infra.realtime

/**
 * 实时语音会话配置
 * @param modelId 模型 ID
 * @param voiceId 音色 ID
 * @param systemPrompt 角色设定
 * @param temperature 温度参数
 * @param vadMode VAD 模式 (server_vad / client_vad)
 * @param inputFormat 输入音频格式
 * @param outputFormat 输出音频格式
 */
data class RealtimeVoiceConfig(
    val modelId: String = "doubao-realtime-voice-v1",
    val voiceId: String? = null,
    val systemPrompt: String? = null,
    val temperature: Float = 0.7f,
    val vadMode: String = "server_vad",
    val inputFormat: AudioFormat = AudioFormat.PCM_16K,
    val outputFormat: AudioFormat = AudioFormat.OGG_OPUS_24K
)

/**
 * 音频格式配置
 * @param codec 编码格式 ("pcm", "ogg_opus")
 * @param sampleRate 采样率
 * @param channels 声道数
 * @param bitDepth 位深
 */
data class AudioFormat(
    val codec: String,
    val sampleRate: Int,
    val channels: Int = 1,
    val bitDepth: Int = 16
) {
    companion object {
        /** PCM 16kHz 单声道 (客户端上传格式) */
        val PCM_16K = AudioFormat("pcm", 16000)

        /** OGG/Opus 24kHz (服务端返回格式) */
        val OGG_OPUS_24K = AudioFormat("ogg_opus", 24000)

        /** PCM 24kHz (可选的返回格式) */
        val PCM_24K = AudioFormat("pcm", 24000)
    }
}

/**
 * 实时语音会话状态
 */
sealed class RealtimeState {
    /** 空闲状态 */
    data object Idle : RealtimeState()

    /** 正在连接 */
    data object Connecting : RealtimeState()

    /** 已连接，等待用户说话 */
    data object Connected : RealtimeState()

    /** 用户正在说话 */
    data object UserSpeaking : RealtimeState()

    /** AI 正在回复 */
    data object AssistantSpeaking : RealtimeState()

    /** 错误状态 */
    data class Error(val message: String) : RealtimeState()
}
