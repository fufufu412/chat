package com.example.chat.infra.mqtt

import android.content.Context
import android.util.Log
import com.example.chat.infra.cag.CagJson
import com.example.chat.infra.cag.EventEnvelope
import com.example.chat.infra.config.ConfigManager
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.suspendCancellableCoroutine
import org.eclipse.paho.client.mqttv3.IMqttActionListener
import org.eclipse.paho.client.mqttv3.IMqttDeliveryToken
import org.eclipse.paho.client.mqttv3.IMqttToken
import org.eclipse.paho.client.mqttv3.MqttAsyncClient
import org.eclipse.paho.client.mqttv3.MqttCallbackExtended
import org.eclipse.paho.client.mqttv3.MqttConnectOptions
import org.eclipse.paho.client.mqttv3.persist.MemoryPersistence
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

private const val TAG = "MqttManager"

/**
 * MQTT 连接管理器
 *
 * 封装 Eclipse Paho MQTT v3 客户端，提供：
 * - 连接/断开 EMQX 服务器
 * - 订阅/取消订阅主题
 * - 发布消息
 * - 连接状态和消息的 Flow 暴露
 *
 * 配置来源：config.yaml + Nacos（通过 ConfigManager）
 * 连接方式：WebSocket（避免 Android 后台 TCP 保活问题）
 */
