package com.example.chat.ui.role.tab

import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Bundle
import android.view.Gravity
import android.view.LayoutInflater
import android.app.Dialog
import android.view.View
import android.view.ViewGroup
import android.view.animation.DecelerateInterpolator
import android.webkit.ValueCallback
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.ContextCompat
import androidx.core.graphics.toColorInt
import androidx.fragment.app.Fragment
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.example.chat.R
import com.example.chat.core.protocol.InvokeResult
import com.example.chat.core.protocol.MCPManager
import com.example.chat.core.protocol.MCPTool
import com.example.chat.core.protocol.mcpapps.MCPAppsRenderer
import com.example.chat.ui.components.MCPAppFullscreenDialog
import com.example.chat.ui.components.ModernDialogHelper
import com.example.chat.ui.common.UiNotifier
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.util.UUID
import javax.inject.Inject

@AndroidEntryPoint
class MCPAppLauncherFragment : Fragment() {

    @Inject
    lateinit var mcpManager: MCPManager

    @Inject
    lateinit var shortcutRepo: MCPAppShortcutRepo

    // MCP Apps 渲染器（全应用单例，与聊天界面共享）
    @Inject
    lateinit var mcpAppsRenderer: MCPAppsRenderer

    // 文件选择回调（处理 WebView 中的 <input type="file">），在 onResume 时绑定到共享 renderer
    private val fileChooserCallback = object : com.example.chat.core.protocol.mcpapps.callback.OnShowFileChooserCallback {
        override fun onShowFileChooser(
            filePathCallback: ValueCallback<Array<Uri>>?,
            acceptTypes: Array<out String>,
            captureMode: String?
        ): Boolean {
            // 保存回调，供 launcher 使用
            webViewFilePathCallback = filePathCallback

            // 根据 acceptTypes 确定 MIME 类型
            // acceptTypes 可能是 MIME 类型（如 "image/*"）或扩展名（如 ".xlsx"）
            val mimeTypes = acceptTypes.map { type ->
                when {
                    // 标准 MIME 类型，直接使用
                    type.contains("/") -> type
                    // 扩展名格式，转换为 MIME 类型
                    type == ".xlsx" || type == "xlsx" -> "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet"
                    type == ".xls" || type == "xls" -> "application/vnd.ms-excel"
                    type == ".csv" || type == "csv" -> "text/csv"
                    type == ".pdf" || type == "pdf" -> "application/pdf"
                    type == ".doc" || type == "doc" -> "application/msword"
                    type == ".docx" || type == "docx" -> "application/vnd.openxmlformats-officedocument.wordprocessingml.document"
                    type == ".txt" || type == "txt" -> "text/plain"
                    type == ".json" || type == "json" -> "application/json"
                    type == ".xml" || type == "xml" -> "application/xml"
                    type == ".zip" || type == "zip" -> "application/zip"
                    else -> "*/*"
                }
            }.filter { it != "*/*" }.toTypedArray()

            // 如果没有有效的 MIME 类型，使用 */*
            val finalMimeTypes = if (mimeTypes.isEmpty()) arrayOf("*/*") else mimeTypes

            // 根据模式选择单选或多选
            if (captureMode == "open_multiple") {
                webViewMultiFilePickerLauncher.launch(finalMimeTypes)
            } else {
                webViewFilePickerLauncher.launch(finalMimeTypes)
            }
            return true
        }
    }

    // WebView 文件选择回调（用于 MCP Apps 中的 <input type="file">）
    private var webViewFilePathCallback: ValueCallback<Array<Uri>>? = null

