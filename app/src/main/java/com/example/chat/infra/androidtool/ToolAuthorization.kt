package com.example.chat.infra.androidtool

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.pm.PackageManager
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * 授权请求结果回调
 */
typealias AuthorizationCallback = (granted: Boolean) -> Unit

/**
 * 授权请求信息
 */
data class AuthorizationRequest(
    val operation: DangerousOperation,
    val targetPackage: String?,
    val description: String,
    val callback: AuthorizationCallback
)

/**
 * 工具安全检查器
 * 对危险操作进行权限和用户授权检查
 */
class ToolSecurityChecker(private val context: Context) {

    companion object {
        private const val PERMISSION_REQUEST_CODE = 1001

        // 需要电话权限的方法
        private val PHONE_PERMISSION_METHODS = setOf("getImei", "getDeviceId")

        // 需要位置权限的方法
        private val LOCATION_PERMISSION_METHODS = setOf("getWifiRssi", "getWifiSsid")
    }

    private val _authorizationRequests = MutableStateFlow<List<AuthorizationRequest>>(emptyList())
    val authorizationRequests: StateFlow<List<AuthorizationRequest>> = _authorizationRequests.asStateFlow()

    private var pendingAuthCallback: AuthorizationCallback? = null

    /**
     * 检查方法是否需要运行时权限
     */
    fun methodRequiresPermission(methodName: String): String? {
        return when (methodName) {
            in PHONE_PERMISSION_METHODS -> Manifest.permission.READ_PHONE_STATE
            in LOCATION_PERMISSION_METHODS -> Manifest.permission.ACCESS_FINE_LOCATION
            else -> null
        }
    }

    /**
     * 检查方法是否为危险操作
     */
    fun isDangerousOperation(methodName: String): DangerousOperation? {
        return DANGEROUS_METHODS[methodName]
    }

    /**
     * 检查是否有运行时权限
     */
    fun hasRuntimePermission(methodName: String): Boolean {
        val permission = methodRequiresPermission(methodName) ?: return true
        return ContextCompat.checkSelfPermission(context, permission) == PackageManager.PERMISSION_GRANTED
    }

    /**
     * 请求运行时权限
     */
    fun requestRuntimePermission(activity: Activity, methodName: String, callback: AuthorizationCallback) {
        val permission = methodRequiresPermission(methodName) ?: run {
            callback(true)
            return
        }

        if (ContextCompat.checkSelfPermission(context, permission) == PackageManager.PERMISSION_GRANTED) {
            callback(true)
            return
        }

        pendingAuthCallback = callback
        ActivityCompat.requestPermissions(
            activity,
            arrayOf(permission),
            PERMISSION_REQUEST_CODE
        )
    }

    /**
     * 处理权限请求结果
     */
    fun onRequestPermissionsResult(requestCode: Int, grantResults: IntArray) {
        if (requestCode == PERMISSION_REQUEST_CODE) {
            val granted = grantResults.isNotEmpty() && grantResults[0] == PackageManager.PERMISSION_GRANTED
            pendingAuthCallback?.invoke(granted)
            pendingAuthCallback = null
        }
    }

    /**
     * 获取危险操作的描述
     */
    fun getDangerousOperationDescription(operation: DangerousOperation, targetPackage: String?): String {
        return when (operation) {
            DangerousOperation.UNINSTALL_APP -> "卸载应用 ($targetPackage)"
            DangerousOperation.LAUNCH_APP -> "启动应用 ($targetPackage)"
            DangerousOperation.OPEN_APP_SETTINGS -> "打开应用设置 ($targetPackage)"
            DangerousOperation.INSTALL_APP -> "安装应用"
            DangerousOperation.QUERY_APP_INFO -> "查询应用信息 ($targetPackage)"
        }
    }

    /**
     * 记录授权请求（用于UI显示）
     */
    fun recordAuthorizationRequest(
        operation: DangerousOperation,
        targetPackage: String?,
        description: String,
        callback: AuthorizationCallback
    ) {
        val request = AuthorizationRequest(operation, targetPackage, description, callback)
        _authorizationRequests.value += request
    }

    /**
     * 完成授权请求
     */
    fun completeAuthorization(request: AuthorizationRequest, granted: Boolean) {
        request.callback(granted)
        _authorizationRequests.value -= request
    }

    /**
     * 清除所有待处理的授权请求
     */
    fun clearPendingRequests() {
        _authorizationRequests.value.forEach { it.callback(false) }
        _authorizationRequests.value = emptyList()
    }
}

