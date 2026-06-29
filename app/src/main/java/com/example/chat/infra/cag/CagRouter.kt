package com.example.chat.infra.cag

import com.example.chat.infra.mqtt.MqttManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.shareIn
import kotlinx.coroutines.launch
import javax.inject.Inject
import javax.inject.Singleton

/**
 * CAG 协议 MQTT 路由层
 *
 * 职责：
 * - 持有当前 user_id / device_id
 * - 封装 topic 生成（command/permission）
 * - 封装命令发送（写入 metadata，自动选 topic）
 * - 暴露 chunk 重组后的 EventEnvelope 流
 *
 * 复用现有 MqttManager 单例：不会自己 connect，依赖 MqttManager 已有的连接。
 */
@Singleton
class CagRouter @Inject constructor(
    private val mqttManager: MqttManager,
    private val userIdProvider: UserIdProvider,
    private val deviceIdProvider: DeviceIdProvider,
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val _envelopes = MutableSharedFlow<EventEnvelope>(extraBufferCapacity = 64)
    private val chunkReassembler = ChunkReassembler { reassembled ->
        _envelopes.tryEmit(reassembled)
    }

    init {
        // 启动 chunk 重组协程
        scope.launch {
            mqttManager.envelopes.collect { envelope ->
                chunkReassembler.feed(envelope)?.let { reassembled ->
                    _envelopes.tryEmit(reassembled)
                }
            }
        }
    }

    /** 当前 user ID */
    fun currentUserId(): String = userIdProvider.get()

    /** 当前 device ID */
    fun currentDeviceId(): String = deviceIdProvider.get()

    /**
     * 暴露 chunk 重组后的 EventEnvelope 流。
     * 订阅方只需 collect 即可，所有订阅共享同一份事件流。
     */
    val envelopes: Flow<EventEnvelope> = _envelopes

    /**
     * 发送命令到 command topic（或 permission topic）。
     *
     * - ReplyPermission / ReplyConfirm → permission topic
     * - 其他 → command topic
     */
    suspend fun sendCommand(
        command: Command,
        metadataOverrides: CommandMetadata? = null,
    ) {
        val metadata = metadataOverrides ?: CommandMetadata(
            taskId = TaskId.new(),
            sessionId = SessionId.new(),
            userId = UserId(currentUserId()),
            deviceId = DeviceId(currentDeviceId()),
            timestamp = System.currentTimeMillis(),
        )
        val inbound = InboundCommand(metadata, command)
        val json = CagJson.encodeToString(inbound)
        val topic = when (command) {
            is Command.ReplyPermission, is Command.ReplyConfirm ->
                CagTopics.permission(currentUserId())
            else ->
                CagTopics.command(currentUserId())
        }
        mqttManager.publish(topic, json, qos = 1)
    }

    /**
     * 订阅本用户的所有 topic（幂等）。
     * 实际是 MqttManager.subscribe。
     */
    suspend fun ensureSubscribed() {
        val userId = currentUserId()
        mqttManager.subscribe(CagTopics.event(userId), qos = 1)
        mqttManager.subscribe(CagTopics.notification(userId), qos = 1)
        mqttManager.subscribe(CagTopics.permission(userId), qos = 1)
        mqttManager.subscribe(CagTopics.heartbeat(userId), qos = 1)
    }
}
