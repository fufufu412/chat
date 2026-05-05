package com.example.chat.ui.wakeword

import android.app.Activity
import android.app.AlertDialog
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.util.Log
import com.example.chat.infra.androidtool.DangerousOperation

/**
 * 透明 Activity，用于显示设备控制授权对话框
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

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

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

        // 获取对话框内容
        val (title, message) = getDialogContent(operation, targetPackage)

        // 使用普通 AlertDialog（不需要 AppCompat 主题）
        AlertDialog.Builder(this)
            .setTitle(title)
            .setMessage(message)
            .setPositiveButton("确认") { dialog, _ ->
                dialog.dismiss()
                invokeCallback(true)
                finish()
            }
            .setNegativeButton("取消") { dialog, _ ->
                dialog.dismiss()
                invokeCallback(false)
                finish()
            }
            .setCancelable(false)
            .setOnCancelListener {
                invokeCallback(false)
                finish()
            }
            .create()
            .show()
    }

    override fun onDestroy() {
        super.onDestroy()
        // 确保回调被调用
        if (!callbackInvoked) {
            Log.w(TAG, "Activity 销毁但回调未执行，强制调用回调")
            invokeCallback(false)
        }
    }

    private fun invokeCallback(result: Boolean) {
        if (!callbackInvoked) {
            callbackInvoked = true
            pendingResultCallback?.invoke(result)
            pendingResultCallback = null
        }
    }

    private fun getDialogContent(operation: DangerousOperation, targetPackage: String?): Pair<String, String> {
        return when (operation) {
            DangerousOperation.UNINSTALL_APP -> Pair(
                "确认卸载应用",
                buildString {
                    appendLine("即将卸载应用：$targetPackage")
                    appendLine()
                    appendLine("警告：")
                    appendLine("• 卸载后应用的所有数据将被删除")
                    appendLine("• 部分系统应用卸载后可能影响系统运行")
                    appendLine()
                    appendLine("确定要继续吗？")
                }
            )
            DangerousOperation.LAUNCH_APP -> Pair(
                "确认启动应用",
                buildString {
                    appendLine("即将启动应用：$targetPackage")
                    appendLine()
                    appendLine("确定要继续吗？")
                }
            )
            DangerousOperation.OPEN_APP_SETTINGS -> Pair(
                "确认打开应用设置",
                buildString {
                    appendLine("即将打开应用设置：$targetPackage")
                    appendLine()
                    appendLine("确定要继续吗？")
                }
            )
            DangerousOperation.INSTALL_APP -> Pair(
                "确认安装应用",
                buildString {
                    appendLine("即将安装新应用")
                    if (!targetPackage.isNullOrBlank()) {
                        appendLine("包名：$targetPackage")
                    }
                    appendLine()
                    appendLine("确定要继续吗？")
                }
            )
            DangerousOperation.QUERY_APP_INFO -> Pair(
                "确认查询应用信息",
                buildString {
                    appendLine("即将查询应用信息")
                    if (!targetPackage.isNullOrBlank()) {
                        appendLine("目标：$targetPackage")
                    }
                    appendLine()
                    appendLine("确定要继续吗？")
                }
            )
        }
    }

    override fun finish() {
        super.finish()
        overridePendingTransition(0, 0)
    }
}
