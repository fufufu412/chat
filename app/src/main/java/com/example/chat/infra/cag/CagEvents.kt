package com.example.chat.infra.cag

import kotlinx.serialization.Contextual
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonClassDiscriminator
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/**
 * CAG 协议 Event
 *
 * 镜像 Rust 端 cag-protocol/src/events.rs。
 *
 * EventPayload 序列化采用 envelope 模式（{type, data}），与 Rust 端
 * `#[serde(tag = "type", content = "data")]` 完全一致。
 * 由于 kotlinx-serialization 1.6 不支持 `content` discriminator，
 * 通过 CagJson.encodeEventEnvelope/decodeEventEnvelope 手动包/解 data。
 */

@Serializable
enum class EventKind {
    @SerialName("TaskCreated") TaskCreated,
    @SerialName("TaskQueued") TaskQueued,
    @SerialName("TaskStarted") TaskStarted,
    @SerialName("TaskThinking") TaskThinking,
    @SerialName("TaskOutput") TaskOutput,
    @SerialName("TaskProgress") TaskProgress,
    @SerialName("ToolCall") ToolCall,
    @SerialName("ToolResult") ToolResult,
    @SerialName("PermissionRequest") PermissionRequest,
    @SerialName("PermissionGranted") PermissionGranted,
    @SerialName("PermissionDenied") PermissionDenied,
    @SerialName("ConfirmRequest") ConfirmRequest,
    @SerialName("ConfirmYes") ConfirmYes,
    @SerialName("ConfirmNo") ConfirmNo,
    @SerialName("TaskCompleted") TaskCompleted,
    @SerialName("TaskFailed") TaskFailed,
    @SerialName("TaskCancelled") TaskCancelled,
    @SerialName("TaskTimeout") TaskTimeout,
    @SerialName("Heartbeat") Heartbeat,
    @SerialName("Presence") Presence,
    @SerialName("SessionCreated") SessionCreated,
    @SerialName("SessionClosed") SessionClosed,
    @SerialName("SessionRecovered") SessionRecovered,
    @SerialName("ProcessOutput") ProcessOutput,
    @SerialName("ProcessExited") ProcessExited,
    @SerialName("RawEvent") RawEvent,
    @SerialName("CommandReceived") CommandReceived,
    @SerialName("ChunkedEvent") ChunkedEvent,
}

@OptIn(ExperimentalSerializationApi::class)
@JsonClassDiscriminator("type")
@Serializable
sealed class EventPayload {

    @Serializable
    @SerialName("TaskCreated")
    data class TaskCreated(
        @SerialName("agent_type") val agentType: AgentType,
        val prompt: String,
        val priority: Int,
    ) : EventPayload()

    @Serializable
    @SerialName("TaskQueued")
    data class TaskQueued(
        @SerialName("queue_position") val queuePosition: Int,
    ) : EventPayload()

    @Serializable
    @SerialName("TaskStarted")
    data class TaskStarted(
        @Contextual @SerialName("agent_id") val agentId: AgentId,
        @Contextual @SerialName("process_id") val processId: ProcessId,
        @SerialName("sdk_session_id") val sdkSessionId: String? = null,
        val model: String? = null,
    ) : EventPayload()

    @Serializable
    @SerialName("TaskThinking")
    data class TaskThinking(
        val message: String,
        @SerialName("is_delta") val isDelta: Boolean,
    ) : EventPayload()

    @Serializable
    @SerialName("TaskOutput")
    data class TaskOutput(
        val content: String,
        @SerialName("is_delta") val isDelta: Boolean,
    ) : EventPayload()

    @Serializable
    @SerialName("TaskProgress")
    data class TaskProgress(
        val percent: Float,
        val message: String? = null,
    ) : EventPayload()

    @Serializable
    @SerialName("ToolCall")
    data class ToolCall(
        @SerialName("tool_name") val toolName: String,
        @SerialName("tool_input") val toolInput: JsonElement,
        @SerialName("call_id") val callId: String? = null,
    ) : EventPayload()

    @Serializable
    @SerialName("ToolResult")
    data class ToolResult(
        @SerialName("tool_name") val toolName: String,
        val result: JsonElement,
        @SerialName("call_id") val callId: String? = null,
    ) : EventPayload()

    @Serializable
    @SerialName("PermissionRequest")
    data class PermissionRequest(
        @SerialName("permission_id") val permissionId: String,
        @SerialName("tool_name") val toolName: String,
        val description: String,
        @SerialName("risk_level") val riskLevel: String,
    ) : EventPayload()

    @Serializable
    @SerialName("PermissionGranted")
    data class PermissionGranted(
        @SerialName("permission_id") val permissionId: String,
    ) : EventPayload()

    @Serializable
    @SerialName("PermissionDenied")
    data class PermissionDenied(
        @SerialName("permission_id") val permissionId: String,
        val reason: String? = null,
    ) : EventPayload()

    @Serializable
    @SerialName("ConfirmRequest")
    data class ConfirmRequest(
        @SerialName("confirm_id") val confirmId: String,
        val message: String,
    ) : EventPayload()

