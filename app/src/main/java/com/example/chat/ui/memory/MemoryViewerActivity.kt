package com.example.chat.ui.memory

import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.text.InputType
import android.view.LayoutInflater
import android.view.MenuItem
import android.view.View
import android.view.animation.AnimationUtils
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import com.example.chat.R
import com.example.chat.core.memory.file.AgentMemoryFile
import com.example.chat.core.memory.file.AgentMemoryRepository
import com.example.chat.databinding.ActivityMemoryViewerBinding
import com.example.chat.databinding.DialogModernPlainInputBinding
import com.example.chat.infra.file.RoleFileStore
import com.example.chat.ui.common.ToastTop
import com.example.chat.ui.components.ModernDialogHelper
import com.google.android.material.bottomsheet.BottomSheetDialog
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import javax.inject.Inject

/**
 * 长期记忆查看器
 *
 * 双 Tab 设计：
 * - 预览（WebView 渲染 markdown）
 * - 编辑（双层 RecyclerView：段落 → bullet）
 *
 * 用户永远不直接编辑 MD 文本，所有操作通过 Repository 段落级 API，
 * 保证 MD 格式不被破坏（H2 标题、日期前缀、frontmatter 全部由代码生成）。
 *
 * 缓存一致性：
 * - 每次 onResume 调用 repo.load() 走缓存（命中即用，miss 自动回填）
 * - 写操作通过 Repository 的 mutex + cache 双写保证
 */
@AndroidEntryPoint
class MemoryViewerActivity : AppCompatActivity() {

    companion object {
        const val EXTRA_ROLE_ID = "role_id"
        const val EXTRA_ROLE_NAME = "role_name"

        private val DATE_FORMAT = SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.getDefault())

