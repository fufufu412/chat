package com.example.chat.ui.components

import android.app.Dialog
import android.content.Context
import android.graphics.Color
import android.os.Build
import android.view.View
import android.view.WindowInsets
import android.view.WindowManager
import android.webkit.WebView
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
 */
class MCPAppFullscreenDialog(
    context: Context,
    private val appName: String,
    private val serverId: String,
    private val uiUri: String,
    private val mcpAppsRenderer: MCPAppsRenderer
) : Dialog(context, android.R.style.Theme_Material_Light_NoActionBar) {

    private var webView: WebView? = null

    init {
        // 先设置内容视图，再设置窗口属性
        setContentView(createContentView())
        setupWindow()
    }

    private fun setupWindow() {
        window?.apply {
            // 全屏显示（但保留状态栏和导航栏）
            setLayout(
                WindowManager.LayoutParams.MATCH_PARENT,
                WindowManager.LayoutParams.MATCH_PARENT
            )

            // 设置状态栏和导航栏颜色
            statusBarColor = Color.WHITE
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
        return LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            setBackgroundColor(Color.parseColor("#F5F5F5"))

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
            // 与卡片样式一致
            radius = (12 * density)
            cardElevation = (1 * density)
            setCardBackgroundColor(Color.WHITE)
            strokeColor = Color.parseColor("#E0E0E0")
            strokeWidth = (0.5f * density).toInt()
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.MATCH_PARENT
            )

            // WebView 容器
            val container = FrameLayout(context).apply {
                id = R.id.fullscreen_webview_container
            }
            addView(container)

            // 创建 WebView
            webView = mcpAppsRenderer.createFullscreenWebView(serverId, uiUri)
            container.addView(webView, FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT
            ))
        }
    }

    override fun dismiss() {
        // 清理 WebView
        webView?.let {
            it.loadUrl("about:blank")
            (it.parent as? FrameLayout)?.removeView(it)
        }
        webView = null
        mcpAppsRenderer.cleanupFullscreen()
        super.dismiss()
    }

    companion object {
        /**
         * 显示全屏 MCP App 对话框
         */
        fun show(
            context: Context,
            appName: String,
            serverId: String,
            uiUri: String,
            mcpAppsRenderer: MCPAppsRenderer
        ): MCPAppFullscreenDialog {
            return MCPAppFullscreenDialog(context, appName, serverId, uiUri, mcpAppsRenderer).apply {
                show()
            }
        }
    }
}
