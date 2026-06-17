package com.example.chat.ui.floating.auth

import android.Manifest
import android.app.Dialog
import android.content.Context
import android.content.pm.PackageManager
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.util.Log
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import com.example.chat.R
import com.example.chat.infra.cli.anno.DangerousOperation
import com.example.chat.infra.cli.security.AuthOutcome
import com.example.chat.ui.components.AuthDialogConfig
import com.example.chat.ui.components.AuthDialogHelper
import com.example.chat.ui.common.ToastTop
import java.io.File

/**
 * 透明 Activity，用于显示设备控制授权对话框
 * 莫兰迪色系简约风格
 */
class DeviceControlAuthActivity : AppCompatActivity() {

    companion object {
        private const val TAG = "DeviceControlAuthActivity"
        private const val EXTRA_OPERATION_NAME = "operation_name"
        private const val EXTRA_TARGET_PACKAGE = "target_package"
        private const val EXTRA_MODE = "mode"
        private const val MODE_AUTH = "auth"
        private const val MODE_IMAGE_PICKER = "image_picker"
        private const val MODE_CAMERA = "camera"

        private var pendingResultCallback: ((AuthOutcome) -> Unit)? = null
        private var pendingImageCallback: ((Uri?) -> Unit)? = null

        // 相机拍照临时文件
        private var cameraImageFile: File? = null

        fun start(context: Context, operation: DangerousOperation, targetPackage: String?, onResult: (AuthOutcome) -> Unit) {
            pendingResultCallback = onResult
            val intent = Intent(context, DeviceControlAuthActivity::class.java).apply {
                putExtra(EXTRA_OPERATION_NAME, operation.name)
                putExtra(EXTRA_TARGET_PACKAGE, targetPackage)
                putExtra(EXTRA_MODE, MODE_AUTH)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                addFlags(Intent.FLAG_ACTIVITY_EXCLUDE_FROM_RECENTS)
            }
            context.startActivity(intent)
        }

        /**
         * 启动图片选择器
         */
        fun startImagePicker(context: Context, onResult: (Uri?) -> Unit) {
            pendingImageCallback = onResult
            val intent = Intent(context, DeviceControlAuthActivity::class.java).apply {
                putExtra(EXTRA_MODE, MODE_IMAGE_PICKER)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                addFlags(Intent.FLAG_ACTIVITY_EXCLUDE_FROM_RECENTS)
            }
            context.startActivity(intent)
        }

        /**
         * 启动相机拍照
         */
        fun startCamera(context: Context, onResult: (Uri?) -> Unit) {
            pendingImageCallback = onResult
            val intent = Intent(context, DeviceControlAuthActivity::class.java).apply {
                putExtra(EXTRA_MODE, MODE_CAMERA)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                addFlags(Intent.FLAG_ACTIVITY_EXCLUDE_FROM_RECENTS)
            }
            context.startActivity(intent)
        }
    }

    private var callbackInvoked = false
    private var dialog: Dialog? = null

    // 相机权限请求
    private val cameraPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { isGranted: Boolean ->
        if (isGranted) {
            doLaunchCamera()
        } else {
            ToastTop.show(findViewById(android.R.id.content), "需要相机权限才能拍照")
            invokeImageCallback(null)
            finish()
        }
    }

    // 图片选择器
    private val imagePickerLauncher = registerForActivityResult(
        ActivityResultContracts.GetContent()
    ) { uri: Uri? ->
        invokeImageCallback(uri)
        finish()
    }

    // 相机拍照
    private val cameraLauncher = registerForActivityResult(
        ActivityResultContracts.TakePicture()
    ) { success: Boolean ->
        if (success && cameraImageFile != null && cameraImageFile!!.exists()) {
            val uri = Uri.fromFile(cameraImageFile)
            invokeImageCallback(uri)
        } else {
            // 拍照失败或取消，清理临时文件
            cameraImageFile?.delete()
            cameraImageFile = null
            invokeImageCallback(null)
        }
        finish()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        // 设置透明背景
        window?.setBackgroundDrawableResource(android.R.color.transparent)

        val mode = intent.getStringExtra(EXTRA_MODE) ?: MODE_AUTH

        when (mode) {
            MODE_IMAGE_PICKER -> {
                // 启动图片选择器
                launchImagePicker()
            }
            MODE_CAMERA -> {
                // 启动相机拍照
                launchCamera()
            }
            else -> {
                // 授权模式
                val operationName = intent.getStringExtra(EXTRA_OPERATION_NAME)
                val targetPackage = intent.getStringExtra(EXTRA_TARGET_PACKAGE)

                if (operationName == null) {
                    invokeCallback(AuthOutcome(granted = false))
                    finish()
                    return
                }

                val operation = try {
                    DangerousOperation.valueOf(operationName)
                } catch (e: Exception) {
                    invokeCallback(AuthOutcome(granted = false))
                    finish()
                    return
                }

                // 显示美化的授权对话框
                showAuthDialog(operation, targetPackage)
            }
        }
    }

