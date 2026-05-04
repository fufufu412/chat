package com.example.chat.infra.realtime

import com.google.gson.Gson
import com.google.gson.JsonObject
import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.UUID

/**
 * 豆包实时语音对话协议
 * 参考 Java 示例实现
 */
object RealtimeProtocol {

    private val gson = Gson()

    // 消息类型
    enum class MsgType(val value: Int) {
        INVALID(0),
        FULL_CLIENT(1),
        AUDIO_ONLY_CLIENT(2),
        FULL_SERVER(9),
        AUDIO_ONLY_SERVER(11),
        FRONT_END_RESULT_SERVER(12),
        ERROR(15);

        companion object {
            fun fromBits(bits: Int): MsgType {
                return entries.find { it.value == bits } ?: INVALID
            }
        }
    }

    // 消息类型标志位
    const val MSG_TYPE_FLAG_NO_SEQ = 0
    const val MSG_TYPE_FLAG_POSITIVE_SEQ = 0b1
    const val MSG_TYPE_FLAG_LAST_NO_SEQ = 0b10
    const val MSG_TYPE_FLAG_NEGATIVE_SEQ = 0b11
    const val MSG_TYPE_FLAG_WITH_EVENT = 0b100

    // 版本和头部大小
    const val VERSION_1 = 0x10
    const val HEADER_SIZE_4 = 0x1

    // 序列化方法
    const val SERIALIZATION_RAW = 0
    const val SERIALIZATION_JSON = 0b1 shl 4

    // 压缩方法
    const val COMPRESSION_NONE = 0

    // 事件类型
    object Event {
        const val START_CONNECTION = 1
        const val START_SESSION = 100
        const val SESSION_STARTED = 150
        const val FINISH_SESSION = 102
        const val SAY_HELLO = 300
        const val AUDIO_DATA = 200
        const val CHAT_TEXT_QUERY = 501
        const val SESSION_END = 359
    }

    data class Message(
        var type: MsgType = MsgType.INVALID,
        var typeFlag: Int = 0,
        var event: Int = 0,
        var sessionId: String = "",
        var connectId: String = "",
        var sequence: Int = 0,
        var errorCode: Long = 0,
        var payload: ByteArray? = null
    )

    /**
     * 序列化消息
     */
    fun marshal(msg: Message): ByteArray {
        val baos = ByteArrayOutputStream()
        val dos = DataOutputStream(baos)

        // 构建头部
        val versionAndHeaderSize = VERSION_1 or HEADER_SIZE_4
        dos.writeByte(versionAndHeaderSize)

        // 消息类型和标志
        val typeAndFlag = (msg.type.value shl 4) or (msg.typeFlag and 0x0F)
        dos.writeByte(typeAndFlag)

        // 序列化和压缩
        val serializationAndCompression = SERIALIZATION_JSON or COMPRESSION_NONE
        dos.writeByte(serializationAndCompression)

        // 保留字节
        dos.writeByte(0)

        // 事件ID
        if (containsEvent(msg.typeFlag)) {
            dos.writeInt(msg.event)
        }

        // 会话ID
        if (shouldWriteSessionId(msg)) {
            val sessionIdBytes = msg.sessionId.toByteArray(Charsets.UTF_8)
            dos.writeInt(sessionIdBytes.size)
            dos.write(sessionIdBytes)
        }

        // 连接ID
        if (shouldWriteConnectId(msg)) {
            val connectIdBytes = msg.connectId.toByteArray(Charsets.UTF_8)
            dos.writeInt(connectIdBytes.size)
            dos.write(connectIdBytes)
        }

        // 序列号
        if (containsSequence(msg.typeFlag)) {
            dos.writeInt(msg.sequence)
        }

        // 错误码
        if (msg.type == MsgType.ERROR) {
            dos.writeInt(msg.errorCode.toInt())
        }

        // 载荷
        if (msg.payload != null) {
            dos.writeInt(msg.payload!!.size)
            dos.write(msg.payload!!)
        } else {
            dos.writeInt(0)
        }

        return baos.toByteArray()
    }

