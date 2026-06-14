package com.example.chat.ui.common

import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import androidx.annotation.StringRes
import androidx.coordinatorlayout.widget.CoordinatorLayout
import androidx.core.content.ContextCompat
import com.example.chat.R
import com.google.android.material.snackbar.Snackbar

/**
 * UI 层的统一提示入口
 *
 * 职责边界：
 * - 跨 ViewModel 的**业务级错误**（LLM / Agent / Tool / SubAgent / Media）走
 *   [com.example.chat.core.error.UiError] + ErrorPresenter + ErrorBannerView。
 * - 单次操作的反馈（文件 I/O、保存/下载、输入校验、状态/成功提示）走本工具。
 *
 * 目标：
 * - 统一使用 Material Snackbar（避免 UI 层混用 Toast）。
 * - 统一颜色、时长、圆角、Action 样式。
 * - 自动 attach 到最近的 CoordinatorLayout（动画更顺），fallback 到给定 view。
 */
object UiNotifier {

    /** 严重错误：文件 I/O 失败、权限被拒、网络读不到等 */
    fun error(anchor: View, message: String) =
        show(anchor, message, Style.ERROR)

    fun error(anchor: View, @StringRes messageRes: Int) =
        show(anchor, anchor.context.getString(messageRes), Style.ERROR)

    /** 警告：可恢复的边缘情况 */
    fun warning(anchor: View, message: String) =
        show(anchor, message, Style.WARNING)

    fun warning(anchor: View, @StringRes messageRes: Int) =
        show(anchor, anchor.context.getString(messageRes), Style.WARNING)

    /** 普通信息：操作进行中、操作可继续 */
    fun info(anchor: View, message: String) =
        show(anchor, message, Style.INFO)

    fun info(anchor: View, @StringRes messageRes: Int) =
        show(anchor, anchor.context.getString(messageRes), Style.INFO)

    /** 成功反馈：操作完成 */
    fun success(anchor: View, message: String, actionLabel: String? = null, onAction: (() -> Unit)? = null) =
        show(anchor, message, Style.SUCCESS, actionLabel, onAction)

    fun success(anchor: View, @StringRes messageRes: Int, actionLabel: String? = null, onAction: (() -> Unit)? = null) =
        show(anchor, anchor.context.getString(messageRes), Style.SUCCESS, actionLabel, onAction)

    private enum class Style { ERROR, WARNING, INFO, SUCCESS }

    private fun show(
        anchor: View,
        message: String,
        style: Style,
        actionLabel: String? = null,
        onAction: (() -> Unit)? = null
    ) {
        val context = anchor.context
        val (bgColor, duration) = when (style) {
            Style.ERROR -> ContextCompat.getColor(context, R.color.morandi_dusty_rose_dark) to Snackbar.LENGTH_LONG
            Style.WARNING -> ContextCompat.getColor(context, R.color.morandi_warning) to Snackbar.LENGTH_LONG
            Style.INFO -> ContextCompat.getColor(context, R.color.morandi_btn_primary) to Snackbar.LENGTH_SHORT
            Style.SUCCESS -> ContextCompat.getColor(context, R.color.morandi_success) to Snackbar.LENGTH_SHORT
        }

        val snackbar = Snackbar.make(anchor, message, duration)
        val view = snackbar.view
        // 顶部对齐 + 状态栏下方 16dp,与 [ToastTop] 保持一致
        val params = view.layoutParams
        when (params) {
            is CoordinatorLayout.LayoutParams -> {
                params.gravity = Gravity.TOP
                params.topMargin = snackbarTopOffset(context)
            }
            is FrameLayout.LayoutParams -> {
                params.gravity = Gravity.TOP
                params.topMargin = snackbarTopOffset(context)
            }
        }
        view.layoutParams = params
        view.setBackgroundColor(bgColor)
        view.elevation = view.resources.displayMetrics.density * 6f
        // 文字颜色：保持项目莫兰迪风格的"低饱和"，深色背景下用浅色
        val textView = view.findViewById<android.widget.TextView>(
            com.google.android.material.R.id.snackbar_text
        )
        textView?.setTextColor(android.graphics.Color.WHITE)

        if (actionLabel != null) {
            snackbar.setAction(actionLabel) { onAction?.invoke() }
            val actionText = view.findViewById<android.widget.TextView>(
                com.google.android.material.R.id.snackbar_action
            )
            actionText?.setTextColor(android.graphics.Color.WHITE)
        }

        snackbar.show()
    }
}
