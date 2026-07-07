package com.example.chat.ui.chat

import android.annotation.SuppressLint
import android.os.Bundle
import android.text.format.DateFormat
import android.view.LayoutInflater
import android.view.Menu
import android.view.MenuItem
import android.view.View
import android.view.ViewGroup
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.example.chat.R
import com.example.chat.databinding.ActivityToolHistoryBinding
import com.example.chat.databinding.ItemToolCallEventBinding
import com.example.chat.infra.cache.JsonlEventStorage
import com.example.chat.ui.common.ToastTop
import com.example.chat.ui.components.ModernDialogHelper
import com.google.android.material.snackbar.Snackbar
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
 * 交互（复用原 Toolbar，避免 ActionMode 覆盖式标题）：
 * - 短按（未选中态）→ 查看完整 JSON 详情
 * - 长按 → 切换选中态（再点切换选中），Toolbar 标题切换为"已选 N 项"，右侧动态出现"删除选中"/"全选"按钮
 * - 选中数归零 → Toolbar 自动恢复原标题，清除动态按钮
 * - Toolbar 菜单"清空全部" → 清空整个会话（带二次确认）
 *
 * 用途：用户排查 Agent 行为、查看工具调用失败原因、审计副作用。
 */
@AndroidEntryPoint
class ToolHistoryActivity : AppCompatActivity() {

    companion object {
        const val EXTRA_SESSION_ID = "session_id"
        const val EXTRA_ROLE_NAME = "role_name"
        /** SnackBar 撤销时长（毫秒） */
        private const val UNDO_DURATION_MS = 5_000L
    }

    @Inject lateinit var jsonlEventStorage: JsonlEventStorage

    private lateinit var binding: ActivityToolHistoryBinding
    private lateinit var adapter: ToolCallEventAdapter

    private var sessionId: String = ""
    private var roleName: String = "当前角色"