    /**
     * 启动图片选择器
     */
    private fun launchImagePicker() {
        try {
            imagePickerLauncher.launch("image/*")
        } catch (e: Exception) {
            Log.e(TAG, "启动图片选择器失败", e)
            invokeImageCallback(null)
            finish()
        }
    }

    /**
     * 启动相机拍照
     */
    private fun launchCamera() {
        // 检查相机权限
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA)
            != PackageManager.PERMISSION_GRANTED) {
            // 请求相机权限
            cameraPermissionLauncher.launch(Manifest.permission.CAMERA)
        } else {
            doLaunchCamera()
        }
    }

    /**
     * 实际启动相机
     */
    private fun doLaunchCamera() {
        try {
            // 创建临时文件存储拍照结果
            cameraImageFile = File(cacheDir, "camera_${System.currentTimeMillis()}.jpg")

            // 使用 FileProvider 获取 URI
            val uri = FileProvider.getUriForFile(
                this,
                "${packageName}.fileprovider",
                cameraImageFile!!
            )

            cameraLauncher.launch(uri)
        } catch (e: Exception) {
            Log.e(TAG, "启动相机失败", e)
            cameraImageFile?.delete()
            cameraImageFile = null
            invokeImageCallback(null)
            finish()
        }
    }

    private fun showAuthDialog(operation: DangerousOperation, targetPackage: String?) {
        // 获取对话框内容
        val (title, message, iconRes) = getDialogContent(operation, targetPackage)

        dialog = AuthDialogHelper.show(
            context = this,
            config = AuthDialogConfig(
                title = title,
                message = message,
                iconRes = iconRes,
                showRememberToday = true,
            ),
            onConfirm = { rememberToday ->
                invokeCallback(AuthOutcome(granted = true, rememberToday = rememberToday))
            },
            onCancel = {
                invokeCallback(AuthOutcome(granted = false, rememberToday = false))
            },
            onDismiss = {
                finish()
            }
        )
    }

    private fun dismissDialog() {
        dialog?.dismiss()
        dialog = null
        finish()
    }

    override fun onDestroy() {
        super.onDestroy()
        // 确保回调被调用
        if (!callbackInvoked) {
            Log.w(TAG, "Activity 销毁但回调未执行，强制调用回调")
            invokeCallback(AuthOutcome(granted = false))
            invokeImageCallback(null)
        }
        dialog?.dismiss()
        dialog = null
    }

    private fun invokeCallback(result: AuthOutcome) {
        if (!callbackInvoked) {
            callbackInvoked = true
            pendingResultCallback?.invoke(result)
            pendingResultCallback = null
        }
    }

    private fun invokeImageCallback(uri: Uri?) {
        callbackInvoked = true
        pendingImageCallback?.invoke(uri)
        pendingImageCallback = null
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
            DangerousOperation.EXECUTE_SHELL -> Triple(
                "执行 Shell 命令",
                buildString {
                    appendLine("即将通过 Shizuku 执行 Shell 命令")
                    if (!targetPackage.isNullOrBlank()) {
                        appendLine()
                        appendLine(targetPackage)
                    }
                    appendLine()
                    appendLine("该命令不在安全白名单中，请确认内容安全")
                },
                R.drawable.ic_error
            )
            DangerousOperation.ACCESS_UI_TREE -> Triple(
                "访问 UI 树",
                buildString {
                    appendLine("即将通过无障碍服务读取当前屏幕 UI 结构")
                    appendLine()
                    appendLine("密码等敏感信息已自动隐藏")
                },
                R.drawable.ic_preview
            )
            DangerousOperation.EXECUTE_TERMUX -> Triple(
                "执行 Bash 命令",
                buildString {
                    appendLine("即将通过 Termux 执行 Bash 命令")
                    if (!targetPackage.isNullOrBlank()) {
                        appendLine()
                        appendLine(targetPackage)
                    }
                    appendLine()
                    appendLine("沙盒限制：工作目录限制在 app files 目录内，30 秒超时")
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
