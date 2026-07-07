package com.example.chat.ui.components

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Color
import android.graphics.Typeface
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.webkit.WebView
import android.widget.FrameLayout
import android.widget.ImageButton
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.graphics.toColorInt
import com.example.chat.R
import com.example.chat.ui.chat.mcpapp.view.SplitPaneTransitionMask

/**
 * 分屏面板
 *
 * 单个分屏面板，包含 Chrome 风格 Header + WebView 容器。
 * （位置和大小由 SplitViewContainer 管理）
 */
@SuppressLint("ViewConstructor")
class SplitPane(
    context: Context,
    private val appName: String,
    private val messageId: String
) : FrameLayout(context) {

    companion object {
        private const val TAG = "SplitPane"
        private const val HEADER_HEIGHT_DP = 32f
    }

    // ---- 子 View ----
    private val headerView: View
    /**
     * WebView 容器（对外暴露，供 [WebViewHost.SplitIn] 查询和操作）
     */
    val webViewContainer: FrameLayout
    private lateinit var collapsedOverlay: View
    private lateinit var btnCollapse: ImageButton

    // ---- 状态 ----
    var currentWebView: WebView? = null
        private set
    var isCollapsed: Boolean = false
        private set

    // ---- 回调 ----
    var onRestore: ((messageId: String) -> Unit)? = null
    var onClose: ((messageId: String) -> Unit)? = null
    var onCollapseChanged: ((messageId: String, collapsed: Boolean) -> Unit)? = null

    private val density = context.resources.displayMetrics.density

    /**
     * WebView 自适应缩放期间的"友好过渡蒙版"。
     * 详见 [SplitPaneTransitionMask]。
     */
    private var transitionMask: SplitPaneTransitionMask? = null

    init {
        // 白色背景 + 轻微阴影
        setBackgroundColor(Color.WHITE)
        elevation = 2f * density

        // Header
        headerView = createHeader()
        val headerHeight = (HEADER_HEIGHT_DP * density).toInt()
        // 使用 FrameLayout.LayoutParams 显式指定 header 高度
        addView(headerView, LayoutParams(LayoutParams.MATCH_PARENT, headerHeight))

        // WebView 容器
        webViewContainer = FrameLayout(context).apply {
            id = R.id.split_pane_webview_container
        }
        // webViewContainer 高度在 onMeasure 中动态计算（MATCH_PARENT - headerHeight）
        addView(webViewContainer, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))

        // 确保缩放动画不被裁剪（WebView 缩放移动动画时可能超出容器边界）
        webViewContainer.clipChildren = false

        // 折叠覆盖层：当 pane 折叠时显示（内容已隐藏，仅显示提示文字+取消分屏按钮）
        collapsedOverlay = android.widget.FrameLayout(context).apply {
            layoutParams = LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT)
            setBackgroundColor(android.graphics.Color.WHITE)
            visibility = View.GONE

            addView(android.widget.TextView(context).apply {
                text = "WebView 已折叠"
                textSize = 13f
                setTextColor("#999999".toColorInt())
                gravity = android.view.Gravity.CENTER
                layoutParams = LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT)
            })
        }
        addView(collapsedOverlay)

        // 过渡蒙版（默认 GONE）：
        // 用骨架闪烁提供 WebView 自适应缩放期间的视觉遮罩，
        // 避免用户在 HTML resize/layout 突变时看到中间状态。
        // z-order：在 webViewContainer 之上、collapsedOverlay 之下 —— 不阻塞折叠覆盖层。
        transitionMask = SplitPaneTransitionMask(context).apply {
            layoutParams = LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT)
        }
        addView(transitionMask)
    }

    /**
     * 创建 Chrome 风格 Header
     */
    @SuppressLint("SetTextI18n")
    private fun createHeader(): View {
        val headerHeight = (HEADER_HEIGHT_DP * density).toInt()
        val handleColor = "#804A5C50".toColorInt()

        return LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            setBackgroundColor("#F5F5F5".toColorInt())
            setPadding(
                (8 * density).toInt(), 0,
                (4 * density).toInt(), 0
            )
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LayoutParams(LayoutParams.MATCH_PARENT, headerHeight).apply {
                gravity = Gravity.TOP
            }

            // Chrome 风格窗口按钮（红黄绿点）
            addView(createWindowButtons())

            // 应用名称
            addView(TextView(context).apply {
                text = appName
                textSize = 11f
                setTextColor("#5F6368".toColorInt())
                setPadding((8 * density).toInt(), 0, 0, 0)
                typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
                ellipsize = TextUtils.TruncateAt.END
                maxLines = 1
            }, LinearLayout.LayoutParams(
                0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f
            ))

            // 折叠/展开按钮
            btnCollapse = ImageButton(context).apply {
                setImageResource(R.drawable.ic_expand_more)
                rotation = 180f  // 展开状态：朝上的箭头（点击收起）
                val outValue = android.util.TypedValue()
                context.theme.resolveAttribute(android.R.attr.selectableItemBackgroundBorderless, outValue, true)
                setBackgroundResource(outValue.resourceId)
                val size = (24 * density).toInt()
                layoutParams = LinearLayout.LayoutParams(size, size).apply {
                    marginEnd = (2 * density).toInt()
                }
                setPadding((4 * density).toInt(), (4 * density).toInt(), (4 * density).toInt(), (4 * density).toInt())
                setColorFilter(handleColor)
                contentDescription = "收起"
                setOnClickListener { toggleCollapse() }
            }

            // 还原按钮
            addView(ImageButton(context).apply {
                setImageResource(R.drawable.ic_minimize)
                val outValue = android.util.TypedValue()
                context.theme.resolveAttribute(android.R.attr.selectableItemBackgroundBorderless, outValue, true)
                setBackgroundResource(outValue.resourceId)
                val size = (24 * density).toInt()
                layoutParams = LinearLayout.LayoutParams(size, size).apply {
                    marginEnd = (2 * density).toInt()
                }
                setPadding((4 * density).toInt(), (4 * density).toInt(), (4 * density).toInt(), (4 * density).toInt())
                setColorFilter(handleColor)
                setOnClickListener { onRestore?.invoke(messageId) }
                contentDescription = "还原到消息"
            })

            // 关闭按钮
            addView(ImageButton(context).apply {
                setImageResource(R.drawable.ic_close)
                val outValue = android.util.TypedValue()
                context.theme.resolveAttribute(android.R.attr.selectableItemBackgroundBorderless, outValue, true)
                setBackgroundResource(outValue.resourceId)
                val size = (24 * density).toInt()
                layoutParams = LinearLayout.LayoutParams(size, size)
                setPadding((4 * density).toInt(), (4 * density).toInt(), (4 * density).toInt(), (4 * density).toInt())
                setColorFilter(handleColor)
                setOnClickListener { onClose?.invoke(messageId) }
                contentDescription = "关闭"
            })
        }
    }

    private fun createWindowButtons(): View {
        return LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL

            addView(android.view.View(context).apply {
                setBackgroundResource(R.drawable.circle_red)
            }, LinearLayout.LayoutParams((8 * density).toInt(), (8 * density).toInt()).apply {
                marginEnd = (4 * density).toInt()
            })

            addView(android.view.View(context).apply {
                setBackgroundResource(R.drawable.circle_yellow)
            }, LinearLayout.LayoutParams((8 * density).toInt(), (8 * density).toInt()).apply {
                marginEnd = (4 * density).toInt()
            })

            addView(android.view.View(context).apply {
                setBackgroundResource(R.drawable.circle_green)
            }, LinearLayout.LayoutParams((8 * density).toInt(), (8 * density).toInt()))
        }
    }

    /**
     * 将 WebView 移入分屏面板
     */
    fun attachWebView(webView: WebView) {
        (webView.parent as? ViewGroup)?.removeView(webView)

        // 启用 WebView 内容级缩放（分屏模式需要）
        webView.settings.apply {
            setSupportZoom(true)
            builtInZoomControls = true
            displayZoomControls = false
        }

        // 重置 WebView 布局参数
        webView.layoutParams = FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.MATCH_PARENT,
            FrameLayout.LayoutParams.MATCH_PARENT
        )

        webViewContainer.removeAllViews()
        webViewContainer.addView(webView)
        currentWebView = webView
        webView.requestLayout()
        // 触发 JavaScript 重新计算尺寸
        webView.evaluateJavascript("window.dispatchEvent(new Event('resize'));", null)
        // 进入分屏 → 显示过渡蒙版，盖住 WebView 的初始 resize/layout 阶段
        // 具体的隐藏时机由调用方决定（hero 动画结束后 / 拖拽释放后 等）
        transitionMask?.show(reason = "ENTER")
    }

    /**
     * 拖拽期间的蒙版——用一个不透明的分隔层遮挡 WebView 内容，
     * 避免拖拽时 WebView 内容跟随面板缩放产生性能开销。
     * 相比动态加减子 View（会干扰 WebView 的 layout 计算），
     * 采用固定一个 overlay View 来切换可见性的方式。
     */
    private var dragMask: View? = null
    private var originalContainerBg: Int = android.graphics.Color.WHITE

    /** 显示拖拽蒙版：用浅灰背景覆盖 WebView */
    fun showDragMask() {
        // 直接把 webViewContainer 背景色设成浅灰（掩盖 WebView 内容）
        // 恢复时再把背景设回白色
        webViewContainer.setBackgroundColor(android.graphics.Color.parseColor("#F0F0F0"))
        webViewContainer.setTag(com.example.chat.R.id.split_pane_webview_container, true)
    }

    /** 隐藏拖拽蒙版：恢复 WebView 容器背景 */
    fun hideDragMask() {
        webViewContainer.setBackgroundColor(android.graphics.Color.TRANSPARENT)
        webViewContainer.setTag(com.example.chat.R.id.split_pane_webview_container, null)
    }

    /** 强制 WebView 重新计算尺寸（拖拽结束后调用，含兜底机制） */
    fun forceWebViewReflow() {
        currentWebView?.let { wv ->
            doForceReflow(wv, 0)
        }
    }

    /**
     * 拖拽分割线释放后由 [SplitViewContainer] 调用：
     * 短暂显示过渡蒙版，等 webViewContainer 尺寸稳定后淡出。
     *
     * 设计意图：拖拽中已有 [showDragMask]（浅灰背景）骗过视觉，但释放后
     * HTML 内容的 resize/重排是瞬间突变的。本方法提供约 100~250ms 的
     * 友好过渡，覆盖从"尺寸已更新"到"HTML 完成 reflow"的窗口期。
     */
    fun notifyDragResizeEnd() {
        val mask = transitionMask ?: return
        if (webViewContainer.visibility != View.VISIBLE || currentWebView == null) {
            // 折叠中或无 WebView 时跳过（折叠面板不应该闪烁骨架屏）
            return
        }
        mask.show(reason = "RESIZE")
        mask.hideAfterStable(
            targetView = webViewContainer,
            stableMs = 100L,
            timeoutMs = 600L
        ) {
            mask.hide()
        }
    }

    /** 递归兜底：最多尝试 3 次，每次间隔一帧 */
    private fun doForceReflow(wv: WebView, attempt: Int) {
        val targetW = webViewContainer.width
        val targetH = webViewContainer.height
        if (targetW <= 0 || targetH <= 0) {
            if (attempt < 3) {
                wv.post { doForceReflow(wv, attempt + 1) }
            }
            return
        }

        // 路径一：用 MATCH_PARENT 让 WebView 跟随容器
        wv.layoutParams = FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.MATCH_PARENT,
            FrameLayout.LayoutParams.MATCH_PARENT
        )
        wv.requestLayout()
        wv.forceLayout()

        // 下一帧验证尺寸 + 通知 JS resize
        wv.post {
            // 验证：WebView 实际尺寸是否匹配容器
            val actualW = wv.width
            val actualH = wv.height
            val matched = actualW == targetW && actualH == targetH

            if (!matched && attempt < 2) {
                // 兜底路径：显式设置像素尺寸（绕过 MATCH_PARENT measure 的可能的缓存问题）
                wv.layoutParams = FrameLayout.LayoutParams(targetW, targetH)
                wv.requestLayout()
                wv.post {
                    doFinalResize(wv)
                }
            } else {
                doFinalResize(wv)
            }
        }
    }

    /** 最终步骤：通知 JS resize + 清理 WebView 的 hero 动画残留 transform */
    private fun doFinalResize(wv: WebView) {
        // 重置 hero 动画可能残留的 transform（如果之前做过入场动画）
        wv.translationX = 0f
        wv.translationY = 0f
        wv.scaleX = 1f
        wv.scaleY = 1f
        // 通知前端内容重排
        wv.evaluateJavascript("window.dispatchEvent(new Event('resize'));", null)
    }

    /**
     * 切换折叠/展开状态
     * 折叠时：WebView 隐藏，仅显示顶部栏和"已折叠"提示
     * 展开时：WebView 恢复显示
     */
    fun toggleCollapse() {
        isCollapsed = !isCollapsed
        if (isCollapsed) {
            // 折叠：隐藏 WebView 容器，显示折叠覆盖层，按钮朝下（点击展开）
            webViewContainer.visibility = View.GONE
            collapsedOverlay.visibility = View.VISIBLE
            collapsedOverlay.bringToFront()
            btnCollapse.rotation = 0f  // 朝下箭头：点击展开
            btnCollapse.contentDescription = "展开"
        } else {
            // 展开：恢复 WebView 容器，隐藏覆盖层，按钮朝上（点击收起）
            webViewContainer.visibility = View.VISIBLE
            collapsedOverlay.visibility = View.GONE
            btnCollapse.rotation = 180f  // 朝上箭头：点击收起
            btnCollapse.contentDescription = "收起"
            // 展开后面板尺寸变化，短暂显示蒙版让 HTML 完成 resize
            transitionMask?.show(reason = "EXPAND")
            // 展开后通知 WebView 重排尺寸
            forceWebViewReflow()
            // 等尺寸稳定后淡出
            transitionMask?.hideAfterStable(
                targetView = webViewContainer,
                stableMs = 80L,
                timeoutMs = 500L
            ) {
                transitionMask?.hide()
            }
            // 通知 SplitViewContainer 调整布局（让空间被释放）
            requestLayout()
        }
        onCollapseChanged?.invoke(messageId, isCollapsed)
    }

    /**
     * 将 WebView 移出分屏面板（还原给调用方）
     *
     * 重置分屏期间的缩放状态变更：
     * 1. 禁用缩放 + 重置缩放比例
     * 2. CSS/viewport 的 JS 重置由 onWebViewRestored 统一执行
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
            // 取消过渡蒙版（WebView 移走后掩盖层失去意义，且避免回到卡片时还显示遮罩）
            transitionMask?.cancel()
            android.util.Log.d(TAG, "WebView detached from split pane, messageId=$messageId")
        }
        return wv
    }

    /**
     * 获取 Header 高度（供 SplitViewContainer 布局计算使用）
     */
    fun getHeaderHeight(): Int {
        return if (headerView.measuredHeight > 0) headerView.measuredHeight else (HEADER_HEIGHT_DP * density).toInt()
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        super.onMeasure(widthMeasureSpec, heightMeasureSpec)
    }

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        val w = r - l
        val headerH = getHeaderHeight()
        // Header 在顶部
        headerView.layout(0, 0, w, headerH)
        // WebView 容器在 Header 下方
        webViewContainer.layout(0, headerH, w, b - t)
        // 强制 webViewContainer 重新 measure 减去 header 高度的尺寸
        webViewContainer.measure(
            MeasureSpec.makeMeasureSpec(w, MeasureSpec.EXACTLY),
            MeasureSpec.makeMeasureSpec((b - t - headerH).coerceAtLeast(0), MeasureSpec.EXACTLY)
        )
        // 重新 layout WebView 在 webViewContainer 中
        webViewContainer.layout(0, headerH, w, b - t)
        // 过渡蒙版与 webViewContainer 同区域（z-order 在其之上）
        // 默认 GONE，不参与用户视觉，仅在自适应缩放期间淡入
        transitionMask?.layout(0, headerH, w, b - t)
    }

    // ---- hero 动画辅助方法 ----

    /** 获取 webViewContainer 在屏幕上的坐标 */
    fun getWebViewContainerLocationInWindow(): IntArray {
        val loc = IntArray(2)
        webViewContainer.getLocationInWindow(loc)
        return loc
    }

    /** webViewContainer 当前宽度 */
    val webViewContainerWidth: Int get() = webViewContainer.width

    /** webViewContainer 当前高度 */
    val webViewContainerHeight: Int get() = webViewContainer.height

    /**
     * WebView 入场"英雄动画"：从原始位置缩放+移动到分屏面板
     *
     * 设计：视觉缩放动画和 HTML 内容布局解耦——
     * 1. 视觉上：WebView 从原始消息气泡位置缩放+移动到分屏面板
     * 2. 内容上：立即通知 HTML resize，内容按目标尺寸重排，
     *    不等待视觉动画完成，避免"空白间隔"
     *
     * @param originalLocation 原始位置 [x, y] 在 window 坐标系
     * @param originalWidth 原始宽度
     * @param originalHeight 原始高度
     */
    fun playHeroEnterAnimation(
        webView: WebView,
        originalLocation: IntArray,
        originalWidth: Int,
        originalHeight: Int
    ) {
        val targetLoc = getWebViewContainerLocationInWindow()
        val w = webViewContainerWidth
        val h = webViewContainerHeight
        if (w <= 0 || h <= 0) {
            // 容器还未 layout，直接 attach 不做动画
            webView.translationX = 0f
            webView.translationY = 0f
            webView.scaleX = 1f
            webView.scaleY = 1f
            webView.evaluateJavascript("window.dispatchEvent(new Event('resize'));", null)
            return
        }

        // 计算起始偏移和缩放
        val dx = (originalLocation[0] - targetLoc[0]).toFloat()
        val dy = (originalLocation[1] - targetLoc[1]).toFloat()
        val sx = if (w > 0) originalWidth.toFloat() / w else 1f
        val sy = if (h > 0) originalHeight.toFloat() / h else 1f

        // 立即让 HTML 内容按目标尺寸重排（不等视觉动画完成）
        webView.evaluateJavascript("window.dispatchEvent(new Event('resize'));", null)

        // 设置 WebView 的起始变换（视觉上在原始位置）
        webView.pivotX = 0f
        webView.pivotY = 0f
        webView.translationX = dx
        webView.translationY = dy
        webView.scaleX = sx
        webView.scaleY = sy

        // 视觉动画：从原始位置缩放移动到分屏面板
        webView.animate()
            .translationX(0f)
            .translationY(0f)
            .scaleX(1f)
            .scaleY(1f)
            .setDuration(350L)
            .setInterpolator(android.view.animation.OvershootInterpolator(0.8f))
            .withEndAction {
                // 确保动画结束后清除所有 transform（防止干扰后续拖拽缩放）
                webView.translationX = 0f
                webView.translationY = 0f
                webView.scaleX = 1f
                webView.scaleY = 1f
                // 最终再通知一次 HTML resize，确保内容正确
                webView.evaluateJavascript("window.dispatchEvent(new Event('resize'));", null)
                // hero 动画结束 → 等容器尺寸稳定后淡出过渡蒙版
                // 稳定检测让 WebView 完成布局调整，避免用户看到 resize 中的中间态
                transitionMask?.hideAfterStable(
                    targetView = webViewContainer,
                    stableMs = 120L,
                    timeoutMs = 800L
                ) {
                    transitionMask?.hide()
                }
            }
            .start()
    }
}
