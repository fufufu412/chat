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
 * @deprecated 已被 SplitPane 替代，分屏模式取代悬浮窗模式
 * 保留此类以兼容可能的非 MCP App 调用方
 */
@Deprecated("Use SplitPane instead", ReplaceWith("SplitPane"))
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
        // 圆角 + 阴影
        elevation = 6f * density
        outlineProvider = object : ViewOutlineProvider() {
            override fun getOutline(view: View, outline: Outline) {
                outline.setRoundRect(0, 0, view.width, view.height, 10f * density)
            }
        }
        clipToOutline = true
        setBackgroundColor(Color.WHITE)

        // WebView 容器（四边内边距避开按钮区域）
        // 缩小按钮到 16dp，padding 设为 20dp（按钮 + 4dp 间隙）
        val btnZone = (20 * density).toInt()
        webViewContainer = FrameLayout(context).apply {
            id = R.id.floating_webview_container
            layoutParams = LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT)
            setPadding(btnZone, btnZone, btnZone, btnZone)
        }
        addView(webViewContainer)

        val handleSize = (16 * density).toInt()
        val handleColor = "#804A5C50".toColorInt()

        // 左上角拖拽手柄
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
            setPadding((2 * density).toInt(), (2 * density).toInt(), (2 * density).toInt(), (2 * density).toInt())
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
            val size = (16 * density).toInt()
            layoutParams = LayoutParams(size, size).apply {
                gravity = Gravity.END or Gravity.TOP
                topMargin = (4 * density).toInt()
                marginEnd = (4 * density).toInt()
            }
            setPadding((2 * density).toInt(), (2 * density).toInt(), (2 * density).toInt(), (2 * density).toInt())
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
            val size = (16 * density).toInt()
            layoutParams = LayoutParams(size, size).apply {
                gravity = Gravity.START or Gravity.BOTTOM
                bottomMargin = (4 * density).toInt()
                marginStart = (4 * density).toInt()
            }
            setPadding((2 * density).toInt(), (2 * density).toInt(), (2 * density).toInt(), (2 * density).toInt())
            setColorFilter(handleColor)
            contentDescription = "固定位置"
            setOnClickListener { togglePin() }
        }
        addView(pinBtn)

        // 右下角调整大小手柄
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
            setPadding((2 * density).toInt(), (2 * density).toInt(), (2 * density).toInt(), (2 * density).toInt())
            setColorFilter(handleColor)
            contentDescription = "调整大小"
            setOnTouchListener(ResizeTouchListener())
        }
        addView(resizeHandle)

        // 默认尺寸和位置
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

        Log.d(TAG, "WebView attached to floating window with zoom, messageId=$messageId")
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