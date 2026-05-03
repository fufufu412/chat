package com.example.chat.infra.realtime

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFormat as AndroidAudioFormat
import android.media.AudioManager
import android.media.AudioTrack
import com.example.chat.infra.storage.SecureStorage
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import okhttp3.*
import okio.ByteString
import okio.ByteString.Companion.toByteString
import javax.inject.Inject
import javax.inject.Singleton

/**
 * 豆包实时语音大模型服务实现
 *
 * API 文档：https://www.volcengine.com/docs/6561/1594356
 *
 * WebSocket 地址：wss://openspeech.bytedance.com/api/v3/realtime_voice
 */
@Singleton
class DoubaoRealtimeVoiceService @Inject constructor(
    @ApplicationContext private val context: Context,
    private val secureStorage: SecureStorage
) : RealtimeVoiceService {

    companion object {
        private const val TAG = "DoubaoRealtimeVoice"

        // 豆包实时语音 WebSocket 地址
        private const val WS_URL = "wss://openspeech.bytedance.com/api/v3/realtime_voice"

        // 音频播放参数
        private const val PLAYBACK_SAMPLE_RATE = 24000
        private const val PLAYBACK_CHANNEL_CONFIG = AndroidAudioFormat.CHANNEL_OUT_MONO
        private const val PLAYBACK_AUDIO_FORMAT = AndroidAudioFormat.ENCODING_PCM_16BIT
    }

    private val _state = MutableStateFlow<RealtimeState>(RealtimeState.Idle)
    override val state: StateFlow<RealtimeState> = _state.asStateFlow()

    private val _asrText = MutableStateFlow("")
    override val asrText: StateFlow<String> = _asrText.asStateFlow()

    private val _chatText = MutableStateFlow("")
    override val chatText: StateFlow<String> = _chatText.asStateFlow()

    private var webSocket: WebSocket? = null
    private var okHttpClient: OkHttpClient? = null
    private var audioTrack: AudioTrack? = null
    private val scope = CoroutineScope(Dispatchers.IO + SupervisorJob())

    private var currentConfig: RealtimeVoiceConfig? = null

    init {
        okHttpClient = OkHttpClient.Builder()
            .pingInterval(30, java.util.concurrent.TimeUnit.SECONDS)
            .build()
    }

    override suspend fun connect(config: RealtimeVoiceConfig): Result<Unit> = withContext(Dispatchers.IO) {
        if (_state.value == RealtimeState.Connecting || _state.value == RealtimeState.Connected) {
            return@withContext Result.success(Unit)
        }

        try {
            _state.value = RealtimeState.Connecting
            currentConfig = config

            // 获取认证信息
            val voiceConfig = secureStorage.getRealtimeVoiceConfig()
            if (voiceConfig == null) {
                _state.value = RealtimeState.Error("未配置实时语音服务")
                return@withContext Result.failure(IllegalStateException("未配置实时语音服务"))
            }

            // 构建 WebSocket 请求
            val request = Request.Builder()
                .url("$WS_URL?app_id=${voiceConfig.appId}")
                .addHeader("Authorization", "Bearer ${voiceConfig.token}")
                .build()

            // 建立 WebSocket 连接
            webSocket = okHttpClient?.newWebSocket(request, webSocketListener)

            // 等待连接建立
            delay(500)

            // 发送 StartSession
            sendStartSession(config)

            // 初始化音频播放器
            initAudioTrack()

            _state.value = RealtimeState.Connected

            Result.success(Unit)
        } catch (e: Exception) {
            _state.value = RealtimeState.Error(e.message ?: "连接失败")
            Result.failure(e)
        }
    }

    /**
     * 发送 StartSession 事件
     */
    private fun sendStartSession(config: RealtimeVoiceConfig) {
        val data = RealtimeProtocol.encodeStartSession(
            modelId = config.modelId,
            voiceId = config.voiceId,
            systemPrompt = config.systemPrompt,
            inputFormat = config.inputFormat,
            outputFormat = config.outputFormat,
            vadMode = config.vadMode,
            temperature = config.temperature
        )
        webSocket?.send(data.toByteString())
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
        if (_state.value != RealtimeState.Connected && _state.value != RealtimeState.UserSpeaking) {
            return
        }

        _state.value = RealtimeState.UserSpeaking

        val data = RealtimeProtocol.encodeTaskRequest(audioData)
        webSocket?.send(data.toByteString())
    }

    override fun stopSending() {
        // 在 server_vad 模式下，服务端会自动检测语音结束
        // 此方法可用于 client_vad 模式
    }

    override fun interrupt() {
        // 停止音频播放
        audioTrack?.pause()
        audioTrack?.flush()

        // 发送打断事件
        val data = RealtimeProtocol.encodeInterrupt()
        webSocket?.send(data.toByteString())

        // 清空状态
        _chatText.value = ""
        _state.value = RealtimeState.Connected
    }

    override fun disconnect() {
        // 发送 EndSession
        val data = RealtimeProtocol.encodeEndSession()
        webSocket?.send(data.toByteString())

        // 关闭 WebSocket
        webSocket?.close(1000, "Normal closure")
        webSocket = null

        // 停止音频播放
        audioTrack?.stop()
        audioTrack?.release()
        audioTrack = null

        _state.value = RealtimeState.Idle
        _asrText.value = ""
        _chatText.value = ""
    }

    override fun release() {
        disconnect()
        okHttpClient?.dispatcher?.executorService?.shutdown()
        okHttpClient = null
        scope.cancel()
    }

    /**
     * WebSocket 监听器
     */
    private val webSocketListener = object : WebSocketListener() {

        override fun onOpen(webSocket: WebSocket, response: Response) {
            // 连接已建立
        }

        override fun onMessage(webSocket: WebSocket, bytes: ByteString) {
            val event = RealtimeProtocol.decodeMessage(bytes.toByteArray())
            when (event) {
                is RealtimeEvent.ASRInfo -> handleASRInfo(event)
                is RealtimeEvent.ChatInfo -> handleChatInfo(event)
                is RealtimeEvent.TTSInfo -> handleTTSInfo(event)
                is RealtimeEvent.SessionEnded -> handleSessionEnded()
                is RealtimeEvent.Error -> handleError(event)
                null -> { /* 忽略未知事件 */ }
            }
        }

        override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
            webSocket.close(1000, null)
        }

        override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
            _state.value = RealtimeState.Idle
        }

        override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
            _state.value = RealtimeState.Error(t.message ?: "连接失败")
        }
    }

    /**
     * 处理 ASR 信息
     */
    private fun handleASRInfo(event: RealtimeEvent.ASRInfo) {
        if (event.isFinal) {
            _asrText.value = event.text
        } else {
            _asrText.value = event.text
        }
    }

    /**
     * 处理 Chat 信息
     */
    private fun handleChatInfo(event: RealtimeEvent.ChatInfo) {
        _state.value = RealtimeState.AssistantSpeaking
        if (event.isComplete) {
            _chatText.value = event.text
        } else {
            _chatText.value = event.text
        }
    }

    /**
     * 处理 TTS 音频
     */
    private fun handleTTSInfo(event: RealtimeEvent.TTSInfo) {
        // 播放音频
        playAudio(event.audioData)
    }

    /**
     * 播放音频数据
     */
    private fun playAudio(audioData: ByteArray) {
        if (audioTrack?.playState != AudioTrack.PLAYSTATE_PLAYING) {
            audioTrack?.play()
        }
        audioTrack?.write(audioData, 0, audioData.size)
    }

    /**
     * 处理会话结束
     */
    private fun handleSessionEnded() {
        audioTrack?.stop()
        _state.value = RealtimeState.Connected
    }

    /**
     * 处理错误
     */
    private fun handleError(event: RealtimeEvent.Error) {
        _state.value = RealtimeState.Error(event.message)
    }
}