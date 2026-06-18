package com.example.chat.ui.settings.skill

import android.app.Dialog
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
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.example.chat.R
import com.example.chat.core.agent.skill.AgentSkillLoader
import com.example.chat.core.agent.skill.SkillEntry
import com.example.chat.databinding.ActivityFolderFilesBinding
import com.example.chat.databinding.ItemFileListBinding
import dagger.hilt.android.AndroidEntryPoint
import javax.inject.Inject

/**
 * 技能子目录文件列表界面
 *
 * 显示指定子目录（scripts/references/assets）下的所有文件，点击文件可在 WebView 中预览。
 */
@AndroidEntryPoint
class FolderFilesActivity : AppCompatActivity() {

    private lateinit var binding: ActivityFolderFilesBinding

    @Inject
    lateinit var agentSkillLoader: AgentSkillLoader

    private lateinit var entry: SkillEntry
    private lateinit var folderName: String
    private lateinit var files: List<String>

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityFolderFilesBinding.inflate(layoutInflater)
        setContentView(binding.root)

        val skillDir = intent.getStringExtra(EXTRA_SKILL_DIR)
        folderName = intent.getStringExtra(EXTRA_FOLDER_NAME) ?: ""
        val displayName = intent.getStringExtra(EXTRA_FOLDER_DISPLAY_NAME) ?: folderName

        if (skillDir == null || folderName.isEmpty()) {
            finish()
            return
        }

        val loaded = agentSkillLoader.loadSkillEntry(skillDir)
        if (loaded == null) {
            finish()
            return
        }
        entry = loaded

        files = when (folderName) {
            "scripts" -> entry.scripts
            "references" -> entry.references
            "assets" -> entry.assets
            else -> emptyList()
        }

        setupToolbar("$displayName (${files.size})")
        setupFileList()
    }

    private fun setupToolbar(title: String) {
        setSupportActionBar(binding.toolbar)
        supportActionBar?.apply {
            setDisplayHomeAsUpEnabled(true)
            setDisplayShowHomeEnabled(true)
            this.title = title
            subtitle = entry.skillDir
        }
    }

    private fun setupFileList() {
        if (files.isEmpty()) {
            binding.textEmpty.visibility = View.VISIBLE
            binding.recyclerFiles.visibility = View.GONE
            return
        }
        binding.textEmpty.visibility = View.GONE
        binding.recyclerFiles.visibility = View.VISIBLE

        val adapter = FileAdapter(files) { fileName ->
            showFilePreview(fileName)
        }
        binding.recyclerFiles.layoutManager = LinearLayoutManager(this)
        binding.recyclerFiles.adapter = adapter
    }

    private fun showFilePreview(fileName: String) {
        val relativePath = "$folderName/$fileName"
        val content = agentSkillLoader.loadSkillResource(entry.skillDir, relativePath) ?: return
        val isMarkdown = fileName.endsWith(".md")
        showContentDialog(fileName, content, isMarkdown)
    }

    private fun showContentDialog(fileName: String, content: String, isMarkdown: Boolean) {
        val dialog = Dialog(this, R.style.FilePreviewDialog)
        dialog.setContentView(R.layout.dialog_file_preview)
        dialog.setCancelable(true)

        val textFileName = dialog.findViewById<TextView>(R.id.textPreviewFileName)
        val btnClose = dialog.findViewById<ImageButton>(R.id.btnClosePreview)
        val btnRotate = dialog.findViewById<ImageButton>(R.id.btnRotateScreen)
        val webView = dialog.findViewById<WebView>(R.id.webViewPreview)

        textFileName.text = fileName
        btnClose.setOnClickListener { dialog.dismiss() }
        btnRotate.visibility = View.GONE

        val topBar = dialog.findViewById<android.widget.LinearLayout>(R.id.filePreviewTopBar)
        val statusBarResId = resources.getIdentifier("status_bar_height", "dimen", "android")
        if (statusBarResId > 0) {
            val statusBarHeight = resources.getDimensionPixelSize(statusBarResId)
            topBar.setPadding(topBar.paddingLeft, statusBarHeight, topBar.paddingRight, topBar.paddingBottom)
        }

        webView.settings.apply {
            javaScriptEnabled = true
            allowFileAccess = true
            // 允许 file:// 页面中的 JS 访问 file:// 资源(assets 中的 marked.min.js / highlight.min.js)
            allowFileAccessFromFileURLs = true
            allowUniversalAccessFromFileURLs = true
            defaultTextEncodingName = "UTF-8"
            setSupportZoom(true)
            builtInZoomControls = true
            displayZoomControls = false
        }

        var pageReady = false
        var contentReady = false
        val mode = if (isMarkdown) "md" else "code"

        fun injectIfReady() {
            if (!pageReady || !contentReady) return
            val escaped = content
                .replace("\\", "\\\\")
                .replace("\"", "\\\"")
                .replace("\n", "\\n")
                .replace("\r", "\\r")
                .replace("\t", "\\t")
            webView.evaluateJavascript("renderContent(\"$escaped\", \"$mode\")", null)
        }

        webView.webViewClient = object : WebViewClient() {
            override fun onPageFinished(view: WebView?, url: String?) {
                pageReady = true
                injectIfReady()
            }
        }
        webView.loadUrl("file:///android_asset/file_preview/preview.html")
        contentReady = true
        injectIfReady()

        dialog.window?.setDimAmount(0.85f)
        dialog.show()
        dialog.window?.setLayout(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.MATCH_PARENT
        )
    }

    override fun onOptionsItemSelected(item: MenuItem): Boolean {
        return when (item.itemId) {
            android.R.id.home -> { finish(); true }
            else -> super.onOptionsItemSelected(item)
        }
    }

    private class FileAdapter(
        private val files: List<String>,
        private val onClick: (String) -> Unit
    ) : RecyclerView.Adapter<FileAdapter.ViewHolder>() {

        class ViewHolder(val binding: ItemFileListBinding) :
            RecyclerView.ViewHolder(binding.root)

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): ViewHolder {
            val binding = ItemFileListBinding.inflate(
                LayoutInflater.from(parent.context), parent, false
            )
            return ViewHolder(binding)
        }

        override fun onBindViewHolder(holder: ViewHolder, position: Int) {
            val fileName = files[position]
            with(holder.binding) {
                textFileName.text = fileName
                iconFile.setImageResource(getFileIcon(detectSkillFileType(fileName)))
                root.setOnClickListener { onClick(fileName) }
            }
        }

        override fun getItemCount(): Int = files.size

        private fun getFileIcon(type: SkillFileType): Int = when (type) {
            SkillFileType.SKILL_MD -> R.drawable.ic_file_md
            SkillFileType.SCRIPT -> R.drawable.ic_file_code
            SkillFileType.MARKDOWN -> R.drawable.ic_file_md
            SkillFileType.TEXT -> R.drawable.ic_file_txt
            SkillFileType.JSON -> R.drawable.ic_file_json
            SkillFileType.IMAGE -> R.drawable.ic_image
            SkillFileType.OTHER -> R.drawable.ic_file
        }
    }

    companion object {
        const val EXTRA_SKILL_DIR = "extra_skill_dir"
        const val EXTRA_FOLDER_NAME = "extra_folder_name"
        const val EXTRA_FOLDER_DISPLAY_NAME = "extra_folder_display_name"
    }
}
