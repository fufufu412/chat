package com.example.chat.ui.common

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.Typeface
import android.os.Build
import android.provider.Settings
import android.text.SpannableString
import android.text.Spanned
import android.text.TextUtils
import android.text.method.LinkMovementMethod
import android.text.style.ClickableSpan
import android.text.style.ForegroundColorSpan
import android.text.style.StyleSpan
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.TextView
import androidx.annotation.StringRes
import com.example.chat.R


@SuppressLint("StaticFieldLeak")
object ToastTop {

    private const val DURATION_SHORT_MS = 2000L
    private const val DURATION_LONG_MS = 3500L
    private const val FADE_IN_MS = 180L
    private const val FADE_OUT_MS = 160L

    /** 当前正显示的容器,用于重入时收起 */
    private var currentContainer: FrameLayout? = null

    /** 当前容器的 WindowManager.LayoutParams 引用,用于走窗口级 alpha 动画 */
    private var currentParams: WindowManager.LayoutParams? = null

    fun show(context: Context, message: CharSequence, duration: Int = android.widget.Toast.LENGTH_SHORT) {
        showInternal(context.applicationContext, message, null, null, duration)
    }

    /**
     * 接受 [View] 锚点的便捷重载:从 [View.getContext] 取 Context,
     * 兼容旧 [UiNotifier] 风格的 (anchor, message) 调用形态。
     */
    fun show(anchor: View, message: CharSequence, duration: Int = android.widget.Toast.LENGTH_SHORT) {
        showInternal(anchor.context.applicationContext, message, null, null, duration)
    }

    /**
     * 带 action 按钮的重载:`actionLabel` 显示在文案右侧并可点击,
     * 触发 [onAction] 回调并立即收起 Toast。action 用粗体 + 主题绿
     * (#8B9A82) 与正文黑色区分,展示时长自动 +1s。
     */
    fun show(
        anchor: View,
        message: CharSequence,
        actionLabel: CharSequence? = null,
        onAction: (() -> Unit)? = null,
        duration: Int = android.widget.Toast.LENGTH_SHORT
    ) {
        showInternal(anchor.context.applicationContext, message, actionLabel, onAction, duration)
    }

    fun show(context: Context, @StringRes messageRes: Int, duration: Int = android.widget.Toast.LENGTH_SHORT) {
        showInternal(context.applicationContext, context.getString(messageRes), null, null, duration)
    }

    private fun showInternal(
        appContext: Context,
        message: CharSequence,
        actionLabel: CharSequence?,
        onAction: (() -> Unit)?,
        duration: Int
    ) {
        val windowManager = appContext.getSystemService(Context.WINDOW_SERVICE) as? WindowManager ?: return

        // 权限检查:无 SYSTEM_ALERT_WINDOW 运行时权限时,降级为系统 Toast
        if (!Settings.canDrawOverlays(appContext)) {
            fallbackSystemToast(appContext, message, duration)
            return
        }

        // 收起上一个,避免叠在一起
        dismissCurrent(windowManager)

        val maxWidth = (appContext.resources.displayMetrics.widthPixels * 0.8f).toInt()

        val container = createContainer(appContext, message, actionLabel, onAction)
        val params = WindowManager.LayoutParams(
            maxWidth,
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
                or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
            y = snackbarTopOffset(appContext)
            packageName = appContext.packageName
            // 关键:起始 alpha=0,让 SurfaceFlinger 在窗口层做淡入合成,
            // 避免 view.alpha 在硬件层上 addView 后第一帧以 alpha=1 短暂绘制
            alpha = 0f
        }

        try {
            windowManager.addView(container, params)
        } catch (t: Throwable) {
            // 极端情况下(如应用进程无窗口)addView 失败,降级为系统 Toast
            fallbackSystemToast(appContext, message, duration)
            return
        }

        currentContainer = container
        currentParams = params

        // 窗口级淡入:ValueAnimator 改 params.alpha 并 updateViewLayout,
        // 让 SurfaceFlinger 在窗口层做合成,而不是 view 级别的硬件层
        animateWindowAlpha(params, container, windowManager, from = 0f, to = 1f, FADE_IN_MS, onEnd = null)

        // 自动消失。带 action 时延长 1s
        val baseHold = if (duration == android.widget.Toast.LENGTH_LONG) DURATION_LONG_MS else DURATION_SHORT_MS
        val hold = if (actionLabel != null && onAction != null) baseHold + 1000L else baseHold
        container.postDelayed({
            // 二次校验:仍是同一个容器才淡出,防止中途被新 Toast 替换后还误删新 Toast
            if (currentContainer === container) {
                startFadeOut(container, params, windowManager)
            }
        }, hold)
    }

