package com.example.chat.ui.common

import android.animation.ObjectAnimator
import android.content.Context
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.Typeface
import android.os.Build
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.TextView
import androidx.annotation.StringRes
import com.example.chat.R

/**
 * 全局统一的"顶部 Toast"入口。
 *
 * ## 视觉
 * 圆角矩形 + 白底 + 黑字 + 8dp elevation。淡入淡出动画。
 *
 * ## 实现
 * 由于 Android 11+ (API 30) 起 [android.widget.Toast.setView] 被废弃并被系统忽略,
 * 应用无法再自定义系统 Toast 的外观。绕开方式:用 [WindowManager.addView] 叠一个
 * [TextView] 浮在应用窗口上(类型 [WindowManager.LayoutParams.TYPE_APPLICATION_PANEL])。
 *
 * ## 位置
 * 屏幕顶部 + 状态栏高度 + 16dp,使用项目内统一的 [snackbarTopOffset] 算法。
 *
 * ## 上下文
 * 一律使用 `applicationContext`,避免持有 Activity 导致泄漏;Service/Floating 场景同样适用。
 *
 * ## 重入
 * 同一时间最多展示一个 Toast。新 `show` 触发时立即收起上一个,然后淡入新的(对齐原生 Toast 行为)。
 */
object ToastTop {

    private const val DURATION_SHORT_MS = 2000L
    private const val DURATION_LONG_MS = 3500L

    /** 当前正显示的容器,用于重入时收起 */
    private var currentContainer: FrameLayout? = null

    fun show(context: Context, message: CharSequence, duration: Int = android.widget.Toast.LENGTH_SHORT) {
        showInternal(context.applicationContext, message, duration)
    }

    fun show(context: Context, @StringRes messageRes: Int, duration: Int = android.widget.Toast.LENGTH_SHORT) {
        showInternal(context.applicationContext, context.getString(messageRes), duration)
    }

    private fun showInternal(appContext: Context, message: CharSequence, duration: Int) {
        val windowManager = appContext.getSystemService(Context.WINDOW_SERVICE) as? WindowManager ?: return

        // 收起上一个,避免叠在一起
        dismissCurrent(windowManager)

        val container = createContainer(appContext, message)
        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_PANEL,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
                or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN
                or WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
            y = snackbarTopOffset(appContext)
            // 8.0+ 必须显式指定 packageName(无障碍/截屏服务对未声明包名的浮窗有更严限制)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                packageName = appContext.packageName
            }
        }

        try {
            windowManager.addView(container, params)
        } catch (t: Throwable) {
            // 极端情况下(如应用进程无窗口)addView 失败,降级为系统 Toast,至少不静默丢消息
            fallbackSystemToast(appContext, message, duration)
            return
        }

        currentContainer = container

        // 淡入
        container.alpha = 0f
        ObjectAnimator.ofFloat(container, View.ALPHA, 0f, 1f).apply {
            setDuration(180L)
            start()
        }

        // 自动消失
        val hold = if (duration == android.widget.Toast.LENGTH_LONG) DURATION_LONG_MS else DURATION_SHORT_MS
        container.postDelayed({
            // 二次校验:仍是同一个容器才淡出,防止中途被新 Toast 替换后还误删新 Toast
            if (currentContainer === container) {
                val fadeOut = ObjectAnimator.ofFloat(container, View.ALPHA, container.alpha, 0f)
                fadeOut.setDuration(160L)
                fadeOut.addListener(object : android.animation.AnimatorListenerAdapter() {
                    override fun onAnimationEnd(animation: android.animation.Animator) {
                        if (currentContainer === container) {
                            try {
                                windowManager.removeView(container)
                            } catch (_: Throwable) {
                            }
                            currentContainer = null
                        }
                    }
                })
                fadeOut.start()
            }
        }, hold)
    }

    private fun createContainer(context: Context, message: CharSequence): FrameLayout {
        val density = context.resources.displayMetrics.density
        val hPad = (16 * density).toInt()
        val vPad = (10 * density).toInt()
        // 限制最大宽度 = 屏宽 80%,超长文案在 TextView 内 ellipsize
        val maxWidth = (context.resources.displayMetrics.widthPixels * 0.8f).toInt()

        val text = TextView(context).apply {
            this.text = message
            setTextColor(Color.BLACK)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            typeface = Typeface.SANS_SERIF
            setPadding(hPad, vPad, hPad, vPad)
            maxLines = 4
            ellipsize = android.text.TextUtils.TruncateAt.END
            isFocusable = false
            isClickable = false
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
            // 自身最大宽度 = 屏宽 80%,通过 LayoutParams 的 width 在 WindowManager 测量阶段生效
            layoutParams = FrameLayout.LayoutParams(maxWidth, FrameLayout.LayoutParams.WRAP_CONTENT)
        }
    }

    private fun dismissCurrent(windowManager: WindowManager) {
        val prev = currentContainer ?: return
        currentContainer = null
        try {
            windowManager.removeView(prev)
        } catch (_: Throwable) {
        }
    }

    private fun fallbackSystemToast(context: Context, message: CharSequence, duration: Int) {
        // WindowManager 不可用时的兜底:让用户至少能看到文字(使用系统 Toast 默认外观)
        android.widget.Toast.makeText(context, message, duration).show()
    }
}

/**
 * 顶部 Y 偏移(状态栏 + 16dp),供 Toast / Snackbar 共享,
 * 保证 Toast/Snackbar 顶部位置计算口径一致。
 */
fun snackbarTopOffset(context: android.content.Context): Int {
    val density = context.resources.displayMetrics.density
    val paddingPx = (16f * density).toInt()
    val statusBarHeight = runCatching {
        val resId = context.resources.getIdentifier("status_bar_height", "dimen", "android")
        if (resId > 0) context.resources.getDimensionPixelSize(resId) else 0
    }.getOrDefault(0)
    return statusBarHeight + paddingPx
}
