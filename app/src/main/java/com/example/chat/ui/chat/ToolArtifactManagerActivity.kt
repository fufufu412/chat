package com.example.chat.ui.chat

import android.annotation.SuppressLint
import android.os.Bundle
import android.text.format.DateFormat
import android.view.LayoutInflater
import android.view.MenuItem
import android.view.View
import android.view.ViewGroup
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.example.chat.R
import com.example.chat.core.agent.artifact.ToolArtifactStore
import com.example.chat.databinding.ActivityToolArtifactManagerBinding
import com.example.chat.databinding.ItemToolArtifactBinding
import com.example.chat.ui.common.ToastTop
import com.example.chat.ui.components.ModernDialogHelper
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.Date
import javax.inject.Inject

/**
 * 工具执行落盘产物管理器
 *
 * scripts-output 目录当前是全局的（不分 role），按 mtime 倒序展示所有产物。
 * 用户可：
 * - 单条删除
 * - 按 kind 过滤（脚本产物 / tool 截断产物 / 其他）
 * - 一键清空
 *
 * 预览：复用 HtmlPreviewHelper / WebView 渲染 JSON / TXT 内容。
 */
@AndroidEntryPoint
class ToolArtifactManagerActivity : AppCompatActivity() {

    @Inject lateinit var artifactStore: ToolArtifactStore

    private lateinit var binding: ActivityToolArtifactManagerBinding
    private lateinit var adapter: ArtifactAdapter

    private var allItems: List<ToolArtifactStore.ArtifactInfo> = emptyList()
    private var currentKind: ToolArtifactStore.ArtifactInfo.Kind = ToolArtifactStore.ArtifactInfo.Kind.SCRIPT

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityToolArtifactManagerBinding.inflate(layoutInflater)
        setContentView(binding.root)

