package com.example.chat.ui.settings.skill

import android.app.Dialog
import android.os.Bundle
import android.view.MenuItem
import android.view.View
import android.view.ViewGroup
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.ImageButton
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.recyclerview.widget.LinearLayoutManager
import com.example.chat.R
import com.example.chat.core.agent.skill.AgentSkillLoader
import com.example.chat.core.agent.skill.McpSkillGenerator
import com.example.chat.core.agent.skill.SkillEntry
import com.example.chat.core.protocol.MCPManager
import com.example.chat.databinding.ActivitySkillsBinding
import com.example.chat.infra.cli.core.LocalToolProvider
import com.google.gson.Gson
import dagger.hilt.android.AndroidEntryPoint
import javax.inject.Inject

/**
 * 技能查看界面
 *
 * 展示所有静态（assets/skills/）和动态（MCP 等运行时生成）的 Skill，
 * 支持按类型筛选，点击查看完整内容。
 */
@AndroidEntryPoint
class SkillsActivity : AppCompatActivity() {

    private lateinit var binding: ActivitySkillsBinding
    private lateinit var adapter: SkillAdapter

    @Inject
    lateinit var agentSkillLoader: AgentSkillLoader

    @Inject
    lateinit var mcpSkillGenerator: McpSkillGenerator

    @Inject
    lateinit var mcpManager: MCPManager

    private var allItems: List<SkillItem> = emptyList()
    private var currentFilter = SkillFilter.ALL

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivitySkillsBinding.inflate(layoutInflater)
        setContentView(binding.root)

