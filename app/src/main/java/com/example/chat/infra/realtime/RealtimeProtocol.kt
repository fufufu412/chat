package com.example.chat.infra.realtime

import com.google.gson.Gson
import com.google.gson.JsonObject
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * 豆包实时语音大模型二进制协议编解码
 *
 * 消息头格式：
 * | 字节 0 | 字节 1-2 | 字节 3-6 | 字节 7-... |
 * | 版本  | 消息类型 | 序列号   | Payload    |
 */
object RealtimeProtocol {

    private const val VERSION: Byte = 0x01
    private val gson = Gson()

    // ==================== 消息类型常量 ====================

    /** 客户端 -> 服务端：初始化会话 */
    const val TYPE_START_SESSION: Short = 0x0001

    /** 客户端 -> 服务端：发送音频数据 */
    const val TYPE_TASK_REQUEST: Short = 0x0002

    /** 客户端 -> 服务端：打断 */
    const val TYPE_INTERRUPT: Short = 0x0003

    /** 客户端 -> 服务端：结束会话 */
    const val TYPE_END_SESSION: Short = 0x0004

    /** 服务端 -> 客户端：语音识别结果 */
    const val TYPE_ASR_INFO: Short = 0x0101

    /** 服务端 -> 客户端：大模型回复 */
    const val TYPE_CHAT_INFO: Short = 0x0102

    /** 服务端 -> 客户端：语音合成音频 */
    const val TYPE_TTS_INFO: Short = 0x0103

    /** 服务端 -> 客户端：会话结束 */
    const val TYPE_SESSION_ENDED: Short = 0x0104

    /** 服务端 -> 客户端：错误 */
    const val TYPE_ERROR: Short = 0x01FF

    // ==================== 序列号生成 ====================

    private var sequenceNumber: Int = 0

    private fun nextSequenceNumber(): Int {
        return sequenceNumber++.also {
            if (it >= Int.MAX_VALUE - 1) {
                sequenceNumber = 0
            }
        }
    }

    // ==================== 编码方法 ====================

    /**
     * 编码 StartSession 事件
     */
    fun encodeStartSession(
        modelId: String,
        voiceId: String?,
        systemPrompt: String?,
        inputFormat: AudioFormat,
        outputFormat: AudioFormat,
        vadMode: String = "server_vad",
        temperature: Float = 0.7f
    ): ByteArray {
        val payload = JsonObject().apply {
            addProperty("model", modelId)
            voiceId?.let { addProperty("voice", it) }
            systemPrompt?.let { addProperty("system_prompt", it) }
            addProperty("temperature", temperature)

            add("input_audio", JsonObject().apply {
                addProperty("format", inputFormat.codec)
                addProperty("sample_rate", inputFormat.sampleRate)
                addProperty("channels", inputFormat.channels)
                addProperty("bit_depth", inputFormat.bitDepth)
            })

            add("output_audio", JsonObject().apply {
                addProperty("format", outputFormat.codec)
                addProperty("sample_rate", outputFormat.sampleRate)
                addProperty("channels", outputFormat.channels)
                addProperty("bit_depth", outputFormat.bitDepth)
            })

            add("vad", JsonObject().apply {
                addProperty("mode", vadMode)
            })
        }

        return encodeMessage(TYPE_START_SESSION, gson.toJson(payload).toByteArray())
    }

    /**
     * 编码 TaskRequest 事件（发送音频数据）
     */
    fun encodeTaskRequest(audioData: ByteArray): ByteArray {
        return encodeMessage(TYPE_TASK_REQUEST, audioData)
    }

    /**
     * 编码 Interrupt 事件（打断）
     */
    fun encodeInterrupt(): ByteArray {
        return encodeMessage(TYPE_INTERRUPT, ByteArray(0))
    }

    /**
     * 编码 EndSession 事件
     */
    fun encodeEndSession(): ByteArray {
        return encodeMessage(TYPE_END_SESSION, ByteArray(0))
    }

    /**
     * 编码消息
     */
    private fun encodeMessage(type: Short, payload: ByteArray): ByteArray {
        val buffer = ByteBuffer.allocate(7 + payload.size)
        buffer.order(ByteOrder.LITTLE_ENDIAN)

        buffer.put(VERSION)                          // 1 byte: 版本
        buffer.putShort(type)                        // 2 bytes: 消息类型
        buffer.putInt(nextSequenceNumber())           // 4 bytes: 序列号
        buffer.put(payload)                          // N bytes: Payload

        return buffer.array()
    }