@Singleton
class MqttManager @Inject constructor(
    private val configManager: ConfigManager,
    @ApplicationContext private val context: Context,
) {
    companion object {
        private const val TAG = "MqttManager"
        private const val PREFS_NAME = "mqtt_subscriptions"
        private const val KEY_USER_TOPICS = "user_topics"
    }

    private val _connectionState = MutableStateFlow(MqttConnectionState.DISCONNECTED)
    val connectionState: StateFlow<MqttConnectionState> = _connectionState.asStateFlow()

    // 当前生效的 MQTT 连接信息（供 UI 显示），连接建立后写入，断开后保留用于排错
    data class MqttConnectionInfo(
        val serverAddr: String,
        val port: Int,
        val websocketPort: Int,
        val useWebsocket: Boolean,
        val serverUri: String,
        val clientId: String,
        val username: String,
        val password: String,
        val autoConnect: Boolean,
        val defaultTopics: List<String>,
    )

    private val _connectionInfo = MutableStateFlow<MqttConnectionInfo?>(null)
    val connectionInfo: StateFlow<MqttConnectionInfo?> = _connectionInfo.asStateFlow()

    private val _incomingMessages = MutableSharedFlow<MqttReceivedMessage>(extraBufferCapacity = 64)
    val incomingMessages: SharedFlow<MqttReceivedMessage> = _incomingMessages.asSharedFlow()

    // 解析成功的 EventEnvelope 流（Agent 模块消费）
    // 不在 MqttManager 内做 chunk 重组，chunk 处理由 CagRouter 负责。
    private val _envelopes = MutableSharedFlow<EventEnvelope>(extraBufferCapacity = 64)
    val envelopes: SharedFlow<EventEnvelope> = _envelopes.asSharedFlow()

    private val _subscriptions = MutableStateFlow<List<String>>(emptyList())
    val subscriptions: StateFlow<List<String>> = _subscriptions.asStateFlow()

    /** 所有需要订阅的主题 = 配置默认主题 + 用户手动添加的主题 */
    private val allTopics: List<String>
        get() {
            val defaultTopics = configManager.getAppConfig().emqx.defaultTopics
            val userTopics = loadUserTopics()
            return (defaultTopics + userTopics).distinct()
        }

    @Volatile
    private var client: MqttAsyncClient? = null

    /** 是否应该自动连接 */
    fun shouldAutoConnect(): Boolean = configManager.getAppConfig().emqx.autoConnect

    /** 获取当前 EMQX 配置 */
    fun getConfig() = configManager.getAppConfig().emqx

    /**
     * 连接到 EMQX 服务器
     */
    suspend fun connect() {
        if (_connectionState.value == MqttConnectionState.CONNECTED) {
            Log.d(TAG, "已连接，跳过")
            return
        }

        _connectionState.value = MqttConnectionState.CONNECTING

        val emqxConfig = configManager.getAppConfig().emqx

        try {
            // 构建 broker URL
            val serverUri = if (emqxConfig.useWebsocket) {
                "ws://${emqxConfig.serverAddr}:${emqxConfig.websocketPort}/mqtt"
            } else {
                "tcp://${emqxConfig.serverAddr}:${emqxConfig.port}"
            }

            // clientId：配置值优先，否则生成随机 ID
            val clientId = emqxConfig.clientId.ifBlank {
                "chat-app-${UUID.randomUUID().toString().take(8)}"
            }

            // 暴露当前连接信息供 UI 展示
            _connectionInfo.value = MqttConnectionInfo(
                serverAddr = emqxConfig.serverAddr,
                port = emqxConfig.port,
                websocketPort = emqxConfig.websocketPort,
                useWebsocket = emqxConfig.useWebsocket,
                serverUri = serverUri,
                clientId = clientId,
                username = emqxConfig.username,
                password = emqxConfig.password,
                autoConnect = emqxConfig.autoConnect,
                defaultTopics = emqxConfig.defaultTopics,
            )

            Log.i(TAG, "连接 EMQX: $serverUri, clientId=$clientId")

            // 关闭旧连接
            disconnectInternal()

            // 创建客户端
            val mqttClient = MqttAsyncClient(serverUri, clientId, MemoryPersistence())
            this.client = mqttClient

            // 设置回调
            mqttClient.setCallback(object : MqttCallbackExtended {
                override fun connectComplete(reconnect: Boolean, serverURI: String?) {
                    Log.i(TAG, "MQTT 连接成功 (reconnect=$reconnect): $serverURI")
                    _connectionState.value = MqttConnectionState.CONNECTED
                    // 首次连接或重连后，自动订阅所有主题（默认 + 用户持久化的）
                    resubscribeAll()
                }

                override fun connectionLost(cause: Throwable?) {
                    Log.w(TAG, "MQTT 连接断开: ${cause?.message}")
                    _connectionState.value = MqttConnectionState.DISCONNECTED
                }

                override fun messageArrived(topic: String?, message: org.eclipse.paho.client.mqttv3.MqttMessage?) {
                    if (topic != null && message != null) {
                        val msg = MqttReceivedMessage(
                            topic = topic,
                            payload = String(message.payload),
                            qos = message.qos,
                            retained = message.isRetained
                        )
                        _incomingMessages.tryEmit(msg)
                        // 尝试解析为 EventEnvelope（解析失败的消息不会 emit，
                        // 兼容现有 MqttActivity 等只关心原始消息的模块）
                        try {
                            val envelope = CagJson.decodeEventEnvelope(msg.payload)
                            _envelopes.tryEmit(envelope)
                        } catch (e: Exception) {
                            // 非 CAG 格式消息，忽略
                        }
                    }
                }

                override fun deliveryComplete(token: IMqttDeliveryToken?) {
                    // 发布完成回调，无需处理
                }
            })

            // 连接选项
            val options = MqttConnectOptions().apply {
                isAutomaticReconnect = true
                isCleanSession = true
                connectionTimeout = 10
                keepAliveInterval = 30
                if (emqxConfig.username.isNotBlank()) {
                    userName = emqxConfig.username
                }
                if (emqxConfig.password.isNotBlank()) {
                    password = emqxConfig.password.toCharArray()
                }
            }

            // 异步连接（挂起等待结果）
            suspendCancellableCoroutine<Unit> { cont ->
                val connectToken = mqttClient.connect(options, null, object : IMqttActionListener {
                    override fun onSuccess(asyncActionToken: IMqttToken?) {
                        Log.i(TAG, "MQTT 连接成功")
                        _connectionState.value = MqttConnectionState.CONNECTED
                        if (cont.isActive) cont.resume(Unit)
                    }

                    override fun onFailure(asyncActionToken: IMqttToken?, exception: Throwable?) {
                        Log.e(TAG, "MQTT 连接失败: ${exception?.message}")
                        _connectionState.value = MqttConnectionState.FAILED
                        if (cont.isActive) cont.resumeWithException(exception ?: RuntimeException("MQTT connect failed"))
                    }
                })

                cont.invokeOnCancellation {
                    try { connectToken?.let { t -> mqttClient.disconnect() } } catch (_: Exception) {}
                }
            }
        } catch (e: Exception) {
            Log.e(TAG, "MQTT 连接异常: ${e.message}")
            _connectionState.value = MqttConnectionState.FAILED
            throw e
        }
    }

    /**
     * 断开连接
     */
    fun disconnect() {
        disconnectInternal()
        _connectionState.value = MqttConnectionState.DISCONNECTED
    }

    /**
     * 订阅主题
     */
    suspend fun subscribe(topic: String, qos: Int = 1) {
        val mqttClient = client ?: throw IllegalStateException("MQTT 未连接")
        if (_connectionState.value != MqttConnectionState.CONNECTED) {
            throw IllegalStateException("MQTT 未连接")
        }

        suspendCancellableCoroutine<Unit> { cont ->
            mqttClient.subscribe(topic, qos, null, object : IMqttActionListener {
                override fun onSuccess(asyncActionToken: IMqttToken?) {
                    Log.i(TAG, "订阅成功: $topic")
                    _subscriptions.value = (_subscriptions.value + topic).distinct()
                    // 持久化用户手动订阅的主题
                    saveUserTopic(topic)
                    if (cont.isActive) cont.resume(Unit)
                }

                override fun onFailure(asyncActionToken: IMqttToken?, exception: Throwable?) {
                    Log.e(TAG, "订阅失败: $topic - ${exception?.message}")
                    if (cont.isActive) cont.resumeWithException(exception ?: RuntimeException("Subscribe failed"))
                }
            })
        }
    }

    /**
     * 取消订阅
     */
    suspend fun unsubscribe(topic: String) {
        val mqttClient = client ?: throw IllegalStateException("MQTT 未连接")
        if (_connectionState.value != MqttConnectionState.CONNECTED) {
            throw IllegalStateException("MQTT 未连接")
        }

        suspendCancellableCoroutine<Unit> { cont ->
            mqttClient.unsubscribe(topic, null, object : IMqttActionListener {
                override fun onSuccess(asyncActionToken: IMqttToken?) {
                    Log.i(TAG, "取消订阅成功: $topic")
                    _subscriptions.value = _subscriptions.value.filter { it != topic }
                    // 从持久化中移除
                    removeUserTopic(topic)
                    if (cont.isActive) cont.resume(Unit)
                }

                override fun onFailure(asyncActionToken: IMqttToken?, exception: Throwable?) {
                    Log.e(TAG, "取消订阅失败: $topic - ${exception?.message}")
                    if (cont.isActive) cont.resumeWithException(exception ?: RuntimeException("Unsubscribe failed"))
                }
            })
        }
    }

    /**
     * 发布消息
     */
    suspend fun publish(topic: String, payload: String, qos: Int = 1, retained: Boolean = false) {
        val mqttClient = client ?: throw IllegalStateException("MQTT 未连接")
        if (_connectionState.value != MqttConnectionState.CONNECTED) {
            throw IllegalStateException("MQTT 未连接")
        }

        val message = org.eclipse.paho.client.mqttv3.MqttMessage(payload.toByteArray()).apply {
            setQos(qos)
            isRetained = retained
        }

        suspendCancellableCoroutine<Unit> { cont ->
            mqttClient.publish(topic, message, null, object : IMqttActionListener {
                override fun onSuccess(asyncActionToken: IMqttToken?) {
                    Log.d(TAG, "发布成功: $topic")
                    if (cont.isActive) cont.resume(Unit)
                }

                override fun onFailure(asyncActionToken: IMqttToken?, exception: Throwable?) {
                    Log.e(TAG, "发布失败: $topic - ${exception?.message}")
                    if (cont.isActive) cont.resumeWithException(exception ?: RuntimeException("Publish failed"))
                }
            })
        }
    }

    /**
     * 连接/重连后订阅所有主题（配置默认 + 用户持久化的）
     */
    private fun resubscribeAll() {
        val mqttClient = client ?: return
        val topics = allTopics
        if (topics.isEmpty()) return

        // 更新订阅列表状态
        _subscriptions.value = topics

        topics.forEach { topic ->
            try {
                mqttClient.subscribe(topic, 1, null, object : IMqttActionListener {
                    override fun onSuccess(asyncActionToken: IMqttToken?) {
                        Log.i(TAG, "自动订阅成功: $topic")
                    }

                    override fun onFailure(asyncActionToken: IMqttToken?, exception: Throwable?) {
                        Log.w(TAG, "自动订阅失败: $topic - ${exception?.message}")
                    }
                })
            } catch (e: Exception) {
                Log.w(TAG, "自动订阅异常: $topic - ${e.message}")
            }
        }
    }

    /**
     * 内部断开连接
     */
    private fun disconnectInternal() {
        val mqttClient = client
        this.client = null
        if (mqttClient != null && mqttClient.isConnected) {
            try {
                mqttClient.disconnect(1000)
            } catch (e: Exception) {
                Log.w(TAG, "MQTT 断开异常（忽略）: ${e.message}")
            }
        }
    }

    // ==================== 用户订阅主题持久化 ====================

    private fun loadUserTopics(): List<String> {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val raw = prefs.getString(KEY_USER_TOPICS, null) ?: return emptyList()
        return raw.split(",").filter { it.isNotBlank() }
    }

    private fun saveUserTopic(topic: String) {
        val current = loadUserTopics().toMutableList()
        if (topic !in current) {
            current.add(topic)
            context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .edit().putString(KEY_USER_TOPICS, current.joinToString(",")).apply()
        }
    }

    private fun removeUserTopic(topic: String) {
        val current = loadUserTopics().toMutableList()
        if (current.remove(topic)) {
            context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .edit().putString(KEY_USER_TOPICS, current.joinToString(",")).apply()
        }
    }
}
