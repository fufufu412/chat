package com.example.chat.infra.cli.core

import android.content.Context
import android.content.pm.PackageManager
import android.util.Log
import androidx.core.content.ContextCompat
import com.example.chat.infra.cli.anno.DANGEROUS_METHODS
import com.example.chat.infra.cli.anno.DangerousOperation
import com.example.chat.infra.cli.anno.DangerousOp
import com.example.chat.infra.cli.anno.RUNTIME_PERMISSION_METHODS
import com.example.chat.infra.cli.anno.extractCommandTarget
import com.example.chat.annotations.ToolParam
import com.example.chat.infra.cli.core.cache.CacheStats
import com.example.chat.infra.cli.core.cache.MethodCacheRegistry
import com.example.chat.infra.cli.core.cache.MethodInfo
import com.example.chat.infra.cli.core.registry.LocalToolRegistry
import com.example.chat.infra.llm.LLMProviderFactory
import kotlinx.coroutines.suspendCancellableCoroutine
import java.lang.reflect.Method
import java.lang.reflect.Modifier
import kotlin.coroutines.Continuation
import kotlin.coroutines.intrinsics.COROUTINE_SUSPENDED
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/**
 * 工具调用结果
 */
sealed class ToolResult {
    data class Success(val value: Any?, val methodName: String) : ToolResult()
    data class Error(val message: String, val methodName: String) : ToolResult()
    data class PendingAuthorization(
        val operation: DangerousOperation,
        val targetPackage: String?,
        val methodName: String
    ) : ToolResult()
}

/**
 * 安全工具调用器
 * 通过函数名（字符串）加参数列表来调用Tool的方法
 * 对危险操作进行权限和授权检查
 *
 * 优化：
 * 1. 方法缓存 - 避免重复反射查找
 * 2. 注解标记参数名 - 解决 Kotlin/Java 反射参数名丢失问题
 * 3. 基本类型支持 - 正确处理 int/Integer 等类型转换
 * 4. 完整日志 - 记录异常堆栈便于调试
 * 5. 规范挂起函数 (suspend) 的反射桥接
 */
open class ToolInvoker(context: Context, llmProviderFactory: LLMProviderFactory) {

    companion object {
        private const val TAG = "ToolInvoker"

        // 基本类型到包装类型的映射
        private val primitiveToWrapper = mapOf(
            Int::class.java to Int::class.javaObjectType,
            Long::class.java to Long::class.javaObjectType,
            Double::class.java to Double::class.javaObjectType,
            Float::class.java to Float::class.javaObjectType,
            Boolean::class.java to Boolean::class.javaObjectType,
            Byte::class.java to Byte::class.javaObjectType,
            Short::class.java to Short::class.javaObjectType,
            Char::class.java to Char::class.javaObjectType
        )
    }

    private val toolRegistry = LocalToolRegistry.getInstance(context, llmProviderFactory)
    private val appContext: Context = context.applicationContext

    /**
     * 检查方法是否需要运行时权限
     */
    fun methodRequiresRuntimePermission(methodName: String): String? {
        return RUNTIME_PERMISSION_METHODS[methodName]
    }

    /**
     * 检查是否有运行时权限
     */
    fun hasRuntimePermission(methodName: String): Boolean {
        val permission = methodRequiresRuntimePermission(methodName) ?: return true
        return ContextCompat.checkSelfPermission(appContext, permission) == PackageManager.PERMISSION_GRANTED
    }

    /**
     * 检查方法是否为危险操作
     */
    fun isDangerousOperation(methodName: String): DangerousOperation? {
        return DANGEROUS_METHODS[methodName]
    }

