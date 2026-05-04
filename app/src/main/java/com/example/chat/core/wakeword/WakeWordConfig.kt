package com.example.chat.core.wakeword

import java.util.UUID

/**
 * 唤醒词配置
 * @param id 唯一标识
 * @param keyword 唤醒词文本，如 "嗨小美"
 * @param roleId 绑定的角色 ID
 * @param roleName 角色名称（用于显示）
 * @param roleAvatar 角色头像 URL
 * @param voiceId 豆包 TTS 音色 ID
 * @param enabled 是否启用
 * @param sensitivity 灵敏度 (0.0 - 1.0)
 */
data class WakeWordConfig(
    val id: String = UUID.randomUUID().toString(),
    val keyword: String,
    val roleId: String,
    val roleName: String,
    val roleAvatar: String? = null,
    val voiceId: String? = null,
    val enabled: Boolean = true,
    val sensitivity: Float = 0.5f
)

/**
 * 唤醒词检测状态
 */
sealed class WakeWordState {
    /** 空闲状态 */
    data object Idle : WakeWordState()

    /** 正在加载模型 */
    data class Loading(val message: String = "正在加载...") : WakeWordState()

    /** 正在监听 */
    data object Listening : WakeWordState()

    /** 检测到唤醒词 */
    data class Detected(val config: WakeWordConfig) : WakeWordState()

    /** 错误状态 */
    data class Error(val message: String) : WakeWordState()
}
