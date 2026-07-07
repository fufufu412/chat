package com.example.chat.ui.chat.mcpapp.view

import android.content.Context
import android.graphics.Color
import android.os.Handler
import android.os.Looper
import android.util.AttributeSet
import android.util.Log
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.animation.AnimationUtils
import android.widget.FrameLayout
import android.widget.LinearLayout
import com.example.chat.R
import androidx.core.graphics.toColorInt

/**
 * 分屏面板 WebView 自适应缩放时的"友好过渡蒙版"
 *
 * 解决痛点：
 *   - WebView 从嵌入位置 hero 入场时，几何变换已完成但 HTML 布局仍在 resize
 *   - 用户拖动分割线调整分屏比例释放后，HTML 内容瞬间重排，没有过渡
 *   - 多面板加入时已有面板尺寸突变，已有位移动画但视觉仍有"抖一下"
 *
 * 设计：
 * 1. 复用 [R.anim.skeleton_shimmer] 的视觉风格（α 0.3 ↔ 1.0 reverse infinite），
 *    视觉上与 MCPAppFullscreenDialog / McpAppBodyView 的骨架屏一致
 * 2. 提供 `show / hide / hideAfterStable` 三档 API：
 *    - show: 立即淡入（默认 120ms），启动 shimmer
 *    - hide: 立即淡出（默认 200ms），停止 shimmer
 *    - hideAfterStable: 等容器尺寸连续 [stableMs] 不变后再淡出，
 *      配合 [timeoutMs] 兜底避免无限等待
 * 3. 不拦截触摸事件 ([isClickable=false]，底层 WebView 仍可响应）
 * 4. 并发安全：每次 show 取消 pending hide；hide 同理
 *
 * 用法：
 * ```
 * val mask = SplitPaneTransitionMask(context)
 * container.addView(mask)
 * mask.show(reason = "ENTER")
 * mask.hideAfterStable(stableMs = 120L, timeoutMs = 800L)
 * ```
 */
class SplitPaneTransitionMask @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : FrameLayout(context, attrs) {

    private val tag = "SplitPaneTransitionMask"

    /** 淡入时长（ms） */
    private val fadeInMs: Long = 120L

    /** 淡出时长（ms） */
    private val fadeOutMs: Long = 200L

    /** 当前激活的 shimmer 动画引用（用于停止） */
    private var shimmerAnim: android.view.animation.Animation? = null

    /** P3-2: 缓存的 shimmer 动画（仅首次加载，后续复用） */
    private var shimmerAnimationCache: android.view.animation.Animation? = null

    /** pending 操作（用于 cancel） */
    private val mainHandler = Handler(Looper.getMainLooper())
    private var pendingStableCheck: Runnable? = null
    private var pendingTimeout: Runnable? = null
    private var pendingHide: Runnable? = null

    /** 防重复 show：上次 show 的 reason（用于去重） */
    private var lastShownReason: String? = null

    init {
        layoutParams = LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT)

        // 浅色背景（与骨架屏统一）
        setBackgroundColor("#FFFFFF".toColorInt())

        // 不拦截触摸
        isClickable = false
        isFocusable = false

        // 默认 GONE，不影响初始体验
        visibility = View.GONE
        alpha = 0f

