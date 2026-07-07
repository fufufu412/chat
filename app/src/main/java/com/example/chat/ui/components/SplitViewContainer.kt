package com.example.chat.ui.components

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Color
import android.view.View
import android.view.animation.AccelerateDecelerateInterpolator
import android.widget.FrameLayout
import androidx.core.graphics.toColorInt

/**
 * 分屏布局容器
 *
 * 手机端采用**上下分屏**：聊天界面在上方，分屏面板在下方，符合竖屏特性。
 *
 * 布局规则（chatOffset 为聊天区域底部 Y 坐标）：
 * - 1 面板：聊天区（顶部 chatOffset 高度） + 1 横向分割线 + 1 面板占满底部宽度
 * - 2 面板：聊天区 + 下方面板区域左右分 2 列（V 线分割）
 * - 3 面板：聊天区 + 下方上排 1 大 + 下排 2 小（H + V 线）
 * - 4 面板：聊天区 + 下方 2×2 网格（H + V + 中心点）
 *
 * 分割线说明：
 * - chatDivider：横向，聊天区与分屏面板之间
 * - verticalDivider：垂直，分屏面板内的左右分割
 * - horizontalDivider：横向，分屏面板内的上下分割
 * - centerHandle：4 面板中心交叉点
 */
class SplitViewContainer(context: Context) : FrameLayout(context) {

    companion object {
        private const val TAG = "SplitViewContainer"
        private const val DIVIDER_THICKNESS_DP = 6f
        private const val MIN_RATIO = 0.3f
        private const val MAX_RATIO = 0.7f
        private const val DEFAULT_RATIO = 0.5f
        private const val REFLOW_DURATION = 300L
    }

    var verticalRatio: Float = DEFAULT_RATIO
        private set
    var horizontalRatio: Float = DEFAULT_RATIO
        private set

    /** 分屏面板底部 Y 坐标（同时也是聊天分割线位置） */
    var chatOffset: Int = 0
        private set

    /** 分屏面板顶部 Y 坐标（topBar 底部，面板从此处开始） */
    var chatContentTopY: Int = 0
        private set
    /** 系统状态栏高度（用于避免 WebView 与状态栏重叠） */
    var systemStatusBarHeight: Int = 0
        private set

    private val panes = mutableListOf<SplitPane>()
    private val verticalDivider: DividerHandle
    private val horizontalDivider: DividerHandle
    private val centerHandle: DividerHandle
    private val chatDivider: DividerHandle

    private val density = context.resources.displayMetrics.density
    private val dividerThickness = (DIVIDER_THICKNESS_DP * density).toInt()

    private var isDragging = false

    /** 聊天分割线拖拽回调（dy 为像素增量） */
    var onChatDividerDrag: ((dy: Int) -> Unit)? = null

    private var reflowAnimator: ValueAnimator? = null
    private data class Bounds(val l: Int, val t: Int, val r: Int, val b: Int)
    private val lastLaidOutBounds = mutableMapOf<View, Bounds>()
    private var pendingReflow = false

    init {
        setBackgroundColor(Color.TRANSPARENT)
        clipChildren = false

        // 分屏面板内：垂直分割线（左右分）
        verticalDivider = DividerHandle(context, DividerHandle.VERTICAL).apply {
            id = View.generateViewId()
            onDrag = { dx, _ -> onVerticalDividerDrag(dx) }
            onDragStart = { onDragStart() }
            onDragEnd = { onDragEnd() }
        }
        // 分屏面板内：水平分割线（上下分）
        horizontalDivider = DividerHandle(context, DividerHandle.HORIZONTAL).apply {
            id = View.generateViewId()
            onDrag = { _, dy -> onHorizontalDividerDrag(dy) }
            onDragStart = { onDragStart() }
            onDragEnd = { onDragEnd() }
        }
        centerHandle = DividerHandle(context, DividerHandle.BOTH).apply {
            id = View.generateViewId()
            onDrag = { dx, dy ->
                onVerticalDividerDrag(dx)
                onHorizontalDividerDrag(dy)
            }
            onDragStart = { onDragStart() }
            onDragEnd = { onDragEnd() }
        }
        // 聊天-分屏分割线：横向（H），在 chatOffset 位置
        chatDivider = DividerHandle(context, DividerHandle.HORIZONTAL).apply {
            id = View.generateViewId()
            background = android.graphics.drawable.GradientDrawable().apply {
                setColor("#9AA0A6".toColorInt())
                cornerRadius = 1f * density
            }
            onDrag = { _, dy -> onChatDividerDrag?.invoke(dy) }
            onDragStart = { onDragStart() }
            onDragEnd = { onDragEnd() }
        }

        addView(chatDivider)
        addView(verticalDivider)
        addView(horizontalDivider)
        addView(centerHandle)
    }

