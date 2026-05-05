package com.example.chat.ui.wakeword

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.os.Bundle
import android.util.Log
import android.view.Gravity
import android.view.LayoutInflater
import android.view.View
import android.view.WindowManager
import android.widget.ImageView
import android.widget.PopupWindow
import android.widget.TextView
import com.example.chat.R
import com.example.chat.infra.androidtool.DangerousOperation

/**
 * 透明 Activity，用于显示设备控制授权对话框
 * 莫兰迪色系简约风格
 */
class DeviceControlAuthActivity : Activity() {

    companion object {
        private const val TAG = "DeviceControlAuthActivity"
        private const val EXTRA_OPERATION_NAME = "operation_name"
        private const val EXTRA_TARGET_PACKAGE = "target_package"

        private var pendingResultCallback: ((Boolean) -> Unit)? = null

        fun start(context: Context, operation: DangerousOperation, targetPackage: String?, onResult: (Boolean) -> Unit) {
            pendingResultCallback = onResult
            val intent = Intent(context, DeviceControlAuthActivity::class.java).apply {
                putExtra(EXTRA_OPERATION_NAME, operation.name)
                putExtra(EXTRA_TARGET_PACKAGE, targetPackage)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                addFlags(Intent.FLAG_ACTIVITY_EXCLUDE_FROM_RECENTS)
            }
            context.startActivity(intent)
        }
    }

    private var callbackInvoked = false
    private var popupWindow: PopupWindow? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        // 设置透明背景
        window?.setBackgroundDrawableResource(android.R.color.transparent)

        val operationName = intent.getStringExtra(EXTRA_OPERATION_NAME)
        val targetPackage = intent.getStringExtra(EXTRA_TARGET_PACKAGE)

        if (operationName == null) {
            invokeCallback(false)
            finish()
            return
        }

        val operation = try {
            DangerousOperation.valueOf(operationName)
        } catch (e: Exception) {
            invokeCallback(false)
            finish()
            return
        }

        // 显示美化的授权对话框
        showAuthDialog(operation, targetPackage)
    }

    private fun showAuthDialog(operation: DangerousOperation, targetPackage: String?) {
        val inflater = LayoutInflater.from(this)
        val dialogView = inflater.inflate(R.layout.dialog_device_auth, null)

        // 获取对话框内容
        val (title, message, iconRes) = getDialogContent(operation, targetPackage)

        // 设置内容
        dialogView.findViewById<TextView>(R.id.textTitle)?.text = title
        dialogView.findViewById<TextView>(R.id.textMessage)?.text = message
        dialogView.findViewById<ImageView>(R.id.imageIcon)?.setImageResource(iconRes)

        // 设置按钮点击
        dialogView.findViewById<TextView>(R.id.btnCancel)?.setOnClickListener {
            invokeCallback(false)
            dismissDialog()
        }

        dialogView.findViewById<TextView>(R.id.btnConfirm)?.setOnClickListener {
            invokeCallback(true)
            dismissDialog()
        }

        // 创建 PopupWindow
        popupWindow = PopupWindow(dialogView,
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            true).apply {
            setBackgroundDrawable(null)
            isOutsideTouchable = false
            animationStyle = android.R.style.Animation_Dialog
        }

        // 显示在屏幕中央
        val rootView = View(this)
        window?.setContentView(rootView)
        popupWindow?.showAtLocation(rootView, Gravity.CENTER, 0, 0)
    }

    private fun dismissDialog() {
        popupWindow?.dismiss()
        popupWindow = null
        finish()
    }

    override fun onDestroy() {
        super.onDestroy()
        // 确保回调被调用
        if (!callbackInvoked) {
            Log.w(TAG, "Activity 销毁但回调未执行，强制调用回调")
            invokeCallback(false)
        }
        popupWindow?.dismiss()
        popupWindow = null
    }

    private fun invokeCallback(result: Boolean) {
        if (!callbackInvoked) {
            callbackInvoked = true
            pendingResultCallback?.invoke(result)
            pendingResultCallback = null
        }
    }

    private fun getDialogContent(operation: DangerousOperation, targetPackage: String?): Triple<String, String, Int> {
        return when (operation) {
            DangerousOperation.UNINSTALL_APP -> Triple(
                "卸载应用",
                buildString {
                    appendLine("即将卸载应用")
                    if (!targetPackage.isNullOrBlank()) {
                        appendLine()
                        appendLine(targetPackage)
                    }
                    appendLine()
                    appendLine("卸载后数据将被删除且无法恢复")
                },
                R.drawable.ic_delete
            )
            DangerousOperation.LAUNCH_APP -> Triple(
                "启动应用",
                buildString {
                    appendLine("即将启动应用")
                    if (!targetPackage.isNullOrBlank()) {
                        appendLine()
                        appendLine(targetPackage)
                    }
                },
                R.drawable.ic_launch
            )
            DangerousOperation.OPEN_APP_SETTINGS -> Triple(
                "打开设置",
                buildString {
                    appendLine("即将打开应用设置")
                    if (!targetPackage.isNullOrBlank()) {
                        appendLine()
                        appendLine(targetPackage)
                    }
                },
                R.drawable.ic_settings
            )
            DangerousOperation.INSTALL_APP -> Triple(
                "安装应用",
                buildString {
                    appendLine("即将安装新应用")
                    if (!targetPackage.isNullOrBlank()) {
                        appendLine()
                        appendLine(targetPackage)
                    }
                },
                R.drawable.ic_install
            )
            DangerousOperation.QUERY_APP_INFO -> Triple(
                "查询应用",
                buildString {
                    appendLine("即将查询应用信息")
                    if (!targetPackage.isNullOrBlank()) {
                        appendLine()
                        appendLine(targetPackage)
                    }
                },
                R.drawable.ic_info
            )
        }
    }

    override fun finish() {
        super.finish()
        overridePendingTransition(0, 0)
    }
}
