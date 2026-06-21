package com.example.chat.ui.chat.files

import android.annotation.SuppressLint
import android.app.Dialog
import android.content.Intent
import android.os.Bundle
import android.view.LayoutInflater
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
import com.example.chat.databinding.ActivityChatFilesBinding
import com.example.chat.databinding.ItemForwardContactBinding
import com.example.chat.infra.file.RoleFileStore
import com.example.chat.core.role.BotRole
import com.example.chat.ui.chat.adapter.AvatarClipHelper
import com.example.chat.ui.chat.ChatActivity
import com.example.chat.ui.common.FilePreviewWebView
import com.example.chat.ui.common.HtmlPreviewHelper
import com.example.chat.ui.components.ModernDialogHelper
import coil.load
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import javax.inject.Inject

/**
 * 聊天文件界面
 *
 * 从 ChatSessionSettingsActivity 进入，仅展示当前角色（roleId）生成的文件：
 * 大模型回复创建的文件（FileTool）和生成的图片（ImageGenerateTool / 自拍）。
 */
@AndroidEntryPoint
class ChatFilesActivity : AppCompatActivity() {

    companion object {
        const val EXTRA_ROLE_ID = "role_id"
        const val EXTRA_ROLE_NAME = "role_name"

        /** 走 [HtmlPreviewHelper] 的文件扩展名（复用 mcpapps config 层） */
        private val HTML_FILE_TYPES = setOf("html", "htm")
    }

    private lateinit var binding: ActivityChatFilesBinding
    private lateinit var adapter: ChatFileAdapter

    @Inject
    lateinit var context: android.content.Context

    @Inject
    lateinit var roleManager: com.example.chat.core.role.RoleManager

    private var roleId: String = RoleFileStore.DEFAULT_ROLE_ID
    private var roleName: String = "当前角色"

    private var allFiles: List<ChatFileInfo> = emptyList()
    private var currentFilter = FileFilter.ALL

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityChatFilesBinding.inflate(layoutInflater)
        setContentView(binding.root)