    // ---- 公开 API ----

    fun addPane(pane: SplitPane) {
        panes.add(pane)
        addView(pane, 0)
        pendingReflow = true
        updateDividerVisibility()
        // 关键：如果容器还未 layout（width/height=0），延后到下一帧执行
        // 否则 pane 会按错误尺寸 measure，导致 WebView 按错误尺寸渲染
        if (width == 0 || height == 0) {
            post {
                requestLayout()
            }
        } else {
            requestLayout()
        }
    }

    fun removePane(pane: SplitPane) {
        panes.remove(pane)
        removeView(pane)
        pendingReflow = true
        updateDividerVisibility()
        if (width == 0 || height == 0) {
            post {
                requestLayout()
            }
        } else {
            requestLayout()
        }
    }

    fun getPaneCount(): Int = panes.size

    fun getPanes(): List<SplitPane> = panes.toList()

    /**
     * 更新聊天区域底部偏移
     * @param offsetPx 分屏面板底部 Y 坐标（分割线位置）
     * @param requestLayoutOnChange 是否触发 requestLayout
     */
    fun updateChatOffset(offsetPx: Int, requestLayoutOnChange: Boolean = true) {
        val newOffset = offsetPx.coerceAtLeast(0)
        if (newOffset == chatOffset) return
        chatOffset = newOffset
        if (requestLayoutOnChange) {
            requestLayout()
        }
    }

    /**
     * 更新分屏面板顶部 Y 坐标（topBar 底部）
     */
    fun updateContentTopY(topInset: Int) {
        chatContentTopY = topInset.coerceAtLeast(0)
    }

    fun updateSystemStatusBarHeight(h: Int) {
        systemStatusBarHeight = h.coerceAtLeast(0)
    }

    /**
     * 布局变化完成后启动已有面板的平滑过渡动画。
     * 用 translationX/Y 属性动画替代 snap-back 方式：
     * - panes 已经 layout 到新位置（由 onLayout 完成）
     * - 用 translation 把每个 pane 从新位置"拉开"回旧位置（视觉上）
     * - 然后 animate translation 到 0（平滑回到新位置）
     * - 没有 snap-back，WebView 不会经历旧→新→旧→新的抖动
     */
    fun animateLayoutChange(duration: Long = REFLOW_DURATION) {
        // 用 translationX/Y 记录并动画化位置变化
        var hasChanges = false

        for (i in 0 until childCount) {
            val child = getChildAt(i)
            if (child !is SplitPane) continue

            val oldBounds = lastLaidOutBounds[child]
            val currentBounds = Bounds(child.left, child.top, child.right, child.bottom)

            if (oldBounds != null && oldBounds != currentBounds) {
                hasChanges = true
                // layout 已经在新位置，用 translation 拉开到旧位置
                child.translationX = (oldBounds.l - currentBounds.l).toFloat()
                child.translationY = (oldBounds.t - currentBounds.t).toFloat()
            }
            lastLaidOutBounds[child] = currentBounds
        }

        if (!hasChanges) return

        reflowAnimator?.cancel()

        val animator = ValueAnimator.ofFloat(0f, 1f).apply {
            this.duration = duration
            this.interpolator = AccelerateDecelerateInterpolator()
            addUpdateListener { anim ->
                val t = anim.animatedValue as Float
                for (i in 0 until childCount) {
                    val child = getChildAt(i)
                    if (child !is SplitPane) continue
                    // 当前 pane 在 layout 位置 + (1-t) * translationX
                    // 当 t=0 时在旧位置（translation 全开），t=1 时在新位置（translation=0）
                    val oldBounds = lastLaidOutBounds[child]
                    val newBounds = Bounds(child.left, child.top, child.right, child.bottom)
                    if (oldBounds != null && oldBounds != newBounds) {
                        val tx = (oldBounds.l - newBounds.l) * (1f - t)
                        val ty = (oldBounds.t - newBounds.t) * (1f - t)
                        child.translationX = tx
                        child.translationY = ty
                    }
                }
            }
            addListener(object : AnimatorListenerAdapter() {
                override fun onAnimationEnd(animation: Animator) {
                    reflowAnimator = null
                    // 清除 translation，触发布局重置
                    for (i in 0 until childCount) {
                        val child = getChildAt(i)
                        if (child is SplitPane) {
                            child.translationX = 0f
                            child.translationY = 0f
                        }
                    }
                    // 重新 layout 确保分割线归位
                    requestLayout()
                }
            })
        }
        reflowAnimator = animator
        animator.start()
    }

