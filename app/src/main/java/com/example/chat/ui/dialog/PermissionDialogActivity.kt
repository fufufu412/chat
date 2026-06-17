package com.example.chat.ui.dialog

import android.app.Dialog
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.view.LayoutInflater
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import com.example.chat.R
import com.example.chat.infra.cli.security.AuthOutcome
import com.example.chat.ui.components.AuthDialogConfig

/**
 * 透明对话框 Activity
 *
 * 用于在任何界面（包括后台）显示授权对话框
 * 通过启动这个透明 Activity 来显示对话框，避免绑定到特定 Activity
 *
 * 支持危险操作授权：
 * - 通过 [AuthDialogConfig.showRememberToday] 控制是否显示"今天内不再询问"
 * - 回调载荷为 [AuthOutcome]，包含 granted + rememberToday
 */
class PermissionDialogActivity : AppCompatActivity() {

    private var dialog: Dialog? = null

    companion object {
        const val EXTRA_TITLE = "extra_title"
        const val EXTRA_MESSAGE = "extra_message"
        const val EXTRA_ICON_RES = "extra_icon_res"
        const val EXTRA_CONFIRM_TEXT = "extra_confirm_text"
        const val EXTRA_CANCEL_TEXT = "extra_cancel_text"
        const val EXTRA_SHOW_REMEMBER = "extra_show_remember"

        // 回调管理
        private var pendingCallback: ((AuthOutcome) -> Unit)? = null

        /**
         * 显示授权对话框
         * @param context 上下文（可以是任何 Context，包括 Service）
         * @param config 对话框配置
         * @param onResult 结果回调
         */
        fun show(
            context: Context,
            config: AuthDialogConfig,
            onResult: (AuthOutcome) -> Unit
        ) {
            pendingCallback = onResult

            val intent = Intent(context, PermissionDialogActivity::class.java).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                addFlags(Intent.FLAG_ACTIVITY_EXCLUDE_FROM_RECENTS)
                putExtra(EXTRA_TITLE, config.title)
                putExtra(EXTRA_MESSAGE, config.message)
                putExtra(EXTRA_ICON_RES, config.iconRes)
                putExtra(EXTRA_CONFIRM_TEXT, config.confirmText)
                putExtra(EXTRA_CANCEL_TEXT, config.cancelText)
                putExtra(EXTRA_SHOW_REMEMBER, config.showRememberToday)
            }
            context.startActivity(intent)
        }

        /**
         * 获取并清除待处理的回调
         */
        fun getAndClearCallback(): ((AuthOutcome) -> Unit)? {
            val callback = pendingCallback
            pendingCallback = null
            return callback
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        // 获取参数
        val title = intent.getStringExtra(EXTRA_TITLE) ?: "确认操作"
        val message = intent.getStringExtra(EXTRA_MESSAGE) ?: ""
        val iconRes = intent.getIntExtra(EXTRA_ICON_RES, R.drawable.ic_shield)
        val confirmText = intent.getStringExtra(EXTRA_CONFIRM_TEXT) ?: "确认"
        val cancelText = intent.getStringExtra(EXTRA_CANCEL_TEXT) ?: "取消"
        val showRemember = intent.getBooleanExtra(EXTRA_SHOW_REMEMBER, false)

        // 创建并显示对话框
        showDialog(title, message, iconRes, confirmText, cancelText, showRemember)
    }

    private fun showDialog(
        title: String,
        message: String,
        iconRes: Int,
        confirmText: String,
        cancelText: String,
        showRemember: Boolean,
    ) {
        dialog = Dialog(this, R.style.ThemeOverlay_Chat_BottomSheet).apply {
            val view = LayoutInflater.from(this@PermissionDialogActivity)
                .inflate(R.layout.dialog_modern_confirm, null)
            setContentView(view)

            window?.setLayout(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
            window?.setGravity(android.view.Gravity.BOTTOM)
            window?.setWindowAnimations(R.style.DialogSlideAnimation)

            // 图标
            view.findViewById<ImageView>(R.id.imageIcon).apply {
                setImageResource(iconRes)
                when (iconRes) {
                    R.drawable.ic_delete, R.drawable.ic_uninstall -> {
                        alpha = 0.8f
                        setColorFilter(getColor(R.color.error))
                    }
                    else -> {
                        alpha = 0.8f
                        setColorFilter(getColor(R.color.primary))
                    }
                }
            }

            view.findViewById<TextView>(R.id.textTitle).text = title
            view.findViewById<TextView>(R.id.textMessage).text = message

            // "今天内不再询问"复选框——仅在 showRemember=true 时显示
            val cb = view.findViewById<com.google.android.material.checkbox.MaterialCheckBox>(R.id.cbRememberToday)
            cb.visibility = if (showRemember) android.view.View.VISIBLE else android.view.View.GONE
            cb.setOnCheckedChangeListener { _, _ -> /* 状态在点击确认时读取 */ }

            // 取消按钮
            view.findViewById<TextView>(R.id.btnCancel).apply {
                text = cancelText
                setOnClickListener {
                    notifyResult(AuthOutcome(granted = false, rememberToday = false))
                    dismiss()
                    finish()
                }
            }

            // 确认按钮
            view.findViewById<TextView>(R.id.btnConfirm).apply {
                text = confirmText
                when (iconRes) {
                    R.drawable.ic_delete, R.drawable.ic_uninstall -> {
                        setBackgroundResource(R.drawable.miku_button_danger)
                    }
                    else -> {
                        setBackgroundResource(R.drawable.miku_button_primary)
                    }
                }
                setOnClickListener {
                    val remember = cb.visibility == android.view.View.VISIBLE && cb.isChecked
                    notifyResult(AuthOutcome(granted = true, rememberToday = remember))
                    dismiss()
                    finish()
                }
            }

            setCanceledOnTouchOutside(true)
            setOnCancelListener {
                notifyResult(AuthOutcome(granted = false, rememberToday = false))
                finish()
            }

            show()
        }
    }

    private fun notifyResult(outcome: AuthOutcome) {
        getAndClearCallback()?.invoke(outcome)
    }

    override fun onDestroy() {
        super.onDestroy()
        dialog?.dismiss()
        dialog = null
    }

    override fun finish() {
        super.finish()
        // 移除过渡动画
        overridePendingTransition(0, 0)
    }
}
