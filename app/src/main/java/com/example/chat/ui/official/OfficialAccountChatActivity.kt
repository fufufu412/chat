package com.example.chat.ui.official

import android.os.Bundle
import android.view.LayoutInflater
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.example.chat.R
import com.example.chat.databinding.ActivityOfficialAccountChatBinding
import dagger.hilt.android.AndroidEntryPoint
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@AndroidEntryPoint
class OfficialAccountChatActivity : AppCompatActivity() {

    private lateinit var binding: ActivityOfficialAccountChatBinding
    private lateinit var adapter: OfficialAccountMessageAdapter

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityOfficialAccountChatBinding.inflate(layoutInflater)
        setContentView(binding.root)

        val roleName = intent.getStringExtra("role_name") ?: "公众号"
        binding.textRoleName.text = roleName

        setupRecyclerView()
        setupListeners()
        loadPlaceholderMessages()
    }

    private fun setupRecyclerView() {
        adapter = OfficialAccountMessageAdapter()
        binding.recyclerMessages.layoutManager = LinearLayoutManager(this).apply {
            stackFromEnd = true
        }
        binding.recyclerMessages.adapter = adapter
    }

    private fun setupListeners() {
        binding.btnBack.setOnClickListener {
            finish()
        }
    }

    private fun loadPlaceholderMessages() {
        // 占位信息
        val placeholderMessages = listOf(
            OfficialAccountMessage(
                content = "欢迎关注新闻公众号！这里会为您推送最新的新闻资讯。",
                timestamp = System.currentTimeMillis() - 3600000
            ),
            OfficialAccountMessage(
                content = "【今日头条】\n\n1. 科技行业最新动态\n2. 国际重大新闻\n3. 财经市场分析\n\n更多精彩内容，请持续关注我们。",
                timestamp = System.currentTimeMillis() - 7200000
            ),
            OfficialAccountMessage(
                content = "【温馨提示】\n\n新闻内容每日更新，敬请期待更多精彩资讯。",
                timestamp = System.currentTimeMillis()
            )
        )
        adapter.submitList(placeholderMessages)
    }
}

// 公众号消息数据类
data class OfficialAccountMessage(
    val content: String,
    val timestamp: Long
)

// 公众号消息适配器
class OfficialAccountMessageAdapter : RecyclerView.Adapter<OfficialAccountMessageAdapter.MessageViewHolder>() {

    private val messages = mutableListOf<OfficialAccountMessage>()
    private val dateFormat = SimpleDateFormat("HH:mm", Locale.getDefault())

    fun submitList(newMessages: List<OfficialAccountMessage>) {
        messages.clear()
        messages.addAll(newMessages)
        notifyDataSetChanged()
    }

    override fun onCreateViewHolder(parent: android.view.ViewGroup, viewType: Int): MessageViewHolder {
        val view = LayoutInflater.from(parent.context)
            .inflate(R.layout.item_official_account_message, parent, false)
        return MessageViewHolder(view)
    }

    override fun onBindViewHolder(holder: MessageViewHolder, position: Int) {
        holder.bind(messages[position])
    }

    override fun getItemCount(): Int = messages.size

    class MessageViewHolder(itemView: android.view.View) : RecyclerView.ViewHolder(itemView) {
        private val textContent: TextView = itemView.findViewById(R.id.textMessageContent)
        private val textTimestamp: TextView = itemView.findViewById(R.id.textMessageTime)

        fun bind(message: OfficialAccountMessage) {
            textContent.text = message.content
            textTimestamp.text = dateFormat.format(Date(message.timestamp))
        }

        private val dateFormat = SimpleDateFormat("HH:mm", Locale.getDefault())
    }
}
