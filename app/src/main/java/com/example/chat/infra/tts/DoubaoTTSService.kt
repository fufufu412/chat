package com.example.chat.infra.tts

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import android.util.Log
import com.example.chat.infra.storage.SecureStorage
import com.google.gson.Gson
import com.google.gson.JsonObject
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import okhttp3.*
import okio.ByteString
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Doubao (豆包) TTS Service using direct WebSocket protocol
 * 基于火山引擎 WebSocket 协议实现 - 流式播放版本
 */
@Singleton
class DoubaoTTSService @Inject constructor(
    private val context: Context,
    private val secureStorage: SecureStorage
) : TTSService {

    companion object {
        private const val TAG = "DoubaoTTS"

        // WebSocket 端点
        private const val WS_URL = "wss://openspeech.bytedance.com/api/v3/tts/unidirectional/stream"

        // 资源 ID - 豆包语音合成模型1.0
        private const val RESOURCE_ID = "seed-tts-1.0"

        // 协议常量
        private const val PROTOCOL_VERSION = 0b0001
        private const val HEADER_SIZE = 0b0001  // 4 bytes
        private const val MSG_TYPE_TEXT = 0b0001
        private const val FLAGS_SEND_TEXT = 0b0000
        private const val SERIAL_JSON = 0b0001
        private const val COMPRESS_NONE = 0b0000

        // 音频配置
        private const val DEFAULT_SAMPLE_RATE = 24000
        private const val DEFAULT_CHANNELS = 1
        private const val DEFAULT_BITS = 16

        // 淡入淡出配置 - 10ms 重叠 (减小以避免小帧被过度处理)
        private const val CROSSFADE_SAMPLES = 240  // 10ms @ 24000Hz (480 bytes)
        private const val CROSSFADE_FRAMES = 3     // 淡入淡出帧数 (6 bytes)
    }

    private val _isInitialized = MutableStateFlow(false)
    override val isInitialized: StateFlow<Boolean> = _isInitialized.asStateFlow()

    private val _state = MutableStateFlow<TTSState>(TTSState.Idle)
    override val state: StateFlow<TTSState> = _state.asStateFlow()

    private val scope = CoroutineScope(Dispatchers.IO + SupervisorJob())
    private var currentJob: Job? = null

    private var appId = ""
    private var token = ""
    private var voice = SecureStorage.DEFAULT_TTS_VOICE

    private var audioTrack: AudioTrack? = null
    private var isPlaying = false

    private var webSocket: WebSocket? = null
    private var okHttpClient: OkHttpClient? = null

    private val gson = Gson()

    // 流式播放用：上一帧的尾部（用于淡入淡出）
    private var lastChunkTail: ByteArray? = null

    // 音频数据回调，用于 TTSAudioRecorder 累积音频
    private var audioDataCallback: ((ByteArray) -> Unit)? = null

    /**
     * 设置音频数据回调
     * 回调会在每次收到音频数据时触发，用于 TTSAudioRecorder 累积音频
     */
    override fun setAudioDataCallback(callback: ((ByteArray) -> Unit)?) {
        this.audioDataCallback = callback
    }

    init {
        Log.d(TAG, "===> DoubaoTTSService 初始化")
        secureStorage.getDoubaoTTSConfig()?.let { config ->
            Log.d(TAG, "===> 找到已保存的配置，appId: ${config.appId.take(8)}...")
            configure(config.appId, config.token, config.voice)
        } ?: run {
            Log.d(TAG, "===> 没有找到已保存的配置")
        }
        _isInitialized.value = true
    }

    fun configure(appId: String, token: String, voice: String = SecureStorage.DEFAULT_TTS_VOICE) {
        Log.d(TAG, "===> 配置豆包 TTS: appId=${appId.take(8)}..., voice=$voice")
        this.appId = appId
        this.token = token
        this.voice = voice
    }

    override suspend fun speak(text: String, params: TTSParams): Result<Unit> = withContext(Dispatchers.IO) {
        val appIdDisplay = if (appId.isNotBlank()) appId.take(8) else "空"
        Log.d(TAG, "===> speak() 被调用, text长度=${text.length}, appId=$appIdDisplay...")

        if (appId.isBlank() || token.isBlank()) {
            Log.e(TAG, "===> TTS 未配置，请先在设置中配置豆包语音 API 凭证")
            _state.value = TTSState.Error("请先配置豆包语音 API 凭证")
            return@withContext Result.failure(Exception("TTS not configured"))
        }

        try {
            _state.value = TTSState.Speaking
            currentJob?.cancel()
            stopPlayback()
            lastChunkTail = null

            // 执行流式合成
            val success = synthesizeStreaming(text, params)

            if (success) {
                Log.d(TAG, "===> 合成完成，设置状态为 Idle")
                _state.value = TTSState.Idle
                Result.success(Unit)
            } else {
                Log.e(TAG, "===> 合成失败")
                _state.value = TTSState.Error("语音合成失败")
                Result.failure(Exception("Synthesized failed"))
            }
        } catch (e: Exception) {
            Log.e(TAG, "===> TTS 错误: ${e.message}", e)
            _state.value = TTSState.Error(e.message ?: "Unknown error")
            Result.failure(e)
        }
    }

    private suspend fun synthesizeStreaming(text: String, params: TTSParams): Boolean = withContext(Dispatchers.IO) {
        Log.d(TAG, "===> 开始流式合成...")

        // 预初始化 AudioTrack
        initAudioTrack()

        try {
            okHttpClient = OkHttpClient.Builder()
                .pingInterval(30, TimeUnit.SECONDS)
                .readTimeout(60, TimeUnit.SECONDS)
                .writeTimeout(60, TimeUnit.SECONDS)
                .callTimeout(120, TimeUnit.SECONDS)
                .build()

            val voiceToUse = params.voiceName ?: voice

            val request = Request.Builder()
                .url(WS_URL)
                .header("X-Api-App-Key", appId)
                .header("X-Api-Access-Key", token)
                .header("X-Api-Resource-Id", RESOURCE_ID)
                .header("X-Api-Request-Id", java.util.UUID.randomUUID().toString())
                .build()

            Log.d(TAG, "===> 建立 WebSocket 连接...")

            var audioReceived = false
            var sessionFinished = false

            webSocket = okHttpClient?.newWebSocket(request, object : WebSocketListener() {
                override fun onOpen(webSocket: WebSocket, response: Response) {
                    Log.d(TAG, "===> WebSocket 连接成功")
                    sendSynthesisRequest(text, voiceToUse, params.emotion, params.emotionScale)
                }

                override fun onMessage(webSocket: WebSocket, bytes: ByteString) {
                    Log.d(TAG, "===> 收到二进制消息: ${bytes.size} bytes")
                    try {
                        val result = handleServerMessageStreaming(bytes.toByteArray())
                        if (result != null && result.isNotEmpty()) {
                            audioReceived = true
                            // 回调音频数据给 Recorder
                            audioDataCallback?.invoke(result)
                            // 直接播放
                            playAudioChunk(result)
                        }
                        // 检查是否收到 SessionFinished
                        if (handleServerMessageStreaming(bytes.toByteArray()) == null &&
                            bytes.size < 100) {  // 小数据包通常是事件帧
                            // 检查是否是 SessionFinished
                            val data = bytes.toByteArray()
                            if (data.size >= 20) {
                                val byte1 = data[1].toInt()
                                val messageType = (byte1 shr 4) and 0x0F
                                val flags = byte1 and 0x0F
                                if (messageType == 0x9 && flags == 4) {
                                    val buffer = ByteBuffer.wrap(data, 4, data.size - 4)
                                    buffer.order(ByteOrder.BIG_ENDIAN)
                                    if (buffer.remaining() >= 4) {
                                        val eventValue = buffer.int
                                        if (eventValue == 152) {
                                            Log.d(TAG, "===> 收到 SessionFinished，标记结束")
                                            sessionFinished = true
                                        }
                                    }
                                }
                            }
                        }
                    } catch (e: Exception) {
                        Log.e(TAG, "===> 处理服务器消息失败: ${e.message}", e)
                    }
                }

                override fun onMessage(webSocket: WebSocket, text: String) {
                    Log.d(TAG, "===> 收到文本消息: $text")
                }

                override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
                    Log.d(TAG, "===> WebSocket 关闭中: code=$code, reason=$reason")
                    webSocket.close(1000, null)
                }

                override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                    Log.d(TAG, "===> WebSocket 已关闭: code=$code, reason=$reason")
                }

                override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                    Log.e(TAG, "===> WebSocket 连接失败: ${t.message}", t)
                }
            })

            // 等待 SessionFinished 或超时
            val startTime = System.currentTimeMillis()
            val timeout = 60000L
            while (!sessionFinished && (System.currentTimeMillis() - startTime) < timeout) {
                delay(100)
            }

            // 等待 AudioTrack 实际播放完成（检查播放位置）
            waitForAudioTrackPlaybackComplete()

            webSocket?.close(1000, "合成完成")
            webSocket = null

            audioReceived
        } catch (e: Exception) {
            Log.e(TAG, "===> 合成异常: ${e.message}", e)
            webSocket?.close(1000, "异常关闭")
            webSocket = null
            false
        }
    }

    private fun initAudioTrack(): AudioTrack {
        val sampleRate = DEFAULT_SAMPLE_RATE
        val bufferSize = AudioTrack.getMinBufferSize(
            sampleRate,
            AudioFormat.CHANNEL_OUT_MONO,
            AudioFormat.ENCODING_PCM_16BIT
        ) * 2  // 双缓冲

        val track = AudioTrack.Builder()
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                    .build()
            )
            .setAudioFormat(
                AudioFormat.Builder()
                    .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                    .setSampleRate(sampleRate)
                    .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                    .build()
            )
            .setBufferSizeInBytes(bufferSize.coerceAtLeast(9600))
            .setTransferMode(AudioTrack.MODE_STREAM)
            .build()

        Log.d(TAG, "===> AudioTrack 已创建，bufferSize=$bufferSize")
        return track
    }

    private fun playAudioChunk(audioData: ByteArray) {
        try {
            if (audioTrack == null) {
                audioTrack = initAudioTrack()
            }
            audioTrack?.play()
            audioTrack?.write(audioData, 0, audioData.size)
            Log.d(TAG, "===> 播放音频帧: ${audioData.size} bytes")
        } catch (e: Exception) {
            Log.e(TAG, "===> 播放音频帧失败: ${e.message}", e)
        }
    }

    /**
     * 应用淡入淡出处理后播放音频
     */
    private fun playAudioChunkWithCrossfade(newChunk: ByteArray) {
        val tail = lastChunkTail
        if (tail == null || tail.size < CROSSFADE_FRAMES * 2) {
            // 没有尾部数据，直接播放新chunk
            playAudioChunk(newChunk)
            return
        }

        // 确保 AudioTrack 处于播放状态
        if (!isPlaying) {
            audioTrack?.play()
            isPlaying = true
        }

        // 构建淡入淡用区域：新chunk头部 + 旧chunk尾部
        val crossfadeSize = minOf(CROSSFADE_FRAMES * 2, tail.size, newChunk.size)
        if (crossfadeSize < 4) {
            playAudioChunk(newChunk)
            return
        }

        // 创建淡入淡出后的音频
        val output = ByteArray(crossfadeSize)

        for (i in 0 until crossfadeSize step 2) {
            val idx1 = i
            val idx2 = i

            // 旧chunk尾部 - 淡出
            val sample1 = (tail[tail.size - crossfadeSize + idx1].toInt() and 0xFF) or
                    ((tail[tail.size - crossfadeSize + idx1 + 1].toInt() and 0xFF) shl 8)
            val signedSample1 = if (sample1 > 32767) sample1 - 65536 else sample1

            // 新chunk头部 - 淡入
            val sample2 = (newChunk[idx2].toInt() and 0xFF) or
                    ((newChunk[idx2 + 1].toInt() and 0xFF) shl 8)
            val signedSample2 = if (sample2 > 32767) sample2 - 65536 else sample2

            // 线性插值淡入淡出
            val weight = i.toDouble() / crossfadeSize
            val mixed = (signedSample1 * (1 - weight) + signedSample2 * weight).toInt()
            val unsignedMixed = if (mixed < 0) mixed + 65536 else mixed

            output[i] = (unsignedMixed and 0xFF).toByte()
            output[i + 1] = ((unsignedMixed shr 8) and 0xFF).toByte()
        }

        // 写入淡入淡出部分
        audioTrack?.write(output, 0, output.size)

        // 写入新chunk剩余部分
        val remaining = newChunk.size - crossfadeSize
        if (remaining > 0) {
            audioTrack?.write(newChunk, crossfadeSize, remaining)
        }

        Log.d(TAG, "===> 淡入淡出播放: crossfade=$crossfadeSize, remaining=$remaining")
    }

    private fun sendSynthesisRequest(text: String, voice: String, emotion: String? = null, emotionScale: Int? = null) {
        Log.d(TAG, "===> 发送合成请求, voice=$voice, emotion=$emotion, emotionScale=$emotionScale")

        val reqParams = JsonObject().apply {
            addProperty("text", text)
            addProperty("speaker", voice)
            addProperty("namespace", "BidirectionalTTS")
            add("audio_params", JsonObject().apply {
                addProperty("format", "pcm")
                addProperty("sample_rate", DEFAULT_SAMPLE_RATE)
                addProperty("speech_rate", 0)  // 1倍速
                // 添加情感参数
                if (!emotion.isNullOrBlank()) {
                    addProperty("emotion", emotion)
                    // 如果设置了情感但未设置强度，使用默认值4
                    addProperty("emotion_scale", emotionScale ?: 1)
                } else if (emotionScale != null) {
                    // 只设置了强度，使用neutral情感
                    addProperty("emotion", "neutral")
                    addProperty("emotion_scale", emotionScale)
                }
            })
        }

        val request = JsonObject().apply {
            add("user", JsonObject().apply {
                addProperty("uid", "android_tts_user")
            })
            add("req_params", reqParams)
        }

        val requestJson = gson.toJson(request)
        Log.d(TAG, "===> 请求 JSON: $requestJson")

        val payloadBytes = requestJson.toByteArray(Charsets.UTF_8)
        val frame = buildBinaryFrame(payloadBytes)

        val sent = webSocket?.send(ByteString.of(*frame)) ?: false
        Log.d(TAG, "===> 请求发送${if (sent) "成功" else "失败"}")
    }

    private fun buildBinaryFrame(payload: ByteArray): ByteArray {
        val buffer = ByteBuffer.allocate(4 + 4 + payload.size)
        buffer.order(ByteOrder.BIG_ENDIAN)

        buffer.put(((PROTOCOL_VERSION shl 4) or HEADER_SIZE).toByte())
        buffer.put(((MSG_TYPE_TEXT shl 4) or FLAGS_SEND_TEXT).toByte())
        buffer.put(((SERIAL_JSON shl 4) or COMPRESS_NONE).toByte())
        buffer.put(0.toByte())
        buffer.putInt(payload.size)
        buffer.put(payload)

        return buffer.array()
    }

    /**
     * 流式处理服务器消息 - 按照 protocol/Message.java 的方式解析
     */
    private fun handleServerMessageStreaming(data: ByteArray): ByteArray? {
        if (data.isEmpty()) return null

        try {
            // 按照 Message.java 解析协议
            // Byte 0: version(高4位) + header_size(低4位)
            // Byte 1: message_type(高4位) + flags(低4位)
            // Byte 2: serialization(高4位) + compression(低4位)
            // Byte 3: reserved

            val byte0 = data[0].toInt()
            val byte1 = data[1].toInt()
            val headerSize = ((byte0 and 0x0F) * 4)  // header 大小（字节）
            val messageType = (byte1 shr 4) and 0x0F
            val flags = byte1 and 0x0F

            Log.d(TAG, "===> 收到消息: type=$messageType, flags=$flags, headerSize=$headerSize, 总大小=${data.size}")

            // 创建 buffer 解析后续数据
            val buffer = ByteBuffer.wrap(data, headerSize, data.size - headerSize)
            buffer.order(ByteOrder.BIG_ENDIAN)

            // WITH_EVENT (flags=4) 时，event 数据在 payload 前面
            if (flags == 4) {
                // 读取 event (4 bytes)
                if (buffer.remaining() >= 4) {
                    val eventValue = buffer.int
                    Log.d(TAG, "===> 事件: $eventValue")
                }

                // 读取 sessionIdLen (4 bytes)
                val sessionIdLen = if (buffer.remaining() >= 4) buffer.int else 0
                Log.d(TAG, "===> sessionIdLen=$sessionIdLen")

                // 跳过 sessionId
                if (sessionIdLen > 0 && buffer.remaining() >= sessionIdLen) {
                    buffer.position(buffer.position() + sessionIdLen)
                }
            }

            // 读取 payload (消息末尾 4 字节是长度，后面是数据)
            if (buffer.remaining() < 4) return null

            val payloadLength = buffer.int
            Log.d(TAG, "===> payloadLength=$payloadLength, remaining=${buffer.remaining()}")

            if (payloadLength <= 0 || buffer.remaining() < payloadLength) {
                Log.d(TAG, "===> Payload 无效")
                return null
            }

            val payload = ByteArray(payloadLength)
            buffer.get(payload)

            when (messageType) {
                0xB -> {
                    // AUDIO_ONLY_SERVER - 音频帧
                    Log.d(TAG, "===> 收到音频帧: ${payload.size} bytes")
                    updateTailForCrossfade(payload)
                    return payload
                }
                0x9 -> {
                    // FULL_SERVER_RESPONSE - 事件帧
                    Log.d(TAG, "===> 收到事件帧")
                }
                0xF -> {
                    Log.e(TAG, "===> 服务器错误: ${String(payload, Charsets.UTF_8)}")
                }
                else -> {
                    Log.d(TAG, "===> 未知类型: $messageType")
                }
            }
        } catch (e: Exception) {
            Log.e(TAG, "===> 解析失败: ${e.message}", e)
        }
        return null
    }

    private fun updateTailForCrossfade(audioData: ByteArray) {
        val tailSize = CROSSFADE_FRAMES * 2
        lastChunkTail = if (audioData.size > tailSize) {
            audioData.copyOfRange(audioData.size - tailSize, audioData.size)
        } else {
            audioData
        }
    }

    private fun stopPlayback() {
        isPlaying = false
        try {
            audioTrack?.stop()
            audioTrack?.release()
            audioTrack = null
        } catch (e: Exception) {
            Log.e(TAG, "===> 停止播放失败: ${e.message}")
        }
    }

    /**
     * 等待 AudioTrack 实际播放完成
     * 通过检查播放位置来判断是否播放完毕
     */
    private fun waitForAudioTrackPlaybackComplete() {
        val track = audioTrack ?: return

        try {
            // 获取总写入的帧数（近似值，通过缓冲区大小估算）
            val bufferSize = track.bufferSizeInFrames
            var lastPosition = track.playbackHeadPosition
            var stableCount = 0

            // 等待播放位置不再变化（表示播放完成或停止）
            while (track.playState == AudioTrack.PLAYSTATE_PLAYING && stableCount < 5) {
                Thread.sleep(50)
                val currentPosition = track.playbackHeadPosition

                if (currentPosition == lastPosition) {
                    stableCount++
                } else {
                    stableCount = 0
                    lastPosition = currentPosition
                }
            }

            Log.d(TAG, "===> AudioTrack 播放完成，最终位置: $lastPosition")
        } catch (e: Exception) {
            Log.e(TAG, "===> 等待播放完成失败: ${e.message}")
        }
    }

    override fun stop() {
        currentJob?.cancel()
        stopPlayback()
        webSocket?.close(1000, "用户停止")
        webSocket = null
        scope.launch {
            _state.value = TTSState.Idle
        }
    }

    override fun release() {
        stop()
        okHttpClient?.dispatcher?.executorService?.shutdown()
        okHttpClient = null
        scope.cancel()
        _isInitialized.value = false
    }
}