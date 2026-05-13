package com.example.chat.ui.components

import android.app.Dialog
import android.content.Context
import android.view.LayoutInflater
import android.view.Window
import android.view.WindowManager
import android.widget.ImageView
import android.widget.TextView
import androidx.annotation.DrawableRes
import com.example.chat.R

/**
 * 授权对话框配置
 */
data class AuthDialogConfig(
    val title: String,
    val message: String,
    @DrawableRes val iconRes: Int = R.drawable.ic_shield,
    val confirmText: String = "确认",
    val cancelText: String = "取消",
    val showSteps: Boolean = false,
    val steps: List<String> = emptyList()
)

/**
 * 授权对话框帮助类
 * 统一的莫兰迪色系底部弹出授权对话框
 */
object AuthDialogHelper {

    /**
     * 检查 Context 是否为有效的 Activity
     */
    private fun isActivityValid(context: Context): Boolean {
        return if (context is android.app.Activity) {
            !context.isFinishing && !context.isDestroyed
        } else {
            true // 非 Activity Context，允许显示（如 Service 的 Context）
        }
    }

    /**
     * 显示授权对话框
     * @param context 上下文
     * @param config 对话框配置
     * @param onConfirm 确认回调
     * @param onCancel 取消回调（可选）
     * @param onDismiss 对话框消失回调（可选）
     * @return 对话框实例，如果 Context 无效则返回 null
     */
    fun show(
        context: Context,
        config: AuthDialogConfig,
        onConfirm: () -> Unit,
        onCancel: (() -> Unit)? = null,
        onDismiss: (() -> Unit)? = null
    ): Dialog? {
        // 检查 Activity 是否有效
        if (!isActivityValid(context)) {
            android.util.Log.w("AuthDialogHelper", "Activity is not valid, cannot show dialog")
            onCancel?.invoke()
            onDismiss?.invoke()
            return null
        }

        return Dialog(context).apply {
            requestWindowFeature(Window.FEATURE_NO_TITLE)
            setCancelable(true)
            setOnCancelListener {
                onCancel?.invoke()
                onDismiss?.invoke()
            }

            val dialogView = LayoutInflater.from(context).inflate(R.layout.dialog_auth_bottom, null)
            setContentView(dialogView)

            // 设置内容
            dialogView.findViewById<TextView>(R.id.textTitle)?.text = config.title
            dialogView.findViewById<TextView>(R.id.textMessage)?.text = config.message
            dialogView.findViewById<ImageView>(R.id.imageIcon)?.setImageResource(config.iconRes)
            dialogView.findViewById<TextView>(R.id.btnConfirm)?.text = config.confirmText
            dialogView.findViewById<TextView>(R.id.btnCancel)?.text = config.cancelText

            // 设置按钮点击
            dialogView.findViewById<TextView>(R.id.btnCancel)?.setOnClickListener {
                onCancel?.invoke()
                onDismiss?.invoke()
                dismiss()
            }

            dialogView.findViewById<TextView>(R.id.btnConfirm)?.setOnClickListener {
                onConfirm()
                onDismiss?.invoke()
                dismiss()
            }

            // 设置窗口属性 - 透明背景，底部弹出
            window?.setBackgroundDrawableResource(android.R.color.transparent)
            window?.setLayout(
                WindowManager.LayoutParams.MATCH_PARENT,
                WindowManager.LayoutParams.WRAP_CONTENT
            )
            // 设置对话框在底部显示
            window?.setGravity(android.view.Gravity.BOTTOM)
            // 设置进入动画 - 从底部滑入
            window?.attributes?.windowAnimations = R.style.PermissionDialogAnimation

            show()
        }
    }

    /**
     * 显示权限引导对话框
     * 用于引导用户去设置页面授权
     * @return 对话框实例，如果 Context 无效则返回 null
     */
    fun showPermissionGuide(
        context: Context,
        title: String = "需要权限",
        message: String,
        @DrawableRes iconRes: Int = R.drawable.ic_timer,
        steps: List<String> = emptyList(),
        onGoSettings: () -> Unit,
        onLater: (() -> Unit)? = null
    ): Dialog? {
        // 检查 Activity 是否有效
        if (!isActivityValid(context)) {
            android.util.Log.w("AuthDialogHelper", "Activity is not valid, cannot show dialog")
            onLater?.invoke()
            return null
        }

        return Dialog(context).apply {
            requestWindowFeature(Window.FEATURE_NO_TITLE)
            setCancelable(true)
            setOnCancelListener {
                onLater?.invoke()
            }

            val dialogView = LayoutInflater.from(context).inflate(R.layout.dialog_auth_bottom, null)
            setContentView(dialogView)

            // 设置内容
            dialogView.findViewById<TextView>(R.id.textTitle)?.text = title
            dialogView.findViewById<TextView>(R.id.textMessage)?.text = message
            dialogView.findViewById<ImageView>(R.id.imageIcon)?.setImageResource(iconRes)
            dialogView.findViewById<TextView>(R.id.btnConfirm)?.text = "去设置"
            dialogView.findViewById<TextView>(R.id.btnCancel)?.text = "稍后再说"

            // 设置按钮点击
            dialogView.findViewById<TextView>(R.id.btnCancel)?.setOnClickListener {
                onLater?.invoke()
                dismiss()
            }

            dialogView.findViewById<TextView>(R.id.btnConfirm)?.setOnClickListener {
                onGoSettings()
                dismiss()
            }

            // 设置窗口属性 - 透明背景，底部弹出
            window?.setBackgroundDrawableResource(android.R.color.transparent)
            window?.setLayout(
                WindowManager.LayoutParams.MATCH_PARENT,
                WindowManager.LayoutParams.WRAP_CONTENT
            )
            window?.setGravity(android.view.Gravity.BOTTOM)
            window?.attributes?.windowAnimations = R.style.PermissionDialogAnimation

            show()
        }
    }
}
