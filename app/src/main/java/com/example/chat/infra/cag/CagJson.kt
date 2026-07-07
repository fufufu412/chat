package com.example.chat.infra.cag

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlinx.serialization.modules.SerializersModule
import kotlinx.serialization.modules.contextual
import java.util.UUID

/**
 * CAG 协议使用的 JSON 实例。
 *
 * 配置：
 * - classDiscriminator = "type"：sealed class 用 "type" 区分
 * - ignoreUnknownKeys = true：gateway 扩展字段不影响反序列化
 * - encodeDefaults = true：显式序列化默认值
 * - explicitNulls = false：不写显式 null 字段（与 Rust 行为一致）
 *
 * SerializersModule：注册所有 ID 类型的 serializer。
 *
 * 对外暴露：
 * - encodeToString/decodeFromString：标准序列化（不处理 envelope 包装）
 * - encodeCommand/decodeCommand：Command 的 {type, data} envelope
 * - encodeEventPayload/decodeEventPayload：EventPayload 的 {type, data} envelope
 * - encodeEventEnvelope/decodeEventEnvelope：EventEnvelope 整体（含 payload envelope）
 */
object CagJson {
    private val module = SerializersModule {
        contextual(SessionIdSerializer)
        contextual(TaskIdSerializer)
        contextual(AgentIdSerializer)
        contextual(EventIdSerializer)
        contextual(ProcessIdSerializer)
        contextual(TraceIdSerializer)
        contextual(UserIdSerializer)
        contextual(DeviceIdSerializer)
    }

    val instance: Json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
        explicitNulls = false
        prettyPrint = false
        serializersModule = module
        classDiscriminator = "type"
    }

    // ---------- 通用 ----------

    inline fun <reified T> encodeToString(value: T): String =
        instance.encodeToString(kotlinx.serialization.serializer(), value)

    inline fun <reified T> decodeFromString(json: String): T =
        instance.decodeFromString(kotlinx.serialization.serializer(), json)

    // ---------- Command envelope ----------

    fun encodeCommand(value: Command): String = value.toEnvelopeJson(instance)

    fun decodeCommand(json: String): Command =
        instance.parseToJsonElement(json).jsonObject.extractCommand()

    // ---------- EventPayload envelope ----------

    fun encodeEventPayload(value: EventPayload): String = value.toEnvelopeJson(instance)

    fun decodeEventPayload(json: String): EventPayload =
        instance.parseToJsonElement(json).jsonObject.extractPayload()

    // ---------- EventEnvelope (整体) ----------

    /**
     * 编码 EventEnvelope，payload 字段为 {type, data} envelope（与 Rust 端一致）。
     */
    fun encodeEventEnvelope(value: EventEnvelope): String {
        val obj = buildJsonObject {
            put("id", JsonPrimitive(value.id.value.toString()))
            put("kind", JsonPrimitive(value.kind.name))
            put("timestamp", JsonPrimitive(value.timestamp))
            put("source", JsonPrimitive(value.source))
            put("trace_id", JsonPrimitive(value.traceId.value.toString()))
            put("user_id", JsonPrimitive(value.userId.value))
            put("device_id", JsonPrimitive(value.deviceId.value))
            value.sessionId?.let { put("session_id", JsonPrimitive(it.value.toString())) }
            value.taskId?.let { put("task_id", JsonPrimitive(it.value.toString())) }
            put("payload", kotlinx.serialization.json.Json.parseToJsonElement(encodeEventPayload(value.payload)))
        }
        return obj.toString()
    }

    /**
     * 解码 EventEnvelope，payload 字段从 {type, data} envelope 还原。
     */
    fun decodeEventEnvelope(json: String): EventEnvelope {
        val obj = instance.parseToJsonElement(json).jsonObject
        val payloadJson = kotlinx.serialization.json.Json.encodeToString(
            kotlinx.serialization.json.JsonElement.serializer(), obj["payload"]!!
        )
        val payload = decodeEventPayload(payloadJson)
        return EventEnvelope(
            id = EventId(UUID.fromString(obj["id"]!!.jsonPrimitive.content)),
            kind = EventKind.valueOf(obj["kind"]!!.jsonPrimitive.content),
            timestamp = obj["timestamp"]!!.jsonPrimitive.content.toLong(),
            source = obj["source"]!!.jsonPrimitive.content,
            traceId = TraceId(UUID.fromString(obj["trace_id"]!!.jsonPrimitive.content)),
            userId = UserId(obj["user_id"]!!.jsonPrimitive.content),
            deviceId = DeviceId(obj["device_id"]!!.jsonPrimitive.content),
            sessionId = obj["session_id"]?.jsonPrimitive?.content?.let { SessionId(UUID.fromString(it)) },
            taskId = obj["task_id"]?.jsonPrimitive?.content?.let { TaskId(UUID.fromString(it)) },
            payload = payload,
        )
    }
}
