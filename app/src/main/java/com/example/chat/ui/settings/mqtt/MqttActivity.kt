package com.example.chat.ui.settings.mqtt

import android.os.Bundle
import android.view.LayoutInflater
import android.view.MenuItem
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.example.chat.R
import com.example.chat.databinding.ActivityMqttBinding
import com.example.chat.infra.mqtt.MqttConnectionState
import com.example.chat.infra.mqtt.MqttManager
import com.example.chat.infra.mqtt.MqttReceivedMessage
import com.example.chat.ui.common.ToastTop
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import javax.inject.Inject

/**
 * MQTT 消息服务管理界面
 *
 * 功能：
 * - 连接/断开 EMQX 服务器
 * - 订阅/取消订阅主题
 * - 发布消息
 * - 查看接收到的消息
 */
@AndroidEntryPoint
class MqttActivity : AppCompatActivity() {

    @Inject
    lateinit var mqttManager: MqttManager

    private lateinit var binding: ActivityMqttBinding

    private val subscriptionsAdapter = SubscriptionAdapter()
    private val messagesAdapter = MessageAdapter()

    private var stateJob: Job? = null
    private var messageJob: Job? = null
    private var subListJob: Job? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityMqttBinding.inflate(layoutInflater)
        setContentView(binding.root)

        setupToolbar()
        setupRecyclerViews()
        setupListeners()
        updateConnectionUI(mqttManager.connectionState.value)

