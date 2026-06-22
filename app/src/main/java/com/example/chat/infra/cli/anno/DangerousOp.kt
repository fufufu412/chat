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
 *
 * @param type 危险操作类型
 * @param whitelistMethod 可选：同类内一个签名为 `(Map<String, Any?>) -> Boolean` 的方法名。
 *                        若返回 true，本次调用将跳过授权弹窗直接执行。用于"白名单立即执行、
 *                        其它命令需授权"这类按参数动态决定的场景（典型例子：TermuxTool.execute）。
 */
@Retention(AnnotationRetention.RUNTIME)
@Target(AnnotationTarget.FUNCTION)
annotation class DangerousOp(
    val type: DangerousOperation,
    val whitelistMethod: String = ""
)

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
    "execute" to DangerousOperation.EXECUTE_TERMUX,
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

/**
 * 对于命令级授权的操作（EXECUTE_SHELL / EXECUTE_TERMUX），
 * 从方法参数中提取具体命令作为授权粒度的 key。
 *
 * 返回值将存入 [AuthorizationGrantStore] 的 targetPackage 字段，
 * 使"今天内不再询问"只对**同一条命令**生效，而非对整个工具类别放行。
 *
 * @return 具体命令字符串；若无法提取则返回 null（退化为工具级授权）
 */
fun extractCommandTarget(op: DangerousOperation, args: Map<String, Any?>): String? {
    return when (op) {
        DangerousOperation.EXECUTE_SHELL,
        DangerousOperation.EXECUTE_TERMUX -> {
            // execute / executeCommand 的参数名为 "command"
            (args["command"] as? String)?.trim()?.takeIf { it.isNotBlank() }
                // executeScript 的参数为 skillId + script
                ?: buildScriptTarget(args)
        }
        else -> args["packageName"] as? String
    }
}

/**
 * 对 TermuxTool.executeScript，用 "skillId/script" 作为授权标识。
 */
private fun buildScriptTarget(args: Map<String, Any?>): String? {
    val skillId = args["skillId"] as? String ?: return null
    val script = args["script"] as? String ?: return null
    return "$skillId/$script"
}