    @Serializable
    @SerialName("ConfirmYes")
    data class ConfirmYes(
        @SerialName("confirm_id") val confirmId: String,
    ) : EventPayload()

    @Serializable
    @SerialName("ConfirmNo")
    data class ConfirmNo(
        @SerialName("confirm_id") val confirmId: String,
    ) : EventPayload()

    @Serializable
    @SerialName("TaskCompleted")
    data class TaskCompleted(
        val result: String? = null,
        @SerialName("duration_secs") val durationSecs: Double? = null,
    ) : EventPayload()

    @Serializable
    @SerialName("TaskFailed")
    data class TaskFailed(
        val error: String,
        @SerialName("retry_count") val retryCount: Int,
    ) : EventPayload()

    @Serializable
    @SerialName("TaskCancelled")
    data class TaskCancelled(
        val reason: String? = null,
    ) : EventPayload()

    @Serializable
    @SerialName("TaskTimeout")
    data class TaskTimeout(
        @SerialName("timeout_secs") val timeoutSecs: Long,
    ) : EventPayload()

    @Serializable
    @SerialName("Heartbeat")
    data class Heartbeat(
        val status: String,
    ) : EventPayload()

    @Serializable
    @SerialName("Presence")
    data class Presence(
        val online: Boolean,
    ) : EventPayload()

    @Serializable
    @SerialName("SessionCreated")
    data class SessionCreated(
        @SerialName("agent_type") val agentType: AgentType,
    ) : EventPayload()

    @Serializable
    @SerialName("SessionClosed")
    data class SessionClosed(
        val reason: String? = null,
    ) : EventPayload()

    @Serializable
    @SerialName("SessionRecovered")
    data class SessionRecovered(
        @SerialName("task_count") val taskCount: Int,
    ) : EventPayload()

    @Serializable
    @SerialName("ProcessOutput")
    data class ProcessOutput(
        val stream: ProcessStream,
        val content: String,
    ) : EventPayload()

    @Serializable
    @SerialName("ProcessExited")
    data class ProcessExited(
        @SerialName("exit_code") val exitCode: Int? = null,
    ) : EventPayload()

    @Serializable
    @SerialName("RawEvent")
    data class RawEvent(
        @SerialName("source_format") val sourceFormat: String,
        @SerialName("raw_content") val rawContent: JsonElement,
    ) : EventPayload()

    @Serializable
    @SerialName("CommandReceived")
    data class CommandReceived(
        @SerialName("command_type") val commandType: String,
        val command: Command,
    ) : EventPayload()

    @Serializable
    @SerialName("ChunkedEvent")
    data class ChunkedEvent(
        @Contextual @SerialName("original_event_id") val originalEventId: EventId,
        @SerialName("chunk_index") val chunkIndex: Int,
        @SerialName("total_chunks") val totalChunks: Int,
        @SerialName("chunk_data") val chunkData: String,
    ) : EventPayload()
}

/**
 * 顶层事件信封。
 * 镜像 Rust 端 EventEnvelope。
 * payload 字段在 wire 格式中是 {type, data} envelope。
 */
@Serializable
data class EventEnvelope(
    @Contextual val id: EventId,
    val kind: EventKind,
    val timestamp: Long,
    val source: String,
    @Contextual @SerialName("trace_id") val traceId: TraceId,
    @Contextual @SerialName("user_id") val userId: UserId,
    @Contextual @SerialName("device_id") val deviceId: DeviceId,
    @Contextual @SerialName("session_id") val sessionId: SessionId? = null,
    @Contextual @SerialName("task_id") val taskId: TaskId? = null,
    val payload: EventPayload,
)

/**
 * 把 EventPayload 包成 {type, data} envelope（与 Rust 端 serde 一致）。
 */
fun EventPayload.toEnvelopeJson(json: Json): String {
    // 强制使用 EventPayload 顶层 serializer（带 @JsonClassDiscriminator），
    // 而不是具体子类的 serializer（没有 discriminator）。
    val plain = json.encodeToJsonElement(EventPayload.serializer(), this).jsonObject
    val type = plain["type"]?.jsonPrimitive?.content ?: error("payload missing type")
    val data = buildJsonObject {
        plain.forEach { (k, v) -> if (k != "type") put(k, v) }
    }
    return buildJsonObject {
        put("type", JsonPrimitive(type))
        put("data", data)
    }.toString()
}

/**
 * 把 {type, data} envelope 解码为 EventPayload。
 */
fun JsonObject.extractPayload(): EventPayload {
    val type = this["type"]?.jsonPrimitive?.content ?: error("envelope missing type")
    val data = this["data"] as? JsonObject ?: JsonObject(emptyMap())
    val withType = buildJsonObject {
        put("type", JsonPrimitive(type))
        data.forEach { (k, v) -> put(k, v) }
    }
    return CagJson.instance.decodeFromJsonElement(EventPayload.serializer(), withType)
}
