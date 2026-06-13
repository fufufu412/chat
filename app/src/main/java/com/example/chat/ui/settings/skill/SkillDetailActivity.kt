package com.example.chat.ui.settings.skill

import android.content.Intent
import android.os.Bundle
import android.view.LayoutInflater
import android.view.MenuItem
import android.view.View
import android.view.ViewGroup
import androidx.appcompat.app.AppCompatActivity
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.example.chat.R
import com.example.chat.core.agent.skill.AgentSkillLoader
import com.example.chat.core.agent.skill.SkillEntry
import com.example.chat.core.agent.skill.SkillMetadata
import com.example.chat.core.agent.tool.ToolRegistry
import com.example.chat.databinding.ActivitySkillDetailBinding
import com.example.chat.databinding.ItemSkillSubfolderCardBinding
import com.example.chat.infra.cli.core.LocalToolProvider
import com.google.gson.GsonBuilder
import dagger.hilt.android.AndroidEntryPoint
import javax.inject.Inject

/**
 * 技能详情界面
 *
 * 显示技能的基本信息、SKILL.md 内容，以及子目录（scripts/references/assets）入口。
 */
@AndroidEntryPoint
class SkillDetailActivity : AppCompatActivity() {

    private lateinit var binding: ActivitySkillDetailBinding

    @Inject
    lateinit var agentSkillLoader: AgentSkillLoader

    @Inject
    lateinit var toolRegistry: ToolRegistry

    private lateinit var entry: SkillEntry

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivitySkillDetailBinding.inflate(layoutInflater)
        setContentView(binding.root)

        val skillDir = intent.getStringExtra(EXTRA_SKILL_DIR)
        if (skillDir == null) {
            finish()
            return
        }

        val loaded = agentSkillLoader.loadSkillEntry(skillDir)
        if (loaded == null) {
            finish()
            return
        }
        entry = loaded

