package com.example.chat.ui.components

import android.app.Activity
import android.app.Dialog
import android.content.Context
import android.graphics.Color
import android.os.Build
import android.util.Log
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
    private val onWebViewDetached: ((WebView) -> Unit)? = null
) : Dialog(context, android.R.style.Theme_Material_Light_NoActionBar) {

    private var webViewContainer: FrameLayout? = null
    private var skeletonContainer: View? = null
    private var contentView: View? = null
    private var headerView: View? = null
    private var isDismissing = false

    init {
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
     * 更新 Header 位置，让内容在状态栏下方显示
     */
    private fun updateHeaderPosition(statusBarHeight: Int, density: Float) {
        headerView?.apply {
            // topPadding = statusBarHeight + 原始 padding (8dp)
            setPadding(
                (12 * density).toInt(),
                statusBarHeight + (8 * density).toInt(),
                (8 * density).toInt(),
                (8 * density).toInt()
            )
        }
    }

    /**
     * 创建内容视图
     * 使用 LinearLayout 实现垂直排列：Header + 内容区域
     * 内容区域使用 FrameLayout 层叠：骨架屏 + WebView 容器
     */
    private fun createContentView(): View {
        val density = context.resources.displayMetrics.density

        return LinearLayout(context).apply {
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

            // 内容区域：使用 FrameLayout 层叠骨架屏和 WebView
            val contentArea = FrameLayout(context).apply {
                // 骨架屏容器（覆盖在 WebView 上方）
                skeletonContainer = createSkeletonView(density)
                addView(skeletonContainer, FrameLayout.LayoutParams(
                    FrameLayout.LayoutParams.MATCH_PARENT,
                    FrameLayout.LayoutParams.MATCH_PARENT
                ))

                // WebView 容器（使用 weight=1 填满剩余空间）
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
            }
            addView(contentArea, LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                0,  // height=0，由 weight 控制
                1f   // weight=1，填满剩余空间
            ))
        }
    }

    /**
     * 创建骨架屏视图
     */
    private fun createSkeletonView(density: Float): View {
        return LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.WHITE)
            setPadding((16 * density).toInt(), (16 * density).toInt(), (16 * density).toInt(), (16 * density).toInt())

            // 标题骨架
            addView(View(context).apply {
                setBackgroundColor("#E0E0E0".toColorInt())
            }, LinearLayout.LayoutParams(
                (200 * density).toInt(),
                (24 * density).toInt()
            ).apply {
                bottomMargin = (16 * density).toInt()
            })

            // 内容骨架行
            for (i in 0 until 3) {
                addView(View(context).apply {
                    setBackgroundColor("#E0E0E0".toColorInt())
                }, LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    (16 * density).toInt()
                ).apply {
                    bottomMargin = (12 * density).toInt()
                })
            }

            // 按钮骨架
            addView(View(context).apply {
                setBackgroundColor("#E0E0E0".toColorInt())
            }, LinearLayout.LayoutParams(
                (120 * density).toInt(),
                (40 * density).toInt()
            ).apply {
                topMargin = (16 * density).toInt()
            })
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
            setPadding(
                (12 * density).toInt(),
                (8 * density).toInt(),  // 临时值，show() 后更新
                (8 * density).toInt(),
                (8 * density).toInt()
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

                        // Dialog 关闭后，通知 ViewHolder 还原 WebView
                        // 走和悬浮窗还原一样的完整流程：骨架屏 → JS 重置 → 稳定检测 → 淡入
                        if (detachedWebView != null) {
                            onWebViewDetached?.invoke(detachedWebView)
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
            onWebViewDetached: ((WebView) -> Unit)? = null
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
                onWebViewDetached = onWebViewDetached
            ).apply { show() }
        }
    }
}