    // ---- 测量 ----

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val w = MeasureSpec.getSize(widthMeasureSpec)
        val h = MeasureSpec.getSize(heightMeasureSpec)

        // 聊天分割线（横向）：宽度全屏，高度为 dividerThickness，Y = chatOffset
        chatDivider.measure(
            MeasureSpec.makeMeasureSpec(w, MeasureSpec.EXACTLY),
            MeasureSpec.makeMeasureSpec(dividerThickness, MeasureSpec.EXACTLY)
        )

        // 分屏面板可用区域：chatContentTopY（topBar 底部）到 chatOffset（分割线位置）
        val paneAreaH = (chatOffset - chatContentTopY).coerceAtLeast(0)

        // 分屏面板内分割线
        verticalDivider.measure(
            MeasureSpec.makeMeasureSpec(dividerThickness, MeasureSpec.EXACTLY),
            MeasureSpec.makeMeasureSpec(paneAreaH.coerceAtLeast(0), MeasureSpec.EXACTLY)
        )
        horizontalDivider.measure(
            MeasureSpec.makeMeasureSpec(w, MeasureSpec.EXACTLY),
            MeasureSpec.makeMeasureSpec(dividerThickness, MeasureSpec.EXACTLY)
        )
        centerHandle.measure(
            MeasureSpec.makeMeasureSpec(dividerThickness * 3, MeasureSpec.EXACTLY),
            MeasureSpec.makeMeasureSpec(dividerThickness * 3, MeasureSpec.EXACTLY)
        )

        // 关键：手动 measure 每个面板，使用 paneAreaH 而非父容器的 h
        // 避免 FrameLayout 默认按父容器 h 测量 MATCH_PARENT 子 View
        val paneWidthSpec = MeasureSpec.makeMeasureSpec(w, MeasureSpec.EXACTLY)
        when (panes.size) {
            0 -> { /* 无面板 */ }
            1 -> {
                val hSpec = MeasureSpec.makeMeasureSpec(paneAreaH, MeasureSpec.EXACTLY)
                panes[0].measure(paneWidthSpec, hSpec)
            }
            2 -> {
                val col1W = (w * verticalRatio).toInt()
                val col2W = w - col1W - dividerThickness
                val hSpec = MeasureSpec.makeMeasureSpec(paneAreaH, MeasureSpec.EXACTLY)
                panes[0].measure(MeasureSpec.makeMeasureSpec(col1W, MeasureSpec.EXACTLY), hSpec)
                panes[1].measure(MeasureSpec.makeMeasureSpec(col2W, MeasureSpec.EXACTLY), hSpec)
            }
            3 -> {
                val col1W = (w * verticalRatio).toInt()
                val col2W = w - col1W - dividerThickness
                val row1H = (paneAreaH * horizontalRatio).toInt()
                val row2H = paneAreaH - row1H - dividerThickness
                val row1Spec = MeasureSpec.makeMeasureSpec(row1H, MeasureSpec.EXACTLY)
                val row2Spec = MeasureSpec.makeMeasureSpec(row2H, MeasureSpec.EXACTLY)
                panes[0].measure(paneWidthSpec, row1Spec)
                panes[1].measure(MeasureSpec.makeMeasureSpec(col1W, MeasureSpec.EXACTLY), row1Spec)
                panes[2].measure(MeasureSpec.makeMeasureSpec(col2W, MeasureSpec.EXACTLY), row2Spec)
                // 修正：3 面板的 panes 索引
                panes[0].measure(paneWidthSpec, row1Spec)
                panes[1].measure(MeasureSpec.makeMeasureSpec(col2W, MeasureSpec.EXACTLY), row1Spec)
                panes[2].measure(MeasureSpec.makeMeasureSpec(col1W, MeasureSpec.EXACTLY), row2Spec)
            }
            4 -> {
                val col1W = (w * verticalRatio).toInt()
                val col2W = w - col1W - dividerThickness
                val row1H = (paneAreaH * horizontalRatio).toInt()
                val row2H = paneAreaH - row1H - dividerThickness
                val col1Spec = MeasureSpec.makeMeasureSpec(col1W, MeasureSpec.EXACTLY)
                val col2Spec = MeasureSpec.makeMeasureSpec(col2W, MeasureSpec.EXACTLY)
                val row1Spec = MeasureSpec.makeMeasureSpec(row1H, MeasureSpec.EXACTLY)
                val row2Spec = MeasureSpec.makeMeasureSpec(row2H, MeasureSpec.EXACTLY)
                panes[0].measure(col1Spec, row1Spec)
                panes[1].measure(col2Spec, row1Spec)
                panes[2].measure(col1Spec, row2Spec)
                panes[3].measure(col2Spec, row2Spec)
            }
        }

