package com.example.chat.infra.localtool.core

import android.app.Activity
import android.content.Context
import androidx.lifecycle.LiveData
import androidx.lifecycle.MutableLiveData
import com.example.chat.infra.localtool.anno.DANGEROUS_METHODS
import com.example.chat.infra.localtool.anno.DangerousOperation
import com.example.chat.infra.localtool.core.registry.LocalToolRegistry
import com.example.chat.infra.localtool.security.SecurityValidator
import com.example.chat.infra.localtool.tools.DeviceTool
import com.example.chat.infra.localtool.tools.SystemTool
import com.example.chat.infra.localtool.tools.NetworkTool
import com.example.chat.infra.localtool.tools.AppTool
import com.example.chat.infra.localtool.tools.ScheduleTool
import com.example.chat.infra.localtool.tools.LocationTool
import com.example.chat.infra.localtool.tools.ScreenshotTool
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlin.coroutines.resume

/**
 * Android工具中心
 * 提供统一的工具访问入口
 * 支持危险操作的授权确认
 */
class LocalToolCenter private constructor(private val context: Context) {

    private val registry = LocalToolRegistry.getInstance(context)
    private val invoker = ToolInvoker(context)

    // 待处理授权请求
    private val _pendingAuthorizations = MutableLiveData<List<PendingAuthorization>>(emptyList())
    val pendingAuthorizations: LiveData<List<PendingAuthorization>> = _pendingAuthorizations

    // Activity提供者，用于请求权限
    private var activityProvider: (() -> Activity?)? = null

    // 授权回调 - 用于在执行危险操作前请求用户授权
    private var authorizationCallback: AuthorizationCallback? = null

    /**
     * 授权回调接口
     */
    fun interface AuthorizationCallback {
        /**
         * 请求授权
         * @param operation 操作类型
         * @param targetPackage 目标包名（可选）
         * @param onResult 授权结果回调，true = 授权，false = 拒绝
         */
        fun onAuthorize(operation: DangerousOperation, targetPackage: String?, onResult: (Boolean) -> Unit)
    }

    companion object {
        @Volatile
        private var INSTANCE: LocalToolCenter? = null

        fun getInstance(context: Context): LocalToolCenter {
            return INSTANCE ?: synchronized(this) {
                INSTANCE ?: LocalToolCenter(context.applicationContext).also { INSTANCE = it }
            }
        }
    }

    /**
     * 待处理的授权信息
     */
    data class PendingAuthorization(
        val id: Long,
        val operation: DangerousOperation,
        val targetPackage: String?,
        val methodName: String,
        val toolClass: String,
        val args: Map<String, Any?>,
        var granted: Boolean? = null
    )

    private var authorizationIdCounter = 0L

    /**
     * 设置授权回调
     * @param callback 授权回调，用于在执行危险操作前请求用户授权
     */
    fun setAuthorizationCallback(callback: AuthorizationCallback?) {
        authorizationCallback = callback
    }

    /**
     * 设置Activity提供者（用于权限请求和对话框）
     */
    fun setActivityProvider(provider: () -> Activity?) {
        activityProvider = provider
    }

    /**
     * 通过字符串调用工具方法
     * @param toolClass 工具类名 (如 "DeviceTool", "SystemTool")
     * @param methodName 方法名
     * @param args 参数Map
     * @param skipDangerousCheck 是否跳过危险操作检查（用于已授权的情况）
     * @return ToolResult
     */
    fun call(toolClass: String, methodName: String, args: Map<String, Any?> = emptyMap(), skipDangerousCheck: Boolean = false): ToolResult {
        // 安全验证：在执行任何操作前验证参数
        val toolName = "$toolClass.$methodName"
        val validation = SecurityValidator.validateToolArguments(toolName, args, context)
        if (!validation.isValid) {
            android.util.Log.e("LocalToolCenter", "Security validation failed for $toolName: ${validation.errorMessage}")
            return ToolResult.Error(validation.errorMessage ?: "安全验证失败", methodName)
        }

        // 记录安全警告
        if (validation.warningMessage != null) {
            android.util.Log.w("LocalToolCenter", "Security warning for $toolName: ${validation.warningMessage}")
        }

        return invoker.invoke(toolClass, methodName, args, skipDangerousCheck)
    }

    /**
     * 直接执行方法调用（跳过授权检查）
     * 仅在已确认授权后使用
     */
    fun execute(toolClass: String, methodName: String, args: Map<String, Any?> = emptyMap()): ToolResult {
        return invoker.executeInvocation(toolClass, methodName, args)
    }

    /**
     * 确认授权并执行
     * @param authId 授权ID
     * @param granted 是否授权
     * @return 执行结果
     */
    fun confirmAuthorization(authId: Long, granted: Boolean): ToolResult {
        val pending = _pendingAuthorizations.value?.find { it.id == authId } ?: run {
            return ToolResult.Error("Authorization not found", "confirmAuthorization")
        }

        // 移除待处理请求
        _pendingAuthorizations.value = _pendingAuthorizations.value?.filter { it.id != authId }

        if (!granted) {
            return ToolResult.Error("Authorization denied by user", pending.methodName)
        }

        // 执行方法调用
        return execute(pending.toolClass, pending.methodName, pending.args)
    }