        // 显示 broker 信息
        val config = mqttManager.getConfig()
        val brokerInfo = if (config.useWebsocket) {
            "ws://${config.serverAddr}:${config.websocketPort}/mqtt"
        } else {
            "tcp://${config.serverAddr}:${config.port}"
        }
        binding.textBrokerInfo.text = brokerInfo
    }

    private fun setupToolbar() {
        setSupportActionBar(binding.toolbar)
        supportActionBar?.apply {
            setDisplayHomeAsUpEnabled(true)
            setDisplayShowHomeEnabled(true)
            title = "MQTT 消息服务"
        }
    }

    private fun setupRecyclerViews() {
        binding.recyclerSubscriptions.apply {
            layoutManager = LinearLayoutManager(this@MqttActivity)
            adapter = subscriptionsAdapter
        }
        binding.recyclerMessages.apply {
            layoutManager = LinearLayoutManager(this@MqttActivity).apply {
                stackFromEnd = true
            }
            adapter = messagesAdapter
        }
    }

    private fun setupListeners() {
        // 连接/断开按钮
        binding.btnToggleConnection.setOnClickListener {
            val state = mqttManager.connectionState.value
            if (state == MqttConnectionState.CONNECTED) {
                mqttManager.disconnect()
            } else {
                lifecycleScope.launch {
                    try {
                        binding.btnToggleConnection.isEnabled = false
                        binding.btnToggleConnection.text = "连接中..."
                        mqttManager.connect()
                    } catch (e: Exception) {
                        ToastTop.show(binding.root, "连接失败: ${e.message}")
                    } finally {
                        binding.btnToggleConnection.isEnabled = true
                    }
                }
            }
        }

        // 订阅按钮
        binding.btnSubscribe.setOnClickListener {
            val topic = binding.editSubscribeTopic.text.toString().trim()
            if (topic.isEmpty()) {
                ToastTop.show(binding.root, "请输入主题")
                return@setOnClickListener
            }
            if (mqttManager.connectionState.value != MqttConnectionState.CONNECTED) {
                ToastTop.show(binding.root, "请先连接服务器")
                return@setOnClickListener
            }
            lifecycleScope.launch {
                try {
                    mqttManager.subscribe(topic)
                    binding.editSubscribeTopic.text?.clear()
                    ToastTop.show(binding.root, "已订阅: $topic")
                } catch (e: Exception) {
                    ToastTop.show(binding.root, "订阅失败: ${e.message}")
                }
            }
        }

        // 清除消息记录
        binding.btnClearMessages.setOnClickListener {
            messagesAdapter.clearMessages()
            ToastTop.show(binding.root, "已清除消息记录")
        }

        // 发布按钮
        binding.btnPublish.setOnClickListener {
            val topic = binding.editPublishTopic.text.toString().trim()
            val payload = binding.editPublishPayload.text.toString().trim()
            if (topic.isEmpty()) {
                ToastTop.show(binding.root, "请输入目标主题")
                return@setOnClickListener
            }
            if (payload.isEmpty()) {
                ToastTop.show(binding.root, "请输入消息内容")
                return@setOnClickListener
            }
            if (mqttManager.connectionState.value != MqttConnectionState.CONNECTED) {
                ToastTop.show(binding.root, "请先连接服务器")
                return@setOnClickListener
            }
            lifecycleScope.launch {
                try {
                    mqttManager.publish(topic, payload)
                    // 将发出的消息也加入消息记录
                    messagesAdapter.addMessage(MqttReceivedMessage(
                        topic = topic,
                        payload = payload,
                        qos = 1,
                        isSent = true
                    ))
                    binding.editPublishPayload.text?.clear()
                    ToastTop.show(binding.root, "已发布到: $topic")
                } catch (e: Exception) {
                    ToastTop.show(binding.root, "发布失败: ${e.message}")
                }
            }
        }
    }

    override fun onStart() {
        super.onStart()
        // 观察连接状态
        stateJob = lifecycleScope.launch {
            mqttManager.connectionState.collectLatest { state ->
                updateConnectionUI(state)
            }
        }
        // 观察接收消息
        messageJob = lifecycleScope.launch {
            mqttManager.incomingMessages.collectLatest { message ->
                messagesAdapter.addMessage(message)
            }
        }
        // 观察订阅列表
        subListJob = lifecycleScope.launch {
            mqttManager.subscriptions.collectLatest { subs ->
                subscriptionsAdapter.updateSubscriptions(subs)
            }
        }
    }

    override fun onStop() {
        super.onStop()
        stateJob?.cancel()
        messageJob?.cancel()
        subListJob?.cancel()
    }

    private fun updateConnectionUI(state: MqttConnectionState) {
        when (state) {
            MqttConnectionState.DISCONNECTED -> {
                binding.indicatorConnection.setBackgroundResource(R.drawable.circle_red)
                binding.textConnectionState.text = "未连接"
                binding.btnToggleConnection.text = "连接"
                binding.btnToggleConnection.isEnabled = true
            }
            MqttConnectionState.CONNECTING -> {
                binding.indicatorConnection.setBackgroundResource(R.drawable.circle_yellow)
                binding.textConnectionState.text = "连接中..."
                binding.btnToggleConnection.text = "连接中..."
                binding.btnToggleConnection.isEnabled = false
            }
            MqttConnectionState.CONNECTED -> {
                binding.indicatorConnection.setBackgroundResource(R.drawable.circle_green)
                binding.textConnectionState.text = "已连接"
                binding.btnToggleConnection.text = "断开"
                binding.btnToggleConnection.isEnabled = true
            }
            MqttConnectionState.FAILED -> {
                binding.indicatorConnection.setBackgroundResource(R.drawable.circle_red)
                binding.textConnectionState.text = "连接失败"
                binding.btnToggleConnection.text = "重试"
                binding.btnToggleConnection.isEnabled = true
            }
        }
    }

    override fun onOptionsItemSelected(item: MenuItem): Boolean {
        return when (item.itemId) {
            android.R.id.home -> {
                finish()
                true
            }
            else -> super.onOptionsItemSelected(item)
        }
    }

    // ==================== 内部 Adapter ====================

    /**
     * 订阅列表适配器
     */
    inner class SubscriptionAdapter : RecyclerView.Adapter<SubscriptionAdapter.VH>() {
        private var items: List<String> = emptyList()

        fun updateSubscriptions(subs: List<String>) {
            items = subs
            notifyDataSetChanged()
        }

        inner class VH(view: View) : RecyclerView.ViewHolder(view) {
            val textTopic: TextView = view.findViewById(R.id.textTopic)
            val btnUnsubscribe: View = view.findViewById(R.id.btnUnsubscribe)
        }

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH {
            val view = LayoutInflater.from(parent.context)
                .inflate(R.layout.item_mqtt_subscription, parent, false)
            return VH(view)
        }

        override fun onBindViewHolder(holder: VH, position: Int) {
            val topic = items[position]
            holder.textTopic.text = topic
            holder.btnUnsubscribe.setOnClickListener {
                lifecycleScope.launch {
                    try {
                        mqttManager.unsubscribe(topic)
                        ToastTop.show(binding.root, "已取消订阅: $topic")
                    } catch (e: Exception) {
                        ToastTop.show(binding.root, "取消订阅失败: ${e.message}")
                    }
                }
            }
        }

        override fun getItemCount() = items.size
    }

    /**
     * 消息列表适配器
     */
    inner class MessageAdapter : RecyclerView.Adapter<MessageAdapter.VH>() {
        private val messages = mutableListOf<MqttReceivedMessage>()

        fun addMessage(message: MqttReceivedMessage) {
            messages.add(message)
            notifyItemInserted(messages.size - 1)
            binding.recyclerMessages.scrollToPosition(messages.size - 1)
        }

        fun clearMessages() {
            val size = messages.size
            messages.clear()
            notifyItemRangeRemoved(0, size)
        }

        inner class VH(view: View) : RecyclerView.ViewHolder(view) {
            val textTopic: TextView = view.findViewById(R.id.textMsgTopic)
            val textPayload: TextView = view.findViewById(R.id.textMsgPayload)
            val textTime: TextView = view.findViewById(R.id.textMsgTime)
            val textDirection: TextView = view.findViewById(R.id.textMsgDirection)
        }

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH {
            val view = LayoutInflater.from(parent.context)
                .inflate(R.layout.item_mqtt_message, parent, false)
            return VH(view)
        }

        override fun onBindViewHolder(holder: VH, position: Int) {
            val msg = messages[position]
            holder.textTopic.text = msg.topic
            holder.textPayload.text = msg.payload
            holder.textDirection.text = if (msg.isSent) "↑ 发出" else "↓ 收到"
            holder.textTime.text = formatTime(msg.timestamp)
        }

        override fun getItemCount() = messages.size

        private fun formatTime(timestamp: Long): String {
            val sdf = java.text.SimpleDateFormat("HH:mm:ss", java.util.Locale.getDefault())
            return sdf.format(java.util.Date(timestamp))
        }
    }
}