    /**
     * 序列化音频消息（使用原始序列化）
     */
    fun marshalRawAudio(msg: Message): ByteArray {
        val baos = ByteArrayOutputStream()
        val dos = DataOutputStream(baos)

        // 构建头部 - 使用原始序列化
        val versionAndHeaderSize = VERSION_1 or HEADER_SIZE_4
        dos.writeByte(versionAndHeaderSize)

        // 消息类型和标志
        val typeAndFlag = (msg.type.value shl 4) or (msg.typeFlag and 0x0F)
        dos.writeByte(typeAndFlag)

        // 序列化和压缩 - 使用原始数据
        val serializationAndCompression = SERIALIZATION_RAW or COMPRESSION_NONE
        dos.writeByte(serializationAndCompression)

        // 保留字节
        dos.writeByte(0)

        // 事件ID
        if (containsEvent(msg.typeFlag)) {
            dos.writeInt(msg.event)
        }

        // 会话ID
        if (shouldWriteSessionId(msg)) {
            val sessionIdBytes = msg.sessionId.toByteArray(Charsets.UTF_8)
            dos.writeInt(sessionIdBytes.size)
            dos.write(sessionIdBytes)
        }

        // 载荷
        if (msg.payload != null) {
            dos.writeInt(msg.payload!!.size)
            dos.write(msg.payload!!)
        } else {
            dos.writeInt(0)
        }

        return baos.toByteArray()
    }

    /**
     * 反序列化消息
     */
    fun unmarshal(data: ByteArray): Message? {
        if (data.size < 4) return null

        val buf = ByteBuffer.wrap(data).order(ByteOrder.BIG_ENDIAN)
        val msg = Message()

        // 读取头部
        val versionAndHeaderSize = buf.get().toInt() and 0xFF
        val typeAndFlag = buf.get().toInt() and 0xFF
        val serializationAndCompression = buf.get().toInt() and 0xFF
        val reserved = buf.get().toInt() and 0xFF

        // 解析消息类型
        val msgTypeBits = (typeAndFlag shr 4) and 0x0F
        msg.type = MsgType.fromBits(msgTypeBits)
        msg.typeFlag = typeAndFlag and 0x0F

        // 事件ID
        if (containsEvent(msg.typeFlag)) {
            msg.event = buf.int
        }

        // 会话ID
        if (shouldReadSessionId(msg)) {
            val size = buf.int
            if (size > 0) {
                val bytes = ByteArray(size)
                buf.get(bytes)
                msg.sessionId = String(bytes, Charsets.UTF_8)
            }
        }

        // 连接ID
        if (shouldReadConnectId(msg)) {
            val size = buf.int
            if (size > 0) {
                val bytes = ByteArray(size)
                buf.get(bytes)
                msg.connectId = String(bytes, Charsets.UTF_8)
            }
        }

        // 序列号
        if (containsSequence(msg.typeFlag)) {
            msg.sequence = buf.int
        }

        // 错误码
        if (msg.type == MsgType.ERROR) {
            msg.errorCode = buf.int.toLong() and 0xFFFFFFFFL
        }

        // 载荷
        val payloadSize = buf.int
        if (payloadSize > 0 && buf.remaining() >= payloadSize) {
            msg.payload = ByteArray(payloadSize)
            buf.get(msg.payload!!)
        }

        return msg
    }

    private fun containsEvent(typeFlag: Int): Boolean {
        return (typeFlag and MSG_TYPE_FLAG_WITH_EVENT) == MSG_TYPE_FLAG_WITH_EVENT
    }

    private fun containsSequence(typeFlag: Int): Boolean {
        return (typeFlag and MSG_TYPE_FLAG_POSITIVE_SEQ) == MSG_TYPE_FLAG_POSITIVE_SEQ ||
               (typeFlag and MSG_TYPE_FLAG_NEGATIVE_SEQ) == MSG_TYPE_FLAG_NEGATIVE_SEQ
    }

    private fun shouldWriteSessionId(msg: Message): Boolean {
        return containsEvent(msg.typeFlag) &&
               msg.event != 1 && msg.event != 2 && msg.event != 50 && msg.event != 51 && msg.event != 52
    }

    private fun shouldReadSessionId(msg: Message): Boolean {
        return containsEvent(msg.typeFlag) &&
               msg.event != 1 && msg.event != 2 && msg.event != 50 && msg.event != 51 && msg.event != 52
    }

    private fun shouldWriteConnectId(msg: Message): Boolean {
        return containsEvent(msg.typeFlag) && (msg.event == 50 || msg.event == 51 || msg.event == 52)
    }

