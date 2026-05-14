package com.example.chat.ui.components

import android.app.Dialog
import android.content.Context
import android.graphics.Color
import android.os.Build
import android.util.Log
import android.view.View
import android.view.WindowInsets
import android.view.WindowManager
import android.view.animation.DecelerateInterpolator
import android.widget.FrameLayout
import android.widget.ImageButton
import android.widget.LinearLayout
import android.widget.TextView
import com.example.chat.R
import com.example.chat.core.protocol.mcpapps.MCPAppsRenderer
import com.google.android.material.card.MaterialCardView

/**
 * MCP App 全屏对话框
 * 用于全屏显示 MCP App UI
 * 支持 WebView 移动复用，避免重新渲染
 * 支持缩放过渡动画
 */
class MCPAppFullscreenDialog(
    context: Context,
    private val appName: String,
    private val serverId: String,
    private val uiUri: String,
    private val instanceId: String,  // 实例 ID，用于区分同一 App 的多个实例
    private val mcpAppsRenderer: MCPAppsRenderer,
    private val originalContainer: FrameLayout? = null
) : Dialog(context, android.R.style.Theme_Material_Light_NoActionBar) {

    private var webViewContainer: FrameLayout? = null
    private var movedFromContainer: FrameLayout? = null
    private var contentView: View? = null
    private var cardContainer: MaterialCardView? = null
    private var isDismissing = false

    init {
        // 先设置内容视图，再设置窗口属性
        contentView = createContentView()
        setContentView(contentView!!)
        setupWindow()
    }

    override fun show() {
        super.show()
        // 入场动画：淡入 + 轻微放大
        contentView?.alpha = 0f
        contentView?.scaleX = 0.95f
        contentView?.scaleY = 0.95f
        contentView?.animate()
            ?.alpha(1f)
            ?.scaleX(1f)
            ?.scaleY(1f)
            ?.setDuration(250)
            ?.setInterpolator(DecelerateInterpolator())
            ?.start()
    }

    private fun setupWindow() {
        window?.apply {
            // 全屏显示（但保留状态栏和导航栏）
            setLayout(
                WindowManager.LayoutParams.MATCH_PARENT,
                WindowManager.LayoutParams.MATCH_PARENT
            )

            // 设置透明背景，以便动画效果更好
            setBackgroundDrawableResource(android.R.color.transparent)

            // 设置状态栏和导航栏颜色
            statusBarColor = Color.TRANSPARENT
            navigationBarColor = Color.parseColor("#F5F5F5")

            // 设置状态栏图标为深色（浅色背景）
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

    private fun createContentView(): View {
        return LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.parseColor("#F5F5F5"))

            // 禁止裁剪超出边界的内容（缩放时内容可能超出边界）
            clipChildren = false
            clipToPadding = false

            // Chrome 风格标题栏
            addView(createHeader())

            // WebView 容器（带圆角和阴影）
            addView(createWebViewContainer(), LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                0,
                1f
            ).apply {
                // 与卡片样式一致的边距
                val density = context.resources.displayMetrics.density
                setMargins((8 * density).toInt(), 0, (8 * density).toInt(), (8 * density).toInt())
            })
        }
    }

    private fun createHeader(): View {
        // 获取状态栏高度并添加 padding
        val statusBarHeight = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val windowMetrics = context.getSystemService(android.view.WindowManager::class.java).currentWindowMetrics
            val insets = windowMetrics.windowInsets.getInsetsIgnoringVisibility(WindowInsets.Type.statusBars())
            insets.top
        } else {
            @Suppress("DEPRECATION")
            val resourceId = context.resources.getIdentifier("status_bar_height", "dimen", "android")
            if (resourceId > 0) context.resources.getDimensionPixelSize(resourceId) else 0
        }

        // 标题栏高度 36dp + 状态栏高度
        val density = context.resources.displayMetrics.density
        val headerHeight = (36 * density).toInt() + statusBarHeight

        return LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            setBackgroundColor(Color.parseColor("#F5F5F5"))
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                headerHeight
            )
            setPadding((12 * density).toInt(), statusBarHeight + (9 * density).toInt(), (8 * density).toInt(), 0)
            gravity = android.view.Gravity.CENTER_VERTICAL

            // Chrome 风格窗口控制按钮
            addView(createWindowButtons())

            // 应用名称 - 与卡片样式一致
            addView(TextView(context).apply {
                text = appName
                textSize = 12f
                setTextColor(Color.parseColor("#5F6368"))
                setPadding((12 * density).toInt(), 0, 0, 0)
                typeface = android.graphics.Typeface.create("sans-serif-medium", android.graphics.Typeface.NORMAL)
            }, LinearLayout.LayoutParams(
                0,
                LinearLayout.LayoutParams.WRAP_CONTENT,
                1f
            ))

            // 最小化按钮 - 与卡片全屏按钮样式一致
            addView(ImageButton(context).apply {
                setImageResource(R.drawable.ic_minimize)
                val outValue = android.util.TypedValue()
                context.theme.resolveAttribute(android.R.attr.selectableItemBackgroundBorderless, outValue, true)
                setBackgroundResource(outValue.resourceId)
                layoutParams = LinearLayout.LayoutParams((28 * density).toInt(), (28 * density).toInt())
                setPadding((4 * density).toInt(), (4 * density).toInt(), (4 * density).toInt(), (4 * density).toInt())
                setColorFilter(Color.parseColor("#5F6368"))
                setOnClickListener {
                    dismiss()
                }
            })
        }
    }

    private fun createWindowButtons(): View {
        val density = context.resources.displayMetrics.density
        return LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL

            // 关闭按钮（红色）- 10dp x 10dp
            addView(View(context).apply {
                setBackgroundResource(R.drawable.circle_red)
            }, LinearLayout.LayoutParams((10 * density).toInt(), (10 * density).toInt()).apply {
                marginEnd = (6 * density).toInt()
            })

            // 最小化按钮（黄色）- 10dp x 10dp
            addView(View(context).apply {
                setBackgroundResource(R.drawable.circle_yellow)
            }, LinearLayout.LayoutParams((10 * density).toInt(), (10 * density).toInt()).apply {
                marginEnd = (6 * density).toInt()
            })

            // 最大化按钮（绿色）- 10dp x 10dp
            addView(View(context).apply {
                setBackgroundResource(R.drawable.circle_green)
            }, LinearLayout.LayoutParams((10 * density).toInt(), (10 * density).toInt()))
        }
    }

    private fun createWebViewContainer(): View {
        val density = context.resources.displayMetrics.density
        return MaterialCardView(context).apply {
            // 全屏模式：移除边框和圆角，让内容完全填充
            radius = 0f
            cardElevation = 0f
            setCardBackgroundColor(Color.WHITE)
            strokeColor = Color.TRANSPARENT
            strokeWidth = 0
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.MATCH_PARENT
            )

            // 禁止裁剪超出边界的内容（缩放时内容可能超出卡片边界）
            clipChildren = false
            clipToPadding = false
            // 禁止按轮廓裁剪（圆角裁剪）
            clipToOutline = false

            // 保存卡片容器引用
            cardContainer = this

            // WebView 容器
            webViewContainer = FrameLayout(context).apply {
                id = R.id.fullscreen_webview_container
                // 禁止裁剪
                clipChildren = false
                clipToPadding = false
            }
            addView(webViewContainer)

            // 尝试移动已存在的 WebView（通过 instanceId 查找）
            if (originalContainer != null) {
                movedFromContainer = mcpAppsRenderer.moveWebViewToContainer(
                    serverId = serverId,
                    uiUri = uiUri,
                    instanceId = instanceId,
                    newContainer = webViewContainer!!
                )
                if (movedFromContainer != null) {
                    Log.d("MCPAppFullscreen", "WebView moved from card to fullscreen (reuse), instanceId=$instanceId")
                } else {
                    // 没有找到可移动的 WebView，创建新的
                    Log.d("MCPAppFullscreen", "No WebView found, creating new one, instanceId=$instanceId")
                    val webView = mcpAppsRenderer.createFullscreenWebView(serverId, uiUri, instanceId)
                    webViewContainer?.addView(webView, FrameLayout.LayoutParams(
                        FrameLayout.LayoutParams.MATCH_PARENT,
                        FrameLayout.LayoutParams.MATCH_PARENT
                    ))
                }
            } else {
                // 没有提供原容器，创建新的 WebView
                Log.d("MCPAppFullscreen", "No original container, creating new WebView")
                val webView = mcpAppsRenderer.createFullscreenWebView(serverId, uiUri, instanceId)
                webViewContainer?.addView(webView, FrameLayout.LayoutParams(
                    FrameLayout.LayoutParams.MATCH_PARENT,
                    FrameLayout.LayoutParams.MATCH_PARENT
                ))
            }
        }
    }

    override fun dismiss() {
        if (isDismissing) return
        isDismissing = true

        // 退出动画：淡出 + 缩小
        contentView?.animate()
            ?.alpha(0f)
            ?.scaleX(0.9f)
            ?.scaleY(0.9f)
            ?.setDuration(200)
            ?.setInterpolator(DecelerateInterpolator())
            ?.withEndAction {
                // 如果 WebView 是移动过来的，移回原容器
                if (movedFromContainer != null) {
                    mcpAppsRenderer.moveWebViewBack(
                        serverId = serverId,
                        uiUri = uiUri,
                        instanceId = instanceId,
                        originalContainer = movedFromContainer!!
                    )
                    Log.d("MCPAppFullscreen", "WebView moved back to card, instanceId=$instanceId")
                } else {
                    // 清理新创建的 WebView
                    mcpAppsRenderer.cleanupFullscreen()
                }
                webViewContainer = null
                movedFromContainer = null
                contentView = null
                cardContainer = null
                super.dismiss()
            }
            ?.start()
    }

    companion object {
        private const val TAG = "MCPAppFullscreenDialog"

        /**
         * 显示全屏 MCP App 对话框（复用 WebView，支持多实例）
         * @param originalContainer 卡片中的 WebView 容器，用于移动复用
         * @param instanceId 实例 ID，用于区分同一 App 的多个实例
         */
        fun show(
            context: Context,
            appName: String,
            serverId: String,
            uiUri: String,
            instanceId: String,
            mcpAppsRenderer: MCPAppsRenderer,
            originalContainer: FrameLayout? = null
        ): MCPAppFullscreenDialog {
            return MCPAppFullscreenDialog(
                context = context,
                appName = appName,
                serverId = serverId,
                uiUri = uiUri,
                instanceId = instanceId,
                mcpAppsRenderer = mcpAppsRenderer,
                originalContainer = originalContainer
            ).apply {
                show()
            }
        }
    }
}