        // 搭建居中的占位条
        addView(buildPlaceholderColumn(context))
    }

    /**
     * 构建一个居中的占位列（与 MCPApp 卡片骨架屏视觉风格一致）：
     *  - 顶部：2 条标题占位（140dp / 200dp / 12dp 高）
     *  - 中部：1 个大卡片占位（占满剩余高度 weight=1）
     */
    private fun buildPlaceholderColumn(context: Context): View {
        val density = context.resources.displayMetrics.density

        val placeholderColor = "#D8CFC0".toColorInt()  // 莫兰迪暖灰（与现有骨架屏统一）

        fun placeholder(widthDp: Int, heightDp: Int): View = View(context).apply {
            background = android.graphics.drawable.GradientDrawable().apply {
                setColor(placeholderColor)
                cornerRadius = 6f * density
            }
        }

        return LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT)
            setPadding(
                (20 * density).toInt(),
                (20 * density).toInt(),
                (20 * density).toInt(),
                (20 * density).toInt()
            )

            // 标题占位（140dp）
            addView(placeholder(140, 18), LinearLayout.LayoutParams(
                (140 * density).toInt(),
                (18 * density).toInt()
            ).apply {
                bottomMargin = (10 * density).toInt()
            })

            // 副标题占位（200dp）
            addView(placeholder(200, 12), LinearLayout.LayoutParams(
                (200 * density).toInt(),
                (12 * density).toInt()
            ).apply {
                bottomMargin = (24 * density).toInt()
            })

            // 大卡片占位（占满剩余高度）
            addView(placeholder(0, 0), LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                0,
                1f
            ))
        }
    }

    /**
     * 显示蒙版（淡入 + 启动 shimmer）
     *
     * @param reason 调用来源（用于日志），同一 reason 在蒙版已显示时不会重启动画
     * @return true 表示本次真正显示了蒙版，false 表示被去重
     */
    fun show(reason: String? = null): Boolean {
        // 去重：如果已在显示（alpha > 0.95）且 reason 相同，跳过
        if (visibility == View.VISIBLE && alpha > 0.95f && lastShownReason == reason) {
            return false
        }

        // 取消 pending hide（避免蒙版显示中又被隐藏）
        cancelPendingOperations()

        // 取消现有动画，避免和新动画冲突
        animate().cancel()
        shimmerAnim?.let { clearShimmerAnimations() }

        // 提前启动 shimmer（让用户看到闪烁效果）
        startShimmerAnimations()

        // 显示并淡入
        visibility = View.VISIBLE
        animate()
            .alpha(1f)
            .setDuration(fadeInMs)
            .withEndAction {
                Log.d(tag, "shown [reason=$reason]")
            }
            .start()

        lastShownReason = reason
        return true
    }

    /**
     * 立即淡出蒙版（停止 shimmer）
     */
    fun hide() {
        cancelPendingOperations()

        animate().cancel()
        shimmerAnim?.let { clearShimmerAnimations() }

        if (visibility != View.VISIBLE) {
            return
        }

        animate()
            .alpha(0f)
            .setDuration(fadeOutMs)
            .withEndAction {
                visibility = View.GONE
                lastShownReason = null
            }
            .start()
    }

    /**
     * 等容器尺寸稳定后再淡出蒙版
     *
     * 监听 [targetView] 的尺寸，连续 [stableMs] ms 无变化后回调 [onReady]；
     * 超时 [timeoutMs] ms 兜底也会调用 [onReady]，避免无限等待。
     *
     * @param targetView 被监测尺寸的 View（通常是 webViewContainer）
     * @param stableMs 连续稳定时长（默认 120ms）
     * @param timeoutMs 总超时（默认 800ms）
     * @param onReady 稳定或超时后回调（在主线程上调用）。通常用于触发蒙版淡出。
     */
    fun hideAfterStable(
        targetView: View,
        stableMs: Long = 120L,
        timeoutMs: Long = 800L,
        onReady: () -> Unit
    ) {
        cancelPendingOperations()

        // 启动超时兜底
        pendingTimeout = Runnable {
            if (pendingStableCheck != null) {
                Log.w(tag, "hideAfterStable timeout (${timeoutMs}ms), forcing fade out")
                pendingStableCheck = null
                onReady()
            }
        }
        mainHandler.postDelayed(pendingTimeout!!, timeoutMs)

        // 启动轮询：每 40ms 检查一次尺寸变化
        var lastW = targetView.width
        var lastH = targetView.height
        var stableStart = System.currentTimeMillis()

        val checker = object : Runnable {
            override fun run() {
                if (pendingStableCheck == null) return  // 已取消（被超时兜底或 hide() 抢占）
                val currentW = targetView.width
                val currentH = targetView.height
                if (currentW == lastW && currentH == lastH && currentW > 0) {
                    if (System.currentTimeMillis() - stableStart >= stableMs) {
                        // 稳定时长达标
                        pendingStableCheck = null
                        onReady()
                        return
                    }
                } else {
                    // 尺寸变化，重置起点
                    lastW = currentW
                    lastH = currentH
                    stableStart = System.currentTimeMillis()
                }
                mainHandler.postDelayed(this, STABILITY_POLL_INTERVAL_MS)
            }
        }
        pendingStableCheck = checker
        mainHandler.postDelayed(checker, STABILITY_POLL_INTERVAL_MS)
    }

    /**
     * 取消所有 pending 操作并立即隐藏
     * 通常在 SplitPane detach 时调用
     */
    fun cancel() {
        cancelPendingOperations()
        animate().cancel()
        shimmerAnim?.let { clearShimmerAnimations() }
        if (visibility == View.VISIBLE) {
            // 不做淡出动画，立即 GONE（避免泄漏到下一个 pane 复用场景）
            visibility = View.GONE
            alpha = 0f
            lastShownReason = null
        }
    }

    /**
     * 是否正在显示（包含淡入阶段）
     */
    fun isShowing(): Boolean = visibility == View.VISIBLE && alpha > 0.05f

    // ---- 内部辅助 ----

    private fun startShimmerAnimations() {
        // P3-2: 缓存动画对象，避免每次 show 重新加载 XML 资源
        val anim = shimmerAnimationCache ?: AnimationUtils.loadAnimation(context, R.anim.skeleton_shimmer).also {
            shimmerAnimationCache = it
        }
        shimmerAnim = anim
        for (i in 0 until childCount) {
            getChildAt(i)?.let { child ->
                // 对 child 内部的子 View 也启动（占位列里也有 View）
                if (child is ViewGroup) {
                    for (j in 0 until child.childCount) {
                        child.getChildAt(j)?.startAnimation(anim)
                    }
                } else {
                    child.startAnimation(anim)
                }
            }
        }
    }

    private fun clearShimmerAnimations() {
        for (i in 0 until childCount) {
            getChildAt(i)?.let { child ->
                if (child is ViewGroup) {
                    for (j in 0 until child.childCount) {
                        child.getChildAt(j)?.clearAnimation()
                    }
                } else {
                    child.clearAnimation()
                }
            }
        }
        shimmerAnim = null
    }

    private fun cancelPendingOperations() {
        pendingStableCheck?.let { mainHandler.removeCallbacks(it) }
        pendingStableCheck = null
        pendingTimeout?.let { mainHandler.removeCallbacks(it) }
        pendingTimeout = null
        pendingHide?.let { mainHandler.removeCallbacks(it) }
        pendingHide = null
    }

    override fun onDetachedFromWindow() {
        super.onDetachedFromWindow()
        // 防止泄漏
        cancel()
    }

    companion object {
        private const val STABILITY_POLL_INTERVAL_MS = 40L
    }
}
