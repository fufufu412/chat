package com.example.chat.infra.cag

import kotlinx.serialization.Contextual
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.KSerializer
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.descriptors.SerialDescriptor
import kotlinx.serialization.descriptors.buildClassSerialDescriptor
import kotlinx.serialization.encoding.CompositeDecoder
import kotlinx.serialization.encoding.Decoder
import kotlinx.serialization.encoding.Encoder
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonClassDiscriminator
import kotlinx.serialization.json.JsonDecoder
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonEncoder
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put

/**
 * CAG 协议 Command
 *
 * 镜像 Rust 端 cag-protocol/src/commands.rs：
 * ```json
 * { "metadata": {...}, "command": { "type": "CreateTask", "data": {...} } }
 * ```
 *
 * InboundCommand 用自定义 KSerializer 实现 envelope 模式（command 字段为 {type, data}）。
 */

@Serializable(with = InboundCommandSerializer::class)
data class InboundCommand(
    val metadata: CommandMetadata,
    val command: Command,
)

@Serializable
data class CommandMetadata(
    @Contextual @SerialName("task_id") val taskId: TaskId,
    @Contextual @SerialName("session_id") val sessionId: SessionId,
    @Contextual @SerialName("user_id") val userId: UserId,
    @Contextual @SerialName("device_id") val deviceId: DeviceId,
    val timestamp: Long,
)

/**
 * 命令载荷。
 * 与 Rust `Command` 枚举严格对齐。
 */
@OptIn(ExperimentalSerializationApi::class)
@JsonClassDiscriminator("type")
@Serializable
sealed class Command {

    @Serializable
    @SerialName("CreateTask")
    data class CreateTask(
        @SerialName("agent_type") val agentType: AgentType,
        val prompt: String,
        val priority: Int? = null,
        val context: JsonElement? = null,
        @SerialName("permission_mode") val permissionMode: String? = null,
        @SerialName("working_dir") val workingDir: String? = null,
    ) : Command()

    @Serializable
    @SerialName("SendMessage")
    data class SendMessage(
        val prompt: String,
        @SerialName("working_dir") val workingDir: String? = null,
    ) : Command()

    @Serializable
    @SerialName("CancelTask")
    data class CancelTask(
        val reason: String? = null,
    ) : Command()

    @Serializable
    @SerialName("ReplyPermission")
    data class ReplyPermission(
        @SerialName("permission_id") val permissionId: String,
        val granted: Boolean,
        val reason: String? = null,
    ) : Command()

    @Serializable
    @SerialName("ReplyConfirm")
    data class ReplyConfirm(
        @SerialName("confirm_id") val confirmId: String,
        val confirmed: Boolean,
    ) : Command()

    @Serializable
    @SerialName("Heartbeat")
    data class Heartbeat(
        val status: String,
    ) : Command()

    @Serializable
    @SerialName("Reconnect")
    class Reconnect : Command()
}

/**
 * 把 Command 包成 {type, data} envelope。
 */
fun Command.toEnvelopeJson(json: Json): String {
    val plain = json.encodeToJsonElement(Command.serializer(), this).jsonObject
    val type = plain["type"]?.jsonPrimitive?.content ?: error("command missing type")
    val data = buildJsonObject {
        plain.forEach { (k, v) -> if (k != "type") put(k, v) }
    }
    return buildJsonObject {
        put("type", JsonPrimitive(type))
        put("data", data)
    }.toString()
}

fun JsonObject.extractCommand(): Command {
    val type = this["type"]?.jsonPrimitive?.content ?: error("command envelope missing type")
    val data = this["data"] as? JsonObject ?: JsonObject(emptyMap())
    val withType = buildJsonObject {
        put("type", JsonPrimitive(type))
        data.forEach { (k, v) -> put(k, v) }
    }
    return CagJson.instance.decodeFromJsonElement(Command.serializer(), withType)
}

/**
 * InboundCommand 自定义 serializer：
 * - 序列化时把 command 字段写成 {type, data}
 * - 反序列化时把 command 字段从 {type, data} 还原
 */
object InboundCommandSerializer : KSerializer<InboundCommand> {
    override val descriptor: SerialDescriptor = buildClassSerialDescriptor("InboundCommand")

    override fun serialize(encoder: Encoder, value: InboundCommand) {
        val jsonEncoder = encoder as? JsonEncoder
            ?: error("InboundCommandSerializer only supports JSON encoding")
        val metadataJson = CagJson.instance.encodeToJsonElement(
            CommandMetadata.serializer(), value.metadata
        )
        val commandEnvelope = CagJson.instance.parseToJsonElement(
            value.command.toEnvelopeJson(CagJson.instance)
        )
        val obj = buildJsonObject {
            put("metadata", metadataJson)
            put("command", commandEnvelope)
        }
        jsonEncoder.encodeJsonElement(obj)
    }

    override fun deserialize(decoder: Decoder): InboundCommand {
        val jsonDecoder = decoder as? JsonDecoder
            ?: error("InboundCommandSerializer only supports JSON decoding")
        val root = jsonDecoder.decodeJsonElement().jsonObject
        val metadata = CagJson.instance.decodeFromJsonElement(
            CommandMetadata.serializer(), root["metadata"]!!
        )
        val command = (root["command"] as JsonObject).extractCommand()
        return InboundCommand(metadata, command)
    }
}
