package com.example.chat.infra.cli.anno

import android.Manifest

/**
 * 危险操作类型枚举
 * 用于标记需要用户手动授权的操作
 */
enum class DangerousOperation {
    UNINSTALL_APP,      // 卸载应用
    LAUNCH_APP,         // 启动应用
    OPEN_APP_SETTINGS,  // 打开应用设置
    INSTALL_APP,        // 安装应用
    QUERY_APP_INFO,     // 查询任意应用信息
    EXECUTE_SHELL,      // 执行非白名单 Shell 命令（Shizuku）
    ACCESS_UI_TREE,     // 访问无障碍 UI 树
    EXECUTE_TERMUX,     // 执行 Termux Bash 命令
}

/**
 * 标记危险操作的注解
 */
@Retention(AnnotationRetention.RUNTIME)
@Target(AnnotationTarget.FUNCTION)
annotation class DangerousOp(val type: DangerousOperation)

/**
 * 危险操作对应的方法映射
 */
val DANGEROUS_METHODS: Map<String, DangerousOperation> = mapOf(
    "uninstallApp" to DangerousOperation.UNINSTALL_APP,
    "launchApp" to DangerousOperation.LAUNCH_APP,
    "openAppSettings" to DangerousOperation.OPEN_APP_SETTINGS,
    "getAppInfo" to DangerousOperation.QUERY_APP_INFO,
    "getInstalledApps" to DangerousOperation.QUERY_APP_INFO,
    "getAppPermissions" to DangerousOperation.QUERY_APP_INFO,
    "executeCommand" to DangerousOperation.EXECUTE_SHELL,
    "executeBash" to DangerousOperation.EXECUTE_TERMUX,
    "executeScript" to DangerousOperation.EXECUTE_TERMUX
)

/**
 * 需要运行时权限的方法映射
 */
val RUNTIME_PERMISSION_METHODS: Map<String, String> = mapOf(
    "getImei" to Manifest.permission.READ_PHONE_STATE,
    "getWifiRssi" to Manifest.permission.ACCESS_FINE_LOCATION,
    "getWifiSsid" to Manifest.permission.ACCESS_FINE_LOCATION,
    "getLocation" to Manifest.permission.ACCESS_FINE_LOCATION
)