    /**
     * 调用指定工具的指定方法 (同步)
     */
    fun invoke(
        toolClass: String,
        methodName: String,
        args: Map<String, Any?> = emptyMap(),
        skipDangerousCheck: Boolean = false
    ): ToolResult {
        return try {
            val tool = toolRegistry.getToolRaw(toolClass)
                ?: return ToolResult.Error("Tool not found: $toolClass", methodName)

            val methodInfo = findMethodCached(tool::class.java, methodName, args)
                ?: return ToolResult.Error(
                    "Method not found: $methodName with ${args.size} parameters",
                    methodName
                )

            val effectiveArgs = methodInfo.filledArgs ?: args

            val dangerousOp = methodInfo.dangerousType ?: isDangerousOperation(methodName)
            if (dangerousOp != null && !skipDangerousCheck && !isWhitelisted(tool, methodInfo, effectiveArgs)) {
                val targetPackage = extractCommandTarget(dangerousOp, effectiveArgs)
                return ToolResult.PendingAuthorization(dangerousOp, targetPackage, methodName)
            }

            val requiredPermission = methodRequiresRuntimePermission(methodName)
            if (requiredPermission != null) {
                if (ContextCompat.checkSelfPermission(appContext, requiredPermission) != PackageManager.PERMISSION_GRANTED) {
                    return ToolResult.Error("Runtime permission denied: $requiredPermission", methodName)
                }
            }

            val result = invokeMethod(tool, methodInfo, effectiveArgs)
            ToolResult.Success(result, methodName)

        } catch (e: Exception) {
            logException("invoke", e, toolClass, methodName)
            buildErrorResult(e, methodName)
        }
    }

    /**
     * 直接执行方法调用（跳过授权检查）
     */
    fun executeInvocation(
        toolClass: String,
        methodName: String,
        args: Map<String, Any?> = emptyMap()
    ): ToolResult {
        return try {
            val tool = toolRegistry.getToolRaw(toolClass)
                ?: return ToolResult.Error("Tool not found: $toolClass", methodName)

            val methodInfo = findMethodCached(tool::class.java, methodName, args)
                ?: return ToolResult.Error(
                    "Method not found: $methodName with ${args.size} parameters",
                    methodName
                )

            if (methodInfo.isSuspend) {
                return ToolResult.Error("Suspend function requires invokeSuspend: $methodName", methodName)
            }

            val effectiveArgs = methodInfo.filledArgs ?: args
            val result = invokeMethod(tool, methodInfo, effectiveArgs)
            ToolResult.Success(result, methodName)

        } catch (e: Exception) {
            logException("executeInvocation", e, toolClass, methodName)
            buildErrorResult(e, methodName)
        }
    }

    /**
     * 挂起调用指定工具的指定方法（支持 suspend 函数）
     */
    suspend fun invokeSuspend(
        toolClass: String,
        methodName: String,
        args: Map<String, Any?> = emptyMap(),
        skipDangerousCheck: Boolean = false
    ): ToolResult {
        return try {
            val tool = toolRegistry.getToolRaw(toolClass)
                ?: return ToolResult.Error("Tool not found: $toolClass", methodName)

            val methodInfo = findMethodCached(tool::class.java, methodName, args)
                ?: return ToolResult.Error(
                    "Method not found: $methodName with ${args.size} parameters",
                    methodName
                )

            val effectiveArgs = methodInfo.filledArgs ?: args

            val dangerousOp = methodInfo.dangerousType ?: isDangerousOperation(methodName)
            if (dangerousOp != null && !skipDangerousCheck && !isWhitelisted(tool, methodInfo, effectiveArgs)) {
                val targetPackage = extractCommandTarget(dangerousOp, effectiveArgs)
                return ToolResult.PendingAuthorization(dangerousOp, targetPackage, methodName)
            }

            val requiredPermission = methodRequiresRuntimePermission(methodName)
            if (requiredPermission != null) {
                if (ContextCompat.checkSelfPermission(appContext, requiredPermission) != PackageManager.PERMISSION_GRANTED) {
                    return ToolResult.Error("Runtime permission denied: $requiredPermission", methodName)
                }
            }

            if (methodInfo.isSuspend) {
                invokeSuspendMethod(tool, methodInfo, effectiveArgs)
            } else {
                val result = invokeMethod(tool, methodInfo, effectiveArgs)
                ToolResult.Success(result, methodName)
            }

        } catch (e: Exception) {
            logException("invokeSuspend", e, toolClass, methodName)
            buildErrorResult(e, methodName)
        }
    }