        setupToolbar()
        bindSkillInfo()
        setupSubfolderList()
    }

    private fun setupToolbar() {
        setSupportActionBar(binding.toolbar)
        supportActionBar?.apply {
            setDisplayHomeAsUpEnabled(true)
            setDisplayShowHomeEnabled(true)
            title = entry.metadata.name.ifBlank { entry.skillDir }
        }
    }

    private fun bindSkillInfo() {
        val meta = entry.metadata
        binding.textDomain.text = meta.domain.ifBlank { "unknown" }
        binding.textPriority.text = if (meta.priority > 0) "P${meta.priority}" else ""
        binding.textSkillId.text = entry.skillDir
        val summary = meta.description.ifBlank {
            meta.triggerKeywords.take(5).joinToString("、")
        }
        binding.textSkillDescription.text = summary.ifBlank { "（无描述）" }
        if (meta.triggerKeywords.isNotEmpty()) {
            binding.textKeywords.text = meta.triggerKeywords.joinToString(" · ")
            binding.textKeywords.visibility = View.VISIBLE
        } else {
            binding.textKeywords.visibility = View.GONE
        }
    }

    private fun setupSubfolderList() {
        val items = mutableListOf<SubfolderItem>()

        // SKILL.md 始终在最前面
        items.add(SubfolderItem(
            name = "SKILL.md",
            displayName = "技能说明文档",
            description = "技能的执行规范和参数说明",
            fileCount = 1,
            isFile = true
        ))

        if (entry.scripts.isNotEmpty()) {
            items.add(SubfolderItem("scripts", "脚本", "执行脚本（.py/.sh）", entry.scripts.size, isFile = false))
        }
        if (entry.references.isNotEmpty()) {
            items.add(SubfolderItem("references", "参考文档", "Markdown 参考文档", entry.references.size, isFile = false))
        }
        if (entry.assets.isNotEmpty()) {
            items.add(SubfolderItem("assets", "资源文件", "图片、模板等资源", entry.assets.size, isFile = false))
        }

        val adapter = SubfolderAdapter(items) { item ->
            if (item.isFile) {
                // SKILL.md 直接预览
                showSkillMdPreview()
                return@SubfolderAdapter
            }
            val intent = Intent(this, FolderFilesActivity::class.java).apply {
                putExtra(FolderFilesActivity.EXTRA_SKILL_DIR, entry.skillDir)
                putExtra(FolderFilesActivity.EXTRA_FOLDER_NAME, item.name)
                putExtra(FolderFilesActivity.EXTRA_FOLDER_DISPLAY_NAME, item.displayName)
            }
            startActivity(intent)
        }
        binding.recyclerSubfolders.layoutManager = LinearLayoutManager(this)
        binding.recyclerSubfolders.adapter = adapter
    }

    /**
     * 预览 SKILL.md 内容
     */
    private fun showSkillMdPreview() {
        val base = entry.content.ifBlank { "（无内容）" }
        val tail = buildToolsAppendix()
        val content = if (tail.isBlank()) base else "$base\n\n$tail"
        showContentDialog("SKILL.md", content, isMarkdown = true)
    }

    /**
     * 构造追加在 SKILL.md 末尾的工具详情 Markdown 片段。
     *
     * 使用 [SkillEntry.effectiveAllowedTools] 而非 [SkillMetadata.allowedTools]，
     * 以保证展示的工具列表与 LLM 实际可见的工具池一致（包含基类默认工具如 askUser）。
     */
    private fun buildToolsAppendix(): String {
        val names = entry.effectiveAllowedTools
        if (names.isEmpty()) return ""

        val defsByName = toolRegistry.getAllToolDefinitions().associateBy { it.function.name }
        val localNames = LocalToolProvider.LOCAL_TOOL_NAMES
        val gson = GsonBuilder().setPrettyPrinting().disableHtmlEscaping().create()

        val sb = StringBuilder()
        sb.append("---\n\n")
        sb.append("## 拥有的工具\n\n")
        names.forEach { name ->
            val def = defsByName[name]
            if (def == null) {
                sb.append("### `${name}`\n\n")
                sb.append("> ⚠️ 该工具未注册到当前环境\n\n")
                return@forEach
            }
            val source = if (name in localNames) "local" else "mcp"
            sb.append("### `${def.function.name}`\n\n")
            sb.append("- **来源**: $source\n")
            sb.append("- **描述**: ${def.function.description.ifBlank { "（无描述）" }}\n")
            val params = def.function.parameters
            if (params.isNotEmpty()) {
                sb.append("- **参数**:\n\n")
                sb.append("```json\n")
                sb.append(gson.toJson(params))
                sb.append("\n```\n")
            }
            sb.append("\n")
        }
        return sb.toString().trimEnd()
    }

    /**
     * 全屏显示内容（WebView 渲染 markdown 或代码）
     */
    private fun showContentDialog(fileName: String, content: String, isMarkdown: Boolean) {
        val dialog = android.app.Dialog(this, R.style.FilePreviewDialog)
        dialog.setContentView(R.layout.dialog_file_preview)
        dialog.setCancelable(true)

        val textFileName = dialog.findViewById<android.widget.TextView>(R.id.textPreviewFileName)
        val btnClose = dialog.findViewById<android.widget.ImageButton>(R.id.btnClosePreview)
        val btnRotate = dialog.findViewById<android.widget.ImageButton>(R.id.btnRotateScreen)
        val webView = dialog.findViewById<android.webkit.WebView>(R.id.webViewPreview)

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

        webView.webViewClient = object : android.webkit.WebViewClient() {
            override fun onPageFinished(view: android.webkit.WebView?, url: String?) {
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
            android.view.ViewGroup.LayoutParams.MATCH_PARENT,
            android.view.ViewGroup.LayoutParams.MATCH_PARENT
        )
    }

    override fun onOptionsItemSelected(item: MenuItem): Boolean {
        return when (item.itemId) {
            android.R.id.home -> { finish(); true }
            else -> super.onOptionsItemSelected(item)
        }
    }

    private data class SubfolderItem(
        val name: String,
        val displayName: String,
        val description: String,
        val fileCount: Int,
        val isFile: Boolean = false
    )

    private class SubfolderAdapter(
        private val items: List<SubfolderItem>,
        private val onClick: (SubfolderItem) -> Unit
    ) : RecyclerView.Adapter<SubfolderAdapter.ViewHolder>() {

        class ViewHolder(val binding: ItemSkillSubfolderCardBinding) :
            RecyclerView.ViewHolder(binding.root)

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): ViewHolder {
            val binding = ItemSkillSubfolderCardBinding.inflate(
                LayoutInflater.from(parent.context), parent, false
            )
            return ViewHolder(binding)
        }

        override fun onBindViewHolder(holder: ViewHolder, position: Int) {
            val item = items[position]
            with(holder.binding) {
                textFolderName.text = item.name
                textDisplayName.text = item.displayName
                textDescription.text = item.description
                textFileCount.text = if (item.isFile) "" else "${item.fileCount} 个文件"
                iconItem.setImageResource(
                    if (item.isFile) R.drawable.ic_file_md else R.drawable.ic_folder
                )
                root.setOnClickListener { onClick(item) }
            }
        }

        override fun getItemCount(): Int = items.size
    }

    companion object {
        const val EXTRA_SKILL_DIR = "extra_skill_dir"
    }
}
