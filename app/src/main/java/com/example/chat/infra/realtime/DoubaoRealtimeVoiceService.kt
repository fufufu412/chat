package com.example.chat.infra.realtime

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFormat as AndroidAudioFormat
import android.media.AudioTrack
import android.util.Log
import com.example.chat.infra.storage.SecureStorage
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.java_websocket.client.WebSocketClient
import org.java_websocket.drafts.Draft_6455
import org.java_websocket.handshake.ServerHandshake
import java.net.URI
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton

/**
 * 豆包实时语音对话服务实现
 *
 * 参考 Java 示例实现，使用 Java-WebSocket 库
 * WebSocket 地址：wss://openspeech.bytedance.com/api/v3/realtime/dialogue
 */
@Singleton
class DoubaoRealtimeVoiceService @Inject constructor(
    @ApplicationContext private val context: Context,
    private val secureStorage: SecureStorage
) : RealtimeVoiceService {

    companion object {
        private const val TAG = "DoubaoRealtimeVoice"

        // 豆包实时语音 WebSocket 地址
        private const val WS_URL = "wss://openspeech.bytedance.com/api/v3/realtime/dialogue"
        private const val API_RESOURCE_ID = "volc.speech.dialog"
        private const val API_APP_KEY = "PlgvMymc7f3tQnJ6"

        // 音频播放参数
        private const val PLAYBACK_SAMPLE_RATE = 24000
        private const val PLAYBACK_CHANNEL_CONFIG = AndroidAudioFormat.CHANNEL_OUT_MONO
        private const val PLAYBACK_AUDIO_FORMAT = AndroidAudioFormat.ENCODING_PCM_16BIT

        // 音频缓存最大数量
        private const val MAX_BUFFER_SIZE = 50
    }

    private val _state = MutableStateFlow<RealtimeState>(RealtimeState.Idle)
    override val state: StateFlow<RealtimeState> = _state.asStateFlow()

    private val _asrText = MutableStateFlow("")
    override val asrText: StateFlow<String> = _asrText.asStateFlow()

    private val _chatText = MutableStateFlow("")
    override val chatText: StateFlow<String> = _chatText.asStateFlow()

    private var webSocketClient: NetClient? = null
    private var audioTrack: AudioTrack? = null
    private val scope = CoroutineScope(Dispatchers.IO + SupervisorJob())

    private var currentConfig: RealtimeVoiceConfig? = null
    private var sessionId: String = ""

    // 音频缓存（用于 Connecting 状态）
    private val audioBuffer = mutableListOf<ByteArray>()

    // 会话启动等待
    private var sessionStartedDeferred: CompletableDeferred<Unit>? = null

    override suspend fun connect(config: RealtimeVoiceConfig): Result<Unit> = withContext(Dispatchers.IO) {
        if (_state.value == RealtimeState.Connecting || _state.value == RealtimeState.Connected) {
            return@withContext Result.success(Unit)
        }

        try {
            _state.value = RealtimeState.Connecting
            currentConfig = config
            sessionId = RealtimeProtocol.generateSessionId()

            // 获取认证信息
            val voiceConfig = secureStorage.getRealtimeVoiceConfig()
            if (voiceConfig == null) {
                Log.e(TAG, "未配置实时语音服务")
                _state.value = RealtimeState.Error("未配置实时语音服务")
                return@withContext Result.failure(IllegalStateException("未配置实时语音服务"))
            }

            Log.i(TAG, "SessionId: $sessionId")
            Log.i(TAG, "AppId: ${voiceConfig.appId}")
            Log.i(TAG, "AccessKey: ${voiceConfig.token.take(10)}...")

            // 构建 Headers
            val headers = mutableMapOf<String, String>()
            headers["X-Api-Resource-Id"] = API_RESOURCE_ID
            headers["X-Api-Access-Key"] = voiceConfig.token
            headers["X-Api-App-Key"] = API_APP_KEY
            headers["X-Api-App-ID"] = voiceConfig.appId
            headers["X-Api-Connect-Id"] = sessionId

            Log.i(TAG, "WebSocket URL: $WS_URL")
            Log.i(TAG, "Headers: X-Api-Resource-Id=$API_RESOURCE_ID, X-Api-App-Key=$API_APP_KEY")

            // 建立 WebSocket 连接
            Log.i(TAG, "开始建立 WebSocket 连接...")
            val uri = URI(WS_URL)
            webSocketClient = NetClient(uri, headers)
            webSocketClient?.connectBlocking(30, TimeUnit.SECONDS)

            if (!webSocketClient!!.isOpen) {
                Log.e(TAG, "WebSocket 连接失败")
                _state.value = RealtimeState.Error("连接失败")
                return@withContext Result.failure(IllegalStateException("连接失败"))
            }

            Log.i(TAG, "WebSocket 连接成功")

            // 创建会话启动等待
            sessionStartedDeferred = CompletableDeferred()

            // 发送连接开始消息（事件1）
            sendStartConnection()

            // 发送会话开始消息（事件100）
            sendStartSession(config)

            // 初始化音频播放器
            initAudioTrack()

            // 等待事件 150 (SESSION_STARTED)，最多等待 10 秒
            try {
                withTimeout(10000) {
                    sessionStartedDeferred?.await()
                }
                Log.i(TAG, "会话已确认启动")
            } catch (e: TimeoutCancellationException) {
                Log.e(TAG, "等待会话启动超时")
                _state.value = RealtimeState.Error("连接超时")
                return@withContext Result.failure(IllegalStateException("连接超时"))
            }

            Result.success(Unit)
        } catch (e: Exception) {
            Log.e(TAG, "连接异常: ${e.message}", e)
            _state.value = RealtimeState.Error(e.message ?: "连接失败")
            Result.failure(e)
        }
    }

    /**
     * 发送连接开始消息（事件1）
     */
    private fun sendStartConnection() {
        val data = RealtimeProtocol.createStartConnectionMessage()
        webSocketClient?.send(data)
        Log.i(TAG, "发送 StartConnection")
    }

    /**
     * 发送会话开始消息（事件100）
     */
    private fun sendStartSession(config: RealtimeVoiceConfig) {
        val payload = RealtimeProtocol.buildStartSessionPayload(
            speaker = config.voiceId ?: "zh_female_vv_jupiter_bigtts",
            systemRole = config.systemPrompt ?: "你使用活泼灵动的女声，性格开朗，热爱生活。",
            inputMod = "audio"
        )
        val data = RealtimeProtocol.createStartSessionMessage(sessionId, payload)
        webSocketClient?.send(data)
        Log.i(TAG, "发送 StartSession, payload=${payload.take(100)}...")
    }

    /**
     * 初始化音频播放器
     */
    private fun initAudioTrack() {
        val bufferSize = AudioTrack.getMinBufferSize(
            PLAYBACK_SAMPLE_RATE,
            PLAYBACK_CHANNEL_CONFIG,
            PLAYBACK_AUDIO_FORMAT
        )

        audioTrack = AudioTrack.Builder()
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                    .build()
            )
            .setAudioFormat(
                AndroidAudioFormat.Builder()
                    .setSampleRate(PLAYBACK_SAMPLE_RATE)
                    .setChannelMask(PLAYBACK_CHANNEL_CONFIG)
                    .setEncoding(PLAYBACK_AUDIO_FORMAT)
                    .build()
            )
            .setBufferSizeInBytes(bufferSize * 2)
            .setTransferMode(AudioTrack.MODE_STREAM)
            .build()
    }

    override fun sendAudio(audioData: ByteArray) {
        val currentState = _state.value

        // Connecting 状态下缓存音频
        if (currentState == RealtimeState.Connecting) {
            if (audioBuffer.size < MAX_BUFFER_SIZE) {
                audioBuffer.add(audioData.copyOf())
            }
            return
        }

        // 允许 Connected, UserSpeaking, AssistantSpeaking 状态发送音频
        // AssistantSpeaking 时发送音频表示用户打断
        if (currentState != RealtimeState.Connected &&
            currentState != RealtimeState.UserSpeaking &&
            currentState != RealtimeState.AssistantSpeaking) {
            Log.w(TAG, "sendAudio: 状态不正确, state=$currentState")
            return
        }

        // 如果是 AssistantSpeaking 状态（用户打断），先停止播放
        if (currentState == RealtimeState.AssistantSpeaking) {
            audioTrack?.pause()
            audioTrack?.flush()
            _chatText.value = ""
            Log.i(TAG, "用户打断 AI 回复")
        }

        // 切换到 UserSpeaking（仅在 Connected 或 AssistantSpeaking 时）
        if (currentState == RealtimeState.Connected || currentState == RealtimeState.AssistantSpeaking) {
            _state.value = RealtimeState.UserSpeaking
        }

        // 发送缓存的音频
        while (audioBuffer.isNotEmpty()) {
            val buffered = audioBuffer.removeAt(0)
            val data = RealtimeProtocol.createAudioMessage(sessionId, buffered)
            webSocketClient?.send(data)
        }

        val data = RealtimeProtocol.createAudioMessage(sessionId, audioData)
        webSocketClient?.send(data)
        Log.d(TAG, "sendAudio: size=${audioData.size}")
    }

    override fun stopSending() {
        // 在 server_vad 模式下，服务端会自动检测语音结束
    }

    override fun interrupt() {
        // 停止音频播放
        audioTrack?.pause()
        audioTrack?.flush()

        // 清空状态
        _chatText.value = ""
        _state.value = RealtimeState.Connected
    }

    override fun disconnect() {
        // 发送结束会话消息（事件102）
        val data = RealtimeProtocol.createFinishSessionMessage(sessionId)
        webSocketClient?.send(data)

        // 关闭 WebSocket
        webSocketClient?.close()
        webSocketClient = null

        // 停止音频播放
        audioTrack?.stop()
        audioTrack?.release()
        audioTrack = null

        // 清空状态
        _state.value = RealtimeState.Idle
        _asrText.value = ""
        _chatText.value = ""
        audioBuffer.clear()

        // 清理会话等待
        sessionStartedDeferred = null
    }

    override fun release() {
        disconnect()
        scope.cancel()
    }

    /**
     * WebSocket 客户端
     */
    inner class NetClient(uri: URI, headers: Map<String, String>) : WebSocketClient(uri, Draft_6455(), headers, 0) {

        override fun onOpen(handshakedata: ServerHandshake?) {
            Log.i(TAG, "WebSocket 已连接")
        }

        override fun onMessage(message: String?) {
            Log.d(TAG, "收到文本消息: $message")
        }

        override fun onMessage(bytes: ByteBuffer?) {
            bytes?.let {
                val data = ByteArray(it.remaining())
                it.get(data)
                Log.d(TAG, "收到消息: size=${data.size}")

                val message = RealtimeProtocol.unmarshal(data)
                if (message == null) {
                    Log.w(TAG, "消息解析失败")
                    return
                }

                Log.d(TAG, "消息类型: ${message.type}, 事件: ${message.event}")

                when (message.type) {
                    RealtimeProtocol.MsgType.FULL_SERVER -> {
                        handleFullServerMessage(message)
                    }
                    RealtimeProtocol.MsgType.AUDIO_ONLY_SERVER -> {
                        handleAudioOnlyServerMessage(message)
                    }
                    RealtimeProtocol.MsgType.ERROR -> {
                        handleErrorMessage(message)
                    }
                    else -> {
                        Log.w(TAG, "未知消息类型: ${message.type}")
                    }
                }
            }
        }

        override fun onClose(code: Int, reason: String?, remote: Boolean) {
            Log.i(TAG, "WebSocket 关闭: code=$code, reason=$reason")
            _state.value = RealtimeState.Idle
        }

        override fun onError(ex: Exception?) {
            Log.e(TAG, "WebSocket 错误: ${ex?.message}", ex)
            _state.value = RealtimeState.Error(ex?.message ?: "连接错误")
        }
    }

    /**
     * 处理 FULL_SERVER 消息
     */
    private fun handleFullServerMessage(message: RealtimeProtocol.Message) {
        when (message.event) {
            RealtimeProtocol.Event.SESSION_STARTED -> {
                Log.i(TAG, "会话已启动")
                // 会话启动后更新状态为 Connected
                _state.value = RealtimeState.Connected
                // 完成等待，让 connect() 方法返回
                sessionStartedDeferred?.complete(Unit)
            }
            RealtimeProtocol.Event.SESSION_END -> {
                Log.i(TAG, "会话结束")
                _state.value = RealtimeState.Connected
                // 清空文本
                _asrText.value = ""
                _chatText.value = ""
            }
            350 -> {
                // TTS 开始 - AI 开始回复
                Log.i(TAG, "TTS 开始 - AI 回复")
                _state.value = RealtimeState.AssistantSpeaking
                // 清空之前的回复，准备接收新回复
                _chatText.value = ""
            }
            351 -> {
                // TTS 结束 - AI 回复完成
                Log.i(TAG, "TTS 结束 - AI 回复完成")
                _state.value = RealtimeState.Connected
            }
            451 -> {
                // ASR 结果 - 用户说话
                message.payload?.let { payload ->
                    try {
                        val json = String(payload, Charsets.UTF_8)
                        val jsonObj = com.google.gson.JsonParser.parseString(json).asJsonObject

                        if (jsonObj.has("extra")) {
                            val extra = jsonObj.getAsJsonObject("extra")
                            if (extra.has("origin_text")) {
                                val text = extra.get("origin_text").asString
                                if (text.isNotEmpty()) {
                                    _asrText.value = text
                                    _state.value = RealtimeState.UserSpeaking
                                    Log.i(TAG, "ASR: $text")
                                }
                            }
                        }
                    } catch (e: Exception) {
                        Log.e(TAG, "解析 ASR payload 失败: ${e.message}")
                    }
                }
            }
            550 -> {
                // 大模型输出 - 流式文本
                message.payload?.let { payload ->
                    try {
                        val json = String(payload, Charsets.UTF_8)
                        val jsonObj = com.google.gson.JsonParser.parseString(json).asJsonObject

                        if (jsonObj.has("content")) {
                            val content = jsonObj.get("content").asString
                            if (content.isNotEmpty()) {
                                // 追加到现有文本
                                val currentText = _chatText.value
                                _chatText.value = currentText + content
                                _state.value = RealtimeState.AssistantSpeaking
                                Log.i(TAG, "Chat: $content")
                            }
                        }
                    } catch (e: Exception) {
                        Log.e(TAG, "解析 Chat payload 失败: ${e.message}")
                    }
                }
            }
            else -> {
                // 其他事件
                message.payload?.let { payload ->
                    Log.d(TAG, "FULL_SERVER event=${message.event}, payload: ${String(payload, Charsets.UTF_8).take(100)}")
                }
            }
        }
    }

    /**
     * 处理 AUDIO_ONLY_SERVER 消息
     */
    private fun handleAudioOnlyServerMessage(message: RealtimeProtocol.Message) {
        // 收到音频说明 AI 正在回复
        if (_state.value != RealtimeState.AssistantSpeaking) {
            _state.value = RealtimeState.AssistantSpeaking
        }

        message.payload?.let { audioData ->
            playAudio(audioData)
        }
    }

    /**
     * 处理错误消息
     */
    private fun handleErrorMessage(message: RealtimeProtocol.Message) {
        val errorMsg = message.payload?.let { String(it, Charsets.UTF_8) } ?: "未知错误"
        Log.e(TAG, "服务器错误: code=${message.errorCode}, msg=$errorMsg")
        _state.value = RealtimeState.Error(errorMsg)
    }

    /**
     * 播放音频数据
     * 服务器返回的是 s16le 格式（16位小端），直接播放
     */
    private fun playAudio(audioData: ByteArray) {
        if (audioData.isEmpty()) return

        try {
            // 直接播放 s16le 格式音频
            if (audioTrack?.playState != AudioTrack.PLAYSTATE_PLAYING) {
                audioTrack?.play()
            }
            audioTrack?.write(audioData, 0, audioData.size)

        } catch (e: Exception) {
            Log.e(TAG, "播放音频失败: ${e.message}")
        }
    }
}