        roleId = intent.getStringExtra(EXTRA_ROLE_ID).orEmpty().ifBlank { RoleFileStore.DEFAULT_ROLE_ID }
        roleName = intent.getStringExtra(EXTRA_ROLE_NAME).orEmpty().ifBlank { "当前角色" }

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
            title = "「$roleName」的聊天文件"
        }
    }

    private fun setupRecyclerView() {
        adapter = ChatFileAdapter(
            onPreview = { previewFile(it) },
            onShare = { shareFile(it) },
            onDelete = { deleteFile(it) },
            onForward = { forwardFile(it) }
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
                RoleFileStore.listFiles(context.filesDir, roleId)
                    .filter { it.isFile }
                    .map { ChatFileInfo.fromFile(it) }
                    .sortedByDescending { it.lastModified }
            }

            updateStats()
            applyFilter()
        }
    }

    private fun applyFilter() {
        val filtered = when (currentFilter) {
            FileFilter.ALL -> allFiles
            FileFilter.IMAGES -> allFiles.filter { it.category == ChatFileCategory.IMAGE }
            FileFilter.FILES -> allFiles.filter { it.category == ChatFileCategory.FILE }
        }

        adapter.submitList(filtered)

        binding.recyclerFiles.visibility = if (filtered.isNotEmpty()) View.VISIBLE else View.GONE
        binding.textEmptyState.visibility = if (filtered.isEmpty()) View.VISIBLE else View.GONE
    }

    @SuppressLint("SetTextI18n")
    private fun updateStats() {
        val totalCount = allFiles.size
        val totalSize = allFiles.sumOf { it.size }
        binding.textTotalCount.text = "$totalCount 个文件"
        binding.textTotalSize.text = "总大小: ${formatSize(totalSize)}"
    }

    private fun previewFile(item: ChatFileInfo) {
        if (item.category == ChatFileCategory.IMAGE) {
            showImagePreviewDialog(item)
        } else {
            showFilePreviewDialog(item)
        }
    }

    @SuppressLint("SetJavaScriptEnabled")
    private fun showImagePreviewDialog(item: ChatFileInfo) {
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

        // 适配状态栏，避免预览顶部栏与系统状态栏重叠
        applyStatusBarInset(dialog)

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

    private fun showFilePreviewDialog(item: ChatFileInfo) {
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

        // 适配状态栏，避免预览顶部栏与系统状态栏重叠
        applyStatusBarInset(dialog)

        // HTML / HTM 文件：复用 mcpapps config 层（安全 / 性能 / CSP），跳过 preview.html 中转
        if (item.name.substringAfterLast('.', "").lowercase() in HTML_FILE_TYPES) {
            HtmlPreviewHelper.show(this, webView, item.path, item.displayName)
            dialog.window?.setDimAmount(0.85f)
            dialog.show()
            dialog.window?.setLayout(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
            return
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

        FilePreviewWebView.setup(webView) {
            pageReady = true
            injectIfReady()
        }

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

    private fun forwardFile(item: ChatFileInfo) {
        val file = File(item.path)
        if (!file.exists()) return

        showForwardDialog(item, roleManager.listRoles().filter { !it.isOfficialAccount })
    }

    /**
     * 显示转发 BottomSheet 对话框
     */
    private fun showForwardDialog(item: ChatFileInfo, roles: List<BotRole>) {
        val dialog = com.google.android.material.bottomsheet.BottomSheetDialog(this, R.style.ThemeOverlay_Chat_BottomSheet)
        val view = layoutInflater.inflate(R.layout.bottom_sheet_forward, null)
        dialog.setContentView(view)

        val textFileName = view.findViewById<TextView>(R.id.textFileName)
        val recyclerRoles = view.findViewById<androidx.recyclerview.widget.RecyclerView>(R.id.recyclerRoles)
        val textEmptyState = view.findViewById<View>(R.id.textEmptyState)

        textFileName.text = item.displayName

        if (roles.isEmpty()) {
            recyclerRoles.visibility = View.GONE
            textEmptyState.visibility = View.VISIBLE
        } else {
            recyclerRoles.visibility = View.VISIBLE
            textEmptyState.visibility = View.GONE

            recyclerRoles.layoutManager = androidx.recyclerview.widget.LinearLayoutManager(this)
            recyclerRoles.adapter = ForwardContactAdapter(roles) { role ->
                // 跳转到 ChatActivity 并携带转发文件信息
                val intent = Intent(this, ChatActivity::class.java).apply {
                    putExtra(ChatActivity.EXTRA_ROLE_ID, role.id)
                    putExtra(ChatActivity.EXTRA_FORWARD_FILE_PATH, item.path)
                    putExtra(ChatActivity.EXTRA_FORWARD_FILE_NAME, item.displayName)
                    addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                }
                startActivity(intent)
                dialog.dismiss()
            }
        }

        dialog.show()
    }

    private fun shareFile(item: ChatFileInfo) {
        val file = File(item.path)
        if (!file.exists()) return

        val uri = FileProvider.getUriForFile(this, "${packageName}.fileprovider", file)
        val mimeType = when (item.type) {
            ChatFileType.IMAGE -> "image/png"
            ChatFileType.MARKDOWN -> "text/markdown"
            ChatFileType.JSON -> "application/json"
            ChatFileType.CSV -> "text/csv"
            else -> "text/plain"
        }
        val intent = Intent(Intent.ACTION_SEND).apply {
            type = mimeType
            putExtra(Intent.EXTRA_STREAM, uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        startActivity(Intent.createChooser(intent, "分享文件"))
    }

    private fun deleteFile(item: ChatFileInfo) {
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
        val imageCount = allFiles.count { it.category == ChatFileCategory.IMAGE }
        val fileCount = allFiles.count { it.category == ChatFileCategory.FILE }

        ModernDialogHelper.showConfirmDialog(
            context = this,
            title = "清理全部文件",
            message = "将删除「$roleName」的所有聊天文件：\n· $imageCount 张图片\n· $fileCount 个文件\n\n此操作不可撤销。"
        ) {
            lifecycleScope.launch {
                withContext(Dispatchers.IO) {
                    RoleFileStore.clearRole(context.filesDir, roleId)
                }
                loadFiles()
            }
        }
    }

    /**
     * 为文件预览 Dialog 的顶部栏适配系统状态栏高度，
     * 避免全屏 Dialog 顶部栏与系统状态栏重叠。
     */
    @SuppressLint("InternalInsetResource")
    private fun applyStatusBarInset(dialog: Dialog) {
        val topBar = dialog.findViewById<View>(R.id.filePreviewTopBar)
        val statusBarResId = resources.getIdentifier("status_bar_height", "dimen", "android")
        if (statusBarResId > 0) {
            val statusBarHeight = resources.getDimensionPixelSize(statusBarResId)
            topBar.setPadding(
                topBar.paddingLeft,
                statusBarHeight,
                topBar.paddingRight,
                topBar.paddingBottom
            )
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

    /**
     * 文件筛选类型
     */
    private enum class FileFilter {
        ALL, IMAGES, FILES
    }

    /**
     * 转发联系人列表适配器
     */
    private class ForwardContactAdapter(
        private val roles: List<BotRole>,
        private val onClick: (BotRole) -> Unit
    ) : androidx.recyclerview.widget.RecyclerView.Adapter<ForwardContactAdapter.ViewHolder>() {

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): ViewHolder {
            val binding = ItemForwardContactBinding.inflate(
                LayoutInflater.from(parent.context), parent, false
            )
            return ViewHolder(binding)
        }

        override fun onBindViewHolder(holder: ViewHolder, position: Int) {
            holder.bind(roles[position])
        }

        override fun getItemCount() = roles.size

        inner class ViewHolder(
            private val binding: ItemForwardContactBinding
        ) : androidx.recyclerview.widget.RecyclerView.ViewHolder(binding.root) {

            init {
                AvatarClipHelper.applyRoundedRectClip(binding.imageAvatar)
            }

            fun bind(role: BotRole) {
                binding.textRoleName.text = role.name

                val avatarPath = role.avatar
                if (!avatarPath.isNullOrEmpty()) {
                    binding.imageAvatar.load(java.io.File(avatarPath)) {
                        crossfade(true)
                        placeholder(R.drawable.icon)
                        error(R.drawable.icon)
                    }
                } else {
                    binding.imageAvatar.setImageResource(R.drawable.icon)
                }

                binding.root.setOnClickListener { onClick(role) }
            }
        }
    }
}