    /**
     * 执行 suspend 方法调用 (安全规范的实现)
     * 使用 suspendCancellableCoroutine 正确处理 Kotlin 挂起标记
     */
    private suspend fun invokeSuspendMethod(tool: Any, methodInfo: MethodInfo, args: Map<String, Any?>): ToolResult {
        return try {
            val method = methodInfo.method
            val argsList = buildArgsList(methodInfo, args)

            // 使用 suspendCancellableCoroutine 提供当前协程的 continuation
            val value = suspendCancellableCoroutine { continuation ->
                try {
                    // 执行反射调用，将 continuation 作为最后一个参数传递
                    val result = method.invoke(tool, *argsList.toTypedArray(), continuation)

                    // 核心逻辑：判断方法是否真正挂起了
                    if (result !== COROUTINE_SUSPENDED) {
                        // 如果没有返回 COROUTINE_SUSPENDED，说明函数同步执行完毕了（没有真正的异步延迟）
                        // 此时被调用的方法内部不会触发 resume，我们必须手动将其结果 resume 给外层协程
                        continuation.resume(result)
                    }
                    // 如果结果等于 COROUTINE_SUSPENDED，说明它内部真的挂起了。
                    // 此时我们什么也不用做，等它的挂起逻辑执行完，它内部会自动触发 continuation.resume
                } catch (e: Exception) {
                    val cause = (e as? java.lang.reflect.InvocationTargetException)?.cause ?: e
                    continuation.resumeWithException(cause)
                }
            }
            ToolResult.Success(value, methodInfo.method.name)
        } catch (e: Exception) {
            Log.e(TAG, "invokeSuspendMethod failed", e)
            val cause = (e as? java.lang.reflect.InvocationTargetException)?.cause ?: e
            ToolResult.Error(cause.message ?: "Unknown error", methodInfo.method.name)
        }
    }

    /**
     * 执行同步方法调用
     */
    private fun invokeMethod(tool: Any, methodInfo: MethodInfo, args: Map<String, Any?>): Any? {
        val method = methodInfo.method

        return if (method.parameterCount == 0) {
            method.invoke(tool)
        } else {
            val argsList = buildArgsList(methodInfo, args)
            method.invoke(tool, *argsList.toTypedArray())
        }
    }

    /**
     * 查找方法（带缓存）
     */
    private fun findMethodCached(clazz: Class<*>, methodName: String, args: Map<String, Any?>): MethodInfo? {
        val cacheKey = "${clazz.name}.$methodName(${args.size})"

        // 使用进程级共享缓存
        val cached = MethodCacheRegistry.get(cacheKey)
        if (cached != null && validateArgs(cached, args)) {
            return cached
        }

        val methodInfo = findMethod(clazz, methodName, args)
        if (methodInfo != null) {
            // 传入 ClassLoader 用于插件化场景
            MethodCacheRegistry.put(cacheKey, methodInfo, clazz.classLoader)
            Log.d(TAG, "Cached method: $cacheKey")
        }

        return methodInfo
    }