    @SuppressLint("UseCompatLoadingForDrawables")
    private fun createContainer(
        context: Context,
        message: CharSequence,
        actionLabel: CharSequence?,
        onAction: (() -> Unit)?
    ): FrameLayout {
        val density = context.resources.displayMetrics.density
        val hPad = (16 * density).toInt()
        val vPad = (10 * density).toInt()
        val actionGap = "  "

        val text = TextView(context).apply {
            setTextColor(Color.BLACK)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            typeface = Typeface.SANS_SERIF
            setPadding(hPad, vPad, hPad, vPad)
            maxLines = 4
            ellipsize = TextUtils.TruncateAt.END
            isFocusable = false
            // view.alpha 保持默认 1f;真正的淡入淡出走窗口级 params.alpha
            if (actionLabel != null && onAction != null) {
                movementMethod = LinkMovementMethod.getInstance()
                highlightColor = Color.TRANSPARENT
                val displayed = SpannableString(message.toString() + actionGap + actionLabel)
                val actionStart = message.length + actionGap.length
                val actionEnd = displayed.length
                displayed.setSpan(
                    StyleSpan(Typeface.BOLD),
                    actionStart, actionEnd, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE
                )
                displayed.setSpan(
                    ForegroundColorSpan(0xFF8B9A82.toInt()),
                    actionStart, actionEnd, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE
                )
                displayed.setSpan(object : ClickableSpan() {
                    override fun onClick(widget: View) {
                        // 先执行用户回调(数据/UI 变更),再走窗口级淡出,
                        // 让用户能看到 LinkMovementMethod 的点击反馈 + 平滑消失,
                        // 避免"点击瞬间砰地消失"造成一闪。
                        onAction.invoke()
                        val cur = currentContainer
                        val curParams = currentParams
                        currentContainer = null
                        currentParams = null
                        if (cur != null && curParams != null) {
                            val wm = context.getSystemService(Context.WINDOW_SERVICE) as? WindowManager
                            if (wm != null) {
                                startFadeOut(cur, curParams, wm)
                            } else {
                                try { (context.getSystemService(Context.WINDOW_SERVICE) as? WindowManager)?.removeView(cur) } catch (_: Throwable) {}
                            }
                        }
                    }
                }, actionStart, actionEnd, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                setText(displayed, TextView.BufferType.SPANNABLE)
            } else {
                text = message
            }
        }

        return FrameLayout(context).apply {
            background = context.getDrawable(R.drawable.bg_toast_rounded)
            elevation = 8 * density
            addView(
                text,
                FrameLayout.LayoutParams(
                    FrameLayout.LayoutParams.WRAP_CONTENT,
                    FrameLayout.LayoutParams.WRAP_CONTENT
                )
            )
        }
    }

    private fun dismissCurrent(windowManager: WindowManager) {
        val prev = currentContainer
        val prevParams = currentParams
        currentContainer = null
        currentParams = null
        if (prev != null && prevParams != null) {
            // 走统一的窗口级 fade-out,避免新 Toast 顶替时旧 Toast 瞬间消失造成一闪
            startFadeOut(prev, prevParams, windowManager)
        } else if (prev != null) {
            // 兜底:没有 params 时直接 remove
            try { windowManager.removeView(prev) } catch (_: Throwable) {}
        }
    }

    /**
     * 平滑淡出 [container] 后从 WindowManager 移除。
     *
     * 修复"消失时闪一下"的关键:
     * 用 [WindowManager.LayoutParams.alpha] 在**窗口级别**做淡出,
     * 让整个 overlay 表面在 SurfaceFlinger 层做 alpha 合成,而不是依赖
     * view 级别的 alpha。移除时窗口已经是 alpha=0 的全透明 surface,
     * removeView 不会在合成层产生"突然少了一层"的帧跳变。
     */
    private fun startFadeOut(
        container: View,
        params: WindowManager.LayoutParams,
        windowManager: WindowManager
    ) {
        animateWindowAlpha(
            params = params,
            container = container,
            windowManager = windowManager,
            from = params.alpha,
            to = 0f,
            duration = FADE_OUT_MS,
            onEnd = {
                if (currentContainer === container) {
                    currentContainer = null
                    currentParams = null
                }
                try {
                    windowManager.removeView(container)
                } catch (_: Throwable) {
                }
            }
        )
    }

    /**
     * 通用窗口级 alpha 动画:ValueAnimator 改 [params] 的 alpha 字段,
     * 每帧调 [WindowManager.updateViewLayout] 让 SurfaceFlinger 用最新 alpha 合成。
     * 比 view.alpha 更适合 overlay 窗口,因为后者在硬件层合成,移除瞬间
     * 容易出现 view 没了但 surface 还在合成队列里的帧跳变。
     */
    private fun animateWindowAlpha(
        params: WindowManager.LayoutParams,
        container: View,
        windowManager: WindowManager,
        from: Float,
        to: Float,
        duration: Long,
        onEnd: (() -> Unit)?
    ) {
        val animator = ValueAnimator.ofFloat(from, to)
        animator.setDuration(duration)
        animator.addUpdateListener {
            val newAlpha = it.animatedValue as Float
            // 同一个 params 引用,每次 updateViewLayout 都会让 WindowManager
            // 用新的 alpha 重新合成 surface
            if (params.alpha != newAlpha) {
                params.alpha = newAlpha
                try {
                    windowManager.updateViewLayout(container, params)
                } catch (_: Throwable) {
                    // 视图已被移除/替换,后续帧跳过
                }
            }
        }
        if (onEnd != null) {
            animator.addListener(object : AnimatorListenerAdapter() {
                override fun onAnimationEnd(animation: Animator) {
                    onEnd()
                }
            })
        }
        animator.start()
    }

    private fun fallbackSystemToast(context: Context, message: CharSequence, duration: Int) {
        // 降级为系统 Toast,让用户至少能看到文字(系统默认外观,失去白底黑字)
        android.widget.Toast.makeText(context, message, duration).show()
    }
}

/**
 * 顶部 Y 偏移(状态栏 + 16dp),供 Toast / Snackbar 共享,
 * 保证 Toast/Snackbar 顶部位置计算口径一致。
 */
@SuppressLint("DiscouragedApi")
fun snackbarTopOffset(context: android.content.Context): Int {
    val density = context.resources.displayMetrics.density
    val paddingPx = (16f * density).toInt()
    val statusBarHeight = runCatching {
        val resId = context.resources.getIdentifier("status_bar_height", "dimen", "android")
        if (resId > 0) context.resources.getDimensionPixelSize(resId) else 0
    }.getOrDefault(0)
    return statusBarHeight + paddingPx
}
