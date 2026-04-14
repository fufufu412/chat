package com.example.chat.infra.androidtool

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.pm.PackageManager
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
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