    /**
     * 查找方法
     * 支持默认参数填充：当传入参数数量少于方法参数数量时，
     * 检查缺失参数是否有 @ToolParam(defaultValue) 注解，自动注入默认值
     */
    private fun findMethod(clazz: Class<*>, methodName: String, args: Map<String, Any?>): MethodInfo? {
        val candidateMethods = clazz.methods.filter { method ->
            method.name == methodName && !Modifier.isStatic(method.modifiers)
        }

        // 第一轮：精确匹配（参数数量和名称完全一致）
        for (method in candidateMethods) {
            val isSuspend = isSuspendFunction(method)
            val paramNames = extractParamNames(method, isSuspend)
            val paramTypes = if (isSuspend) {
                method.parameterTypes.dropLast(1).toList()
            } else {
                method.parameterTypes.toList()
            }

            if (matchParameters(paramNames, paramTypes, args)) {
                val dangerousAnnotation = method.getAnnotation(DangerousOp::class.java)
                return MethodInfo(
                    method = method,
                    paramNames = paramNames,
                    paramTypes = paramTypes,
                    hasDangerousAnnotation = dangerousAnnotation != null,
                    dangerousType = dangerousAnnotation?.type,
                    isSuspend = isSuspend,
                    whitelistMethod = resolveWhitelistMethod(method, dangerousAnnotation)
                )
            }
        }

        // 第二轮：按位置匹配（参数数量一致）
        for (method in candidateMethods) {
            val isSuspend = isSuspendFunction(method)
            val effectiveParamCount = if (isSuspend) method.parameterCount - 1 else method.parameterCount

            if (effectiveParamCount == args.size) {
                val paramTypes = if (isSuspend) {
                    method.parameterTypes.dropLast(1).toTypedArray()
                } else {
                    method.parameterTypes
                }
                if (matchByPosition(paramTypes, args)) {
                    val paramNames = extractParamNames(method, isSuspend)
                    val dangerousAnnotation = method.getAnnotation(DangerousOp::class.java)
                    return MethodInfo(
                        method = method,
                        paramNames = paramNames,
                        paramTypes = paramTypes.toList(),
                        hasDangerousAnnotation = dangerousAnnotation != null,
                        dangerousType = dangerousAnnotation?.type,
                        isSuspend = isSuspend,
                        whitelistMethod = resolveWhitelistMethod(method, dangerousAnnotation)
                    )
                }
            }
        }

        // 第三轮：默认参数填充（传入参数少于方法参数时，用 @ToolParam.defaultValue 补充）
        for (method in candidateMethods) {
            val isSuspend = isSuspendFunction(method)
            val paramNames = extractParamNames(method, isSuspend)
            val paramTypes = if (isSuspend) {
                method.parameterTypes.dropLast(1).toList()
            } else {
                method.parameterTypes.toList()
            }

            // 只处理 args 数量少于方法参数数量的情况
            if (args.size >= paramNames.size) continue

            // 提取带默认值的参数信息
            val defaultValues = extractDefaultValues(method, isSuspend)

            // 检查缺失参数是否都有默认值
            val missingParams = paramNames.filter { it !in args }
            val allMissingHaveDefaults = missingParams.all { paramName ->
                defaultValues.containsKey(paramName)
            }

            if (!allMissingHaveDefaults) continue

            // 用默认值填充缺失参数，构建完整的 args
            val filledArgs = args.toMutableMap()
            for (paramName in missingParams) {
                val defaultValue = defaultValues[paramName]!!
                val paramType = paramTypes[paramNames.indexOf(paramName)]
                filledArgs[paramName] = parseDefaultValue(defaultValue, paramType)
            }

            // 用填充后的 args 重新匹配
            if (matchParameters(paramNames, paramTypes, filledArgs)) {
                val dangerousAnnotation = method.getAnnotation(DangerousOp::class.java)
                Log.d(TAG, "Filled default params for $methodName: missing=${missingParams}, filled=$filledArgs")
                return MethodInfo(
                    method = method,
                    paramNames = paramNames,
                    paramTypes = paramTypes,
                    hasDangerousAnnotation = dangerousAnnotation != null,
                    dangerousType = dangerousAnnotation?.type,
                    isSuspend = isSuspend,
                    filledArgs = filledArgs,
                    whitelistMethod = resolveWhitelistMethod(method, dangerousAnnotation)
                )
            }
        }

        return null
    }

    /**
     * 解析 @DangerousOp.whitelistMethod：必须是同类的 `fun(args: Map<String, Any?>): Boolean`。
     * 找不到对应方法时返回 null（按"未白名单"处理）。
     */
    private fun resolveWhitelistMethod(method: Method, anno: DangerousOp?): Method? {
        if (anno == null || anno.whitelistMethod.isEmpty()) return null
        val name = anno.whitelistMethod
        return try {
            method.declaringClass.methods.firstOrNull { m ->
                m.name == name && !Modifier.isStatic(m.modifiers) &&
                    m.parameterCount == 1 && m.parameterTypes[0] == Map::class.java &&
                    m.returnType == Boolean::class.javaPrimitiveType
            }
        } catch (e: Exception) {
            Log.w(TAG, "Failed to resolve whitelist method '$name' for ${method.name}: ${e.message}")
            null
        }
    }