    /**
     * 获取危险操作的描述
     */
    fun getDangerousOperationDescription(operation: DangerousOperation): String {
        // 使用SecurityValidator获取带警告的描述
        val warning = SecurityValidator.getDangerousOperationWarning(operation)
        return when (operation) {
            DangerousOperation.UNINSTALL_APP -> "卸载应用将导致应用被删除，所有相关数据将被移除"
            DangerousOperation.LAUNCH_APP -> "启动应用将打开指定的第三方应用"
            DangerousOperation.OPEN_APP_SETTINGS -> "打开应用设置页面可以修改应用权限和配置"
            DangerousOperation.INSTALL_APP -> "安装应用将下载并安装新的应用"
            DangerousOperation.QUERY_APP_INFO -> "查询应用信息需要访问包管理器的数据"
            DangerousOperation.EXECUTE_SHELL -> "执行 Shell 命令将通过 Shizuku 以 ADB 权限运行"
            DangerousOperation.ACCESS_UI_TREE -> "访问无障碍服务将读取当前屏幕的 UI 结构信息，密码等敏感信息已自动隐藏"
        }
    }

    /**
     * 获取操作类型的中文名称
     */
    fun getOperationName(operation: DangerousOperation): String {
        return when (operation) {
            DangerousOperation.UNINSTALL_APP -> "卸载应用"
            DangerousOperation.LAUNCH_APP -> "启动应用"
            DangerousOperation.OPEN_APP_SETTINGS -> "打开应用设置"
            DangerousOperation.INSTALL_APP -> "安装应用"
            DangerousOperation.QUERY_APP_INFO -> "查询应用信息"
            DangerousOperation.EXECUTE_SHELL -> "执行 Shell 命令"
            DangerousOperation.ACCESS_UI_TREE -> "访问 UI 树"
        }
    }

    /**
     * 简化调用，无需指定工具类名
     * @param skipDangerousCheck 是否跳过危险操作检查（用于已授权的情况）
     */
    fun callByMethodName(methodName: String, args: Map<String, Any?> = emptyMap(), skipDangerousCheck: Boolean = false): ToolResult {
        val toolClass = inferToolClass(methodName)
            ?: return ToolResult.Error("Cannot infer tool class for method: $methodName", methodName)

        // 安全验证
        val validation = SecurityValidator.validateToolArguments("$toolClass.$methodName", args, context)
        if (!validation.isValid) {
            android.util.Log.e("LocalToolCenter", "Security validation failed: ${validation.errorMessage}")
            return ToolResult.Error(validation.errorMessage ?: "安全验证失败", methodName)
        }

        return call(toolClass, methodName, args, skipDangerousCheck)
    }

    /**
     * 挂起调用工具方法，如果遇到危险操作会请求授权
     * @param methodName 方法名
     * @param args 参数Map
     * @return ToolResult
     */
    suspend fun callByMethodNameSuspend(methodName: String, args: Map<String, Any?> = emptyMap()): ToolResult {
        val toolClass = inferToolClass(methodName)
            ?: return ToolResult.Error("Cannot infer tool class for method: $methodName", methodName)

        // 安全验证
        val validation = SecurityValidator.validateToolArguments("$toolClass.$methodName", args, context)
        if (!validation.isValid) {
            android.util.Log.e("LocalToolCenter", "Security validation failed: ${validation.errorMessage}")
            return ToolResult.Error(validation.errorMessage ?: "安全验证失败", methodName)
        }

        return callWithAuthorization(toolClass, methodName, args)
    }

    /**
     * 带授权的调用（支持 suspend 函数）
     */
    private suspend fun callWithAuthorization(toolClass: String, methodName: String, args: Map<String, Any?>): ToolResult {
        // 使用 suspend 版本的调用
        val result = invoker.invokeSuspend(toolClass, methodName, args)

        // 如果需要授权，使用回调请求授权
        if (result is ToolResult.PendingAuthorization) {
            val authorized = suspendCancellableCoroutine { continuation ->
                authorizationCallback?.onAuthorize(result.operation, result.targetPackage) { granted ->
                    continuation.resume(granted)
                } ?: run {
                    // 没有设置回调，默认拒绝
                    continuation.resume(false)
                }
            }

            if (authorized) {
                // 授权通过，执行方法（使用 suspend 版本）
                return invoker.invokeSuspend(toolClass, methodName, args, skipDangerousCheck = true)
            } else {
                // 授权拒绝
                return ToolResult.Error("Authorization denied by user", methodName)
            }
        }

        return result
    }

