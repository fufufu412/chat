package com.example.chat.infra.cli.security

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.pm.PackageManager
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import com.example.chat.R
import com.example.chat.infra.cli.anno.DANGEROUS_METHODS
import com.example.chat.infra.cli.anno.DangerousOperation
import com.example.chat.ui.components.AuthDialogConfig
import com.example.chat.ui.dialog.PermissionDialogActivity
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * 授权请求结果回调（运行时权限路径用）
 */
typealias AuthorizationCallback = (granted: Boolean) -> Unit

/**
 * 危险操作弹窗的结构化返回值。
 *
 * - [granted] 用户是否同意本次操作
 * - [rememberToday] 是否勾选了"今天内不再询问"——仅当 granted=true 时有意义
 */
data class AuthOutcome(
    val granted: Boolean,
    val rememberToday: Boolean = false,
)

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
            DangerousOperation.EXECUTE_SHELL -> if (!targetPackage.isNullOrBlank()) "执行 Shell 命令: $targetPackage" else "执行 Shell 命令"
            DangerousOperation.ACCESS_UI_TREE -> "访问 UI 树"
            DangerousOperation.EXECUTE_TERMUX -> if (!targetPackage.isNullOrBlank()) "执行 Termux 命令: $targetPackage" else "执行 Termux 命令"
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
 * 使用 PermissionDialogActivity 实现，可以在任何界面甚至后台显示
 */
object DangerousOperationConfirmDialog {

    /**
     * 显示危险操作确认对话框
     *
     * 注意：不在 dialog 层写入 AuthorizationGrantStore，因为需要调用方提供 roleId
     * 才能正确按角色隔离。回调中透传 AuthOutcome，由调用方决定是否落库。
     *
     * @param context 上下文（可以是任何 Context，包括 Service）
     * @param operation 危险操作类型
     * @param targetPackage 目标包名（可选）
     * @param onConfirm 确认回调，参数为用户是否勾选"今天内不再询问"
     * @param onCancel 取消回调（可选）
     */
    fun show(
        context: Context,
        operation: DangerousOperation,
        targetPackage: String?,
        onConfirm: (rememberToday: Boolean) -> Unit,
        onCancel: (() -> Unit)? = null
    ) {
        val (title, message, iconRes) = getDialogContent(operation, targetPackage)

        PermissionDialogActivity.show(
            context = context,
            config = AuthDialogConfig(
                title = title,
                message = message,
                iconRes = iconRes,
                showRememberToday = true,
            ),
            onResult = { outcome ->
                if (outcome.granted) {
                    onConfirm(outcome.rememberToday)
                } else {
                    onCancel?.invoke()
                }
            }
        )
    }

    /**
     * 显示危险操作确认对话框（结构化回调）。
     *
     * 调用方拿到 [AuthOutcome] 后自行决定是否落库（用于 LocalToolCenter 这类需要按 operation
     * 维度记录授权的路径）。本重载不会自动写入 [AuthorizationGrantStore]。
     */
    fun show(
        context: Context,
        operation: DangerousOperation,
        targetPackage: String?,
        onResult: (AuthOutcome) -> Unit
    ) {
        val (title, message, iconRes) = getDialogContent(operation, targetPackage)

        PermissionDialogActivity.show(
            context = context,
            config = AuthDialogConfig(
                title = title,
                message = message,
                iconRes = iconRes,
                showRememberToday = true,
            ),
            onResult = onResult
        )
    }

    /**
     * 获取对话框内容
     */
    private fun getDialogContent(
        operation: DangerousOperation,
        targetPackage: String?
    ): Triple<String, String, Int> {
        return when (operation) {
            DangerousOperation.UNINSTALL_APP -> Triple(
                "确认卸载应用",
                buildString {
                    appendLine("即将卸载应用")
                    if (!targetPackage.isNullOrBlank()) {
                        appendLine()
                        appendLine(targetPackage)
                    }
                    appendLine()
                    appendLine("警告：卸载后数据将被删除且无法恢复")
                },
                R.drawable.ic_delete
            )

            DangerousOperation.LAUNCH_APP -> Triple(
                "确认启动应用",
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
                "确认打开设置",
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
                "确认安装应用",
                buildString {
                    appendLine("即将安装新应用")
                    if (!targetPackage.isNullOrBlank()) {
                        appendLine()
                        appendLine(targetPackage)
                    }
                    appendLine()
                    appendLine("警告：安装未知来源应用可能存在安全风险")
                },
                R.drawable.ic_install
            )

            DangerousOperation.QUERY_APP_INFO -> Triple(
                "查询应用信息",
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
                "确认执行 Shell 命令",
                buildString {
                    appendLine("即将通过 Shizuku 执行 Shell 命令")
                    if (!targetPackage.isNullOrBlank()) {
                        appendLine()
                        appendLine(targetPackage)
                    }
                    appendLine()
                    appendLine("警告：该命令不在安全白名单中，请确认命令内容安全")
                },
                R.drawable.ic_info
            )

            DangerousOperation.ACCESS_UI_TREE -> Triple(
                "确认访问 UI 树",
                buildString {
                    appendLine("即将通过无障碍服务读取当前屏幕的 UI 结构信息")
                    appendLine()
                    appendLine("密码等敏感信息已自动隐藏，银行/支付类应用将被自动拦截")
                },
                R.drawable.ic_info
            )

            DangerousOperation.EXECUTE_TERMUX -> Triple(
                "确认执行 Termux 命令",
                buildString {
                    appendLine("即将通过 Termux 执行非白名单命令")
                    if (!targetPackage.isNullOrBlank()) {
                        appendLine()
                        appendLine(targetPackage)
                    }
                    appendLine()
                    appendLine("白名单(python/ls/cat/grep/...)通常自动通过，仅非常规命令需确认。")
                    appendLine("沙盒限制：命令在 Termux 用户空间内执行，30 秒超时")
                },
                R.drawable.ic_info
            )
        }
    }
}