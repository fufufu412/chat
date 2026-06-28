package com.example.chat.infra.mqtt

/**
 * MQTT 消息数据类（用于 UI 展示）
 */
data class MqttReceivedMessage(
    val topic: String,
    val payload: String,
    val qos: Int = 1,
    val retained: Boolean = false,
    val timestamp: Long = System.currentTimeMillis(),
    /** 是否为本端发出的消息（用于 UI 区分方向） */
    val isSent: Boolean = false
)

/**
 * MQTT 连接状态
 */
enum class MqttConnectionState {
    /** 已断开 */
    DISCONNECTED,
    /** 连接中 */
    CONNECTING,
    /** 已连接 */
    CONNECTED,
    /** 连接失败 */
    FAILED
}