    /**
     * 根据方法名推断工具类
     */
    private fun inferToolClass(methodName: String): String? {
        val deviceMethods = setOf(
            "getManufacturer", "getModel", "getBrand", "getAndroidVersion", "getSdkVersion",
            "getDeviceName", "getImei", "getCpuArch", "getCpuModel", "getTotalMemory",
            "getAvailableMemory", "getScreenResolution", "getScreenDensity", "getBatteryLevel",
            "getBatteryStatus", "getUniqueDeviceId", "getDeviceInfoSummary"
        )

        val systemMethods = setOf(
            "getBootTime", "getUptime", "getLanguage", "getLocale", "getTimeZone",
            "getCurrentTimestamp", "getCurrentTime", "getHostName", "getIpAddress",
            "getProcessCount", "getCurrentProcessName", "getMemoryInfo", "isCharging",
            "getScreenBrightness", "getMediaVolume", "getNotificationVolume", "getMaxMediaVolume",
            "isRooted", "getSystemProperty", "getBuildFingerprint", "getKernelVersion"
        )

        val networkMethods = setOf(
            "isNetworkConnected", "getNetworkType", "isWifiConnected", "getWifiSsid",
            "getWifiRssi", "getWifiSignalLevel", "getWifiLinkSpeed", "getWifiMacAddress",
            "getWifiNetworkId", "isMobileDataEnabled", "getNetworkInfoSummary"
        )

        val appMethods = setOf(
            "getCurrentPackageName", "getCurrentVersionName", "getCurrentVersionCode",
            "getCurrentAppName", "getCurrentAppIcon", "getAppInfo", "isSystemApp",
            "isUpdatedSystemApp", "getInstalledApps", "getUserInstalledApps",
            "isAppInstalled", "launchApp", "openAppSettings", "uninstallApp",
            "getAppPermissions", "hasAppPermission"
        )

        val scheduleMethods = setOf(
            "createOneTimeReminder", "createDailyReminder", "createIntervalReminder",
            "cancelReminder"
        )

        val newsMethods = setOf(
            "getLatestNews", "getSportsNews", "getTechNews", "getEntertainmentNews",
            "getHealthNews", "getBusinessNews"
        )

        val screenshotMethods = setOf(
            "captureScreen"
        )

        val uiTreeMethods = setOf(
            "getUITree"
        )

        val visionMethods = setOf(
            "analyzeScreenshot"
        )

        val locationMethods = setOf(
            "getLocation"
        )

        val shellMethods = setOf(
            "executeCommand", "tap", "longPress", "swipe",
            "inputText", "keyEvent", "startActivity"
        )

        return when (methodName) {
            in deviceMethods -> "DeviceTool"
            in systemMethods -> "SystemTool"
            in networkMethods -> "NetworkTool"
            in appMethods -> "AppTool"
            in scheduleMethods -> "ScheduleTool"
            in newsMethods -> "NewsTool"
            in screenshotMethods -> "ScreenshotTool"
            in uiTreeMethods -> "UITreeTool"
            in visionMethods -> "VisionTool"
            in locationMethods -> "LocationTool"
            in shellMethods -> "ShellTool"
            else -> null
        }
    }

    /**
     * 获取所有可用工具列表
     */
    fun getAvailableTools(): List<String> {
        return registry.getRegisteredToolNames()
    }

    /**
     * 获取指定工具的可用方法
     */
    fun getToolMethods(toolClass: String): List<String> {
        return invoker.getAvailableMethods(toolClass)
    }

    /**
     * 获取危险方法列表
     */
    fun getDangerousMethods(): Map<String, DangerousOperation> {
        return invoker.getDangerousMethods()
    }

    /**
     * 获取设备信息
     */
    fun getDeviceInfo(): DeviceTool {
        return registry.getTool<DeviceTool>("DeviceTool")!!
    }

    /**
     * 获取系统工具
     */
    fun getSystemInfo(): SystemTool {
        return registry.getTool<SystemTool>("SystemTool")!!
    }

    /**
     * 获取网络工具
     */
    fun getNetworkInfo(): NetworkTool {
        return registry.getTool<NetworkTool>("NetworkTool")!!
    }

    /**
     * 获取应用工具
     */
    fun getAppInfo(): AppTool {
        return registry.getTool<AppTool>("AppTool")!!
    }

    /**
     * 获取定时任务工具
     */
    fun getScheduleTool(): ScheduleTool {
        return registry.getTool<ScheduleTool>("ScheduleTool")!!
    }

    /**
     * 获取截图工具
     */
    fun getScreenshotTool(): ScreenshotTool {
        return registry.getTool<ScreenshotTool>("ScreenshotTool")!!
    }

    /**
     * 检查是否有待处理的授权请求
     */
    fun hasPendingAuthorizations(): Boolean {
        return _pendingAuthorizations.value?.isNotEmpty() == true
    }

    /**
     * 清除所有待处理的授权请求
     */
    fun clearPendingAuthorizations() {
        _pendingAuthorizations.value = emptyList()
    }
}