/**
 * 危险操作确认对话框
 * 用于在执行危险操作前请求用户确认
 */
object DangerousOperationConfirmDialog {

    /**
     * 显示危险操作确认对话框
     * @param activity 当前的Activity
     * @param operation 危险操作类型
     * @param targetPackage 目标包名（可选）
     * @param onConfirm 确认回调
     * @param onCancel 取消回调（可选）
     */
    fun show(
        activity: Activity,
        operation: DangerousOperation,
        targetPackage: String?,
        onConfirm: () -> Unit,
        onCancel: (() -> Unit)? = null
    ) {
        val (title, message) = getDialogContent(operation, targetPackage)

        MaterialAlertDialogBuilder(activity)
            .setTitle(title)
            .setMessage(message)
            .setPositiveButton("确认") { dialog, _ ->
                dialog.dismiss()
                onConfirm()
            }
            .setNegativeButton("取消") { dialog, _ ->
                dialog.dismiss()
                onCancel?.invoke()
            }
            .setCancelable(false)
            .show()
    }

    /**
     * 显示危险操作确认对话框（使用lambda回调）
     */
    fun show(
        activity: Activity,
        operation: DangerousOperation,
        targetPackage: String?,
        onResult: (confirmed: Boolean) -> Unit
    ) {
        val (title, message) = getDialogContent(operation, targetPackage)

        MaterialAlertDialogBuilder(activity)
            .setTitle(title)
            .setMessage(message)
            .setPositiveButton("确认") { dialog, _ ->
                dialog.dismiss()
                onResult(true)
            }
            .setNegativeButton("取消") { dialog, _ ->
                dialog.dismiss()
                onResult(false)
            }
            .setCancelable(false)
            .show()
    }

    /**
     * 获取对话框内容
     */
    private fun getDialogContent(
        operation: DangerousOperation,
        targetPackage: String?
    ): DialogContent {
        return when (operation) {
            DangerousOperation.UNINSTALL_APP -> DialogContent(
                title = "确认卸载应用",
                message = buildString {
                    appendLine("即将卸载应用：$targetPackage")
                    appendLine()
                    appendLine("警告：")
                    appendLine("• 卸载后应用的所有数据将被删除")
                    appendLine("• 部分系统应用卸载后可能影响系统运行")
                    appendLine("• 如需重新安装，可能需要从应用商店下载")
                    appendLine()
                    appendLine("确定要继续吗？")
                }
            )

            DangerousOperation.LAUNCH_APP -> DialogContent(
                title = "确认启动应用",
                message = buildString {
                    appendLine("即将启动应用：$targetPackage")
                    appendLine()
                    appendLine("说明：")
                    appendLine("• 将打开第三方应用")
                    appendLine("• 请确保该应用是您信任的应用")
                    appendLine()
                    appendLine("确定要继续吗？")
                }
            )

            DangerousOperation.OPEN_APP_SETTINGS -> DialogContent(
                title = "确认打开应用设置",
                message = buildString {
                    appendLine("即将打开应用设置：$targetPackage")
                    appendLine()
                    appendLine("说明：")
                    appendLine("• 可以查看和修改应用的权限")
                    appendLine("• 可以卸载应用（需系统确认）")
                    appendLine()
                    appendLine("确定要继续吗？")
                }
            )

            DangerousOperation.INSTALL_APP -> DialogContent(
                title = "确认安装应用",
                message = buildString {
                    appendLine("即将安装新应用")
                    if (!targetPackage.isNullOrBlank()) {
                        appendLine("包名：$targetPackage")
                    }
                    appendLine()
                    appendLine("警告：")
                    appendLine("• 安装未知来源应用可能存在安全风险")
                    appendLine("• 请确保应用来源可信")
                    appendLine("• 恶意应用可能窃取个人信息")
                    appendLine()
                    appendLine("确定要继续吗？")
                }
            )

            DangerousOperation.QUERY_APP_INFO -> DialogContent(
                title = "查询应用信息",
                message = buildString {
                    appendLine("即将查询应用信息：$targetPackage")
                    appendLine()
                    appendLine("说明：")
                    appendLine("• 将访问应用的系统信息")
                    appendLine("• 包括版本、权限、存储使用等")
                    appendLine()
                    appendLine("确定要继续吗？")
                }
            )
        }
    }

    private data class DialogContent(
        val title: String,
        val message: String
    )
}