    /** 默认 Toolbar 标题（恢复选中态时使用） */
    private val defaultTitle: String
        get() = "「$roleName」工具执行历史"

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
            title = defaultTitle
        }
    }

    private fun setupRecycler() {
        adapter = ToolCallEventAdapter(
            onClick = { event ->
                // 选中态下点选切换选中；非选中态查看详情
                if (adapter.getSelectedCount() > 0) {
                    adapter.toggleSelection(event)
                } else {
                    showEventDetail(event)
                }
            },
            onLongClick = { event ->
                // 长按切换选中态
                adapter.toggleSelection(event)
            },
            onSelectionChange = { count ->
                // 选中数变化时切换 Toolbar 标题与菜单可见性
                supportActionBar?.title = if (count > 0) "已选 $count 项" else defaultTitle
                invalidateOptionsMenu()
            }
        )
        binding.recyclerHistory.layoutManager = LinearLayoutManager(this)
        binding.recyclerHistory.adapter = adapter
    }

    // ────────────────── 批量删除（Toolbar 删除按钮） ──────────────────

    /**
     * Toolbar 选中态"删除选中"按钮：批量删除 + 5 秒 SnackBar 撤销。
     */
    private fun performBatchDelete() {
        val events = adapter.getSelectedEvents()
        if (events.isEmpty()) {
            adapter.clearSelection()
            invalidateOptionsMenu()
            return
        }
        val count = events.size

        lifecycleScope.launch {
            val removed = withContext(Dispatchers.IO) {
                jsonlEventStorage.deleteEvents(sessionId, events)
            }
            adapter.clearSelection()
            invalidateOptionsMenu()
            load()

            if (removed == 0) {
                ToastTop.show(binding.root, "删除失败：记录不存在或已被删除")
                return@launch
            }

            Snackbar.make(
                binding.coordinator,
                "已删除 $removed 条记录",
                Snackbar.LENGTH_LONG
            ).setDuration(UNDO_DURATION_MS.toInt())
                .setAction("撤销") {
                    lifecycleScope.launch {
                        withContext(Dispatchers.IO) {
                            events.forEach { jsonlEventStorage.restoreEvent(sessionId, it) }
                        }
                        ToastTop.show(binding.root, "已恢复 $count 条")
                        load()
                    }
                }.show()
        }
    }

    // ────────────────── 单条删除（带 SnackBar 撤销） ──────────────────

    /**
     * 单条删除（带 SnackBar 5 秒撤销，不弹二次确认对话框）。
     *
     * 设计：单条删除风险低，撤销机制已足够兜底。AlertDialog 会让用户多一步操作。
     */
    private fun deleteEventWithUndo(event: JsonlEventStorage.Event) {
        lifecycleScope.launch {
            val ok = withContext(Dispatchers.IO) {
                jsonlEventStorage.deleteEvent(sessionId, event)
            }
            if (!ok) {
                ToastTop.show(binding.root, "删除失败：记录不存在或已被删除")
                return@launch
            }
            load()

            val toolName = event.data["toolName"] as? String ?: "?"
            Snackbar.make(
                binding.coordinator,
                "已删除：$toolName",
                Snackbar.LENGTH_LONG
            ).setDuration(UNDO_DURATION_MS.toInt())
                .setAction("撤销") {
                    lifecycleScope.launch {
                        withContext(Dispatchers.IO) {
                            jsonlEventStorage.restoreEvent(sessionId, event)
                        }
                        ToastTop.show(binding.root, "已恢复")
                        load()
                    }
                }.show()
        }
    }

    /**
     * Toolbar 菜单"清空全部"操作：删除整个会话的 JSONL 文件（带二次确认 + SnackBar 撤销）。
     *
     * 使用 [ModernDialogHelper.showConfirmDialog] 复用项目统一底部弹窗样式。
     */
    private fun confirmClearAll() {
        ModernDialogHelper.showConfirmDialog(
            context = this,
            title = "清空全部工具历史？",
            message = "该会话的所有工具调用记录将被永久删除，建议仅在排查问题或会话废弃时执行。",
            confirmText = "清空",
            cancelText = "取消",
            onConfirm = {
                lifecycleScope.launch {
                    withContext(Dispatchers.IO) {
                        jsonlEventStorage.deleteSession(sessionId)
                    }
                    load()
                    Snackbar.make(
                        binding.coordinator,
                        "已清空全部工具历史",
                        Snackbar.LENGTH_LONG
                    ).setDuration(UNDO_DURATION_MS.toInt())
                        .setAction("撤销") {
                            // 清空撤销较复杂：需要重建所有原事件。
                            // 此处简化为提示"清空不支持撤销"。
                            ToastTop.show(binding.root, "清空操作不支持撤销")
                        }.show()
                }
            }
        )
    }

    // ────────────────── 详情弹窗 ──────────────────

    /**
     * 点击事件项时弹出完整 JSON 载荷详情对话框。
     */
    @SuppressLint("SetTextI18n", "SetJavaScriptEnabled")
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
        textFileName.text = "$eventTypeLabel  #${(event.data["sequence"] as? Double ?: 0.0).toInt()}"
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

    // ────────────────── 数据加载 ──────────────────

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

    override fun onCreateOptionsMenu(menu: Menu?): Boolean {
        menuInflater.inflate(R.menu.tool_history_menu, menu)
        return true
    }

    /**
     * 根据选中数动态切换菜单可见性：
     * - selectedCount > 0：显示"删除选中"/"全选"，隐藏"清空全部"（避免误操作）
     * - selectedCount == 0：显示"清空全部"，隐藏多选态按钮
     */
    override fun onPrepareOptionsMenu(menu: Menu?): Boolean {
        val count = adapter.getSelectedCount()
        menu?.findItem(R.id.action_delete_selected)?.isVisible = count > 0
        menu?.findItem(R.id.action_select_all)?.isVisible = count > 0
        menu?.findItem(R.id.action_clear_history)?.isVisible = count == 0
        return super.onPrepareOptionsMenu(menu)
    }

    override fun onOptionsItemSelected(item: MenuItem): Boolean {
        return when (item.itemId) {
            android.R.id.home -> { finish(); true }
            R.id.action_delete_selected -> { performBatchDelete(); true }
            R.id.action_select_all -> {
                adapter.selectAll()
                invalidateOptionsMenu()
                true
            }
            R.id.action_clear_history -> { confirmClearAll(); true }
            else -> super.onOptionsItemSelected(item)
        }
    }

    // ────────────────── Adapter ──────────────────

    /**
     * 工具调用事件列表 Adapter
     *
     * 选中状态：selectedKeys 维护选中事件的 (type+ts) 唯一键。
     * 不引入"selectionMode"标志——只要 selectedCount > 0 即处于选中态。
     * 选中态切换通过 [onSelectionChange] 回调驱动 Toolbar 标题与菜单刷新。
     */
    private class ToolCallEventAdapter(
        private val onClick: (JsonlEventStorage.Event) -> Unit,
        private val onLongClick: (JsonlEventStorage.Event) -> Unit,
        private val onSelectionChange: (Int) -> Unit
    ) : RecyclerView.Adapter<ToolCallEventAdapter.ViewHolder>() {

        private val items = mutableListOf<JsonlEventStorage.Event>()
        private val selectedKeys = mutableSetOf<String>()

        /** 用 (type + ts) 作为唯一键，事件本身没有 ID 字段 */
        private fun keyOf(event: JsonlEventStorage.Event): String =
            "${event.type}|${event.ts}"

        @SuppressLint("NotifyDataSetChanged")
        fun submitList(newItems: List<JsonlEventStorage.Event>) {
            items.clear()
            items.addAll(newItems)
            // 提交后选择状态失效（外部 load() 触发），清空选择
            if (selectedKeys.isNotEmpty()) {
                selectedKeys.clear()
                onSelectionChange(0)
            }
            notifyDataSetChanged()
        }

        fun toggleSelection(event: JsonlEventStorage.Event) {
            val key = keyOf(event)
            if (selectedKeys.contains(key)) selectedKeys.remove(key)
            else selectedKeys.add(key)
            val pos = items.indexOfFirst { keyOf(it) == key }
            if (pos >= 0) notifyItemChanged(pos)
            onSelectionChange(selectedKeys.size)
        }

        @SuppressLint("NotifyDataSetChanged")
        fun selectAll() {
            if (items.isEmpty()) return
            selectedKeys.clear()
            items.forEach { selectedKeys += keyOf(it) }
            onSelectionChange(selectedKeys.size)
            notifyDataSetChanged()
        }

        @SuppressLint("NotifyDataSetChanged")
        fun clearSelection() {
            if (selectedKeys.isEmpty()) return
            selectedKeys.clear()
            onSelectionChange(0)
            notifyDataSetChanged()
        }

        fun getSelectedCount(): Int = selectedKeys.size

        fun getSelectedEvents(): List<JsonlEventStorage.Event> =
            items.filter { keyOf(it) in selectedKeys }

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): ViewHolder {
            val binding = ItemToolCallEventBinding.inflate(
                LayoutInflater.from(parent.context), parent, false
            )
            return ViewHolder(binding, onClick, onLongClick)
        }

        override fun getItemCount(): Int = items.size

        override fun onBindViewHolder(holder: ViewHolder, position: Int) {
            val event = items[position]
            val selectionMode = selectedKeys.isNotEmpty()
            holder.bind(event, selectionMode, selectedKeys.contains(keyOf(event)))
        }

        class ViewHolder(
            private val binding: ItemToolCallEventBinding,
            private val onItemClick: (JsonlEventStorage.Event) -> Unit,
            private val onItemLongClick: (JsonlEventStorage.Event) -> Unit
        ) : RecyclerView.ViewHolder(binding.root) {

            @SuppressLint("SetTextI18n")
            fun bind(event: JsonlEventStorage.Event, selectionMode: Boolean, selected: Boolean) {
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

                val detail = if (event.type == JsonlEventStorage.EVENT_TOOL_RESULT) {
                    event.data["observationSummary"] as? String ?: ""
                } else {
                    ""
                }
                binding.textDetail.text = detail
                binding.textDetail.visibility = if (detail.isNotBlank()) View.VISIBLE else View.GONE

                // 多选模式 UI
                binding.imageCheckbox.visibility = if (selectionMode) View.VISIBLE else View.GONE
                binding.imageCheckbox.setImageResource(
                    if (selected) R.drawable.ic_checkbox_checked else R.drawable.ic_checkbox_unchecked
                )
                // 选中态视觉强调：加深背景
                binding.itemRoot.alpha = if (selectionMode && !selected) 0.6f else 1.0f

                // 点击查看完整 JSON 载荷 / 多选模式下切换选中；
                // 长按进入多选模式
                itemView.setOnClickListener { onItemClick(event) }
                itemView.setOnLongClickListener {
                    onItemLongClick(event)
                    true
                }
            }
        }
    }
}