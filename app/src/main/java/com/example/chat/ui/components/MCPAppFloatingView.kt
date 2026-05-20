package com.example.chat.ui.components

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Color
import android.graphics.Outline
import android.util.Log
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.ViewOutlineProvider
import android.webkit.WebView
import android.widget.FrameLayout
import android.widget.ImageButton
import androidx.core.graphics.toColorInt
import com.example.chat.R

/**
 * MCP App 悬浮窗 View
 *
 * 设计：无边框，右上角恢复按钮，左上角拖拽手柄，右下角调整大小手柄
 * 支持双指缩放（WebView 内容级缩放，与全屏模式一致）
 */
class MCPAppFloatingView(
    context: Context,
    private val appName: String,
    private val messageId: String
) : FrameLayout(context) {

    private val webViewContainer: FrameLayout
    private val dragHandle: ImageButton
    private val resizeHandle: ImageButton
    private val pinBtn: ImageButton

    /** 是否固定位置（固定后不可拖拽） */
    var isPinned = false
        private set

    /** WebView 移入/移出回调 */
    var onRestore: ((messageId: String) -> Unit)? = null
    var onClose: ((messageId: String) -> Unit)? = null

    /** 当前持有的 WebView 引用 */
    var currentWebView: WebView? = null
        private set

    private val density = context.resources.displayMetrics.density
    private val screenWidth = context.resources.displayMetrics.widthPixels
    private val screenHeight = context.resources.displayMetrics.heightPixels

    // 最小/最大尺寸（dp 转 px）
    private val minW = (200 * density).toInt()
    private val minH = (250 * density).toInt()

    init {
        // 无边框：圆角 + 阴影
        elevation = 6f * density
        outlineProvider = object : ViewOutlineProvider() {
            override fun getOutline(view: View, outline: Outline) {
                outline.setRoundRect(0, 0, view.width, view.height, 10f * density)
            }
        }
        clipToOutline = true
        setBackgroundColor(Color.WHITE)

        // WebView 容器（填满整个悬浮窗）
        webViewContainer = FrameLayout(context).apply {
            id = R.id.floating_webview_container
            layoutParams = LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT)
        }
        addView(webViewContainer)

        val handleSize = (28 * density).toInt()
        val handleColor = "#804A5C50".toColorInt()

        // 左上角拖拽手柄（移动图标）
        dragHandle = ImageButton(context).apply {
            setImageResource(R.drawable.ic_drag_move)
            val outValue = android.util.TypedValue()
            context.theme.resolveAttribute(android.R.attr.selectableItemBackgroundBorderless, outValue, true)
            setBackgroundResource(outValue.resourceId)
            layoutParams = LayoutParams(handleSize, handleSize).apply {
                gravity = Gravity.START or Gravity.TOP
                topMargin = (4 * density).toInt()
                marginStart = (4 * density).toInt()
            }
            setPadding((4 * density).toInt(), (4 * density).toInt(), (4 * density).toInt(), (4 * density).toInt())
            setColorFilter(handleColor)
            contentDescription = "拖拽移动"
            setOnTouchListener(DragTouchListener())
        }
        addView(dragHandle)

        // 右上角恢复按钮
        val restoreBtn = ImageButton(context).apply {
            setImageResource(R.drawable.ic_minimize)
            val outValue = android.util.TypedValue()
            context.theme.resolveAttribute(android.R.attr.selectableItemBackgroundBorderless, outValue, true)
            setBackgroundResource(outValue.resourceId)
            val size = (32 * density).toInt()
            layoutParams = LayoutParams(size, size).apply {
                gravity = Gravity.END or Gravity.TOP
                topMargin = (4 * density).toInt()
                marginEnd = (4 * density).toInt()
            }
            setPadding((6 * density).toInt(), (6 * density).toInt(), (6 * density).toInt(), (6 * density).toInt())
            setColorFilter(handleColor)
            setOnClickListener { onRestore?.invoke(messageId) }
            contentDescription = "还原到消息"
        }
        addView(restoreBtn)

        // 左下角固定按钮
        pinBtn = ImageButton(context).apply {
            setImageResource(R.drawable.ic_pin)
            val outValue = android.util.TypedValue()
            context.theme.resolveAttribute(android.R.attr.selectableItemBackgroundBorderless, outValue, true)
            setBackgroundResource(outValue.resourceId)
            val size = (32 * density).toInt()
            layoutParams = LayoutParams(size, size).apply {
                gravity = Gravity.START or Gravity.BOTTOM
                bottomMargin = (4 * density).toInt()
                marginStart = (4 * density).toInt()
            }
            setPadding((6 * density).toInt(), (6 * density).toInt(), (6 * density).toInt(), (6 * density).toInt())
            setColorFilter(handleColor)
            contentDescription = "固定位置"
            setOnClickListener { togglePin() }
        }
        addView(pinBtn)

        // 右下角调整大小手柄（缩放图标）
        resizeHandle = ImageButton(context).apply {
            setImageResource(R.drawable.ic_resize_handle)
            val outValue = android.util.TypedValue()
            context.theme.resolveAttribute(android.R.attr.selectableItemBackgroundBorderless, outValue, true)
            setBackgroundResource(outValue.resourceId)
            layoutParams = LayoutParams(handleSize, handleSize).apply {
                gravity = Gravity.END or Gravity.BOTTOM
                bottomMargin = (4 * density).toInt()
                marginEnd = (4 * density).toInt()
            }
            setPadding((4 * density).toInt(), (4 * density).toInt(), (4 * density).toInt(), (4 * density).toInt())
            setColorFilter(handleColor)
            contentDescription = "调整大小"
            setOnTouchListener(ResizeTouchListener())
        }
        addView(resizeHandle)

        // 默认尺寸和位置（在顶部栏下方）
        val defaultW = (screenWidth * 0.6).toInt()
        val defaultH = (screenHeight * 0.5).toInt()
        layoutParams = MarginLayoutParams(defaultW, defaultH).apply {
            leftMargin = (16 * density).toInt()
            topMargin = (88 * density).toInt()
        }
    }

    /**
     * 将 WebView 移入悬浮窗
     */
    fun attachWebView(webView: WebView) {
        (webView.parent as? ViewGroup)?.removeView(webView)

        // 启用 WebView 内容级缩放
        webView.settings.apply {
            setSupportZoom(true)
            builtInZoomControls = true
            displayZoomControls = false  // 隐藏缩放按钮，只保留手势
        }

        // 重置 WebView 布局参数，确保使用 MATCH_PARENT
        // WebView 从消息气泡移入时可能保留了固定高度，需要强制重置
        webView.layoutParams = FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.MATCH_PARENT,
            FrameLayout.LayoutParams.MATCH_PARENT
        )

        webViewContainer.removeAllViews()
        webViewContainer.addView(webView)
        currentWebView = webView

        // 强制 WebView 重新测量，确保跟随悬浮窗尺寸
        webView.requestLayout()

        // 提取 WebView 内容的背景色并应用到悬浮窗
        syncBackgroundColorFromWebView()

        Log.d(TAG, "WebView attached to floating window with zoom, messageId=$messageId")
    }

    /**
     * 从 WebView 中提取 HTML 页面背景色并同步到悬浮窗容器
     *
     * 直接获取 HTML 页面实际显示的背景色
     */
    private fun syncBackgroundColorFromWebView() {
        val webView = currentWebView ?: return

        // 延迟执行，确保 WebView 页面已完全渲染
        webView.postDelayed({
            doSyncBackgroundColor(webView)
        }, 500)  // 等待 500ms 让页面渲染完成
    }

    private fun doSyncBackgroundColor(webView: WebView) {
        // 使用 JavaScript 提取 HTML 页面背景色
        webView.evaluateJavascript("""
            (function() {
                try {
                    // 直接获取 body 的背景色
                    var bodyBg = window.getComputedStyle(document.body).backgroundColor;
                    console.log('[BG] body background: ' + bodyBg);

                    // 如果 body 有有效背景色，直接返回
                    if (bodyBg && bodyBg !== 'rgba(0, 0, 0, 0)' && bodyBg !== 'transparent') {
                        return bodyBg;
                    }

                    // 否则获取 html 的背景色
                    var htmlBg = window.getComputedStyle(document.documentElement).backgroundColor;
                    console.log('[BG] html background: ' + htmlBg);

                    if (htmlBg && htmlBg !== 'rgba(0, 0, 0, 0)' && htmlBg !== 'transparent') {
                        return htmlBg;
                    }

                    // 回退到白色
                    return '#ffffff';
                } catch(e) {
                    console.error('[BG] Error:', e);
                    return '#ffffff';
                }
            })();
        """.trimIndent()) { result ->
            Log.d(TAG, "HTML background color result: $result")

            // 解析返回的颜色值
            val color = parseCssColor(result)
            if (color != null) {
                // 在主线程更新背景色
                post {
                    setBackgroundColor(color)
                    webViewContainer.setBackgroundColor(color)
                    Log.d(TAG, "Synced background color: ${Integer.toHexString(color)}")
                }
            } else {
                Log.w(TAG, "Failed to parse color: $result")
            }
        }
    }

    /**
     * 解析 CSS 颜色值为 Android Color Int
     * 支持格式：rgb(r, g, b), rgba(r, g, b, a), #rrggbb, #rgb
     */
    private fun parseCssColor(cssColor: String): Int? {
        val trimmed = cssColor.trim().removeSurrounding("\"")

        return when {
            // rgb(r, g, b) 或 rgba(r, g, b, a)
            trimmed.startsWith("rgb") -> {
                val values = trimmed
                    .removePrefix("rgba(").removePrefix("rgb(")
                    .removeSuffix(")")
                    .split(",")
                    .map { it.trim().toFloatOrNull() ?: 0f }

                if (values.size >= 3) {
                    val r = values[0].toInt().coerceIn(0, 255)
                    val g = values[1].toInt().coerceIn(0, 255)
                    val b = values[2].toInt().coerceIn(0, 255)
                    val a = if (values.size >= 4) values[3].coerceIn(0f, 1f) else 1f
                    Color.argb((a * 255).toInt(), r, g, b)
                } else null
            }
            // #rrggbb 或 #rgb
            trimmed.startsWith("#") -> {
                try {
                    trimmed.toColorInt()
                } catch (e: Exception) {
                    null
                }
            }
            else -> null
        }
    }

    /**
     * 将 WebView 移出悬浮窗（还原给调用方）
     *
     * 重置悬浮期间的缩放状态变更：
     * 1. 禁用缩放 + 重置缩放比例
     * 2. CSS/viewport 的 JS 重置由 onWebViewRestored 统一执行（可配合骨架屏时机控制）
     */
    fun detachWebView(): WebView? {
        val wv = currentWebView
        if (wv != null) {
            // 还原时禁用内容级缩放（嵌入模式不需要）
            wv.settings.apply {
                setSupportZoom(false)
                builtInZoomControls = false
            }
            // 重置缩放比例到 100%，避免还原后高度计算异常
            wv.setInitialScale(100)
            webViewContainer.removeView(wv)
            currentWebView = null
            Log.d(TAG, "WebView detached from floating window, messageId=$messageId")
        }
        return wv
    }

    /**
     * 切换固定状态
     * 固定后禁止拖拽移动，图标变为实心图钉
     */
    private fun togglePin() {
        isPinned = !isPinned
        if (isPinned) {
            pinBtn.setImageResource(R.drawable.ic_pin_off)
            pinBtn.contentDescription = "取消固定"
            dragHandle.isEnabled = false
            dragHandle.alpha = 0.3f
            Log.d(TAG, "Floating window pinned, messageId=$messageId")
        } else {
            pinBtn.setImageResource(R.drawable.ic_pin)
            pinBtn.contentDescription = "固定位置"
            dragHandle.isEnabled = true
            dragHandle.alpha = 1f
            Log.d(TAG, "Floating window unpinned, messageId=$messageId")
        }
    }

    /**
     * 左上角拖拽监听器
     */
    private inner class DragTouchListener : OnTouchListener {
        private var lastX = 0f
        private var lastY = 0f

        @SuppressLint("ClickableViewAccessibility")
        override fun onTouch(v: View, event: MotionEvent): Boolean {
            if (isPinned) return false
            when (event.action) {
                MotionEvent.ACTION_DOWN -> {
                    lastX = event.rawX
                    lastY = event.rawY
                    return true
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = event.rawX - lastX
                    val dy = event.rawY - lastY
                    lastX = event.rawX
                    lastY = event.rawY

                    val margin = (8 * density)
                    x = (x + dx).coerceIn(margin - width + margin, screenWidth - margin)
                    y = (y + dy).coerceIn(margin - height + margin, screenHeight - margin)
                    return true
                }
            }
            return false
        }
    }

    /**
     * 右下角调整大小监听器
     */
    private inner class ResizeTouchListener : OnTouchListener {
        private var lastX = 0f
        private var lastY = 0f

        @SuppressLint("ClickableViewAccessibility")
        override fun onTouch(v: View, event: MotionEvent): Boolean {
            when (event.action) {
                MotionEvent.ACTION_DOWN -> {
                    lastX = event.rawX
                    lastY = event.rawY
                    return true
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = (event.rawX - lastX).toInt()
                    val dy = (event.rawY - lastY).toInt()
                    lastX = event.rawX
                    lastY = event.rawY

                    val lp = layoutParams
                    if (lp is MarginLayoutParams) {
                        val newW = (lp.width + dx).coerceIn(minW, screenWidth - (32 * density).toInt())
                        val newH = (lp.height + dy).coerceIn(minH, screenHeight - (32 * density).toInt())
                        lp.width = newW
                        lp.height = newH
                        requestLayout()

                        // 强制 WebView 重新测量，确保跟随悬浮窗尺寸变化
                        // WebView 可能因为之前的测量缓存而不会自动调整
                        currentWebView?.let { wv ->
                            wv.layoutParams = FrameLayout.LayoutParams(
                                FrameLayout.LayoutParams.MATCH_PARENT,
                                FrameLayout.LayoutParams.MATCH_PARENT
                            )
                            wv.requestLayout()
                        }
                    }
                    return true
                }
            }
            return false
        }
    }

    companion object {
        private const val TAG = "MCPAppFloatingView"
    }
}