    // ==================== 解码方法 ====================

    /**
     * 解码服务端消息
     */
    fun decodeMessage(data: ByteArray): RealtimeEvent? {
        if (data.size < 7) return null

        val buffer = ByteBuffer.wrap(data)
        buffer.order(ByteOrder.LITTLE_ENDIAN)

        val version = buffer.get()
        if (version != VERSION) return null

        val typeCode = buffer.short
        val seqNum = buffer.int

        val payloadSize = data.size - 7
        val payload = if (payloadSize > 0) {
            ByteArray(payloadSize).also { buffer.get(it) }
        } else {
            ByteArray(0)
        }

        return when (typeCode) {
            TYPE_ASR_INFO -> decodeASRInfo(payload)
            TYPE_CHAT_INFO -> decodeChatInfo(payload)
            TYPE_TTS_INFO -> decodeTTSInfo(payload)
            TYPE_SESSION_ENDED -> RealtimeEvent.SessionEnded
            TYPE_ERROR -> decodeError(payload)
            else -> null
        }
    }

    /**
     * 解码 ASR 信息
     */
    private fun decodeASRInfo(payload: ByteArray): RealtimeEvent.ASRInfo? {
        return try {
            val json = gson.fromJson(String(payload), JsonObject::class.java)
            RealtimeEvent.ASRInfo(
                text = json.get("text")?.asString ?: "",
                isFinal = json.get("is_final")?.asBoolean ?: false
            )
        } catch (e: Exception) {
            null
        }
    }

    /**
     * 解码 Chat 信息
     */
    private fun decodeChatInfo(payload: ByteArray): RealtimeEvent.ChatInfo? {
        return try {
            val json = gson.fromJson(String(payload), JsonObject::class.java)
            RealtimeEvent.ChatInfo(
                text = json.get("text")?.asString ?: "",
                isComplete = json.get("is_complete")?.asBoolean ?: false
            )
        } catch (e: Exception) {
            null
        }
    }

    /**
     * 解码 TTS 信息
     */
    private fun decodeTTSInfo(payload: ByteArray): RealtimeEvent.TTSInfo? {
        return try {
            // TTS 音频数据可能包含头部信息
            // 格式：| 音频数据长度(4B) | 音频数据 |
            if (payload.size < 4) return null

            val buffer = ByteBuffer.wrap(payload)
            buffer.order(ByteOrder.LITTLE_ENDIAN)
            val audioLength = buffer.int

            if (payload.size < 4 + audioLength) return null

            val audioData = ByteArray(audioLength)
            buffer.get(audioData)

            RealtimeEvent.TTSInfo(audioData = audioData)
        } catch (e: Exception) {
            null
        }
    }

    /**
     * 解码错误信息
     */
    private fun decodeError(payload: ByteArray): RealtimeEvent.Error? {
        return try {
            val json = gson.fromJson(String(payload), JsonObject::class.java)
            RealtimeEvent.Error(
                code = json.get("code")?.asInt ?: -1,
                message = json.get("message")?.asString ?: "未知错误"
            )
        } catch (e: Exception) {
            null
        }
    }
}

/**
 * 实时语音事件
 */
sealed class RealtimeEvent {
    /** ASR 识别结果 */
    data class ASRInfo(
        val text: String,
        val isFinal: Boolean
    ) : RealtimeEvent()

    /** 大模型回复 */
    data class ChatInfo(
        val text: String,
        val isComplete: Boolean
    ) : RealtimeEvent()

    /** TTS 音频数据 */
    data class TTSInfo(
        val audioData: ByteArray
    ) : RealtimeEvent() {
        override fun equals(other: Any?): Boolean {
            if (this === other) return true
            if (javaClass != other?.javaClass) return false
            other as TTSInfo
            return audioData.contentEquals(other.audioData)
        }

        override fun hashCode(): Int {
            return audioData.contentHashCode()
        }
    }

    /** 会话结束 */
    data object SessionEnded : RealtimeEvent()

    /** 错误 */
    data class Error(
        val code: Int,
        val message: String
    ) : RealtimeEvent()
}