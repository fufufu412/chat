package com.example.chat.ui.chat

import android.annotation.SuppressLint
import android.os.Bundle
import android.text.format.DateFormat
import android.view.LayoutInflater
import android.view.MenuItem
import android.view.View
import android.view.ViewGroup
import com.google.gson.GsonBuilder
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.example.chat.R
import com.example.chat.databinding.ActivityToolHistoryBinding
import com.example.chat.databinding.ItemToolCallEventBinding
import com.example.chat.infra.cache.JsonlEventStorage
import com.example.chat.ui.common.ToastTop
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.Date
import javax.inject.Inject

/**
 * 工具执行历史查看器
 *
 * 读取 [JsonlEventStorage] 中的 tool_call / tool_result 事件，
 * 按时间倒序列出。点击展开可看完整 JSON 载荷。
 *
 * 用途：用户排查 Agent 行为、查看工具调用失败原因、审计副作用。
 */
@AndroidEntryPoint
class ToolHistoryActivity : AppCompatActivity() {

    companion object {
        const val EXTRA_SESSION_ID = "session_id"
        const val EXTRA_ROLE_NAME = "role_name"
    }

    @Inject lateinit var jsonlEventStorage: JsonlEventStorage

    private lateinit var binding: ActivityToolHistoryBinding
    private lateinit var adapter: ToolCallEventAdapter

    private var sessionId: String = ""
    private var roleName: String = "当前角色"

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityToolHistoryBinding.inflate(layoutInflater)
        setContentView(binding.root)

        sessionId = intent.getStringExtra(EXTRA_SESSION_ID).orEmpty()
        roleName = intent.getStringExtra(EXTRA_ROLE_NAME).orEmpty().ifBlank { "当前角色" }

        if (sessionId.isBlank()) {
            ToastTop.show(binding.root, "会话信息缺失")
            finish()
            return
        }

