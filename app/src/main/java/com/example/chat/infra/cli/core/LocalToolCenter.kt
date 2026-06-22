package com.example.chat.infra.cli.core

import android.app.Activity
import android.content.Context
import androidx.lifecycle.LiveData
import androidx.lifecycle.MutableLiveData
import com.example.chat.infra.cli.anno.DANGEROUS_METHODS
import com.example.chat.infra.cli.anno.DangerousOperation
import com.example.chat.infra.cli.anno.extractCommandTarget
import com.example.chat.infra.cli.core.registry.GeneratedToolRegistryBridge
import com.example.chat.infra.cli.core.registry.LocalToolRegistry
import com.example.chat.infra.cli.security.AuthOutcome
import com.example.chat.infra.cli.security.AuthorizationGrantStore
import com.example.chat.infra.cli.security.SecurityValidator
import com.example.chat.infra.cli.tools.DeviceTool
import com.example.chat.infra.cli.tools.SystemTool
import com.example.chat.infra.cli.tools.NetworkTool
import com.example.chat.infra.cli.tools.AppTool
import com.example.chat.infra.cli.tools.ScheduleTool
import com.example.chat.infra.cli.tools.ScreenshotTool
import com.example.chat.infra.llm.LLMProviderFactory
import com.example.chat.infra.storage.PreferencesStorage
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlin.coroutines.resume

/**
 * Android工具中心
 * 提供统一的工具访问入口
 * 支持危险操作的授权确认 + 长期授权缓存
 */
class LocalToolCenter private constructor(
    private val context: Context,
    private val llmProviderFactory: LLMProviderFactory,
    private val preferencesStorage: PreferencesStorage,
) {

    private val registry = LocalToolRegistry.getInstance(context, llmProviderFactory)
    private val invoker = ToolInvoker(context, llmProviderFactory)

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
         * @param onResult 授权结果回调，含"今天内不再询问"标记
         */
        fun onAuthorize(operation: DangerousOperation, targetPackage: String?, onResult: (AuthOutcome) -> Unit)
    }

    companion object {
        @Volatile
        private var INSTANCE: LocalToolCenter? = null

        fun getInstance(
            context: Context,
            llmProviderFactory: LLMProviderFactory,
            preferencesStorage: PreferencesStorage,
        ): LocalToolCenter {
            return INSTANCE ?: synchronized(this) {
                INSTANCE ?: LocalToolCenter(
                    context.applicationContext,
                    llmProviderFactory,
                    preferencesStorage,
                ).also { INSTANCE = it }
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
            DangerousOperation.EXECUTE_TERMUX -> "执行 Termux 命令：白名单前缀自动通过，其它命令需用户授权"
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
            DangerousOperation.EXECUTE_TERMUX -> "执行 Termux 命令"
        }
    }

    /**
     * 简化调用，无需指定工具类名
     * @param skipDangerousCheck 是否跳过危险操作检查（用于已授权的情况）
     * @param roleId 当前角色 ID，用于按角色隔离授权缓存；null = 无角色场景（浮窗/定时任务等）
     */
    fun callByMethodName(methodName: String, args: Map<String, Any?> = emptyMap(), skipDangerousCheck: Boolean = false, roleId: String? = null): ToolResult {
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
     * @param roleId 当前角色 ID；授权缓存按角色隔离
     * @return ToolResult
     */
    suspend fun callByMethodNameSuspend(methodName: String, args: Map<String, Any?> = emptyMap(), roleId: String? = null): ToolResult {
        // 总开关检查下沉到中心层，UI 端不再重复
        if (!preferencesStorage.localToolEnabled) {
            return ToolResult.Error("本地工具功能未开启，请在设置中开启", methodName)
        }

        val toolClass = inferToolClass(methodName)
            ?: return ToolResult.Error("Cannot infer tool class for method: $methodName", methodName)

        // 安全验证
        val validation = SecurityValidator.validateToolArguments("$toolClass.$methodName", args, context)
        if (!validation.isValid) {
            android.util.Log.e("LocalToolCenter", "Security validation failed: ${validation.errorMessage}")
            return ToolResult.Error(validation.errorMessage ?: "安全验证失败", methodName)
        }

        return callWithAuthorization(toolClass, methodName, args, roleId)
    }

    /**
     * 带授权的调用（支持 suspend 函数）。
     *
     * 流程：
     * 1. 拿 PendingAuthorization 时，先检查 AuthorizationGrantStore 是否有当天有效授权（按 roleId 隔离）
     * 2. 有则直接跳过危险检查执行
     * 3. 没有则弹窗，弹窗结果若勾选"今天内不再询问"则写入 store
     */
    private suspend fun callWithAuthorization(toolClass: String, methodName: String, args: Map<String, Any?>, roleId: String?): ToolResult {
        // 先做一次预检以命中"今天内不再询问"缓存
        val op = DANGEROUS_METHODS[methodName]
        val targetPackage = if (op != null) extractCommandTarget(op, args) else null
        if (op != null && AuthorizationGrantStore.isGranted(roleId, op, targetPackage)) {
            return invoker.invokeSuspend(toolClass, methodName, args, skipDangerousCheck = true)
        }

        val result = invoker.invokeSuspend(toolClass, methodName, args)

        if (result is ToolResult.PendingAuthorization) {
            val outcome = suspendCancellableCoroutine { continuation ->
                authorizationCallback?.onAuthorize(result.operation, result.targetPackage) { o ->
                    continuation.resume(o)
                } ?: run {
                    // 没有设置回调，默认拒绝
                    continuation.resume(AuthOutcome(granted = false))
                }
            }

            if (outcome.granted && outcome.rememberToday) {
                AuthorizationGrantStore.grant(roleId, result.operation, result.targetPackage)
            }

            return if (outcome.granted) {
                invoker.invokeSuspend(toolClass, methodName, args, skipDangerousCheck = true)
            } else {
                ToolResult.Error("Authorization denied by user", methodName)
            }
        }

        return result
    }

    /**
     * 根据方法名推断工具类（优先使用 KSP 生成映射，兜底查询 Registry）
     */
    private fun inferToolClass(methodName: String): String? {
        GeneratedToolRegistryBridge.methodToClass[methodName]?.let { return it }
        return inferToolClassFromRegistry(methodName)
    }

    /**
     * 通过 Registry 反射查找方法所属工具类（兜底，用于未标注 @ToolMethod 的方法）
     */
    private fun inferToolClassFromRegistry(methodName: String): String? {
        val toolNames = registry.getRegisteredToolNames()
        for (toolName in toolNames) {
            val tool = registry.getToolRaw(toolName) ?: continue
            val hasMethod = tool.javaClass.methods.any { it.name == methodName }
            if (hasMethod) return toolName
        }
        return null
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