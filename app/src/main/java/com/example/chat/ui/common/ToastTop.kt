package com.example.chat.ui.common

import android.animation.ObjectAnimator
import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.Typeface
import android.os.Build
import android.provider.Settings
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

        // 权限检查:无 SYSTEM_ALERT_WINDOW 运行时权限时,降级到系统 Toast
        if (!Settings.canDrawOverlays(appContext)) {
            fallbackSystemToast(appContext, message, duration)
            return
        }

        // 收起上一个,避免叠在一起
        dismissCurrent(windowManager)

        val density = appContext.resources.displayMetrics.density
        val maxWidth = (appContext.resources.displayMetrics.widthPixels * 0.8f).toInt()

        val container = createContainer(appContext, message)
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

        try {
            windowManager.addView(container, params)
        } catch (t: Throwable) {
            // 极端情况下(如应用进程无窗口)addView 失败,降级为系统 Toast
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

    @SuppressLint("UseCompatLoadingForDrawables")
    private fun createContainer(context: Context, message: CharSequence): FrameLayout {
        val density = context.resources.displayMetrics.density
        val hPad = (16 * density).toInt()
        val vPad = (10 * density).toInt()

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
