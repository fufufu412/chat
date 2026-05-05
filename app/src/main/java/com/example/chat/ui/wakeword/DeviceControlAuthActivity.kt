package com.example.chat.ui.wakeword

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.os.Bundle
import com.example.chat.infra.androidtool.AndroidToolCenter
import com.example.chat.infra.androidtool.DangerousOperation
import com.example.chat.infra.androidtool.DangerousOperationConfirmDialog

/**
 * 透明 Activity，用于显示设备控制授权对话框
 */
class DeviceControlAuthActivity : Activity() {

    companion object {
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

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val operationName = intent.getStringExtra(EXTRA_OPERATION_NAME)
        val targetPackage = intent.getStringExtra(EXTRA_TARGET_PACKAGE)

        if (operationName == null) {
            pendingResultCallback?.invoke(false)
            pendingResultCallback = null
            finish()
            return
        }

        val operation = try {
            DangerousOperation.valueOf(operationName)
        } catch (e: Exception) {
            pendingResultCallback?.invoke(false)
            pendingResultCallback = null
            finish()
            return
        }

        // 显示授权对话框
        DangerousOperationConfirmDialog.show(
            activity = this,
            operation = operation,
            targetPackage = targetPackage,
            onResult = { granted ->
                pendingResultCallback?.invoke(granted)
                pendingResultCallback = null
                finish()
            }
        )
    }

    override fun finish() {
        super.finish()
        overridePendingTransition(0, 0)
    }
}