        setupToolbar()
        setupRecyclerView()
        setupFilterTabs()
        loadSkills()
    }

    private fun setupToolbar() {
        setSupportActionBar(binding.toolbar)
        supportActionBar?.apply {
            setDisplayHomeAsUpEnabled(true)
            setDisplayShowHomeEnabled(true)
            title = "技能管理"
        }
    }

    private fun setupRecyclerView() {
        adapter = SkillAdapter { entry -> showSkillContentDialog(entry) }
        binding.recyclerSkills.layoutManager = LinearLayoutManager(this)
        binding.recyclerSkills.adapter = adapter
    }

    private fun setupFilterTabs() {
        val tabs = listOf(binding.tabAll, binding.tabStatic, binding.tabDynamic)
        val filters = listOf(SkillFilter.ALL, SkillFilter.STATIC, SkillFilter.DYNAMIC)

        tabs.forEachIndexed { index, tab ->
            tab.setOnClickListener {
                currentFilter = filters[index]
                tabs.forEach { it.setTextColor(getColor(R.color.text_secondary)) }
                tab.setTextColor(getColor(R.color.text_primary))
                // 切换到动态 tab 时，主动刷新 MCP skill 列表
                if (currentFilter == SkillFilter.DYNAMIC) {
                    refreshMcpSkills()
                }
                applyFilter()
            }
        }
    }

    private fun loadSkills() {
        val dynamicIds = agentSkillLoader.getDynamicIds()
        val entries = agentSkillLoader.loadAllSkillEntries()
            .filter { it.metadata.domain != "system" }

        allItems = entries.map { entry ->
            SkillItem(
                entry = entry,
                isDynamic = entry.skillDir in dynamicIds
            )
        }

        updateStats()
        applyFilter()
    }

    /**
     * 刷新 MCP 动态 skill 列表
     *
     * McpSkillGenerator 会在 OrchestratorAgent 编排时自动刷新，
     * 但进入此页面时可能尚未触发，所以主动调用一次。
     */
    private fun refreshMcpSkills() {
        mcpSkillGenerator.refreshMcpSkills()
        loadSkills()
    }

    private fun applyFilter() {
        val filtered = when (currentFilter) {
            SkillFilter.ALL -> allItems
            SkillFilter.STATIC -> allItems.filter { !it.isDynamic }
            SkillFilter.DYNAMIC -> allItems.filter { it.isDynamic }
        }

        adapter.submitList(filtered)

        binding.recyclerSkills.visibility = if (filtered.isNotEmpty()) android.view.View.VISIBLE else android.view.View.GONE
        binding.textEmptyState.visibility = if (filtered.isEmpty()) android.view.View.VISIBLE else android.view.View.GONE
    }

    private fun updateStats() {
        val totalCount = allItems.size
        val staticCount = allItems.count { !it.isDynamic }
        val dynamicCount = allItems.count { it.isDynamic }
        binding.textTotalCount.text = "$totalCount 个技能"
        binding.textStatsDetail.text = "静态: $staticCount · 动态: $dynamicCount"
    }

    /**
     * 全屏显示技能内容（WebView 渲染 markdown，复用文件预览模板）
     */
    private fun showSkillContentDialog(entry: SkillEntry) {
        val meta = entry.metadata
        val dialog = Dialog(this, R.style.FilePreviewDialog)
        dialog.setContentView(R.layout.dialog_file_preview)
        dialog.setCancelable(true)

        // 标题 + 关闭
        val textFileName = dialog.findViewById<TextView>(R.id.textPreviewFileName)
        val btnClose = dialog.findViewById<ImageButton>(R.id.btnClosePreview)
        val btnRotate = dialog.findViewById<ImageButton>(R.id.btnRotateScreen)
        val webView = dialog.findViewById<WebView>(R.id.webViewPreview)

        textFileName.text = meta.name.ifBlank { entry.skillDir }
        btnClose.setOnClickListener { dialog.dismiss() }
        btnRotate.visibility = View.GONE

        // 状态栏高度 padding，避免顶部栏与系统状态栏重叠
        val topBar = dialog.findViewById<android.widget.LinearLayout>(R.id.filePreviewTopBar)
        val statusBarResId = resources.getIdentifier("status_bar_height", "dimen", "android")
        if (statusBarResId > 0) {
            val statusBarHeight = resources.getDimensionPixelSize(statusBarResId)
            topBar.setPadding(topBar.paddingLeft, statusBarHeight, topBar.paddingRight, topBar.paddingBottom)
        }

        // WebView 配置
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
        val rawContent = buildRawContentWithTools(entry)

        fun injectIfReady() {
            if (!pageReady || !contentReady) return
            val escaped = rawContent
                .replace("\\", "\\\\")
                .replace("\"", "\\\"")
                .replace("\n", "\\n")
                .replace("\r", "\\r")
                .replace("\t", "\\t")
            webView.evaluateJavascript("renderContent(\"$escaped\", \"md\")", null)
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

    /**
     * 拼接 skill 正文 + 工具详情的完整 markdown
     */
    private fun buildRawContentWithTools(entry: SkillEntry): String {
        val toolNames = entry.metadata.allowedTools
        if (toolNames.isEmpty()) return entry.content

        val sb = StringBuilder(entry.content)
        sb.appendLine()
        sb.appendLine()
        sb.appendLine("## 可用工具详情")
        sb.appendLine()

        for (name in toolNames) {
            // 优先查本地工具，再查 MCP 工具
            val localTool = LocalToolProvider.getToolByName(name)
            if (localTool != null) {
                sb.appendLine("### ${localTool.function.name}")
                sb.appendLine(localTool.function.description)
                appendParamsFromMap(sb, localTool.function.parameters)
                sb.appendLine()
                continue
            }

            val mcpTool = mcpManager.getToolByName(name)
            if (mcpTool != null) {
                sb.appendLine("### ${mcpTool.name}")
                sb.appendLine(mcpTool.description)
                appendParamsFromSchema(sb, mcpTool.inputSchema)
                sb.appendLine()
                continue
            }

            // 找不到定义，只列名称
            sb.appendLine("### $name")
            sb.appendLine("（未找到工具定义）")
            sb.appendLine()
        }

        return sb.toString()
    }

    /**
     * 从 ToolDefinition 的 parameters Map 提取参数信息
     */
    @Suppress("UNCHECKED_CAST")
    private fun appendParamsFromMap(sb: StringBuilder, parameters: Map<String, Any>) {
        val properties = parameters["properties"] as? Map<*, *> ?: return
        if (properties.isEmpty()) return
        val required = (parameters["required"] as? List<*>)?.toSet() ?: emptySet()

        sb.appendLine()
        sb.appendLine("**参数：**")
        sb.appendLine()
        sb.appendLine("| 参数名 | 类型 | 必填 | 描述 |")
        sb.appendLine("| --- | --- | --- | --- |")

        for ((key, value) in properties) {
            val prop = value as? Map<*, *> ?: continue
            val type = prop["type"]?.toString() ?: "any"
            val desc = prop["description"]?.toString() ?: ""
            val tag = if (required.contains(key)) "是" else "否"
            sb.appendLine("| $key | $type | $tag | $desc |")
        }
    }

    /**
     * 从 MCPTool 的 inputSchema JsonObject 提取参数信息
     */
    private fun appendParamsFromSchema(sb: StringBuilder, schema: com.google.gson.JsonObject) {
        val properties = schema.getAsJsonObject("properties") ?: return
        if (properties.size() == 0) return
        val required = schema.getAsJsonArray("required")
            ?.map { it.asString }?.toSet() ?: emptySet()

        sb.appendLine()
        sb.appendLine("**参数：**")
        sb.appendLine()
        sb.appendLine("| 参数名 | 类型 | 必填 | 描述 |")
        sb.appendLine("| --- | --- | --- | --- |")

        for ((key, element) in properties.entrySet()) {
            val prop = element as? com.google.gson.JsonObject ?: continue
            val type = prop.get("type")?.asString ?: "any"
            val desc = prop.get("description")?.asString ?: ""
            val tag = if (key in required) "是" else "否"
            sb.appendLine("| $key | $type | $tag | $desc |")
        }
    }

    override fun onOptionsItemSelected(item: MenuItem): Boolean {
        return when (item.itemId) {
            android.R.id.home -> { finish(); true }
            else -> super.onOptionsItemSelected(item)
        }
    }
}

/**
 * 技能筛选类型
 */
private enum class SkillFilter {
    ALL, STATIC, DYNAMIC
}
