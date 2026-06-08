package com.example.chat.ui.settings.tools

import android.app.Dialog
import android.content.Intent
import android.os.Bundle
import android.view.MenuItem
import android.view.View
import android.view.ViewGroup
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.ImageButton
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.FileProvider
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import com.example.chat.R
import com.example.chat.databinding.ActivityToolFilesBinding
import com.example.chat.ui.components.ModernDialogHelper
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import javax.inject.Inject

/**
 * 工具生成文件管理界面
 *
 * 管理 ImageGenerateTool 生成的图片和 FileTool / RolePersonalizerResponse 创建的文件。
 */
@AndroidEntryPoint
class ToolFilesActivity : AppCompatActivity() {

    private lateinit var binding: ActivityToolFilesBinding
    private lateinit var adapter: ToolFileAdapter

    @Inject
    lateinit var context: android.content.Context

    private var allFiles: List<ToolFileInfo> = emptyList()
    private var currentFilter = FileFilter.ALL

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityToolFilesBinding.inflate(layoutInflater)
        setContentView(binding.root)

        setupToolbar()
        setupRecyclerView()
        setupFilterTabs()
        setupListeners()
        loadFiles()
    }

    private fun setupToolbar() {
        setSupportActionBar(binding.toolbar)
        supportActionBar?.apply {
            setDisplayHomeAsUpEnabled(true)
            setDisplayShowHomeEnabled(true)
            title = "工具文件管理"
        }
    }

    private fun setupRecyclerView() {
        adapter = ToolFileAdapter(
            onPreview = { previewFile(it) },
            onShare = { shareFile(it) },
            onDelete = { deleteFile(it) }
        )
        binding.recyclerFiles.layoutManager = LinearLayoutManager(this)
        binding.recyclerFiles.adapter = adapter
    }

    private fun setupFilterTabs() {
        val tabs = listOf(binding.tabAll, binding.tabImages, binding.tabFiles)
        val filters = listOf(FileFilter.ALL, FileFilter.IMAGES, FileFilter.FILES)

        tabs.forEachIndexed { index, tab ->
            tab.setOnClickListener {
                currentFilter = filters[index]
                tabs.forEach { it.setTextColor(getColor(R.color.text_secondary)) }
                tab.setTextColor(getColor(R.color.text_primary))
                applyFilter()
            }
        }
    }

    private fun setupListeners() {
        binding.btnClearAll.setOnClickListener {
            showClearAllDialog()
        }
    }

    private fun loadFiles() {
        lifecycleScope.launch {
            allFiles = withContext(Dispatchers.IO) {
                val files = mutableListOf<ToolFileInfo>()

                // 扫描 filesDir 根目录中的生成图片
                val rootDir = context.filesDir
                rootDir.listFiles()?.forEach { file ->
                    if (file.isFile && (file.name.startsWith("generated_image_") || file.name.startsWith("selfie_"))) {
                        files.add(ToolFileInfo.fromFile(file))
                    }
                }

                // 扫描 created_files 目录
                val createdDir = File(rootDir, "created_files")
                if (createdDir.exists()) {
                    createdDir.listFiles()?.forEach { file ->
                        if (file.isFile) {
                            files.add(ToolFileInfo.fromFile(file))
                        }
                    }
                }

                // 按修改时间倒序
                files.sortedByDescending { it.lastModified }
            }

            updateStats()
            applyFilter()
        }
    }

    private fun applyFilter() {
        val filtered = when (currentFilter) {
            FileFilter.ALL -> allFiles
            FileFilter.IMAGES -> allFiles.filter { it.category == FileCategory.IMAGE }
            FileFilter.FILES -> allFiles.filter { it.category == FileCategory.FILE }
        }

        adapter.submitList(filtered)

        binding.recyclerFiles.visibility = if (filtered.isNotEmpty()) View.VISIBLE else View.GONE
        binding.textEmptyState.visibility = if (filtered.isEmpty()) View.VISIBLE else View.GONE
    }

    private fun updateStats() {
        val totalCount = allFiles.size
        val totalSize = allFiles.sumOf { it.size }
        binding.textTotalCount.text = "$totalCount 个文件"
        binding.textTotalSize.text = "总大小: ${formatSize(totalSize)}"
    }

    private fun previewFile(item: ToolFileInfo) {
        if (item.category == FileCategory.IMAGE) {
            showImagePreviewDialog(item)
        } else {
            showFilePreviewDialog(item)
        }
    }

    private fun showImagePreviewDialog(item: ToolFileInfo) {
        val dialog = Dialog(this, R.style.FilePreviewDialog)
        dialog.setContentView(R.layout.dialog_file_preview)
        dialog.setCancelable(true)

        val textFileName = dialog.findViewById<TextView>(R.id.textPreviewFileName)
        val btnClose = dialog.findViewById<ImageButton>(R.id.btnClosePreview)
        val btnRotate = dialog.findViewById<ImageButton>(R.id.btnRotateScreen)
        val webView = dialog.findViewById<WebView>(R.id.webViewPreview)

        textFileName.text = item.displayName
        btnClose.setOnClickListener { dialog.dismiss() }
        btnRotate.visibility = View.GONE

        webView.settings.apply {
            javaScriptEnabled = true
            allowFileAccess = true
            builtInZoomControls = true
            displayZoomControls = false
        }

        webView.webViewClient = object : WebViewClient() {
            override fun onPageFinished(view: WebView?, url: String?) {
                val escaped = item.path.replace("\\", "/")
                view?.evaluateJavascript(
                    "renderContent(\"<img src='file://$escaped' style='max-width:100%;height:auto;' />\", \"html\")",
                    null
                )
            }
        }
        webView.loadUrl("file:///android_asset/file_preview/preview.html")

        dialog.window?.setDimAmount(0.85f)
        dialog.show()
        dialog.window?.setLayout(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.MATCH_PARENT
        )
    }

    private fun showFilePreviewDialog(item: ToolFileInfo) {
        val file = File(item.path)
        if (!file.exists()) return

        val dialog = Dialog(this, R.style.FilePreviewDialog)
        dialog.setContentView(R.layout.dialog_file_preview)
        dialog.setCancelable(true)

        val textFileName = dialog.findViewById<TextView>(R.id.textPreviewFileName)
        val btnClose = dialog.findViewById<ImageButton>(R.id.btnClosePreview)
        val btnRotate = dialog.findViewById<ImageButton>(R.id.btnRotateScreen)
        val webView = dialog.findViewById<WebView>(R.id.webViewPreview)

        textFileName.text = item.displayName
        btnClose.setOnClickListener { dialog.dismiss() }
        btnRotate.visibility = View.GONE

        webView.settings.apply {
            javaScriptEnabled = true
            allowFileAccess = true
            defaultTextEncodingName = "UTF-8"
            setSupportZoom(true)
            builtInZoomControls = true
            displayZoomControls = false
        }

        var pageReady = false
        var parsedContent: String? = null

        fun injectIfReady() {
            val text = parsedContent ?: return
            if (!pageReady) return
            val escaped = text
                .replace("\\", "\\\\")
                .replace("\"", "\\\"")
                .replace("\n", "\\n")
                .replace("\r", "\\r")
                .replace("\t", "\\t")
            val ext = item.name.substringAfterLast('.', "").lowercase()
            webView.evaluateJavascript("renderContent(\"$escaped\", \"$ext\")", null)
        }

        webView.webViewClient = object : WebViewClient() {
            override fun onPageFinished(view: WebView?, url: String?) {
                pageReady = true
                injectIfReady()
            }
        }
        webView.loadUrl("file:///android_asset/file_preview/preview.html")

        lifecycleScope.launch {
            parsedContent = try {
                file.readText(Charsets.UTF_8)
            } catch (e: Exception) {
                "文件解析失败：${e.message}"
            }
            injectIfReady()
        }

        dialog.window?.setDimAmount(0.85f)
        dialog.show()
        dialog.window?.setLayout(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.MATCH_PARENT
        )
    }

    private fun shareFile(item: ToolFileInfo) {
        val file = File(item.path)
        if (!file.exists()) return

        val uri = FileProvider.getUriForFile(this, "${packageName}.fileprovider", file)
        val mimeType = when (item.type) {
            FileType.IMAGE -> "image/png"
            FileType.MARKDOWN -> "text/markdown"
            FileType.JSON -> "application/json"
            FileType.CSV -> "text/csv"
            else -> "text/plain"
        }
        val intent = Intent(Intent.ACTION_SEND).apply {
            type = mimeType
            putExtra(Intent.EXTRA_STREAM, uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        startActivity(Intent.createChooser(intent, "分享文件"))
    }

    private fun deleteFile(item: ToolFileInfo) {
        ModernDialogHelper.showConfirmDialog(
            context = this,
            title = "删除文件",
            message = "确定要删除 ${item.displayName} 吗？"
        ) {
            lifecycleScope.launch {
                val deleted = withContext(Dispatchers.IO) {
                    File(item.path).delete()
                }
                if (deleted) {
                    loadFiles()
                }
            }
        }
    }

    private fun showClearAllDialog() {
        val imageCount = allFiles.count { it.category == FileCategory.IMAGE }
        val fileCount = allFiles.count { it.category == FileCategory.FILE }

        ModernDialogHelper.showConfirmDialog(
            context = this,
            title = "清理全部文件",
            message = "将删除所有工具生成的文件：\n· $imageCount 张图片\n· $fileCount 个文件\n\n此操作不可撤销。"
        ) {
            lifecycleScope.launch {
                withContext(Dispatchers.IO) {
                    allFiles.forEach { File(it.path).delete() }
                }
                loadFiles()
            }
        }
    }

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
}

/**
 * 文件筛选类型
 */
private enum class FileFilter {
    ALL, IMAGES, FILES
}