        setupToolbar()
        setupRecycler()
        setupFilterTabs()
        binding.btnClearAll.setOnClickListener { showClearAllDialog() }
        load()
    }

    override fun onResume() {
        super.onResume()
        load()
    }

    private fun setupToolbar() {
        setSupportActionBar(binding.toolbar)
        supportActionBar?.apply {
            setDisplayHomeAsUpEnabled(true)
            setDisplayShowHomeEnabled(true)
            title = "工具执行产物管理"
        }
    }

    private fun setupRecycler() {
        adapter = ArtifactAdapter(
            onPreview = { previewArtifact(it) },
            onDelete = { deleteArtifact(it) }
        )
        binding.recyclerArtifacts.layoutManager = LinearLayoutManager(this)
        binding.recyclerArtifacts.adapter = adapter
    }

    private fun setupFilterTabs() {
        binding.tabScripts.setOnClickListener {
            currentKind = ToolArtifactStore.ArtifactInfo.Kind.SCRIPT
            applyFilter()
            highlightTab(binding.tabScripts)
        }
        binding.tabTools.setOnClickListener {
            currentKind = ToolArtifactStore.ArtifactInfo.Kind.TOOL
            applyFilter()
            highlightTab(binding.tabTools)
        }
        binding.tabOther.setOnClickListener {
            currentKind = ToolArtifactStore.ArtifactInfo.Kind.OTHER
            applyFilter()
            highlightTab(binding.tabOther)
        }
        highlightTab(binding.tabScripts)
    }

    private fun highlightTab(selected: android.widget.TextView) {
        val all = listOf(binding.tabScripts, binding.tabTools, binding.tabOther)
        all.forEach {
            it.setTextColor(
                if (it === selected) getColor(R.color.text_primary)
                else getColor(R.color.text_secondary)
            )
        }
    }

    private fun load() {
        lifecycleScope.launch {
            val (items, stats) = withContext(Dispatchers.IO) {
                artifactStore.listAll() to artifactStore.stats()
            }
            allItems = items
            applyFilter()
            binding.textStats.text = "${stats.count} 个文件 · 总大小 ${formatSize(stats.totalSizeBytes)}"
        }
    }

    private fun applyFilter() {
        val filtered = allItems.filter { it.kind == currentKind }
        adapter.submitList(filtered)
        binding.recyclerArtifacts.visibility = if (filtered.isNotEmpty()) View.VISIBLE else View.GONE
        binding.textEmpty.visibility = if (filtered.isEmpty()) View.VISIBLE else View.GONE
    }

    private fun previewArtifact(item: ToolArtifactStore.ArtifactInfo) {
        // 统一通过 FilePreviewRouter 走 AndroidDocViewer 渲染
        com.example.chat.infra.file.FilePreviewRouter.previewFile(this, item.file.absolutePath, item.name)
    }

    private fun deleteArtifact(item: ToolArtifactStore.ArtifactInfo) {
        ModernDialogHelper.showConfirmDialog(
            context = this,
            title = "删除产物",
            message = "确定要删除 ${item.name} 吗？\n\n如需在 LLM 上下文中继续引用此产物，请勿删除。"
        ) {
            lifecycleScope.launch {
                val ok = withContext(Dispatchers.IO) { artifactStore.delete(item.name) }
                if (ok) {
                    ToastTop.show(binding.root, "已删除")
                    load()
                } else {
                    ToastTop.show(binding.root, "删除失败")
                }
            }
        }
    }

    private fun showClearAllDialog() {
        if (allItems.isEmpty()) {
            ToastTop.show(binding.root, "当前没有产物")
            return
        }
        ModernDialogHelper.showConfirmDialog(
            context = this,
            title = "清空所有产物",
            message = "将删除全部 ${allItems.size} 个产物文件。\n\nLLM 上下文中如仍有引用会失效。\n此操作不可撤销。"
        ) {
            lifecycleScope.launch {
                val deleted = withContext(Dispatchers.IO) { artifactStore.clearAll() }
                ToastTop.show(binding.root, "已删除 $deleted 个文件")
                load()
            }
        }
    }

    @SuppressLint("DefaultLocale")
    private fun formatSize(bytes: Long): String = when {
        bytes < 1024 -> "$bytes B"
        bytes < 1024 * 1024 -> "${bytes / 1024} KB"
        bytes < 1024 * 1024 * 1024 -> String.format("%.1f MB", bytes / (1024.0 * 1024.0))
        else -> String.format("%.2f GB", bytes / (1024.0 * 1024.0 * 1024.0))
    }

    override fun onOptionsItemSelected(item: MenuItem): Boolean {
        return when (item.itemId) {
            android.R.id.home -> { finish(); true }
            else -> super.onOptionsItemSelected(item)
        }
    }

    private class ArtifactAdapter(
        private val onPreview: (ToolArtifactStore.ArtifactInfo) -> Unit,
        private val onDelete: (ToolArtifactStore.ArtifactInfo) -> Unit
    ) : RecyclerView.Adapter<ArtifactAdapter.ViewHolder>() {

        private val items = mutableListOf<ToolArtifactStore.ArtifactInfo>()

        fun submitList(newItems: List<ToolArtifactStore.ArtifactInfo>) {
            items.clear()
            items.addAll(newItems)
            notifyDataSetChanged()
        }

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): ViewHolder {
            val binding = ItemToolArtifactBinding.inflate(
                LayoutInflater.from(parent.context), parent, false
            )
            return ViewHolder(binding)
        }

        override fun getItemCount(): Int = items.size

        override fun onBindViewHolder(holder: ViewHolder, position: Int) {
            holder.bind(items[position])
            holder.itemView.setOnClickListener { onPreview(items[position]) }
            holder.itemView.setOnLongClickListener {
                onDelete(items[position])
                true
            }
        }

        class ViewHolder(
            private val binding: ItemToolArtifactBinding
        ) : RecyclerView.ViewHolder(binding.root) {

            @SuppressLint("SetTextI18n")
            fun bind(item: ToolArtifactStore.ArtifactInfo) {
                binding.textName.text = item.name
                binding.textSource.text = "${kindLabel(item.kind)} · ${item.sourceId.ifBlank { "(未知)" }}"
                binding.textSize.text = formatSize(item.sizeBytes)
                binding.textTime.text = DateFormat.format(
                    "MM-dd HH:mm", Date(item.lastModifiedMs)
                )
            }

            @SuppressLint("DefaultLocale")
            private fun formatSize(bytes: Long): String = when {
                bytes < 1024 -> "$bytes B"
                bytes < 1024 * 1024 -> "${bytes / 1024} KB"
                else -> String.format("%.1f MB", bytes / (1024.0 * 1024.0))
            }

            private fun kindLabel(kind: ToolArtifactStore.ArtifactInfo.Kind): String = when (kind) {
                ToolArtifactStore.ArtifactInfo.Kind.SCRIPT -> "脚本"
                ToolArtifactStore.ArtifactInfo.Kind.TOOL -> "工具"
                ToolArtifactStore.ArtifactInfo.Kind.OTHER -> "其他"
            }
        }
    }
}