        setupToolbar()
        setupRecycler()
        load()
    }

    private fun setupToolbar() {
        setSupportActionBar(binding.toolbar)
        supportActionBar?.apply {
            setDisplayHomeAsUpEnabled(true)
            setDisplayShowHomeEnabled(true)
            title = "「$roleName」工具执行历史"
        }
    }

    private fun setupRecycler() {
        adapter = ToolCallEventAdapter(
            onClick = { event -> showEventDetail(event) }
        )
        binding.recyclerHistory.layoutManager = LinearLayoutManager(this)
        binding.recyclerHistory.adapter = adapter
    }

    /**
     * 点击事件项时弹出完整 JSON 载荷详情对话框。
     */
    private fun showEventDetail(event: JsonlEventStorage.Event) {
        val eventTypeLabel = when (event.type) {
            JsonlEventStorage.EVENT_TOOL_CALL -> "工具调用"
            JsonlEventStorage.EVENT_TOOL_RESULT -> "工具结果"
            else -> event.type
        }
        val ts = DateFormat.format("yyyy-MM-dd HH:mm:ss", Date(event.ts))
        val gson = com.google.gson.GsonBuilder().setPrettyPrinting().create()
        val dataJson = gson.toJson(event.data)

        val content = buildString {
            appendLine("【$eventTypeLabel】")
            appendLine("时间：$ts")
            appendLine()
            appendLine("完整数据：")
            appendLine(dataJson)
        }

        val dialog = android.app.Dialog(this, R.style.FilePreviewDialog)
        dialog.setContentView(com.example.chat.R.layout.dialog_file_preview)
        val textFileName = dialog.findViewById<android.widget.TextView>(com.example.chat.R.id.textPreviewFileName)
        val btnClose = dialog.findViewById<android.widget.ImageButton>(com.example.chat.R.id.btnClosePreview)
        val webView = dialog.findViewById<android.webkit.WebView>(com.example.chat.R.id.webViewPreview)
        textFileName.text = "${eventTypeLabel}  #${(event.data["sequence"] as? Double ?: 0.0).toInt()}"
        btnClose.setOnClickListener { dialog.dismiss() }

        webView.settings.javaScriptEnabled = true
        webView.settings.builtInZoomControls = true
        webView.settings.displayZoomControls = false

        val escaped = content
            .replace("&", "&amp;")
            .replace("<", "&lt;")
            .replace(">", "&gt;")
        val htmlContent = "<html><head><meta charset='utf-8'>" +
            "<style>body{margin:0;padding:0;background:#fafafa;}" +
            "pre{word-wrap:break-word;white-space:pre-wrap;font-family:monospace;" +
            "font-size:13px;padding:16px;margin:0;color:#333;}</style></head>" +
            "<body><pre>$escaped</pre></body></html>"
        webView.loadDataWithBaseURL(null, htmlContent, "text/html", "utf-8", null)

        dialog.window?.setDimAmount(0.85f)
        dialog.show()
        dialog.window?.setLayout(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.MATCH_PARENT
        )
    }

    private fun load() {
        lifecycleScope.launch {
            val (events, stats) = withContext(Dispatchers.IO) {
                jsonlEventStorage.loadToolCallHistory(sessionId) to
                    jsonlEventStorage.getToolCallStats(sessionId)
            }
            adapter.submitList(events)
            binding.textStats.text = buildString {
                append("工具调用 ${stats.toolCallCount} 次")
                append(" · 结果 ${stats.toolResultCount} 次")
                if (stats.errorCount > 0) {
                    append(" · 失败 ${stats.errorCount} 次")
                }
            }
            binding.textEmpty.visibility = if (events.isEmpty()) View.VISIBLE else View.GONE
        }
    }

    override fun onOptionsItemSelected(item: MenuItem): Boolean {
        return when (item.itemId) {
            android.R.id.home -> { finish(); true }
            else -> super.onOptionsItemSelected(item)
        }
    }

    /**
     * 工具调用事件列表 Adapter
     */
    private class ToolCallEventAdapter(
        private val onClick: (JsonlEventStorage.Event) -> Unit
    ) : RecyclerView.Adapter<ToolCallEventAdapter.ViewHolder>() {

        private val items = mutableListOf<JsonlEventStorage.Event>()

        fun submitList(newItems: List<JsonlEventStorage.Event>) {
            items.clear()
            items.addAll(newItems)
            notifyDataSetChanged()
        }

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): ViewHolder {
            val binding = ItemToolCallEventBinding.inflate(
                LayoutInflater.from(parent.context), parent, false
            )
            return ViewHolder(binding, onClick)
        }

        override fun getItemCount(): Int = items.size

        override fun onBindViewHolder(holder: ViewHolder, position: Int) {
            holder.bind(items[position])
        }

        class ViewHolder(
            private val binding: ItemToolCallEventBinding,
            private val onItemClick: (JsonlEventStorage.Event) -> Unit
        ) : RecyclerView.ViewHolder(binding.root) {

            @SuppressLint("SetTextI18n")
            fun bind(event: JsonlEventStorage.Event) {
                val isError = event.data["isError"] == true
                val toolName = event.data["toolName"] as? String ?: "?"
                val toolCallId = event.data["toolCallId"] as? String ?: ""
                val sequence = event.data["sequence"] as? Double ?: 0.0

                binding.textSequence.text = "#${sequence.toInt()}"
                binding.textType.text = when (event.type) {
                    JsonlEventStorage.EVENT_TOOL_CALL -> "调用"
                    JsonlEventStorage.EVENT_TOOL_RESULT -> if (isError) "失败" else "结果"
                    else -> event.type
                }
                binding.textType.setBackgroundResource(
                    if (event.type == JsonlEventStorage.EVENT_TOOL_RESULT && isError)
                        R.drawable.bg_type_chip_error
                    else
                        R.drawable.bg_type_chip
                )
                binding.textToolName.text = toolName
                binding.textToolCallId.text = if (toolCallId.length > 16) {
                    toolCallId.take(16) + "…"
                } else {
                    toolCallId
                }
                binding.textTimestamp.text = DateFormat.format(
                    "MM-dd HH:mm:ss", Date(event.ts)
                )

                // 详情：tool_result 显示 observation 摘要，tool_call 显示参数摘要
                val detail = if (event.type == JsonlEventStorage.EVENT_TOOL_RESULT) {
                    event.data["observationSummary"] as? String ?: ""
                } else {
                    ""
                }
                binding.textDetail.text = detail
                binding.textDetail.visibility = if (detail.isNotBlank()) View.VISIBLE else View.GONE

                // ✅ 点击查看完整 JSON 载荷
                itemView.setOnClickListener { onItemClick(event) }
            }
        }
    }
}
