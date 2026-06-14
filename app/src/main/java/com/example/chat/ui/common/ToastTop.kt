package com.example.chat.ui.common

import android.content.Context
import android.view.Gravity
import android.widget.Toast

/**
 * 全局统一的"顶部 Toast"入口。
 *
 * 背景：项目里散落着 [Toast.makeText] 直调约 20 处,默认位置跟随系统(底部/居中)不一致,
 * 难以做统一 UX。集中到这里,强制 [Gravity.TOP] + 状态栏高度 + 16dp 内边距,
 * 保证所有提示统一出现在屏幕顶部、状态栏之下,不被刘海/状态栏遮挡。
 *
 * 兼容:
 * - Android 11+ 系统 Toast 仍然尊重 [Toast.setGravity] 的位置与 Y 偏移(外观由系统决定)。
 * - 浮动窗 / Service 场景下系统 Toast 仍按全局屏幕坐标渲染,本工具同样生效。
 */
object ToastTop {

    fun show(context: Context, message: CharSequence, duration: Int = Toast.LENGTH_SHORT) {
        showInternal(context, message, duration)
    }

    fun show(context: Context, @androidx.annotation.StringRes messageRes: Int, duration: Int = Toast.LENGTH_SHORT) {
        showInternal(context, context.getString(messageRes), duration)
    }

    private fun showInternal(context: Context, message: CharSequence, duration: Int) {
        val toast = Toast.makeText(context, message, duration)
        toast.setGravity(Gravity.TOP, 0, snackbarTopOffset(context))
        toast.show()
    }
}

/**
 * Snackbar 顶部 Y 偏移(状态栏 + 16dp),供 [UiNotifier] 等内部使用,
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
