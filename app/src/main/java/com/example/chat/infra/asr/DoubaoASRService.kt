package com.example.chat.infra.asr

import android.Manifest
import android.content.Context
import android.media.AudioFocusRequest
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioRecord
import android.media.MediaRecorder
import android.os.Build
import android.util.Log
import com.example.chat.core.error.MediaError
import com.google.gson.Gson
import com.google.gson.JsonObject
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import okhttp3.*
import okio.ByteString
import org.json.JSONObject
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.util.concurrent.TimeUnit
import java.util.zip.GZIPInputStream
import java.util.zip.GZIPOutputStream
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Doubao (豆包) ASR Service using Volcengine API via WebSocket
 * 语音识别实现，基于火山引擎大模型流式语音识别API
 */
@Singleton
class DoubaoASRService @Inject constructor(
    private val context: Context
) : ASRService {

    // Wrapper to ensure each emission triggers update (unique sequence = different object)
    private data class TranscriptionResult(val text: String, val sequence: Int)

    companion object {
        private const val TAG = "DoubaoASR"

        // 协议常量
        private const val PROTOCOL_VERSION = 0b0001
        private const val DEFAULT_HEADER_SIZE = 0b0001

        // Message Type
        private const val CLIENT_FULL_REQUEST = 0b0001
        private const val CLIENT_AUDIO_ONLY_REQUEST = 0b0010
        private const val SERVER_FULL_RESPONSE = 0b1001
        private const val SERVER_ERROR_RESPONSE = 0b1111

        // Message Type Specific Flags
        private const val NO_SEQUENCE = 0b0000
        private const val POS_SEQUENCE = 0b0001
        private const val NEG_SEQUENCE = 0b0010
        private const val NEG_WITH_SEQUENCE = 0b0011

        // Serialization Type
        private const val NO_SERIALIZATION = 0b0000
        private const val JSON = 0b0001

        // Compression Type
        private const val GZIP = 0b0001

        // 音频处理常量
        private const val DEFAULT_SAMPLE_RATE = 16000
        private const val DEFAULT_BITS = 16
        private const val DEFAULT_CHANNELS = 1
        private const val DEFAULT_SEGMENT_DURATION_MS = 200

        // API 配置 - 用户需要替换为自己的值
        private const val DEFAULT_URL = "wss://openspeech.bytedance.com/api/v3/sauc/bigmodel_async"
        private const val RESOURCE_ID = "volc.bigasr.sauc.duration"
    }

    private val _isListening = MutableStateFlow(false)
    override val isListening: StateFlow<Boolean> = _isListening.asStateFlow()

    // Scope must be declared before _transcription since it uses stateIn(scope, ...)
    private val scope = CoroutineScope(Dispatchers.IO + SupervisorJob())

    // Internal SharedFlow to trigger updates
    private val _transcriptionShared = MutableSharedFlow<String>(replay = 1, extraBufferCapacity = 64)
    // Use a wrapper to ensure each emission is unique, triggering StateFlow update
    private val _transcription = MutableStateFlow(TranscriptionResult("", 0))
    override val transcription: StateFlow<String> = _transcription.map { it.text }.stateIn(scope, SharingStarted.Lazily, "")

    private val _error = MutableStateFlow<MediaError?>(null)
    override val error: StateFlow<MediaError?> = _error.asStateFlow()

    // Audio configuration - can be configured via setAudioConfig
    private var appId = ""
    private var token = ""
    private var apiUrl = DEFAULT_URL

    private var audioRecord: AudioRecord? = null
    private var recordingJob: Job? = null
    private var webSocket: WebSocket? = null
    private var okHttpClient: OkHttpClient? = null
    private var audioManager: AudioManager? = null
    private var audioFocusRequest: AudioFocusRequest? = null
    private var isWebSocketConnected = false

    private val sampleRate = DEFAULT_SAMPLE_RATE
    private val channelConfig = AudioFormat.CHANNEL_IN_MONO
    private val audioFormat = AudioFormat.ENCODING_PCM_16BIT
    private val bufferSize = AudioRecord.getMinBufferSize(sampleRate, channelConfig, audioFormat)

    private val gson = Gson()
    private var isRunning = true
    private var transcriptionSequence = 0
    private var isFirstAudioPacket = true

    /**
     * 配置豆包 API 凭证
     */
    fun configure(appId: String, token: String, url: String = DEFAULT_URL) {
        this.appId = appId
        this.token = token
        this.apiUrl = url
    }

    @androidx.annotation.RequiresPermission(Manifest.permission.RECORD_AUDIO)
    override suspend fun startListening(): Result<Unit> = withContext(Dispatchers.IO) {
        if (_isListening.value) {
            return@withContext Result.success(Unit)
        }

        try {
            _error.value = null
            _transcriptionShared.tryEmit("")
            _transcription.value = TranscriptionResult("", transcriptionSequence++)
            isRunning = true

            if (appId.isBlank() || token.isBlank()) {
                // 抛出 typed MediaError，让上游能识别"未配置"并引导用户去设置
                val err = MediaError.ASR.NotConfigured()
                _error.value = err
                return@withContext Result.failure(err)
            }

            // 创建 OkHttpClient
            okHttpClient = OkHttpClient.Builder()
                .pingInterval(60, TimeUnit.SECONDS)
                .readTimeout(60, TimeUnit.SECONDS)
                .writeTimeout(60, TimeUnit.SECONDS)
                .callTimeout(60, TimeUnit.SECONDS)
                .build()

            // 构建请求
            val request = Request.Builder()
                .url(apiUrl)
                .header("X-Api-App-Key", appId)
                .header("X-Api-Access-Key", token)
                .header("X-Api-Resource-Id", RESOURCE_ID)
                .header("X-Api-Connect-Id", java.util.UUID.randomUUID().toString())
                .build()

            // 创建 WebSocket 连接
            isWebSocketConnected = false
            webSocket = okHttpClient?.newWebSocket(request, object : WebSocketListener() {
                override fun onOpen(webSocket: WebSocket, response: Response) {
                    Log.d(TAG, "===> WebSocket 连接已建立, X-Tt-Logid: ${response.header("X-Tt-Logid")}")
                    isWebSocketConnected = true
                }

                override fun onMessage(webSocket: WebSocket, text: String) {
                    Log.e(TAG, "===> 收到错误消息: $text")
                    // 尝试解析错误信息
                    try {
                        val json = JSONObject(text)
                        val code = json.optInt("code")
                        val message = json.optString("message")
                        _error.value = MediaError.ASR.NetworkFailed(
                            RuntimeException("服务端错误 [$code]: $message")
                        )
                    } catch (e: Exception) {
                        _error.value = MediaError.ASR.NetworkFailed(RuntimeException(text))
                    }
                }

                override fun onMessage(webSocket: WebSocket, bytes: ByteString) {
                    try {
                        val response = parseResponse(bytes.toByteArray())
                        Log.d(TAG, "===> 收到响应: $response")

                        if (response.isLastPackage) {
                            Log.d(TAG, "===> 最后一个包，序号: ${response.payloadSequence}")
                            isRunning = false
                            scope.launch { stopListening() }
                        }

                        if (response.code != 0 && response.payloadMsg.isNotEmpty()) {
                            _error.value = MediaError.ASR.NetworkFailed(RuntimeException(response.payloadMsg))
                        }

                        // 解析并更新转写文本
                        if (response.payloadMsg.isNotEmpty()) {
                            try {
                                val jsonResult = gson.fromJson(response.payloadMsg, JsonObject::class.java)
                                val text = jsonResult.get("text")?.asString
                                    ?: jsonResult.get("result")?.asJsonObject?.get("text")?.asString
                                    ?: ""
                                if (text.isNotEmpty()) {
                                    _transcriptionShared.tryEmit(text)
                                    _transcription.value = TranscriptionResult(text, transcriptionSequence++)
                                }
                            } catch (e: Exception) {
                                Log.e(TAG, "解析响应失败: ${e.message}")
                            }
                        }
                    } catch (e: Exception) {
                        Log.e(TAG, "处理响应失败: ${e.message}")
                    }
                }

                override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
                    Log.d(TAG, "===> WebSocket 连接正在关闭: code=$code, reason=$reason")
                    isRunning = false
                    isWebSocketConnected = false
                }

                override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                    Log.e(TAG, "===> WebSocket 连接失败: ${t.message}")
                    _error.value = MediaError.ASR.NetworkFailed(t)
                    isRunning = false
                    isWebSocketConnected = false
                    _isListening.value = false
                }
            })

            // 等待 WebSocket 连接建立（最多等待 3 秒）
            var waitCount = 0
            while (!isWebSocketConnected && waitCount < 30) {
                delay(100)
                waitCount++
            }
            if (!isWebSocketConnected) {
                val err = MediaError.ASR.NetworkFailed(RuntimeException("WebSocket 连接超时"))
                _error.value = err
                webSocket?.close(1000, "连接超时")
                return@withContext Result.failure(err)
            }
            Log.d(TAG, "WebSocket 连接成功，等待 ${waitCount * 100}ms")

            // 请求音频焦点
            if (!requestAudioFocus()) {
                val err = MediaError.Recording.NoMic()
                _error.value = err
                webSocket?.close(1000, "音频焦点获取失败")
                return@withContext Result.failure(err)
            }
            Log.d(TAG, "音频焦点获取成功")

            // 初始化 AudioRecord
            audioRecord = AudioRecord(
                MediaRecorder.AudioSource.MIC,
                sampleRate,
                channelConfig,
                audioFormat,
                bufferSize * 2
            )

            if (audioRecord?.state != AudioRecord.STATE_INITIALIZED) {
                val err = MediaError.Recording.NoMic()
                _error.value = err
                releaseAudioFocus()
                webSocket?.close(1000, "麦克风初始化失败")
                return@withContext Result.failure(err)
            }

            Log.d(TAG, "AudioRecord 初始化完成, state=${audioRecord?.state}")

            // 短暂延迟确保系统准备好
            delay(100)

            // 启动 AudioRecord
            audioRecord?.startRecording()

            // 验证录音状态
            if (audioRecord?.recordingState != AudioRecord.RECORDSTATE_RECORDING) {
                val err = MediaError.Recording.Interrupted(
                    RuntimeException("录音启动失败，状态: ${audioRecord?.recordingState}")
                )
                _error.value = err
                audioRecord?.release()
                audioRecord = null
                releaseAudioFocus()
                webSocket?.close(1000, "录音启动失败")
                return@withContext Result.failure(err)
            }

            Log.d(TAG, "AudioRecord 开始录音, recordingState=${audioRecord?.recordingState}")
            _isListening.value = true

            // 启动音频发送循环
            recordingJob = scope.launch {
                try {
                    // 首先发送完整客户端请求
                    sendFullClientRequest()

                    // 然后开始发送音频数据
                    val buffer = ByteArray(bufferSize)
                    var seq = 1
                    isFirstAudioPacket = true

                    while (isActive && audioRecord?.recordingState == AudioRecord.RECORDSTATE_RECORDING && isRunning) {
                        val read = audioRecord?.read(buffer, 0, buffer.size) ?: 0
                        if (read > 0) {
                            seq++
                            val isLast = false // 持续录音，直到 stop
                            sendAudioSegment(buffer.copyOf(read), isLast, seq, isFirstAudioPacket)
                            isFirstAudioPacket = false
                        }
                    }
                    Log.d(TAG, "录音循环结束")
                } catch (e: Exception) {
                    Log.e(TAG, "录音错误: ${e.message}")
                }
            }

            Result.success(Unit)
        } catch (e: SecurityException) {
            Log.e(TAG, "麦克风权限被拒绝", e)
            val err = MediaError.Recording.PermissionDenied(e)
            _error.value = err
            _isListening.value = false
            Result.failure(err)
        } catch (e: Exception) {
            Log.e(TAG, "启动监听失败: ${e.message}", e)
            val err = MediaError.Recording.Interrupted(e)
            _error.value = err
            _isListening.value = false
            Result.failure(err)
        }
    }

    private fun sendFullClientRequest() {
        val user = JsonObject().apply {
            addProperty("uid", "android_asr_user")
        }

        val audio = JsonObject().apply {
            addProperty("format", "wav")
            addProperty("codec", "raw")
            addProperty("rate", sampleRate)
            addProperty("bits", DEFAULT_BITS)
            addProperty("channel", DEFAULT_CHANNELS)
        }

        val request = JsonObject().apply {
            addProperty("model_name", "bigmodel")
            addProperty("enable_itn", true)
            addProperty("enable_punc", true)
            addProperty("enable_ddc", true)
            addProperty("show_utterances", true)
            addProperty("enable_nonstream", false)
        }

        val payload = JsonObject().apply {
            add("user", user)
            add("audio", audio)
            add("request", request)
        }

        val payloadStr = gson.toJson(payload)
        Log.d(TAG, "发送完整客户端请求: $payloadStr")

        val payloadBytes = gzipCompress(payloadStr.toByteArray())
        val header = buildHeader(CLIENT_FULL_REQUEST, POS_SEQUENCE, JSON, GZIP, 0)
        val payloadSize = intToBytes(payloadBytes.size)
        val seqBytes = intToBytes(1) // 初始序号为1

        val fullRequest = ByteArray(header.size + seqBytes.size + payloadSize.size + payloadBytes.size)
        var offset = 0
        System.arraycopy(header, 0, fullRequest, offset, header.size)
        offset += header.size
        System.arraycopy(seqBytes, 0, fullRequest, offset, seqBytes.size)
        offset += seqBytes.size
        System.arraycopy(payloadSize, 0, fullRequest, offset, payloadSize.size)
        offset += payloadSize.size
        System.arraycopy(payloadBytes, 0, fullRequest, offset, payloadBytes.size)

        webSocket?.send(ByteString.of(*fullRequest))
    }

    private fun sendAudioSegment(buffer: ByteArray, isLast: Boolean, seq: Int, addWavHeader: Boolean = false) {
        // 如果需要添加 WAV 头，将原始 PCM 数据封装为 WAV 格式
        val audioData = if (addWavHeader) {
            addWavHeader(buffer)
        } else {
            buffer
        }

        val messageTypeSpecificFlags = if (isLast) NEG_WITH_SEQUENCE else POS_SEQUENCE
        val header = buildHeader(CLIENT_AUDIO_ONLY_REQUEST, messageTypeSpecificFlags, JSON, GZIP, 0)
        val sequenceBytes = intToBytes(seq)
        val compressedBuffer = gzipCompress(audioData)
        val payloadSize = intToBytes(compressedBuffer.size)

        val audioRequest = ByteArray(header.size + sequenceBytes.size + payloadSize.size + compressedBuffer.size)
        var offset = 0
        System.arraycopy(header, 0, audioRequest, offset, header.size)
        offset += header.size
        System.arraycopy(sequenceBytes, 0, audioRequest, offset, sequenceBytes.size)
        offset += sequenceBytes.size
        System.arraycopy(payloadSize, 0, audioRequest, offset, payloadSize.size)
        offset += payloadSize.size
        System.arraycopy(compressedBuffer, 0, audioRequest, offset, compressedBuffer.size)

        webSocket?.send(ByteString.of(*audioRequest))
    }

    /**
     * 为 PCM 数据添加 WAV 头，使其成为标准的 WAV 文件格式
     */
    private fun addWavHeader(pcmData: ByteArray): ByteArray {
        val totalDataLen = pcmData.size
        val totalAudioLen = 36 + totalDataLen
        val byteRate = sampleRate * DEFAULT_CHANNELS * (DEFAULT_BITS / 8)

        val wavHeader = ByteArray(44)

        // RIFF header
        wavHeader[0] = 'R'.code.toByte()
        wavHeader[1] = 'I'.code.toByte()
        wavHeader[2] = 'F'.code.toByte()
        wavHeader[3] = 'F'.code.toByte()

        // ChunkSize (total file size - 8)
        wavHeader[4] = (totalAudioLen and 0xff).toByte()
        wavHeader[5] = ((totalAudioLen shr 8) and 0xff).toByte()
        wavHeader[6] = ((totalAudioLen shr 16) and 0xff).toByte()
        wavHeader[7] = ((totalAudioLen shr 24) and 0xff).toByte()

        // WAVE
        wavHeader[8] = 'W'.code.toByte()
        wavHeader[9] = 'A'.code.toByte()
        wavHeader[10] = 'V'.code.toByte()
        wavHeader[11] = 'E'.code.toByte()

        // fmt subchunk
        wavHeader[12] = 'f'.code.toByte()
        wavHeader[13] = 'm'.code.toByte()
        wavHeader[14] = 't'.code.toByte()
        wavHeader[15] = ' '.code.toByte()

        // Subchunk1Size (16 for PCM)
        wavHeader[16] = 16
        wavHeader[17] = 0
        wavHeader[18] = 0
        wavHeader[19] = 0

        // AudioFormat (1 = PCM)
        wavHeader[20] = 1
        wavHeader[21] = 0

        // NumChannels
        wavHeader[22] = DEFAULT_CHANNELS.toByte()
        wavHeader[23] = 0

        // SampleRate
        wavHeader[24] = (sampleRate and 0xff).toByte()
        wavHeader[25] = ((sampleRate shr 8) and 0xff).toByte()
        wavHeader[26] = ((sampleRate shr 16) and 0xff).toByte()
        wavHeader[27] = ((sampleRate shr 24) and 0xff).toByte()

        // ByteRate (SampleRate * NumChannels * BitsPerSample/8)
        wavHeader[28] = (byteRate and 0xff).toByte()
        wavHeader[29] = ((byteRate shr 8) and 0xff).toByte()
        wavHeader[30] = ((byteRate shr 16) and 0xff).toByte()
        wavHeader[31] = ((byteRate shr 24) and 0xff).toByte()

        // BlockAlign (NumChannels * BitsPerSample/8)
        val blockAlign = DEFAULT_CHANNELS * (DEFAULT_BITS / 8)
        wavHeader[32] = blockAlign.toByte()
        wavHeader[33] = 0

        // BitsPerSample
        wavHeader[34] = DEFAULT_BITS.toByte()
        wavHeader[35] = 0

        // data subchunk
        wavHeader[36] = 'd'.code.toByte()
        wavHeader[37] = 'a'.code.toByte()
        wavHeader[38] = 't'.code.toByte()
        wavHeader[39] = 'a'.code.toByte()

        // Subchunk2Size (num bytes of audio data)
        wavHeader[40] = (totalDataLen and 0xff).toByte()
        wavHeader[41] = ((totalDataLen shr 8) and 0xff).toByte()
        wavHeader[42] = ((totalDataLen shr 16) and 0xff).toByte()
        wavHeader[43] = ((totalDataLen shr 24) and 0xff).toByte()

        // 组合 WAV 头和音频数据
        val wavData = ByteArray(44 + pcmData.size)
        System.arraycopy(wavHeader, 0, wavData, 0, 44)
        System.arraycopy(pcmData, 0, wavData, 44, pcmData.size)

        return wavData
    }

    override fun stopListening() {
        try {
            isRunning = false
            isWebSocketConnected = false
            recordingJob?.cancel()
            recordingJob = null

            audioRecord?.stop()
            audioRecord?.release()
            audioRecord = null

            releaseAudioFocus()

            webSocket?.close(1000, "正常关闭")
            webSocket = null

            okHttpClient?.dispatcher?.executorService?.shutdown()
            okHttpClient = null

            _isListening.value = false
        } catch (e: Exception) {
            Log.e(TAG, "停止监听错误: ${e.message}")
        }
    }

    /**
     * 请求音频焦点
     */
    private fun requestAudioFocus(): Boolean {
        try {
            if (audioManager == null) {
                audioManager = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
            }

            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                audioFocusRequest = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK)
                    .setOnAudioFocusChangeListener { focusChange ->
                        Log.d(TAG, "音频焦点变化: $focusChange")
                        if (focusChange == AudioManager.AUDIOFOCUS_LOSS) {
                            // 失去焦点时停止录音
                            scope.launch { stopListening() }
                        }
                    }
                    .build()
                val result = audioManager?.requestAudioFocus(audioFocusRequest!!)
                Log.d(TAG, "请求音频焦点结果 (API 26+): $result")
                return result == AudioManager.AUDIOFOCUS_REQUEST_GRANTED
            } else {
                @Suppress("DEPRECATION")
                val result = audioManager?.requestAudioFocus(
                    { focusChange ->
                        Log.d(TAG, "音频焦点变化: $focusChange")
                        if (focusChange == AudioManager.AUDIOFOCUS_LOSS) {
                            scope.launch { stopListening() }
                        }
                    },
                    AudioManager.STREAM_MUSIC,
                    AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK
                )
                Log.d(TAG, "请求音频焦点结果 (Legacy): $result")
                return result == AudioManager.AUDIOFOCUS_REQUEST_GRANTED
            }
        } catch (e: Exception) {
            Log.e(TAG, "请求音频焦点失败: ${e.message}")
            return false
        }
    }

    /**
     * 释放音频焦点
     */
    private fun releaseAudioFocus() {
        try {
            if (audioManager != null) {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && audioFocusRequest != null) {
                    audioManager?.abandonAudioFocusRequest(audioFocusRequest!!)
                    audioFocusRequest = null
                } else {
                    @Suppress("DEPRECATION")
                    audioManager?.abandonAudioFocus(null)
                }
                Log.d(TAG, "音频焦点已释放")
            }
        } catch (e: Exception) {
            Log.e(TAG, "释放音频焦点失败: ${e.message}")
        }
    }

    override fun release() {
        stopListening()
        scope.cancel()
    }

    private fun buildHeader(
        messageType: Int,
        messageTypeSpecificFlags: Int,
        serializationMethod: Int,
        compressionType: Int,
        reserved: Int
    ): ByteArray {
        return byteArrayOf(
            ((PROTOCOL_VERSION shl 4) or DEFAULT_HEADER_SIZE).toByte(),
            ((messageType shl 4) or messageTypeSpecificFlags).toByte(),
            ((serializationMethod shl 4) or compressionType).toByte(),
            reserved.toByte()
        )
    }

    private fun intToBytes(a: Int): ByteArray {
        return byteArrayOf(
            ((a shr 24) and 0xFF).toByte(),
            ((a shr 16) and 0xFF).toByte(),
            ((a shr 8) and 0xFF).toByte(),
            (a and 0xFF).toByte()
        )
    }

    private fun bytesToInt(src: ByteArray): Int {
        if (src.size != 4) {
            throw IllegalArgumentException("Invalid byte array for int conversion")
        }
        return ((src[0].toInt() and 0xFF) shl 24) or
                ((src[1].toInt() and 0xFF) shl 16) or
                ((src[2].toInt() and 0xFF) shl 8) or
                (src[3].toInt() and 0xFF)
    }

    private fun gzipCompress(src: ByteArray): ByteArray {
        if (src.isEmpty()) return byteArrayOf()
        val out = ByteArrayOutputStream()
        try {
            GZIPOutputStream(out).use { gzip ->
                gzip.write(src)
            }
        } catch (e: IOException) {
            Log.e(TAG, "GZIP压缩失败: ${e.message}")
            return byteArrayOf()
        }
        return out.toByteArray()
    }

    private fun gzipDecompress(src: ByteArray): ByteArray {
        if (src.isEmpty()) return byteArrayOf()
        val out = ByteArrayOutputStream()
        try {
            GZIPInputStream(ByteArrayInputStream(src)).use { gzip ->
                val buffer = ByteArray(256)
                var len: Int
                while (gzip.read(buffer).also { len = it } > 0) {
                    out.write(buffer, 0, len)
                }
            }
        } catch (e: IOException) {
            Log.e(TAG, "GZIP解压失败: ${e.message}")
            return byteArrayOf()
        }
        return out.toByteArray()
    }

    private fun parseResponse(res: ByteArray): AsrResponse {
        val result = AsrResponse()

        if (res.isEmpty()) return result

        // 解析头部
        val protocolVersion = (res[0].toInt() shr 4) and 0x0f
        val headerSize = res[0].toInt() and 0x0f
        val messageType = (res[1].toInt() shr 4) and 0x0f
        val messageTypeSpecificFlags = res[1].toInt() and 0x0f
        val serializationMethod = (res[2].toInt() shr 4) and 0x0f
        val messageCompression = res[2].toInt() and 0x0f

        Log.d(TAG, "响应头: version=$protocolVersion, headerSize=$headerSize, messageType=$messageType, flags=$messageTypeSpecificFlags")

        // 解析payload
        var payload = res.copyOfRange(headerSize * 4, res.size)

        // 解析 messageTypeSpecificFlags
        if ((messageTypeSpecificFlags and 0x01) != 0) {
            result.payloadSequence = bytesToInt(payload.copyOfRange(0, 4))
            payload = payload.copyOfRange(4, payload.size)
        }
        if ((messageTypeSpecificFlags and 0x02) != 0) {
            result.isLastPackage = true
        }
        if ((messageTypeSpecificFlags and 0x04) != 0) {
            result.event = bytesToInt(payload.copyOfRange(0, 4))
            payload = payload.copyOfRange(4, payload.size)
        }

        // 解析 messageType
        when (messageType) {
            SERVER_FULL_RESPONSE -> {
                result.payloadSize = bytesToInt(payload.copyOfRange(0, 4))
                payload = payload.copyOfRange(4, payload.size)
            }
            SERVER_ERROR_RESPONSE -> {
                result.code = bytesToInt(payload.copyOfRange(0, 4))
                result.payloadSize = bytesToInt(payload.copyOfRange(4, 8))
                payload = payload.copyOfRange(8, payload.size)
            }
        }

        if (payload.isEmpty()) return result

        // 是否压缩
        if (messageCompression == GZIP) {
            payload = gzipDecompress(payload)
        }

        // 解析 payload
        if (serializationMethod == JSON && payload.isNotEmpty()) {
            result.payloadMsg = String(payload)
        }

        return result
    }

    /**
     * ASR 响应解析结果
     */
    data class AsrResponse(
        var code: Int = 0,
        var event: Int = 0,
        var isLastPackage: Boolean = false,
        var payloadSequence: Int = 0,
        var payloadSize: Int = 0,
        var payloadMsg: String = ""
    )
}