    // WebView 文件选择 launcher（单选）
    private val webViewFilePickerLauncher = registerForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri: Uri? ->
        val callback = webViewFilePathCallback
        if (callback != null) {
            if (uri != null) {
                callback.onReceiveValue(arrayOf(uri))
            } else {
                callback.onReceiveValue(null)
            }
            webViewFilePathCallback = null
        }
    }

    // WebView 多文件选择 launcher（多选）
    private val webViewMultiFilePickerLauncher = registerForActivityResult(
        ActivityResultContracts.OpenMultipleDocuments()
    ) { uris: List<Uri> ->
        val callback = webViewFilePathCallback
        if (callback != null) {
            if (uris.isNotEmpty()) {
                callback.onReceiveValue(uris.toTypedArray())
            } else {
                callback.onReceiveValue(null)
            }
            webViewFilePathCallback = null
        }
    }

    // 图片选择器 - 用于更换图标
    private var pendingIconShortcutId: String? = null

    private val imagePickerLauncher = registerForActivityResult(
        ActivityResultContracts.PickVisualMedia()
    ) { uri: Uri? ->
        uri?.let {
            val shortcutId = pendingIconShortcutId ?: return@registerForActivityResult
            val shortcut = shortcutRepo.getAll().find { s -> s.id == shortcutId } ?: return@registerForActivityResult
            pendingIconShortcutId = null

            lifecycleScope.launch {
                val savedPath = copyImageToInternalStorage(it)
                if (savedPath != null) {
                    shortcutRepo.update(shortcut.copy(iconUri = savedPath))
                    refreshGrid()
                    UiNotifier.success(requireActivity().findViewById(android.R.id.content), "图标已更换")
                } else {
                    UiNotifier.error(requireActivity().findViewById(android.R.id.content), "图片保存失败")
                }
            }
        }
    }

    private suspend fun copyImageToInternalStorage(uri: Uri): String? = withContext(Dispatchers.IO) {
        try {
            val dir = File(requireContext().filesDir, "ic_shortcuts")
            if (!dir.exists()) dir.mkdirs()
            val file = File(dir, "${UUID.randomUUID()}.jpg")
            requireContext().contentResolver.openInputStream(uri)?.use { input ->
                file.outputStream().use { output ->
                    input.copyTo(output)
                }
            }
            file.absolutePath
        } catch (e: Exception) {
            null
        }
    }

    private lateinit var recyclerView: RecyclerView
    private lateinit var emptyView: View
    private lateinit var fullscreenLoadingView: View
    // 已删除 titleView 变量

    /** 防重复点击：正在启动的 shortcut id */
    private var launchingShortcutId: String? = null

    /** 当前 adapter 引用，避免每次 refreshGrid 都重建 */
    private var currentAdapter: MCPAppShortcutAdapter? = null

    // ==========================================
    // 🎨 莫兰迪色系主题配置 (Modern Morandi Palette)
    // ==========================================
    private val colorBgPrimary = "#F7F6F3".toColorInt()
    val colorTextPrimary = "#42464D".toColorInt()
    private val colorTextSecondary = "#94989E".toColorInt()
    private val colorEmptyBg = "#EAE8E3".toColorInt()
    private val colorEmptyCell = "#C4C8C5".toColorInt()

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View {
        val density = requireContext().resources.displayMetrics.density

        // 外层 FrameLayout：内容层 + 全屏加载覆盖层
        return FrameLayout(requireContext()).apply {
            setBackgroundColor(colorBgPrimary)
            layoutParams = ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )

            // ===== 内容层 =====
            addView(LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                layoutParams = FrameLayout.LayoutParams(
                    FrameLayout.LayoutParams.MATCH_PARENT,
                    FrameLayout.LayoutParams.MATCH_PARENT
                )

                // ===== 网格容器 =====
                recyclerView = RecyclerView(context).apply {
                    layoutManager = GridLayoutManager(context, 4)
                    setPadding(
                        (12 * density).toInt(),
                        (24 * density).toInt(),
                        (12 * density).toInt(),
                        (24 * density).toInt()
                    )
                    clipToPadding = false
                    setBackgroundColor(Color.TRANSPARENT)
                    overScrollMode = RecyclerView.OVER_SCROLL_NEVER
                }
                addView(recyclerView, LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    0,
                    1f
                ))

                // ===== 空状态视图 =====
                emptyView = createEmptyView(density)
                addView(emptyView, LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    0,
                    1f
                ))
            })

            // ===== 全屏加载覆盖层（初始隐藏） =====
            fullscreenLoadingView = FrameLayout(context).also { overlay ->
                overlay.layoutParams = FrameLayout.LayoutParams(
                    FrameLayout.LayoutParams.MATCH_PARENT,
                    FrameLayout.LayoutParams.MATCH_PARENT
                )
                overlay.setBackgroundColor(Color.parseColor("#CCFFFFFF"))
                overlay.visibility = View.GONE

                // 居中加载转圈
                overlay.addView(android.widget.ProgressBar(context, null, android.R.attr.progressBarStyleLarge).also { pb ->
                    pb.layoutParams = FrameLayout.LayoutParams(
                        FrameLayout.LayoutParams.WRAP_CONTENT,
                        FrameLayout.LayoutParams.WRAP_CONTENT
                    ).apply { gravity = Gravity.CENTER }
                })
            }
            addView(fullscreenLoadingView)
        }
    }

    private fun createEmptyView(density: Float): View {
        val container = FrameLayout(requireContext())
        container.setBackgroundColor(Color.TRANSPARENT)

        val content = LinearLayout(requireContext()).also { layout ->
            layout.orientation = LinearLayout.VERTICAL
            layout.gravity = Gravity.CENTER

            // 占位图标（改为正圆形）
            val iconContainer = FrameLayout(requireContext()).also { frame ->
                val gridSize = (64 * density).toInt()
                val cellSize = (18 * density).toInt()
                val gap = (6 * density).toInt()

                val drawable = GradientDrawable().apply {
                    shape = GradientDrawable.OVAL // 【修改点】改为正圆形
                    setColor(colorEmptyBg)
                }
                frame.background = drawable
                frame.layoutParams = LinearLayout.LayoutParams(gridSize, gridSize)

                // 4个小圆块模拟网格
                for (row in 0..1) {
                    for (col in 0..1) {
                        val cell = View(requireContext()).also { v ->
                            val cellDrawable = GradientDrawable().apply {
                                shape = GradientDrawable.OVAL // 【修改点】内部元素也改为正圆形
                                setColor(colorEmptyCell)
                            }
                            v.background = cellDrawable
                            v.layoutParams = FrameLayout.LayoutParams(cellSize, cellSize).apply {
                                leftMargin = col * (cellSize + gap) + (gridSize - cellSize * 2 - gap) / 2
                                topMargin = row * (cellSize + gap) + (gridSize - cellSize * 2 - gap) / 2
                            }
                        }
                        frame.addView(cell)
                    }
                }
            }
            layout.addView(iconContainer, LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                bottomMargin = (20 * density).toInt()
            })

            // 空状态文字
            layout.addView(TextView(requireContext()).also { tv ->
                tv.text = "暂无小程序"
                tv.setTextColor(colorTextPrimary)
                tv.textSize = 16f
                tv.gravity = Gravity.CENTER
                tv.typeface = android.graphics.Typeface.create("sans-serif-medium", android.graphics.Typeface.NORMAL)
            }, LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ))

            // 副标题
            layout.addView(TextView(requireContext()).also { tv ->
                tv.text = "点击右上角 + 添加 MCP 工具"
                tv.setTextColor(colorTextSecondary)
                tv.textSize = 13f
                tv.gravity = Gravity.CENTER
                tv.setPadding(0, (8 * density).toInt(), 0, 0)
            }, LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ))
        }

        container.addView(content, FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.WRAP_CONTENT,
            FrameLayout.LayoutParams.WRAP_CONTENT
        ).apply {
            gravity = Gravity.CENTER
            bottomMargin = (40 * density).toInt()
        })

        return container
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        refreshGrid()

        lifecycleScope.launch {
            mcpManager.servers.collectLatest {
                refreshGrid()
            }
        }
    }

    override fun onResume() {
        super.onResume()
        // 共享单例 renderer：前台时把文件选择回调指向本界面的 file picker launcher
        mcpAppsRenderer.fileChooserCallback = fileChooserCallback
    }

    // ==========================================
    // 逻辑部分保持原样，未做任何修改
    // ==========================================

    private fun refreshGrid() {
        val shortcuts = shortcutRepo.getAll()
        val hasItems = shortcuts.isNotEmpty()
        emptyView.visibility = if (hasItems) View.GONE else View.VISIBLE
        recyclerView.visibility = if (hasItems) View.VISIBLE else View.GONE

        currentAdapter = MCPAppShortcutAdapter(
            shortcuts = shortcuts,
            onShortcutClick = { shortcut -> launchShortcut(shortcut) },
            onShortcutLongClick = { shortcut ->
                showEditOptions(shortcut)
                true
            }
        ).also {
            it.launchingId = launchingShortcutId
            recyclerView.adapter = it
        }
    }

    /**
     * 右滑入场动画：图标从底部滑入到指定位置
     * 参考 fitness 模块的 slideInVertically + fadeIn + 交错延迟模式
     */
    fun animateEntrance() {
        recyclerView.post {
            // 重置所有子项位置到底部
            val screenHeight = requireContext().resources.displayMetrics.heightPixels.toFloat()
            val itemCount = recyclerView.childCount

            if (itemCount > 0) {
                // 先全部设置到起始位置
                for (i in 0 until itemCount) {
                    val child = recyclerView.getChildAt(i)
                    child.animate().cancel()
                    child.translationY = screenHeight / 3f
                    child.alpha = 0f
                }
                // 下一帧开始交错动画，确保起始位置已应用
                recyclerView.post {
                    for (i in 0 until itemCount) {
                        val child = recyclerView.getChildAt(i)
                        child.animate()
                            .translationY(0f)
                            .alpha(1f)
                            .setDuration(350)
                            .setStartDelay((i * 50).toLong())
                            .setInterpolator(DecelerateInterpolator())
                            .start()
                    }
                }
            } else if (emptyView.visibility == View.VISIBLE) {
                // 空状态视图也做滑入动画
                emptyView.animate().cancel()
                emptyView.translationY = screenHeight / 4f
                emptyView.alpha = 0f
                emptyView.animate()
                    .translationY(0f)
                    .alpha(1f)
                    .setDuration(350)
                    .setInterpolator(DecelerateInterpolator())
                    .start()
            }
        }
    }

    private fun showFullscreenLoading() {
        fullscreenLoadingView.visibility = View.VISIBLE
        fullscreenLoadingView.alpha = 0f
        fullscreenLoadingView.animate()
            .alpha(1f)
            .setDuration(150)
            .start()
    }

    private fun hideFullscreenLoading() {
        fullscreenLoadingView.animate()
            .alpha(0f)
            .setDuration(150)
            .withEndAction {
                fullscreenLoadingView.visibility = View.GONE
            }
            .start()
    }

    fun handleNewShortcut() {
        val servers = mcpManager.servers.value
            .filter { it.enabled && it.tools.isNotEmpty() }

        if (servers.isEmpty()) {
            UiNotifier.warning(requireActivity().findViewById(android.R.id.content), "没有可用的 MCP 服务，请先在 MCP 管理中配置")
            return
        }

        val serverNames = servers.map { it.name }.toTypedArray()
        val serverIds = servers.map { it.id }

        ModernDialogHelper.showListDialog(
            context = requireContext(),
            title = "选择 MCP 服务",
            items = serverNames,
            onItemSelected = { index ->
                showToolList(serverIds[index])
            }
        )
    }

    private fun showToolList(serverId: String) {
        val server = mcpManager.servers.value.find { it.id == serverId } ?: return
        val tools = server.tools

        if (tools.isEmpty()) {
            UiNotifier.warning(requireActivity().findViewById(android.R.id.content), "该服务没有可用工具")
            return
        }

        ModernDialogHelper.showMcpToolsDialog(
            context = requireContext(),
            serverName = server.name,
            tools = tools,
            onToolClick = { tool ->
                createShortcut(serverId, tool)
            }
        )
    }

    private fun createShortcut(serverId: String, tool: MCPTool) {
        if (shortcutRepo.exists(serverId, tool.name)) {
            UiNotifier.info(requireActivity().findViewById(android.R.id.content), "该工具已添加")
            return
        }

        val shortcut = MCPAppShortcut(
            id = UUID.randomUUID().toString(),
            name = tool.name,
            serverId = serverId,
            toolName = tool.name,
            iconColor = "#9CA89E".toColorInt(), // 莫兰迪绿
            createdAt = System.currentTimeMillis()
        )

        shortcutRepo.add(shortcut)
        refreshGrid()
        UiNotifier.success(requireActivity().findViewById(android.R.id.content), "已添加「${tool.name}」")
    }

    private fun launchShortcut(shortcut: MCPAppShortcut) {
        if (launchingShortcutId != null) return // 防重复点击
        launchingShortcutId = shortcut.id

        // 显示全屏加载动画
        showFullscreenLoading()

        // 延迟一帧启动协程，确保主线程已渲染全屏加载转圈
        view?.post {
            lifecycleScope.launch {
                // 记录开始时间，确保加载动画至少显示 300ms
                val startTime = System.currentTimeMillis()
                try {
                    val result = mcpManager.invokeTool(
                        serverId = shortcut.serverId,
                        toolName = shortcut.toolName,
                        arguments = emptyMap()
                    )

                    // 保证加载动画至少显示 300ms
                    val elapsed = System.currentTimeMillis() - startTime
                    if (elapsed < 300L) {
                        delay(300L - elapsed)
                    }

                    if (result.success) {
                        handleToolResult(shortcut, result)
                    } else {
                        hideFullscreenLoading()
                        UiNotifier.error(requireActivity().findViewById(android.R.id.content), "调用失败: ${result.error ?: "未知错误"}")
                    }
                } catch (e: Exception) {
                    hideFullscreenLoading()
                    UiNotifier.error(requireActivity().findViewById(android.R.id.content), "启动失败: ${e.message}")
                } finally {
                    launchingShortcutId = null
                    refreshGrid()
                }
            }
        }
    }

    private fun handleToolResult(shortcut: MCPAppShortcut, result: InvokeResult) {
        // 通知 renderer 初始工具结果，使 WebView 能接收到 sessionId 等会话信息
        mcpAppsRenderer.notifyToolResult(shortcut.serverId, result)

        val server = mcpManager.servers.value.find { it.id == shortcut.serverId }
        val tool = server?.tools?.find { it.name == shortcut.toolName }
        val uiUri = tool?.meta?.ui?.resourceUri

        if (uiUri != null) {
            val instanceId = "launcher-${shortcut.id}"
            val activity = requireActivity()

            lifecycleScope.launch {
                try {
                    val uiResource = mcpManager.fetchUIResource(shortcut.serverId, uiUri, instanceId)
                    if (uiResource != null) {
                        MCPAppFullscreenDialog.show(
                            context = requireContext(),
                            appName = shortcut.name,
                            serverId = shortcut.serverId,
                            uiUri = uiUri,
                            instanceId = instanceId,
                            mcpAppsRenderer = mcpAppsRenderer,
                            activity = activity,
                            onShowAnimationEnd = { hideFullscreenLoading() }
                        )
                    } else {
                        hideFullscreenLoading()
                        UiNotifier.error(requireActivity().findViewById(android.R.id.content), "无法加载 UI 资源")
                    }
                } catch (e: Exception) {
                    hideFullscreenLoading()
                    UiNotifier.error(requireActivity().findViewById(android.R.id.content), "UI 加载失败: ${e.message}")
                }
            }
        } else {
            hideFullscreenLoading()
            val summary = result.result?.toString()?.take(200) ?: "调用成功"
            ModernDialogHelper.showConfirmDialog(
                context = requireContext(),
                title = shortcut.name,
                message = summary,
                confirmText = "确定",
                onConfirm = {}
            )
        }
    }

    private fun showEditOptions(shortcut: MCPAppShortcut) {
        val ctx = requireContext()
        val density = ctx.resources.displayMetrics.density
        val textColor = "#42464D".toColorInt()
        val secondaryColor = "#94989E".toColorInt()
        val dangerColor = "#E53935".toColorInt()

        Dialog(ctx, R.style.ThemeOverlay_Chat_BottomSheet).apply {
            setContentView(LinearLayout(ctx).apply {
                orientation = LinearLayout.VERTICAL
                setBackgroundResource(R.drawable.settings_card_bg)

                // ── Header ──
                addView(LinearLayout(ctx).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    setPadding(
                        (20 * density).toInt(), (18 * density).toInt(),
                        (12 * density).toInt(), (12 * density).toInt()
                    )
                    addView(TextView(ctx).apply {
                        text = shortcut.name
                        setTextColor(textColor)
                        textSize = 17f
                        typeface = android.graphics.Typeface.create("sans-serif-medium", android.graphics.Typeface.NORMAL)
                    }, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
                    addView(ImageView(ctx).apply {
                        setImageResource(R.drawable.ic_delete)
                        setColorFilter(dangerColor)
                        val p = (6 * density).toInt()
                        setPadding(p, p, p, p)
                        setBackgroundResource(R.drawable.miku_icon_button_bg)
                        setOnClickListener { dismiss(); showDeleteConfirm(shortcut) }
                    }, LinearLayout.LayoutParams((32 * density).toInt(), (32 * density).toInt()))
                })

                // ── Divider ──
                addView(divider(ctx))

                // ── 编辑名称 ──
                addView(itemRow(ctx, density, R.drawable.ic_edit, "编辑名称", textColor) {
                    dismiss(); editShortcutName(shortcut)
                })
                // ── 更换图标 ──
                addView(itemRow(ctx, density, R.drawable.ic_image, "更换图标", textColor) {
                    dismiss(); pickNewIcon(shortcut)
                })
                // 底部安全间距
                addView(View(ctx).apply {
                    layoutParams = LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.MATCH_PARENT, (8 * density).toInt())
                })
            })
            window?.setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
            window?.setGravity(Gravity.BOTTOM)
            window?.setWindowAnimations(R.style.DialogSlideAnimation)
            setCanceledOnTouchOutside(true)
            show()
        }
    }

    /** 分割线 */
    private fun divider(ctx: android.content.Context, marginHorizontal: Int = 0): View {
        return View(ctx).apply {
            setBackgroundColor("#E8E7E4".toColorInt())
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, (1f * ctx.resources.displayMetrics.density).toInt()
            ).apply {
                leftMargin = marginHorizontal
                rightMargin = marginHorizontal
            }
        }
    }

    /** 普通选项行：图标 + 文字 */
    private fun itemRow(
        ctx: android.content.Context, density: Float,
        iconRes: Int, label: String, textColor: Int,
        onClick: () -> Unit
    ): LinearLayout {
        return LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setBackgroundResource(R.drawable.settings_item_ripple)
            setPadding(
                (20 * density).toInt(), (14 * density).toInt(),
                (20 * density).toInt(), (14 * density).toInt()
            )
            addView(ImageView(ctx).apply {
                setImageResource(iconRes)
                setColorFilter(textColor)
                layoutParams = LinearLayout.LayoutParams((20 * density).toInt(), (20 * density).toInt()).apply {
                    marginEnd = (14 * density).toInt()
                }
            })
            addView(TextView(ctx).apply {
                text = label
                setTextColor(textColor)
                textSize = 15f
            })
            setOnClickListener { onClick() }
        }
    }

    private fun pickNewIcon(shortcut: MCPAppShortcut) {
        pendingIconShortcutId = shortcut.id
        imagePickerLauncher.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
    }

    private fun editShortcutName(shortcut: MCPAppShortcut) {
        val ctx = requireContext()
        Dialog(ctx, R.style.ThemeOverlay_Chat_BottomSheet).apply {
            val view = LayoutInflater.from(ctx).inflate(R.layout.dialog_modern_plain_input, null)
            view.findViewById<TextView>(R.id.textTitle).text = "编辑名称"
            val editInput = view.findViewById<com.google.android.material.textfield.TextInputEditText>(R.id.editInput)
            editInput.hint = "输入新名称"
            editInput.setText(shortcut.name)
            view.findViewById<ImageView>(R.id.btnClose).setOnClickListener { dismiss() }
            view.findViewById<TextView>(R.id.btnCancel).setOnClickListener { dismiss() }
            view.findViewById<TextView>(R.id.btnSave).setOnClickListener {
                val newName = editInput.text.toString().trim()
                if (newName.isNotBlank()) {
                    shortcutRepo.update(shortcut.copy(name = newName))
                    refreshGrid()
                }
                dismiss()
            }
            setContentView(view)
            window?.setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
            window?.setGravity(Gravity.BOTTOM)
            window?.setWindowAnimations(R.style.DialogSlideAnimation)
            window?.setSoftInputMode(android.view.WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE or android.view.WindowManager.LayoutParams.SOFT_INPUT_STATE_VISIBLE)
            setCanceledOnTouchOutside(true)
            show()
            editInput.requestFocus()
            editInput.post {
                val imm = ctx.getSystemService(android.content.Context.INPUT_METHOD_SERVICE) as android.view.inputmethod.InputMethodManager
                imm.showSoftInput(editInput, android.view.inputmethod.InputMethodManager.SHOW_IMPLICIT)
            }
        }
    }

    private fun showDeleteConfirm(shortcut: MCPAppShortcut) {
        ModernDialogHelper.showConfirmDialog(
            context = requireContext(),
            title = "删除快捷方式",
            message = "确定要删除「${shortcut.name}」吗？",
            confirmText = "删除",
            cancelText = "取消",
            onConfirm = {
                shortcutRepo.remove(shortcut.id)
                refreshGrid()
                UiNotifier.success(requireActivity().findViewById(android.R.id.content), "已删除")
            }
        )
    }

    companion object {
        fun newInstance() = MCPAppLauncherFragment()
    }
}