    /**
     * 调用 whitelistMethod 判定本次调用是否可跳过授权。
     * 任何反射异常都按"未白名单"处理（保守），走原授权流程。
     */
    private fun isWhitelisted(tool: Any, methodInfo: MethodInfo, args: Map<String, Any?>): Boolean {
        val m = methodInfo.whitelistMethod ?: return false
        return try {
            (m.invoke(tool, args) as? Boolean) == true
        } catch (e: Exception) {
            Log.w(TAG, "whitelistMethod ${m.name} threw, fallback to authorized path: ${e.message}")
            false
        }
    }

    /**
     * 提取参数的默认值映射
     */
    private fun extractDefaultValues(method: Method, isSuspend: Boolean): Map<String, String> {
        val params = method.parameters
        val effectiveParamCount = if (isSuspend) params.size - 1 else params.size
        val result = mutableMapOf<String, String>()

        for (index in 0 until effectiveParamCount) {
            val param = params[index]
            val toolParamAnnotation = param.annotations.filterIsInstance<ToolParam>().firstOrNull()
            if (toolParamAnnotation != null && toolParamAnnotation.defaultValue.isNotEmpty()) {
                val paramName = toolParamAnnotation.name
                result[paramName] = toolParamAnnotation.defaultValue
            }
        }

        return result
    }

    /**
     * 将默认值字符串解析为目标类型
     */
    private fun parseDefaultValue(defaultValue: String, targetType: Class<*>): Any? {
        val wrappedTarget = primitiveToWrapper[targetType] ?: targetType

        return when {
            wrappedTarget == Int::class.javaObjectType -> defaultValue.toIntOrNull()
            wrappedTarget == Long::class.javaObjectType -> defaultValue.toLongOrNull()
            wrappedTarget == Double::class.javaObjectType -> defaultValue.toDoubleOrNull()
            wrappedTarget == Float::class.javaObjectType -> defaultValue.toFloatOrNull()
            wrappedTarget == Boolean::class.javaObjectType -> defaultValue.toBooleanStrictOrNull()
            targetType == String::class.java -> defaultValue
            else -> defaultValue
        }
    }

    /**
     * 检测方法是否是 suspend 函数
     */
    private fun isSuspendFunction(method: Method): Boolean {
        val paramTypes = method.parameterTypes
        return paramTypes.isNotEmpty() && paramTypes.last() == Continuation::class.java
    }

    /**
     * 提取参数名
     */
    private fun extractParamNames(method: Method, isSuspend: Boolean = false): List<String> {
        val params = method.parameters
        val effectiveParamCount = if (isSuspend) params.size - 1 else params.size
        return (0 until effectiveParamCount).map { index ->
            val param = params[index]
            val annotations = param.annotations
            val toolParamAnnotation = annotations.filterIsInstance<ToolParam>().firstOrNull()
            toolParamAnnotation?.name ?: param.name
        }
    }

    /**
     * 验证参数是否匹配
     */
    private fun validateArgs(methodInfo: MethodInfo, args: Map<String, Any?>): Boolean {
        return matchParameters(methodInfo.paramNames, methodInfo.paramTypes, args)
    }

    /**
     * 按参数名匹配
     */
    private fun matchParameters(paramNames: List<String>, paramTypes: List<Class<*>>, args: Map<String, Any?>): Boolean {
        if (paramNames.size != args.size) return false

        for ((index, paramName) in paramNames.withIndex()) {
            val argValue = args[paramName]
            val paramType = paramTypes[index]

            if (argValue != null && !isTypeMatch(argValue, paramType)) {
                return false
            }
        }

        return true
    }

    /**
     * 按位置匹配
     */
    private fun matchByPosition(paramTypes: Array<Class<*>>, args: Map<String, Any?>): Boolean {
        val argsList = args.values.toList()
        paramTypes.forEachIndexed { index, paramType ->
            val value = argsList.getOrNull(index)
            if (value != null && !isTypeMatch(value, paramType)) {
                return false
            }
        }
        return true
    }