        // 骨架淡出动画时长 / 兜底强制隐藏时长
        private const val SKELETON_FADE_MS = 220L
        private const val SKELETON_FALLBACK_MS = 2000L
    }

    @Inject lateinit var repository: AgentMemoryRepository

    private lateinit var binding: ActivityMemoryViewerBinding
    private lateinit var sectionAdapter: MemorySectionAdapter

    private var roleId: String = RoleFileStore.DEFAULT_ROLE_ID
    private var roleName: String = "当前角色"

    private var currentFile: AgentMemoryFile? = null
    private var isPreviewTab: Boolean = true
    private var webViewReady: Boolean = false
    private var pendingMarkdown: String? = null
    private var loadingOverlayHidden: Boolean = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityMemoryViewerBinding.inflate(layoutInflater)
        setContentView(binding.root)

        roleId = intent.getStringExtra(EXTRA_ROLE_ID).orEmpty().ifBlank { RoleFileStore.DEFAULT_ROLE_ID }
        roleName = intent.getStringExtra(EXTRA_ROLE_NAME).orEmpty().ifBlank { "当前角色" }

        setupToolbar()
        setupWebView()
        setupRecycler()
        setupTabs()
        setupListeners()
        // 与 ChatActivity 进入聊天界面逻辑一致：全屏骨架加载占位
        startSkeletonAnimation()
        // 兜底：异常路径下也强制隐藏骨架，避免永久显示
        binding.root.postDelayed({ tryHideLoadingOverlay() }, SKELETON_FALLBACK_MS)
    }

    override fun onResume() {
        super.onResume()
        loadAndRender()
    }

    private fun setupToolbar() {
        setSupportActionBar(binding.toolbar)
        supportActionBar?.apply {
            setDisplayHomeAsUpEnabled(true)
            setDisplayShowHomeEnabled(true)
            title = "「$roleName」的长期记忆"
        }
    }

    @SuppressLint("SetJavaScriptEnabled")
    private fun setupWebView() {
        val webView = binding.webViewPreview
        webView.settings.apply {
            javaScriptEnabled = true
            allowFileAccess = true
            defaultTextEncodingName = "UTF-8"
            setSupportZoom(false)
            builtInZoomControls = false
        }
        webView.webViewClient = object : WebViewClient() {
            override fun onPageFinished(view: WebView?, url: String?) {
                webViewReady = true
                injectMarkdownIfReady()
                // WebView preview.html 已就绪，若 markdown 也已准备好则可隐藏骨架
                tryHideLoadingOverlay()
            }
        }
        webView.loadUrl("file:///android_asset/file_preview/preview.html")
    }

    private fun setupRecycler() {
        sectionAdapter = MemorySectionAdapter(
            onDeleteSection = { heading ->
                confirmDeleteSection(heading)
            },
            onAddBullet = { heading ->
                showBulletEditor(heading, null, "")
            },
            onEditBullet = { heading, idx, text ->
                showBulletEditor(heading, idx, text)
            },
            onDeleteBullet = { heading, idx ->
                confirmDeleteBullet(heading, idx)
            }
        )
        binding.recyclerSections.layoutManager = LinearLayoutManager(this)
        binding.recyclerSections.adapter = sectionAdapter
    }

    private fun setupTabs() {
        binding.tabPreview.setOnClickListener { switchTab(true) }
        binding.tabEdit.setOnClickListener { switchTab(false) }
    }

    private fun setupListeners() {
        binding.btnAddSection.setOnClickListener { showAddSectionDialog() }
        binding.btnClearAll.setOnClickListener { confirmClearAll() }
    }

    private fun switchTab(preview: Boolean) {
        isPreviewTab = preview
        if (preview) {
            binding.tabPreview.setTextColor(getColor(R.color.text_primary))
            binding.tabPreview.setTypeface(null, android.graphics.Typeface.BOLD)
            binding.tabEdit.setTextColor(getColor(R.color.text_secondary))
            binding.tabEdit.setTypeface(null, android.graphics.Typeface.NORMAL)
            binding.webViewPreview.visibility = View.VISIBLE
            binding.recyclerSections.visibility = View.GONE
            binding.btnAddSection.visibility = View.GONE
            updateEmptyState(currentFile)
        } else {
            binding.tabEdit.setTextColor(getColor(R.color.text_primary))
            binding.tabEdit.setTypeface(null, android.graphics.Typeface.BOLD)
            binding.tabPreview.setTextColor(getColor(R.color.text_secondary))
            binding.tabPreview.setTypeface(null, android.graphics.Typeface.NORMAL)
            binding.webViewPreview.visibility = View.GONE
            binding.recyclerSections.visibility = View.VISIBLE
            binding.btnAddSection.visibility = View.VISIBLE
            updateEmptyState(currentFile)
        }
    }

    // ============ 加载与渲染 ============

    private fun loadAndRender() {
        lifecycleScope.launch {
            val file = repository.load(roleId)
            currentFile = file
            renderInfoBar(file)
            renderSections(file)
            renderPreview(file)
            updateEmptyState(file)
        }
    }

    private fun renderInfoBar(file: AgentMemoryFile) {
        val sectionCount = file.sections.size
        val sizeKb = file.totalChars / 1024.0
        binding.textInfoLine1.text = "版本 ${file.version} · $sectionCount 个段落 · ${"%.1f".format(sizeKb)} KB"
        binding.textInfoLine2.text = if (file.lastUpdated > 0) {
            "最后更新：${DATE_FORMAT.format(Date(file.lastUpdated))}"
        } else {
            "尚未生成"
        }
    }

    private fun renderSections(file: AgentMemoryFile) {
        // 编辑模式始终展示全部段落（不做优先级截断），用户能看到完整数据
        sectionAdapter.submit(file.sections)
    }

    private fun renderPreview(file: AgentMemoryFile) {
        // 预览模式直接渲染 markdown；H2 标题展示中文标签，底层 markdown 仍是英文
        val markdown = if (file.sections.isEmpty()) {
            "_暂无记忆，开始对话或在编辑 Tab 中添加段落_"
        } else {
            file.sections.joinToString("\n\n") { section ->
                val displayHeading = AgentMemoryRepository.displayNameOf(section.heading)
                "## $displayHeading\n${section.body}"
            }
        }
        pendingMarkdown = markdown
        injectMarkdownIfReady()
        // markdown 已准备好，若 WebView 也已就绪则隐藏骨架
        tryHideLoadingOverlay()
    }

    private fun injectMarkdownIfReady() {
        if (!webViewReady) return
        val md = pendingMarkdown ?: return
        val escaped = md
            .replace("\\", "\\\\")
            .replace("\"", "\\\"")
            .replace("\n", "\\n")
            .replace("\r", "\\r")
            .replace("\t", "\\t")
        binding.webViewPreview.evaluateJavascript("renderContent(\"$escaped\", \"md\")", null)
    }

    private fun updateEmptyState(file: AgentMemoryFile?) {
        val isEmpty = file == null || file.sections.isEmpty()
        if (!isPreviewTab) {
            // 编辑 Tab 不展示「空状态」，因为有「+ 添加段落」按钮
            binding.textEmptyState.visibility = View.GONE
        } else {
            binding.textEmptyState.visibility = if (isEmpty) View.VISIBLE else View.GONE
        }
    }

    // ============ 骨架加载过渡（与 ChatActivity.loadingOverlay 逻辑一致） ============

    /**
     * 启动骨架框加载动画。
     *
     * 与 ChatActivity.startSkeletonAnimation() 保持一致：递归遍历 loadingOverlay 的子 View，
     * 对所有叶子节点（嵌套 LinearLayout 中的子 View）启动 R.anim.skeleton_shimmer 循环动画。
     */
    private fun startSkeletonAnimation() {
        val shimmerAnim = AnimationUtils.loadAnimation(this, R.anim.skeleton_shimmer)
        // 为骨架框中的每个子 View 启动动画
        for (i in 0 until binding.loadingOverlay.childCount) {
            val child = binding.loadingOverlay.getChildAt(i)
            // 遍历子 View 的所有子元素（嵌套 LinearLayout）
            if (child is android.view.ViewGroup) {
                for (j in 0 until child.childCount) {
                    val subChild = child.getChildAt(j)
                    subChild?.clearAnimation()
                    subChild?.startAnimation(shimmerAnim)
                    // 如果还有嵌套（段落卡片的内部 LinearLayout）
                    if (subChild is android.view.ViewGroup) {
                        for (k in 0 until subChild.childCount) {
                            subChild.getChildAt(k)?.clearAnimation()
                            subChild.getChildAt(k)?.startAnimation(shimmerAnim)
                        }
                    }
                }
            } else {
                child?.clearAnimation()
                child?.startAnimation(shimmerAnim)
            }
        }
    }

    /**
     * 停止骨架框加载动画。
     */
    private fun stopSkeletonAnimation() {
        for (i in 0 until binding.loadingOverlay.childCount) {
            val child = binding.loadingOverlay.getChildAt(i)
            if (child is android.view.ViewGroup) {
                for (j in 0 until child.childCount) {
                    val subChild = child.getChildAt(j)
                    subChild?.clearAnimation()
                    if (subChild is android.view.ViewGroup) {
                        for (k in 0 until subChild.childCount) {
                            subChild.getChildAt(k)?.clearAnimation()
                        }
                    }
                }
            } else {
                child?.clearAnimation()
            }
        }
    }

    /**
     * 尝试隐藏骨架加载层。
     *
     * 隐藏条件（两个异步事件均完成才隐藏，避免骨架消失后内容仍空白）：
     * - markdown 已准备好（pendingMarkdown != null，renderPreview 已执行）
     * - WebView preview.html 已加载完成（webViewReady == true）
     *
     * 兜底：onCreate 中延迟 SKELETON_FALLBACK_MS 也会调用本方法，避免异常路径下骨架永久显示。
     */
    private fun tryHideLoadingOverlay() {
        if (loadingOverlayHidden) return
        if (binding.loadingOverlay.visibility != View.VISIBLE) return
        if (pendingMarkdown == null || !webViewReady) return
        loadingOverlayHidden = true
        stopSkeletonAnimation()
        binding.loadingOverlay.animate()
            .alpha(0f)
            .setDuration(SKELETON_FADE_MS)
            .withEndAction {
                binding.loadingOverlay.visibility = View.GONE
                binding.loadingOverlay.alpha = 1f
            }
            .start()
    }

    // ============ 编辑操作 ============

    /** 编辑/添加单条 bullet（单行） */
    private fun showBulletEditor(heading: String, bulletIndex: Int?, currentText: String) {
        val dialog = BottomSheetDialog(this, R.style.ThemeOverlay_Chat_BottomSheet)
        val view = LayoutInflater.from(this)
            .inflate(R.layout.dialog_modern_plain_input, null)
        val dialogBinding = DialogModernPlainInputBinding.bind(view)

        dialog.setContentView(view)
        val displayHeading = AgentMemoryRepository.displayNameOf(heading)
        dialogBinding.textTitle.text = if (bulletIndex == null) {
            "在「$displayHeading」添加一条记忆"
        } else {
            "编辑「$displayHeading」中的记忆"
        }
        dialogBinding.editInput.hint = "记忆内容（无需手动加日期，写入时自动加 [YYYY-MM-DD]）"
        dialogBinding.editInput.setText(currentText)
        dialogBinding.editInput.inputType =
            InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES

        dialogBinding.btnClose.setOnClickListener { dialog.dismiss() }
        dialogBinding.btnCancel.setOnClickListener { dialog.dismiss() }
        dialogBinding.btnSave.setOnClickListener {
            val newText = dialogBinding.editInput.text?.toString()?.trim().orEmpty()
            if (newText.isEmpty()) {
                ToastTop.show(binding.root, "内容不能为空")
                return@setOnClickListener
            }
            dialog.dismiss()
            lifecycleScope.launch {
                // 编辑：先删旧 bullet，再 append 新 bullet（自动加今日日期）
                if (bulletIndex != null) {
                    val r1 = repository.removeBulletAt(roleId, heading, bulletIndex)
                    if (r1.isFailure) {
                        handleResult(r1, "")
                        return@launch
                    }
                }
                val r = repository.appendBullet(roleId, heading, newText)
                handleResult(r, if (bulletIndex == null) "已添加到「$displayHeading」" else "已更新「$displayHeading」")
            }
        }
        dialog.show()
    }

    /** 添加段落选择对话框 */
    private fun showAddSectionDialog() {
        val existing = currentFile?.sections?.map {
            AgentMemoryRepository.normalizeHeading(it.heading)
        }?.toSet() ?: emptySet()

        val candidates = AgentMemoryRepository.PREDEFINED_SECTIONS
        val labels = candidates.map { name ->
            val display = AgentMemoryRepository.displayNameOf(name)
            if (existing.contains(AgentMemoryRepository.normalizeHeading(name))) {
                "$display（已存在）"
            } else {
                display
            }
        }.toTypedArray()

        ModernDialogHelper.showListDialog(
            context = this,
            title = "添加段落",
            items = labels,
            selectedIndex = -1
        ) { which ->
            val heading = candidates[which]
            if (existing.contains(AgentMemoryRepository.normalizeHeading(heading))) {
                val display = AgentMemoryRepository.displayNameOf(heading)
                ToastTop.show(binding.root, "「$display」已存在")
                return@showListDialog
            }
            lifecycleScope.launch {
                val r = repository.upsertSection(roleId, heading, "")
                val display = AgentMemoryRepository.displayNameOf(heading)
                handleResult(r, "已添加段落「$display」")
            }
        }
    }

    private fun confirmDeleteSection(heading: String) {
        val display = AgentMemoryRepository.displayNameOf(heading)
        ModernDialogHelper.showConfirmDialog(
            context = this,
            title = "删除段落",
            message = "确定要删除「$display」整段记忆吗？此操作不可撤销。",
            confirmText = "删除"
        ) {
            lifecycleScope.launch {
                val r = repository.deleteSection(roleId, heading)
                handleResult(r, "已删除「$display」")
            }
        }
    }

    private fun confirmDeleteBullet(heading: String, bulletIndex: Int) {
        ModernDialogHelper.showConfirmDialog(
            context = this,
            title = "删除记忆",
            message = "确定要删除这条记忆吗？",
            confirmText = "删除"
        ) {
            lifecycleScope.launch {
                val r = repository.removeBulletAt(roleId, heading, bulletIndex)
                handleResult(r, "已删除")
            }
        }
    }

    private fun confirmClearAll() {
        ModernDialogHelper.showConfirmDialog(
            context = this,
            title = "清空长期记忆",
            message = "将删除「$roleName」的整个 memory.md 文件和备份。此操作不可撤销。",
            confirmText = "清空"
        ) {
            lifecycleScope.launch {
                val r = repository.clearAll(roleId)
                handleResult(r, "已清空")
            }
        }
    }

    /**
     * 写操作统一回调：成功后重新从 Repository 加载（走缓存，O(1)），
     * 失败则提示错误，缓存与文件保持一致（不更新视图）
     */
    private fun handleResult(result: Result<Unit>, successMsg: String) {
        if (result.isSuccess) {
            if (successMsg.isNotEmpty()) ToastTop.show(binding.root, successMsg)
            loadAndRender()
        } else {
            val msg = result.exceptionOrNull()?.message ?: "操作失败"
            ToastTop.show(binding.root, msg)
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
}
