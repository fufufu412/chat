package com.example.chat.ui.common

import android.animation.ObjectAnimator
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

        // 权限检查:无 SYSTEM_ALERT_WINDOW 运行时权限时,降级到系统 Toast
        if (!Settings.canDrawOverlays(appContext)) {
            fallbackSystemToast(appContext, message, duration)
            return
        }

        // 收起上一个,避免叠在一起
        dismissCurrent(windowManager)

        val density = appContext.resources.displayMetrics.density
        val maxWidth = (appContext.resources.displayMetrics.widthPixels * 0.8f).toInt()

        val container = createContainer(appContext, message, actionLabel, onAction)
        // 关键:maxWidth 走 WindowManager.LayoutParams.width(不是 view.layoutParams,
        // 后者在 addView 时被覆盖,前面的版本是死代码)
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
            // 8.0+ 必须显式指定 packageName,无障碍/截屏服务对未声明包名的浮窗有更严限制
            packageName = appContext.packageName
        }

        // 关键:在 addView 之前把 alpha 设为 0,避免 addView 后第一帧以 alpha=1
        // 绘制出来再被动画压回 0,造成起始"闪一下"。
        container.alpha = 0f

        try {
            windowManager.addView(container, params)
        } catch (t: Throwable) {
            // 极端情况下(如应用进程无窗口)addView 失败,降级为系统 Toast
            fallbackSystemToast(appContext, message, duration)
            return
        }

        currentContainer = container

        // 淡入
        ObjectAnimator.ofFloat(container, View.ALPHA, 0f, 1f).apply {
            setDuration(FADE_IN_MS)
            start()
        }

        // 自动消失。带 action 时延长 1s(原 Snackbar 的 LENGTH_LONG 即 3.5s 节奏)
        val baseHold = if (duration == android.widget.Toast.LENGTH_LONG) DURATION_LONG_MS else DURATION_SHORT_MS
        val hold = if (actionLabel != null && onAction != null) baseHold + 1000L else baseHold
        container.postDelayed({
            // 二次校验:仍是同一个容器才淡出,防止中途被新 Toast 替换后还误删新 Toast
            if (currentContainer === container) {
                startFadeOut(container, windowManager)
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
                        // 先执行用户回调(数据/UI 变更),再平滑淡出,
                        // 让 LinkMovementMethod 的点击反馈有 160ms 视觉过渡,
                        // 避免"点击瞬间砰地消失"造成一闪。
                        onAction.invoke()
                        val cur = currentContainer
                        currentContainer = null
                        if (cur != null) {
                            val wm = context.getSystemService(Context.WINDOW_SERVICE) as? WindowManager
                            if (wm != null) {
                                startFadeOut(cur, wm)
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
        val prev = currentContainer ?: return
        currentContainer = null
        // 走统一的 fade-out,避免新 Toast 顶替时旧 Toast 瞬间消失造成一闪
        startFadeOut(prev, windowManager)
    }

    /**
     * 平滑淡出 [container] 后从 WindowManager 移除。
     *
     * 修复"消失时闪一下":
     * 1. **alpha 与 elevation 用 [AnimatorSet] 同步动画**(关键)——直接把 elevation
     *    设为 0 会让 shadow 在 alpha 还接近 1 时瞬间消失,造成视觉跳变;让 elevation
     *    跟 alpha 一起线性淡出,shadow 与主体同步消失,过渡连续无断层
     * 2. onAnimationEnd 校验 currentContainer 身份后再 removeView,防止与并发 show 冲突
     */
    private fun startFadeOut(container: View, windowManager: WindowManager) {
        val startAlpha = container.alpha
        val startElevation = container.elevation
        val fadeAlpha = ObjectAnimator.ofFloat(container, View.ALPHA, startAlpha, 0f)
        val fadeElevation = ObjectAnimator.ofFloat(container, "elevation", startElevation, 0f)
        val animatorSet = android.animation.AnimatorSet()
        animatorSet.playTogether(fadeAlpha, fadeElevation)
        animatorSet.setDuration(FADE_OUT_MS)
        animatorSet.addListener(object : android.animation.AnimatorListenerAdapter() {
            override fun onAnimationEnd(animation: android.animation.Animator) {
                if (currentContainer === container) {
                    currentContainer = null
                }
                try {
                    windowManager.removeView(container)
                } catch (_: Throwable) {
                }
            }
        })
        animatorSet.start()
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