    private fun shouldReadConnectId(msg: Message): Boolean {
        return containsEvent(msg.typeFlag) && (msg.event == 50 || msg.event == 51 || msg.event == 52)
    }

    // ==================== 消息创建方法 ====================

    /**
     * 创建开始连接消息（事件1）
     */
    fun createStartConnectionMessage(): ByteArray {
        val msg = Message(
            type = MsgType.FULL_CLIENT,
            typeFlag = MSG_TYPE_FLAG_WITH_EVENT,
            event = Event.START_CONNECTION,
            payload = "{}".toByteArray(Charsets.UTF_8)
        )
        return marshal(msg)
    }

    /**
     * 创建开始会话消息（事件100）
     */
    fun createStartSessionMessage(sessionId: String, payload: String): ByteArray {
        val msg = Message(
            type = MsgType.FULL_CLIENT,
            typeFlag = MSG_TYPE_FLAG_WITH_EVENT,
            event = Event.START_SESSION,
            sessionId = sessionId,
            payload = payload.toByteArray(Charsets.UTF_8)
        )
        return marshal(msg)
    }

    /**
     * 创建音频消息（事件200）
     */
    fun createAudioMessage(sessionId: String, audioData: ByteArray): ByteArray {
        val msg = Message(
            type = MsgType.AUDIO_ONLY_CLIENT,
            typeFlag = MSG_TYPE_FLAG_WITH_EVENT,
            event = Event.AUDIO_DATA,
            sessionId = sessionId,
            payload = audioData
        )
        return marshalRawAudio(msg)
    }

    /**
     * 创建问候语消息（事件300）
     */
    fun createSayHelloMessage(sessionId: String, content: String): ByteArray {
        val json = JsonObject().apply {
            addProperty("content", content)
        }
        val msg = Message(
            type = MsgType.FULL_CLIENT,
            typeFlag = MSG_TYPE_FLAG_WITH_EVENT,
            event = Event.SAY_HELLO,
            sessionId = sessionId,
            payload = gson.toJson(json).toByteArray(Charsets.UTF_8)
        )
        return marshal(msg)
    }

    /**
     * 创建结束会话消息（事件102）
     */
    fun createFinishSessionMessage(sessionId: String): ByteArray {
        val msg = Message(
            type = MsgType.FULL_CLIENT,
            typeFlag = MSG_TYPE_FLAG_WITH_EVENT,
            event = Event.FINISH_SESSION,
            sessionId = sessionId,
            payload = "{}".toByteArray(Charsets.UTF_8)
        )
        return marshal(msg)
    }

    /**
     * 生成会话ID
     */
    fun generateSessionId(): String {
        return UUID.randomUUID().toString()
    }

    /**
     * 构建开始会话载荷
     */
    fun buildStartSessionPayload(
        speaker: String = "zh_female_vv_jupiter_bigtts",
        systemRole: String = "你使用活泼灵动的女声，性格开朗，热爱生活。",
        inputMod: String = "audio"
    ): String {
        val payload = JsonObject().apply {
            add("asr", JsonObject().apply {
                add("extra", JsonObject())
            })
            add("tts", JsonObject().apply {
                addProperty("speaker", speaker)
                add("audio_config", JsonObject().apply {
                    addProperty("channel", 1)
                    addProperty("format", "pcm_s16le")
                    addProperty("sample_rate", 24000)
                })
            })
            add("dialog", JsonObject().apply {
                addProperty("dialog_id", "")
                addProperty("bot_name", "豆包")
                addProperty("system_role", systemRole)
                addProperty("speaking_style", "你的说话风格简洁明了，语速适中，语调自然。")
                add("location", JsonObject().apply {
                    addProperty("longitude", 0.0)
                    addProperty("latitude", 0.0)
                    addProperty("city", "北京")
                    addProperty("country", "中国")
                    addProperty("province", "北京")
                    addProperty("district", "")
                    addProperty("town", "")
                    addProperty("country_code", "CN")
                    addProperty("address", "")
                })
                add("extra", JsonObject().apply {
                    addProperty("strict_audit", false)
                    addProperty("audit_response", "抱歉这个问题我无法回答，你可以换个其他话题，我会尽力为你提供帮助。")
                    addProperty("input_mod", inputMod)
                    addProperty("model", "O")
                })
            })
        }
        return gson.toJson(payload)
    }
}
