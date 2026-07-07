package com.example.chat.infra.cag

import kotlinx.serialization.KSerializer
import kotlinx.serialization.Serializable
import kotlinx.serialization.descriptors.PrimitiveKind
import kotlinx.serialization.descriptors.PrimitiveSerialDescriptor
import kotlinx.serialization.descriptors.SerialDescriptor
import kotlinx.serialization.encoding.Decoder
import kotlinx.serialization.encoding.Encoder
import java.util.UUID

/**
 * CAG 协议 ID 类型
 *
 * 镜像 Rust 端 cag-common/src/id.rs。
 *
 * 每个 ID 是普通 data class + 内置专属 KSerializer（直接序列化 UUID 字符串）。
 * 不使用 value class 以避免 kotlinx-serialization 在 value class 序列化时的不稳定行为。
 */

// ---------------------------------------------------------------------------
// 通用 UUID 字符串 primitive serializer
// ---------------------------------------------------------------------------

object UuidStringSerializer : KSerializer<UUID> {
    override val descriptor: SerialDescriptor =
        PrimitiveSerialDescriptor("UuidString", PrimitiveKind.STRING)
    override fun serialize(encoder: Encoder, value: UUID) =
        encoder.encodeString(value.toString())
    override fun deserialize(decoder: Decoder): UUID =
        UUID.fromString(decoder.decodeString())
}

// ---------------------------------------------------------------------------
// UUID-backed ID（每个类用自己的 KSerializer）
// ---------------------------------------------------------------------------

data class SessionId(val value: UUID) {
    companion object {
        fun new(): SessionId = SessionId(UUID.randomUUID())
        fun from(s: String): SessionId = SessionId(UUID.fromString(s))
    }
    override fun toString(): String = value.toString()
}

data class TaskId(val value: UUID) {
    companion object {
        fun new(): TaskId = TaskId(UUID.randomUUID())
        fun from(s: String): TaskId = TaskId(UUID.fromString(s))
    }
    override fun toString(): String = value.toString()
}

data class AgentId(val value: UUID) {
    companion object {
        fun new(): AgentId = AgentId(UUID.randomUUID())
    }
    override fun toString(): String = value.toString()
}

data class EventId(val value: UUID) {
    companion object {
        fun new(): EventId = EventId(UUID.randomUUID())
    }
    override fun toString(): String = value.toString()
}

data class ProcessId(val value: UUID) {
    companion object {
        fun new(): ProcessId = ProcessId(UUID.randomUUID())
    }
    override fun toString(): String = value.toString()
}

data class TraceId(val value: UUID) {
    companion object {
        fun new(): TraceId = TraceId(UUID.randomUUID())
    }
    override fun toString(): String = value.toString()
}

// ---------------------------------------------------------------------------
// String-backed ID
// ---------------------------------------------------------------------------

data class UserId(val value: String) {
    companion object {
        fun new(s: String): UserId = UserId(s)
    }
    override fun toString(): String = value
}

data class DeviceId(val value: String) {
    companion object {
        fun new(s: String): DeviceId = DeviceId(s)
    }
    override fun toString(): String = value
}

// ---------------------------------------------------------------------------
// 每个 ID 类的专属 KSerializer
// ---------------------------------------------------------------------------

object SessionIdSerializer : KSerializer<SessionId> {
    override val descriptor: SerialDescriptor = UuidStringSerializer.descriptor
    override fun serialize(encoder: Encoder, value: SessionId) =
        UuidStringSerializer.serialize(encoder, value.value)
    override fun deserialize(decoder: Decoder): SessionId =
        SessionId(UuidStringSerializer.deserialize(decoder))
}

object TaskIdSerializer : KSerializer<TaskId> {
    override val descriptor: SerialDescriptor = UuidStringSerializer.descriptor
    override fun serialize(encoder: Encoder, value: TaskId) =
        UuidStringSerializer.serialize(encoder, value.value)
    override fun deserialize(decoder: Decoder): TaskId =
        TaskId(UuidStringSerializer.deserialize(decoder))
}

object AgentIdSerializer : KSerializer<AgentId> {
    override val descriptor: SerialDescriptor = UuidStringSerializer.descriptor
    override fun serialize(encoder: Encoder, value: AgentId) =
        UuidStringSerializer.serialize(encoder, value.value)
    override fun deserialize(decoder: Decoder): AgentId =
        AgentId(UuidStringSerializer.deserialize(decoder))
}

object EventIdSerializer : KSerializer<EventId> {
    override val descriptor: SerialDescriptor = UuidStringSerializer.descriptor
    override fun serialize(encoder: Encoder, value: EventId) =
        UuidStringSerializer.serialize(encoder, value.value)
    override fun deserialize(decoder: Decoder): EventId =
        EventId(UuidStringSerializer.deserialize(decoder))
}

object ProcessIdSerializer : KSerializer<ProcessId> {
    override val descriptor: SerialDescriptor = UuidStringSerializer.descriptor
    override fun serialize(encoder: Encoder, value: ProcessId) =
        UuidStringSerializer.serialize(encoder, value.value)
    override fun deserialize(decoder: Decoder): ProcessId =
        ProcessId(UuidStringSerializer.deserialize(decoder))
}

object TraceIdSerializer : KSerializer<TraceId> {
    override val descriptor: SerialDescriptor = UuidStringSerializer.descriptor
    override fun serialize(encoder: Encoder, value: TraceId) =
        UuidStringSerializer.serialize(encoder, value.value)
    override fun deserialize(decoder: Decoder): TraceId =
        TraceId(UuidStringSerializer.deserialize(decoder))
}

object UserIdSerializer : KSerializer<UserId> {
    override val descriptor: SerialDescriptor =
        PrimitiveSerialDescriptor("UserId", PrimitiveKind.STRING)
    override fun serialize(encoder: Encoder, value: UserId) =
        encoder.encodeString(value.value)
    override fun deserialize(decoder: Decoder): UserId =
        UserId(decoder.decodeString())
}

object DeviceIdSerializer : KSerializer<DeviceId> {
    override val descriptor: SerialDescriptor =
        PrimitiveSerialDescriptor("DeviceId", PrimitiveKind.STRING)
    override fun serialize(encoder: Encoder, value: DeviceId) =
        encoder.encodeString(value.value)
    override fun deserialize(decoder: Decoder): DeviceId =
        DeviceId(decoder.decodeString())
}