        // 设置 splitContainer 自身尺寸为父容器尺寸
        setMeasuredDimension(w, h)
    }

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        val w = r - l
        val h = b - t
        // 聊天分割线：横向，Y = chatOffset（分屏面板底部）
        chatDivider.layout(0, chatOffset, w, chatOffset + dividerThickness)

        // 分屏面板从状态栏下方开始，直到 chatOffset
        // LinearLayout 整体被下移到 chatOffset 之下，
        // 留出的空间（chatContentTopY 区域）让 WebView 利用
        // 最小起始位置 = 系统状态栏高度（避免与状态栏重叠）
        val paneStartY = systemStatusBarHeight
        val paneAreaH = (chatOffset - paneStartY).coerceAtLeast(0)

        when (panes.size) {
            0 -> layoutDividers(w, h)
            1 -> layoutSinglePane(0, paneStartY, w, h, paneAreaH)
            2 -> layoutTwoPanes(0, paneStartY, w, h, paneAreaH)
            3 -> layoutThreePanes(0, paneStartY, w, h, paneAreaH)
            4 -> layoutFourPanes(0, paneStartY, w, h, paneAreaH)
        }

        if (pendingReflow) {
            pendingReflow = false
            post { animateLayoutChange() }
        }
    }

    private fun layoutSinglePane(startX: Int, startY: Int, w: Int, h: Int, paneAreaH: Int) {
        panes[0].layout(startX, startY, w, startY + paneAreaH)
        layoutDividers(w, h)
    }

    /**
     * 2 面板：下方左右分 2 列
     */
    private fun layoutTwoPanes(startX: Int, startY: Int, w: Int, h: Int, paneAreaH: Int) {
        val col1W = (w * verticalRatio).toInt()

        panes[0].layout(startX, startY, startX + col1W, startY + paneAreaH)
        panes[1].layout(startX + col1W + dividerThickness, startY, w, startY + paneAreaH)

        // 垂直分割线：仅在分屏面板区域
        verticalDivider.layout(startX + col1W, startY, startX + col1W + dividerThickness, startY + paneAreaH)
        horizontalDivider.layout(0, 0, 0, 0)
        centerHandle.layout(0, 0, 0, 0)
    }

    /**
     * 3 面板：下方上 1 大 + 下 2 小
     */
    private fun layoutThreePanes(startX: Int, startY: Int, w: Int, h: Int, paneAreaH: Int) {
        val row1H = (paneAreaH * horizontalRatio).toInt()
        val row2H = paneAreaH - row1H - dividerThickness
        val col1W = (w * verticalRatio).toInt()

        // 上排：1 个跨满宽度
        panes[0].layout(startX, startY, w, startY + row1H)
        // 下排：左右分 2 列
        panes[1].layout(startX, startY + row1H + dividerThickness, startX + col1W, startY + paneAreaH)
        panes[2].layout(startX + col1W + dividerThickness, startY + row1H + dividerThickness, w, startY + paneAreaH)

        // 水平分割线（仅在分屏面板区域，跨宽度）
        horizontalDivider.layout(startX, startY + row1H, w, startY + row1H + dividerThickness)
        // 垂直分割线（仅在下排高度）
        verticalDivider.layout(startX + col1W, startY + row1H + dividerThickness, startX + col1W + dividerThickness, startY + paneAreaH)
        centerHandle.layout(0, 0, 0, 0)
    }

    /**
     * 4 面板：下方 2×2 网格
     */
    @SuppressLint("DrawAllocation")
    private fun layoutFourPanes(startX: Int, startY: Int, w: Int, h: Int, paneAreaH: Int) {
        val col1W = (w * verticalRatio).toInt()
        val row1H = (paneAreaH * horizontalRatio).toInt()

        // 上排
        panes[0].layout(startX, startY, startX + col1W, startY + row1H)
        panes[1].layout(startX + col1W + dividerThickness, startY, w, startY + row1H)
        // 下排
        panes[2].layout(startX, startY + row1H + dividerThickness, startX + col1W, startY + paneAreaH)
        panes[3].layout(startX + col1W + dividerThickness, startY + row1H + dividerThickness, w, startY + paneAreaH)

        // 垂直分割线（仅在分屏面板区域高度）
        verticalDivider.layout(startX + col1W, startY, startX + col1W + dividerThickness, startY + paneAreaH)
        // 水平分割线（仅在分屏面板区域宽度）
        horizontalDivider.layout(startX, startY + row1H, w, startY + row1H + dividerThickness)
        // 中心交叉点
        val centerSize = dividerThickness * 3
        centerHandle.layout(
            startX + col1W - centerSize / 2,
            startY + row1H - centerSize / 2,
            startX + col1W + dividerThickness + centerSize / 2,
            startY + row1H + dividerThickness + centerSize / 2
        )
    }

    private fun layoutDividers(w: Int, h: Int) {
        verticalDivider.layout(0, 0, 0, 0)
        horizontalDivider.layout(0, 0, 0, 0)
        centerHandle.layout(0, 0, 0, 0)
    }

    // ---- 分割线拖拽联动 ----

    private fun onVerticalDividerDrag(dx: Int) {
        if (width <= 0) return
        val newRatio = verticalRatio + dx.toFloat() / width
        verticalRatio = newRatio.coerceIn(MIN_RATIO, MAX_RATIO)
        requestLayout()
        // 拖拽期间不发 resize 事件，由 onDragEnd 统一触发
    }

    private fun onHorizontalDividerDrag(dy: Int) {
        if (height <= 0) return
        val newRatio = horizontalRatio + dy.toFloat() / height
        horizontalRatio = newRatio.coerceIn(MIN_RATIO, MAX_RATIO)
        requestLayout()
        // 拖拽期间不发 resize 事件，由 onDragEnd 统一触发
    }

    private fun onDragStart() {
        isDragging = true
        // 显示蒙版遮挡 WebView（避免拖拽期间实时重绘）
        panes.forEach { pane ->
            pane.showDragMask()
        }
    }

    private fun onDragEnd() {
        isDragging = false
        // 隐藏蒙版，通知 WebView 重新测量尺寸
        panes.forEach { pane ->
            pane.hideDragMask()
            pane.forceWebViewReflow()
        }
        // 释放后，短暂显示过渡蒙版遮罩 HTML 重排突变（友好过渡）
        panes.forEach { pane -> pane.notifyDragResizeEnd() }
    }

    private fun notifyPanesReflow() {
        panes.forEach { pane ->
            pane.currentWebView?.evaluateJavascript(
                "window.dispatchEvent(new Event('resize'));", null
            )
        }
    }

    /**
     * 上下分屏布局下的分割线可见性：
     * - chatDivider：始终可见（只要有面板）
     * - verticalDivider：2 面板 + 3 面板（仅下排）+ 4 面板 → 都需要左右分
     * - horizontalDivider：3 面板（上下排）+ 4 面板 → 需要上下分
     * - centerHandle：仅 4 面板
     */
    private fun updateDividerVisibility() {
        chatDivider.visibility = if (panes.isNotEmpty()) VISIBLE else GONE
        verticalDivider.visibility = if (panes.size >= 2) VISIBLE else GONE
        horizontalDivider.visibility = if (panes.size >= 3) VISIBLE else GONE
        centerHandle.visibility = if (panes.size >= 4) VISIBLE else GONE
    }
}