package com.example.chat.ui.components

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Color
import android.graphics.Outline
import android.util.Log
import android.view.Gravity
import android.view.MotionEvent
import android.view.ScaleGestureDetector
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
 * 支持双指缩放（UI 组件级别）和 WebView 内容缩放
 */
class MCPAppFloatingView(
    context: Context,
    private val appName: String,
    private val messageId: String
) : FrameLayout(context) {

    private val webViewContainer: FrameLayout
    private val dragHandle: View
    private val resizeHandle: View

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

    // 双指缩放
    private val scaleDetector: ScaleGestureDetector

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

        val handleSize = (18 * density).toInt()
        val handleColor = "#1A000000".toColorInt()

        // 左上角拖拽手柄
        dragHandle = View(context).apply {
            layoutParams = LayoutParams(handleSize, handleSize).apply {
                gravity = Gravity.START or Gravity.TOP
            }
            setBackgroundColor(handleColor)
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
            setColorFilter("#804A5C50".toColorInt())
            setBackgroundColor("#30FFFFFF".toColorInt())
            setOnClickListener { onRestore?.invoke(messageId) }
        }
        addView(restoreBtn)

        // 右下角调整大小手柄
        resizeHandle = View(context).apply {
            layoutParams = LayoutParams(handleSize, handleSize).apply {
                gravity = Gravity.END or Gravity.BOTTOM
            }
            setBackgroundColor(handleColor)
            setOnTouchListener(ResizeTouchListener())
        }
        addView(resizeHandle)

        // 双指缩放检测器
        scaleDetector = ScaleGestureDetector(context, object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
            override fun onScale(detector: ScaleGestureDetector): Boolean {
                val scaleFactor = detector.scaleFactor
                val lp = layoutParams
                if (lp is MarginLayoutParams) {
                    val newW = (lp.width * scaleFactor).toInt().coerceIn(minW, screenWidth - (32 * density).toInt())
                    val newH = (lp.height * scaleFactor).toInt().coerceIn(minH, screenHeight - (32 * density).toInt())
                    lp.width = newW
                    lp.height = newH
                    requestLayout()
                }
                return true
            }
        })

        // 默认尺寸和位置（在顶部栏下方）
        val defaultW = (screenWidth * 0.6).toInt()
        val defaultH = (screenHeight * 0.5).toInt()
        layoutParams = MarginLayoutParams(defaultW, defaultH).apply {
            leftMargin = (16 * density).toInt()
            topMargin = (88 * density).toInt()
        }
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(event: MotionEvent): Boolean {
        // 双指缩放交给 ScaleGestureDetector 处理
        scaleDetector.onTouchEvent(event)
        if (scaleDetector.isInProgress) return true
        return super.onTouchEvent(event)
    }

    override fun onInterceptTouchEvent(ev: MotionEvent): Boolean {
        // 双指时拦截事件交给缩放处理
        if (ev.pointerCount >= 2) return true
        return super.onInterceptTouchEvent(ev)
    }

    /**
     * 将 WebView 积入悬浮窗
     */
    fun attachWebView(webView: WebView) {
        (webView.parent as? ViewGroup)?.removeView(webView)

        // 启用 WebView 内容级缩放
        webView.settings.apply {
            setSupportZoom(true)
            builtInZoomControls = true
            displayZoomControls = false  // 隐藏缩放按钮，只保留手势
        }

        webViewContainer.removeAllViews()
        webViewContainer.addView(webView, FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.MATCH_PARENT,
            FrameLayout.LayoutParams.MATCH_PARENT
        ))
        currentWebView = webView
        Log.d(TAG, "WebView attached to floating window with zoom, messageId=$messageId")
    }

    /**
     * 将 WebView 移出悬浮窗（还原给调用方）
     */
    fun detachWebView(): WebView? {
        val wv = currentWebView
        if (wv != null) {
            // 还原时禁用内容级缩放（嵌入模式不需要）
            wv.settings.apply {
                setSupportZoom(false)
                builtInZoomControls = false
            }
            webViewContainer.removeView(wv)
            currentWebView = null
            Log.d(TAG, "WebView detached from floating window, messageId=$messageId")
        }
        return wv
    }

    /**
     * 左上角拖拽监听器
     */
    private inner class DragTouchListener : OnTouchListener {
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