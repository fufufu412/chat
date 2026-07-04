package com.example.chat.ui.components

import android.app.Activity
import android.app.Dialog
import android.content.Context
import android.content.pm.ActivityInfo
import android.graphics.Color
import android.graphics.Rect
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.WindowInsets
import android.view.WindowManager
import android.view.animation.AnimationUtils
import android.view.animation.DecelerateInterpolator
import android.webkit.WebView
import android.widget.FrameLayout
import android.widget.ImageButton
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.graphics.toColorInt
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import com.example.chat.R
import com.example.chat.core.protocol.mcpapps.MCPAppsRenderer

/**
 * MCP App 全屏对话框
 *
 * 关键设计：
 * 1. 使用 LinearLayout 实现自适应布局
 * 2. WebView 容器使用 weight=1 自动填满剩余空间
 * 3. 屏幕方向变化时自动适应新尺寸
 * 4. 使用骨架屏过渡动画，避免显示中间布局状态
 */
class MCPAppFullscreenDialog(
    context: Context,
    private val appName: String,
    private val serverId: String,
    private val uiUri: String,
    private val instanceId: String,
    private val mcpAppsRenderer: MCPAppsRenderer,
    private val originalContainer: FrameLayout? = null,
    private val activity: Activity? = null,
    private val onShowAnimationEnd: (() -> Unit)? = null,
    private val onWebViewDetached: ((WebView) -> Unit)? = null,
    private val onFullscreenExited: (() -> Unit)? = null
) : Dialog(context, android.R.style.Theme_Material_Light_NoActionBar) {

    /**
     * WebView 容器（对外暴露，供 [WebViewHost.FullscreenIn] 查询和操作）
     */
    var webViewContainer: FrameLayout? = null
        private set
    private var skeletonContainer: View? = null
    private var contentView: View? = null
    private var headerView: View? = null
    private var landscapeControls: View? = null
    private var isDismissing = false
    private var isLandscapeMode = false
    private var originalOrientation = ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
    private val autoHideHandler = Handler(Looper.getMainLooper())
    private val autoHideRunnable = Runnable { hideLandscapeControls() }

    init {
        // 记录进入全屏前的屏幕方向，dismiss 时恢复
        originalOrientation = activity?.requestedOrientation ?: ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
        // 创建内容视图
        contentView = createContentView()
        setContentView(contentView!!)
        setupWindow()
    }

    override fun show() {
        super.show()

        // 重置 alpha，防止上次 dismiss 动画后残留状态影响本次
        contentView?.alpha = 1f

        // 关键：在 window attach 后计算尺寸，避免返回 0
        window?.decorView?.post {
            calculateHeaderHeight()

            Log.d(TAG, "Dialog shown")

            // 显示骨架屏（在尺寸计算完成后）
            showSkeleton()

            // 设置 WebView（必须在容器尺寸计算完成后）
            setupWebView()
        }

        // 入场动画：淡入
        contentView?.alpha = 0f
        contentView?.animate()
            ?.alpha(1f)
            ?.setDuration(250)
            ?.setInterpolator(DecelerateInterpolator())
            ?.withEndAction { onShowAnimationEnd?.invoke() }
            ?.start()
    }

    /**
     * 显示骨架屏加载动画
     */
    private fun showSkeleton() {
        skeletonContainer?.visibility = View.VISIBLE
        skeletonContainer?.alpha = 1f
        skeletonContainer?.bringToFront()  // 确保骨架屏在最上层

        // 为骨架屏中的每个子 View 启动闪烁动画
        val shimmerAnim = AnimationUtils.loadAnimation(context, R.anim.skeleton_shimmer)
        if (skeletonContainer is ViewGroup) {
            val container = skeletonContainer as ViewGroup
            for (i in 0 until container.childCount) {
                container.getChildAt(i)?.let { child ->
                    child.clearAnimation()
                    child.startAnimation(shimmerAnim)
                }
            }
        }
        Log.d(TAG, "Skeleton shown")
    }

    /**
     * 隐藏骨架屏（WebView 加载完成后调用）
     */
    fun hideSkeleton() {
        Log.d(TAG, "Hiding skeleton")
        // 停止所有子 View 的动画
        if (skeletonContainer is ViewGroup) {
            val container = skeletonContainer as ViewGroup
            for (i in 0 until container.childCount) {
                container.getChildAt(i)?.clearAnimation()
            }
        }
        // 恢复 WebView 容器可见性（show() 中设为 alpha=0f 隐藏了中间状态）
        webViewContainer?.animate()
            ?.alpha(1f)
            ?.setDuration(200)
            ?.start()
        // 淡出骨架屏
        skeletonContainer?.animate()
            ?.alpha(0f)
            ?.setDuration(200)
            ?.withEndAction {
                skeletonContainer?.visibility = View.GONE
            }
            ?.start()
    }

    private fun setupWindow() {
        window?.apply {
            // 让内容绘制在系统栏区域
            WindowCompat.setDecorFitsSystemWindows(this, false)

            // 全屏尺寸
            setLayout(
                WindowManager.LayoutParams.MATCH_PARENT,
                WindowManager.LayoutParams.MATCH_PARENT
            )

            // 透明背景
            setBackgroundDrawableResource(android.R.color.transparent)

            // 状态栏和导航栏颜色
            statusBarColor = Color.TRANSPARENT
            navigationBarColor = "#F5F5F5".toColorInt()

            // 状态栏图标为深色
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                decorView.windowInsetsController?.setSystemBarsAppearance(
                    android.view.WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS,
                    android.view.WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS
                )
                decorView.windowInsetsController?.setSystemBarsAppearance(
                    android.view.WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS,
                    android.view.WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS
                )
            } else {
                @Suppress("DEPRECATION")
                decorView.systemUiVisibility = (
                    View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR or
                    View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR
                )
            }

            // edge-to-edge 模式下 adjustResize 被忽略，需要手动处理键盘高度：
            // 键盘弹出时给根布局加 bottom padding，让 WebView 容器缩到键盘上方
            setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
        }

        // 用 GlobalLayoutListener 检测键盘高度（不依赖 WindowInsets 分发，兼容 edge-to-edge）
        val root = contentView ?: return
        val rootView = window?.decorView ?: return
        rootView.viewTreeObserver.addOnGlobalLayoutListener {
            val rect = Rect()
            rootView.getWindowVisibleDisplayFrame(rect)
            val screenHeight = rootView.rootView.height
            val keyboardHeight = screenHeight - rect.bottom
            val bottomPadding = if (keyboardHeight > screenHeight * 0.15) keyboardHeight else 0
            if (root.paddingBottom != bottomPadding) {
                root.setPadding(root.paddingLeft, root.paddingTop, root.paddingRight, bottomPadding)
            }
        }
    }

    /**
     * 计算 Header 高度（状态栏 + 内容区）
     */
    private fun calculateHeaderHeight() {
        val density = context.resources.displayMetrics.density

        val statusBarHeight = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val wm = context.getSystemService(WindowManager::class.java)
            wm.currentWindowMetrics.windowInsets
                .getInsetsIgnoringVisibility(WindowInsets.Type.statusBars())
                .top
        } else {
            @Suppress("DEPRECATION")
            val resourceId = context.resources.getIdentifier("status_bar_height", "dimen", "android")
            if (resourceId > 0) context.resources.getDimensionPixelSize(resourceId) else 0
        }

        // 更新 Header 的 topPadding，让内容在状态栏下方显示
        updateHeaderPosition(statusBarHeight, density)
    }

    /**
     * 更新 Header 位置，让内容在状态栏下方显示。
     * 上下 padding 收紧到 4dp，让 Header 更贴近状态栏、整体更紧凑；
     * 仍保留 4dp 顶部留白，避免与系统任务栏贴在一起。
     */
    private fun updateHeaderPosition(statusBarHeight: Int, density: Float) {
        headerView?.apply {
            // topPadding = statusBarHeight + 4dp（小留白，避免与状态栏紧贴）
            setPadding(
                (12 * density).toInt(),
                statusBarHeight + (4 * density).toInt(),
                (8 * density).toInt(),
                (4 * density).toInt()
            )
        }
        // 骨架屏覆盖整屏（含 Header 区域），其 shimmer 内容从 Header 下方开始排布
        // Header 收紧后：statusBar + 顶部 4dp + 控件高度 + 底部 4dp ≈ 40dp
        skeletonContainer?.setPadding(
            (16 * density).toInt(),
            statusBarHeight + (40 * density).toInt(),
            (16 * density).toInt(),
            (16 * density).toInt()
        )
    }

    /**
     * 创建内容视图
     * 使用 LinearLayout 实现垂直排列：Header + 内容区域
     * 内容区域使用 FrameLayout 层叠：骨架屏 + WebView 容器
     */
    private fun createContentView(): View {
        val density = context.resources.displayMetrics.density

        // 内层：Header + 内容区（垂直排列）
        val innerLayout = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor("#F5F5F5".toColorInt())
            clipChildren = false
            clipToPadding = false

            // Header（尺寸在 show() 后根据 statusBarHeight 更新）
            headerView = createHeader(density)
            addView(headerView!!, LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ))

            // 内容区域：WebView 容器
            val contentArea = FrameLayout(context).apply {
                webViewContainer = FrameLayout(context).apply {
                    id = R.id.fullscreen_webview_container
                    clipChildren = false
                    clipToPadding = false
                    setBackgroundColor(Color.WHITE)
                }
                addView(webViewContainer!!, FrameLayout.LayoutParams(
                    FrameLayout.LayoutParams.MATCH_PARENT,
                    FrameLayout.LayoutParams.MATCH_PARENT
                ))

                // 横屏浮动控制栏（默认隐藏，仅横屏时显示）
                landscapeControls = createLandscapeControls(density)
                addView(landscapeControls, FrameLayout.LayoutParams(
                    FrameLayout.LayoutParams.WRAP_CONTENT,
                    FrameLayout.LayoutParams.WRAP_CONTENT
                ).apply {
                    gravity = Gravity.TOP or Gravity.END
                    // 留出状态栏 + 安全边距
                    setMargins(0, (40 * density).toInt(), (12 * density).toInt(), 0)
                })
            }
            addView(contentArea, LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                0,  // height=0，由 weight 控制
                1f   // weight=1，填满剩余空间
            ))
        }

        // 根：FrameLayout，骨架屏作为根级覆盖层（含 Header 区域，实现真正全屏）
        return FrameLayout(context).apply {
            setBackgroundColor("#F5F5F5".toColorInt())
            clipChildren = false
            clipToPadding = false

            addView(innerLayout, FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT
            ))

            // 骨架屏覆盖整屏（含 Header），WebView 就绪后淡出
            skeletonContainer = createSkeletonView(density)
            addView(skeletonContainer, FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT
            ))
        }
    }

    /**
     * 创建骨架屏视图
     * 整页铺满：标题 + 副标题 + 用 weight 平分剩余高度的大卡片占位，
     * 使骨架填满整个内容区，而非挤在左上角。
     * 注意：各占位条均为本布局的直接子 View，showSkeleton() 会逐个为其启动 shimmer 动画。
     */
    private fun createSkeletonView(density: Float): View {
        val placeholderColor = "#E3E5E8".toColorInt()

        // 圆角占位条工厂
        fun placeholder(radiusDp: Float = 8f): View = View(context).apply {
            background = android.graphics.drawable.GradientDrawable().apply {
                setColor(placeholderColor)
                cornerRadius = radiusDp * density
            }
        }

        return LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.WHITE)
            setPadding((16 * density).toInt(), (16 * density).toInt(), (16 * density).toInt(), (16 * density).toInt())

            // 标题占位（较大、较宽）
            addView(placeholder(6f), LinearLayout.LayoutParams(
                (220 * density).toInt(),
                (30 * density).toInt()
            ).apply {
                bottomMargin = (12 * density).toInt()
            })

            // 副标题占位
            addView(placeholder(6f), LinearLayout.LayoutParams(
                (140 * density).toInt(),
                (18 * density).toInt()
            ).apply {
                bottomMargin = (24 * density).toInt()
            })

            // 多个大卡片占位，使用 weight 平分剩余高度，铺满整页
            for (i in 0 until 3) {
                addView(placeholder(12f), LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    0,
                    1f
                ).apply {
                    if (i < 2) bottomMargin = (16 * density).toInt()
                })
            }
        }
    }

    /**
     * 创建 Header
     */
    private fun createHeader(density: Float): View {
        return LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            setBackgroundColor("#F5F5F5".toColorInt())
            // 初始 padding，topPadding 在 show() 后根据 statusBarHeight 更新
            // 上下 padding 收紧为 4dp，与 updateHeaderPosition 中的运行时 padding 保持一致
            setPadding(
                (12 * density).toInt(),
                (4 * density).toInt(),  // 临时值，show() 后更新
                (8 * density).toInt(),
                (4 * density).toInt()
            )
            gravity = android.view.Gravity.CENTER_VERTICAL

            // Chrome 风格窗口按钮
            addView(createWindowButtons(density))

            // 应用名称
            addView(TextView(context).apply {
                text = appName
                textSize = 12f
                setTextColor("#5F6368".toColorInt())
                setPadding((12 * density).toInt(), 0, 0, 0)
                typeface = android.graphics.Typeface.create("sans-serif-medium", android.graphics.Typeface.NORMAL)
            }, LinearLayout.LayoutParams(
                0,
                LinearLayout.LayoutParams.WRAP_CONTENT,
                1f
            ))


            // 横屏按钮
            addView(ImageButton(context).apply {
                setImageResource(R.drawable.ic_screen_rotation)
                val outValue = android.util.TypedValue()
                context.theme.resolveAttribute(android.R.attr.selectableItemBackgroundBorderless, outValue, true)
                setBackgroundResource(outValue.resourceId)
                layoutParams = LinearLayout.LayoutParams((28 * density).toInt(), (28 * density).toInt()).apply {
                    marginEnd = (4 * density).toInt()
                }
                setPadding((4 * density).toInt(), (4 * density).toInt(), (4 * density).toInt(), (4 * density).toInt())
                setColorFilter("#5F6368".toColorInt())
                contentDescription = "横屏"
                setOnClickListener { enterLandscape() }
            })

            // 最小化按钮
            addView(ImageButton(context).apply {
                setImageResource(R.drawable.ic_minimize)
                val outValue = android.util.TypedValue()
                context.theme.resolveAttribute(android.R.attr.selectableItemBackgroundBorderless, outValue, true)
                setBackgroundResource(outValue.resourceId)
                layoutParams = LinearLayout.LayoutParams((28 * density).toInt(), (28 * density).toInt())
                setPadding((4 * density).toInt(), (4 * density).toInt(), (4 * density).toInt(), (4 * density).toInt())
                setColorFilter("#5F6368".toColorInt())
                setOnClickListener { dismiss() }
            })
        }
    }

    private fun createWindowButtons(density: Float): View {
        return LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL

            addView(View(context).apply {
                setBackgroundResource(R.drawable.circle_red)
            }, LinearLayout.LayoutParams((10 * density).toInt(), (10 * density).toInt()).apply {
                marginEnd = (6 * density).toInt()
            })

            addView(View(context).apply {
                setBackgroundResource(R.drawable.circle_yellow)
            }, LinearLayout.LayoutParams((10 * density).toInt(), (10 * density).toInt()).apply {
                marginEnd = (6 * density).toInt()
            })

            addView(View(context).apply {
                setBackgroundResource(R.drawable.circle_green)
            }, LinearLayout.LayoutParams((10 * density).toInt(), (10 * density).toInt()))
        }
    }

    /**
     * 创建横屏浮动控制栏
     * 半透明小药丸，仅含：还原旋转按钮 + 最小化按钮
     * 默认隐藏，进入横屏时淡入，3 秒后自动淡出
     */
    private fun createLandscapeControls(density: Float): View {
        return LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            visibility = View.GONE
            setBackgroundResource(R.drawable.bg_landscape_controls)
            setPadding((6 * density).toInt(), (4 * density).toInt(), (6 * density).toInt(), (4 * density).toInt())

            // 还原旋转按钮（回到竖屏）
            addView(ImageButton(context).apply {
                setImageResource(R.drawable.ic_screen_rotation)
                val outValue = android.util.TypedValue()
                context.theme.resolveAttribute(android.R.attr.selectableItemBackgroundBorderless, outValue, true)
                setBackgroundResource(outValue.resourceId)
                layoutParams = LinearLayout.LayoutParams((32 * density).toInt(), (32 * density).toInt()).apply {
                    marginEnd = (4 * density).toInt()
                }
                setPadding((5 * density).toInt(), (5 * density).toInt(), (5 * density).toInt(), (5 * density).toInt())
                setColorFilter(Color.WHITE)
                contentDescription = "还原竖屏"
                setOnClickListener { exitLandscape() }
            })

            // 最小化按钮（关闭对话框）
            addView(ImageButton(context).apply {
                setImageResource(R.drawable.ic_minimize)
                val outValue = android.util.TypedValue()
                context.theme.resolveAttribute(android.R.attr.selectableItemBackgroundBorderless, outValue, true)
                setBackgroundResource(outValue.resourceId)
                layoutParams = LinearLayout.LayoutParams((32 * density).toInt(), (32 * density).toInt())
                setPadding((5 * density).toInt(), (5 * density).toInt(), (5 * density).toInt(), (5 * density).toInt())
                setColorFilter(Color.WHITE)
                contentDescription = "最小化"
                setOnClickListener { dismiss() }
            })
        }
    }

    /**
     * 进入横屏模式：
     * 1. 锁定 Activity 为横屏
     * 2. 隐藏 Chrome 风格 Header
     * 3. 显示浮动控制栏（3 秒后自动隐藏）
     * WebView 容器 weight=1，Header 隐藏后自动填满全屏
     */
    private fun enterLandscape() {
        if (isLandscapeMode) return
        isLandscapeMode = true

        activity?.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE

        // 沉浸式全屏：隐藏状态栏和导航栏（从屏幕边缘滑动可临时唤出）
        setSystemBarsVisible(false)

        // 隐藏 Header（GONE 让 WebView 容器的 weight 填满整个屏幕）
        headerView?.visibility = View.GONE

        // 容器尺寸变化后重排 WebView，使页面平铺占满横屏
        reflowWebViewOnSizeChange()

        // 显示浮动控制栏
        landscapeControls?.apply {
            alpha = 0f
            visibility = View.VISIBLE
            animate().alpha(1f).setDuration(200).start()
        }
        scheduleAutoHide()
        Log.d(TAG, "Entered landscape mode")
    }

    /**
     * 退出横屏模式：恢复竖屏 + 恢复 Header + 隐藏浮动控制栏
     */
    private fun exitLandscape() {
        if (!isLandscapeMode) return
        isLandscapeMode = false

        autoHideHandler.removeCallbacks(autoHideRunnable)
        activity?.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_PORTRAIT

        // 恢复系统栏显示
        setSystemBarsVisible(true)

        headerView?.visibility = View.VISIBLE

        // 容器尺寸变化后重排 WebView，恢复竖屏布局
        reflowWebViewOnSizeChange()

        landscapeControls?.apply {
            animate().alpha(0f).setDuration(150).withEndAction {
                visibility = View.GONE
            }.start()
        }
        Log.d(TAG, "Exited landscape mode")
    }

    /** 淡出浮动控制栏到半透明（保持可点击，不遮挡视线） */
    private fun hideLandscapeControls() {
        landscapeControls?.animate()
            ?.alpha(0.25f)
            ?.setDuration(300)
            ?.start()
    }

    /** 3 秒后自动淡到半透明 */
    private fun scheduleAutoHide() {
        autoHideHandler.removeCallbacks(autoHideRunnable)
        autoHideHandler.postDelayed(autoHideRunnable, 3000)
    }

    /**
     * 控制系统栏（状态栏 + 导航栏）显隐
     * 隐藏时采用 BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE，用户从边缘滑动可临时唤出
     */
    private fun setSystemBarsVisible(visible: Boolean) {
        val w = window ?: return
        val controller = WindowInsetsControllerCompat(w, w.decorView)
        if (visible) {
            controller.show(WindowInsetsCompat.Type.systemBars())
        } else {
            controller.systemBarsBehavior =
                WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            controller.hide(WindowInsetsCompat.Type.systemBars())
        }
    }

    /**
     * 横竖屏切换后重排 WebView 内容，使 HTML 按新尺寸平铺占满屏幕。
     * 方向切换是异步的（容器尺寸稍后才变），因此监听容器布局变化，
     * 待新宽高真正生效后再注入 JS 更新 viewport 并派发 resize 事件。
     */
    private fun reflowWebViewOnSizeChange() {
        val container = webViewContainer ?: return
        container.addOnLayoutChangeListener(object : View.OnLayoutChangeListener {
            override fun onLayoutChange(
                v: View, left: Int, top: Int, right: Int, bottom: Int,
                oldLeft: Int, oldTop: Int, oldRight: Int, oldBottom: Int
            ) {
                val newW = right - left
                val newH = bottom - top
                val oldW = oldRight - oldLeft
                val oldH = oldBottom - oldTop
                // 仅在尺寸真正变化且有效时触发一次重排
                if ((newW != oldW || newH != oldH) && newW > 0 && newH > 0) {
                    container.removeOnLayoutChangeListener(this)
                    (container.getChildAt(0) as? WebView)?.let { wv ->
                        wv.post { injectReflow(wv) }
                    }
                }
            }
        })
    }

    /**
     * 通知 WebView 内容窗口尺寸已变化。
     * WebView 本身是 MATCH_PARENT，横竖屏切换后已随容器自动填满，
     * 因此只需派发 resize 事件让页面内响应式布局 / canvas 应用重新计算，
     * 不改 viewport、不改 initialScale、不动 body 样式（这些会把内容推出屏幕）。
     */
    private fun injectReflow(wv: WebView) {
        wv.evaluateJavascript(
            "window.dispatchEvent(new Event('resize'));",
            null
        )
        Log.d(TAG, "WebView resize dispatched for new orientation")
    }

    /**
     * 设置 WebView
     */
    private fun setupWebView() {
        if (originalContainer != null) {
            // 优先尝试通过 Renderer 移动 WebView（标准路径）
            val moved = mcpAppsRenderer.moveWebViewToContainer(
                serverId = serverId,
                uiUri = uiUri,
                instanceId = instanceId,
                newContainer = webViewContainer!!,
                activity = activity,
                onPageFinished = {
                    hideSkeleton()
                }
            )
            if (moved != null) {
                Log.d(TAG, "WebView moved from card to fullscreen, instanceId=$instanceId")
                return
            }

            // moveWebViewToContainer 失败（WebView 可能 parent==null 或不在 activeWebViews）
            // 尝试从 originalContainer 中直接取出 WebView 移到全屏容器
            val existingWv = (0 until originalContainer!!.childCount)
                .mapNotNull { originalContainer.getChildAt(it) as? WebView }
                .firstOrNull()
            if (existingWv != null) {
                Log.d(TAG, "Moving WebView from originalContainer directly, instanceId=$instanceId")
                originalContainer.removeView(existingWv)
                existingWv.layoutParams = FrameLayout.LayoutParams(
                    FrameLayout.LayoutParams.MATCH_PARENT,
                    FrameLayout.LayoutParams.MATCH_PARENT
                )
                existingWv.alpha = 0f
                webViewContainer!!.addView(existingWv)
                existingWv.settings.apply {
                    setSupportZoom(true)
                    builtInZoomControls = true
                    displayZoomControls = false
                }
                // 记录为 MovedFromActive，确保退出时走还原流程
                mcpAppsRenderer.markWebViewMovedToFullscreen(
                    instanceId = instanceId,
                    originalContainer = originalContainer
                )
                webViewContainer!!.post {
                    mcpAppsRenderer.applyFullscreenLayoutWithAnimationPublic(existingWv, webViewContainer!!) {
                        hideSkeleton()
                    }
                }
                return
            }

            // originalContainer 中也没有 WebView，创建新的
            Log.w(TAG, "No WebView found in originalContainer, creating new, instanceId=$instanceId")
            createNewWebView()
        } else {
            createNewWebView()
        }
    }

    private fun createNewWebView() {
        Log.d(TAG, "Creating new WebView, instanceId=$instanceId")
        val info = mcpAppsRenderer.createFullscreenWebView(
            serverId = serverId,
            uiUri = uiUri,
            instanceId = instanceId,
            onPageFinished = {
                // WebView 加载完成，隐藏骨架屏
                hideSkeleton()
            }
        )
        webViewContainer?.addView(info.webView, FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.MATCH_PARENT,
            FrameLayout.LayoutParams.MATCH_PARENT
        ))
        info.webView.post {
            info.webView.setLayerType(View.LAYER_TYPE_HARDWARE, null)
            Log.d(TAG, "Hardware layer activated")
        }
    }

    override fun dismiss() {
        if (isDismissing) return
        isDismissing = true

        Log.d(TAG, "Dismissing fullscreen dialog, instanceId=$instanceId")

        // 恢复进入全屏前的屏幕方向，并清理自动隐藏计时器
        autoHideHandler.removeCallbacks(autoHideRunnable)
        if (isLandscapeMode) {
            setSystemBarsVisible(true)
            activity?.requestedOrientation = originalOrientation
            isLandscapeMode = false
        }

        // 从全屏容器分离 WebView（仅移出 + 重置缩放，不做 JS 重置/淡入）
        // JS 重置和骨架屏过渡由 ViewHolder.onWebViewRestored 处理
        val detachedWebView = mcpAppsRenderer.detachFullscreenWebView()

        val targetView = contentView
        if (targetView != null) {
            // 淡出动画
            targetView.post {
                targetView.animate()
                    .alpha(0f)
                    .setDuration(200)
                    .setInterpolator(DecelerateInterpolator())
                    .withEndAction {
                        webViewContainer = null
                        skeletonContainer = null
                        contentView = null
                        headerView = null
                        super.dismiss()

                        // Dialog 关闭后，通知 ViewHolder
                        if (detachedWebView != null) {
                            // MovedFromActive 路径：WebView 需要还原到卡片容器
                            // 走完整流程：骨架屏 → JS 重置 → 稳定检测 → 淡入
                            onWebViewDetached?.invoke(detachedWebView)
                        } else {
                            // Standalone 路径：全屏 WebView 已销毁，通知 ViewHolder 清除全屏等待标志
                            // 这样 bind() 可以正常处理卡片中可能存在的原始 WebView
                            onFullscreenExited?.invoke()
                        }
                    }
                    .start()
            }
        } else {
            // 兜底：无 contentView 时直接清理关闭
            webViewContainer = null
            skeletonContainer = null
            contentView = null
            headerView = null
            super.dismiss()

            if (detachedWebView != null) {
                onWebViewDetached?.invoke(detachedWebView)
            } else {
                onFullscreenExited?.invoke()
            }
        }
    }

    companion object {
        private const val TAG = "MCPAppFullscreenDialog"

        fun show(
            context: Context,
            appName: String,
            serverId: String,
            uiUri: String,
            instanceId: String,
            mcpAppsRenderer: MCPAppsRenderer,
            originalContainer: FrameLayout? = null,
            activity: Activity? = null,
            onShowAnimationEnd: (() -> Unit)? = null,
            onWebViewDetached: ((WebView) -> Unit)? = null,
            onFullscreenExited: (() -> Unit)? = null
        ): MCPAppFullscreenDialog {
            return MCPAppFullscreenDialog(
                context = context,
                appName = appName,
                serverId = serverId,
                uiUri = uiUri,
                instanceId = instanceId,
                mcpAppsRenderer = mcpAppsRenderer,
                originalContainer = originalContainer,
                activity = activity,
                onShowAnimationEnd = onShowAnimationEnd,
                onWebViewDetached = onWebViewDetached,
                onFullscreenExited = onFullscreenExited
            ).apply { show() }
        }
    }
}