    /**
     * 检查类型是否匹配
     */
    private fun isTypeMatch(value: Any, targetType: Class<*>): Boolean {
        val valueType = value::class.java

        if (targetType.isAssignableFrom(valueType)) return true

        val wrappedTarget = primitiveToWrapper[targetType] ?: targetType
        if (wrappedTarget.isAssignableFrom(valueType)) return true

        if (value is Number && isNumericType(targetType)) return true

        if (targetType == String::class.java) return true

        return false
    }

    /**
     * 检查是否为数值类型
     */
    private fun isNumericType(type: Class<*>): Boolean {
        return type in listOf(
            Int::class.java, Int::class.javaObjectType,
            Long::class.java, Long::class.javaObjectType,
            Double::class.java, Double::class.javaObjectType,
            Float::class.java, Float::class.javaObjectType,
            Byte::class.java, Byte::class.javaObjectType,
            Short::class.java, Short::class.javaObjectType
        )
    }

    /**
     * 构建参数列表
     */
    private fun buildArgsList(methodInfo: MethodInfo, args: Map<String, Any?>): List<Any?> {
        return methodInfo.paramNames.mapIndexed { index, paramName ->
            val argValue = args[paramName]
            val targetType = methodInfo.paramTypes[index]
            convertArg(argValue, targetType)
        }
    }

    /**
     * 参数类型转换
     */
    private fun convertArg(value: Any?, targetType: Class<*>): Any? {
        if (value == null) return null

        if (targetType.isInstance(value)) return value

        val wrappedTarget = primitiveToWrapper[targetType] ?: targetType

        return when {
            wrappedTarget == Int::class.javaObjectType && value is Number -> value.toInt()
            wrappedTarget == Long::class.javaObjectType && value is Number -> value.toLong()
            wrappedTarget == Double::class.javaObjectType && value is Number -> value.toDouble()
            wrappedTarget == Float::class.javaObjectType && value is Number -> value.toFloat()
            wrappedTarget == Boolean::class.javaObjectType && value is Number -> value.toInt() != 0
            wrappedTarget == Boolean::class.javaObjectType && value is String -> value.toBooleanStrictOrNull() ?: false
            wrappedTarget == String::class.java -> value.toString()
            else -> value
        }
    }

    /**
     * 记录异常日志
     */
    private fun logException(operation: String, e: Exception, toolClass: String, methodName: String) {
        Log.e(TAG, "[$operation] Failed to invoke $toolClass.$methodName", e)
        if (e is java.lang.reflect.InvocationTargetException) {
            e.cause?.let { cause ->
                Log.e(TAG, "Target exception: ${cause::class.simpleName}: ${cause.message}", cause)
            }
        }
    }

    /**
     * 构建错误结果
     */
    private fun buildErrorResult(e: Exception, methodName: String): ToolResult.Error {
        val errorMessage = if (e is java.lang.reflect.InvocationTargetException && e.cause != null) {
            "${e.cause!!::class.simpleName}: ${e.cause?.message}"
        } else {
            "${e::class.simpleName}: ${e.message}"
        }
        return ToolResult.Error(errorMessage, methodName)
    }

    /**
     * 获取指定Tool的所有可用方法
     */
    fun getAvailableMethods(toolClass: String): List<String> {
        return try {
            val tool = toolRegistry.getToolRaw(toolClass) ?: return emptyList()
            tool::class.java.methods
                .filter { !it.name.startsWith("get") && !it.name.startsWith("is") && it.declaringClass != Any::class.java }
                .map { it.name }
                .distinct()
        } catch (e: Exception) {
            emptyList()
        }
    }

    /**
     * 获取所有注册的工具类名
     */
    fun getRegisteredTools(): List<String> {
        return toolRegistry.getRegisteredToolNames()
    }

    /**
     * 获取危险方法列表
     */
    fun getDangerousMethods(): Map<String, DangerousOperation> {
        return DANGEROUS_METHODS
    }

    /**
     * 清除方法缓存
     */
    fun clearCache() {
        MethodCacheRegistry.clear()
        Log.d(TAG, "Method cache cleared")
    }

    /**
     * 获取缓存统计信息
     */
    fun getCacheStats(): CacheStats {
        return MethodCacheRegistry.getStats()
    }
}