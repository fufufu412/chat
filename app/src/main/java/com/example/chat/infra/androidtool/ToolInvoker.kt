package com.example.chat.infra.androidtool

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import androidx.core.content.ContextCompat
import java.lang.reflect.Method
import java.lang.reflect.Modifier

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
 */
open class ToolInvoker(context: Context) {

    private val toolRegistry = AndroidToolRegistry.getInstance(context)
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
     * 检查方法是否被 @DangerousOp 注解标记
     */
    private fun getDangerousOpAnnotation(method: Method): DangerousOperation? {
        return try {
            val annotation = method.getAnnotation(DangerousOp::class.java)
            annotation?.type
        } catch (e: Exception) {
            null
        }
    }

    /**
     * 调用指定工具的指定方法
     * @param toolClass 工具类名 (如 "DeviceTool", "SystemTool")
     * @param methodName 方法名
     * @param args 参数列表 (可为空Map)
     * @param skipDangerousCheck 是否跳过危险操作检查（用于已授权的情况）
     * @return ToolResult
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

            val method = findMethod(tool::class.java, methodName, args)
                ?: return ToolResult.Error(
                    "Method not found: $methodName with ${args.size} parameters",
                    methodName
                )

            // 检查危险操作注解（如果已设置跳过检查，则不检查）
            val dangerousAnnotation = getDangerousOpAnnotation(method)
            val dangerousOp = dangerousAnnotation ?: isDangerousOperation(methodName)
            if (dangerousOp != null && !skipDangerousCheck) {
                val targetPackage = args["packageName"] as? String
                return ToolResult.PendingAuthorization(dangerousOp, targetPackage, methodName)
            }

            // 检查运行时权限
            val requiredPermission = methodRequiresRuntimePermission(methodName)
            if (requiredPermission != null) {
                if (ContextCompat.checkSelfPermission(appContext, requiredPermission) != PackageManager.PERMISSION_GRANTED) {
                    return ToolResult.Error("Runtime permission denied: $requiredPermission", methodName)
                }
            }

            method.isAccessible = true

            val result = if (method.parameterCount == 0) {
                method.invoke(tool)
            } else {
                val argsList = buildArgsList(method, args)
                method.invoke(tool, *argsList.toTypedArray())
            }

            ToolResult.Success(result, methodName)
        } catch (e: Exception) {
            ToolResult.Error("${e::class.simpleName}: ${e.message}", methodName)
        }
    }

    /**
     * 直接执行方法调用（跳过授权检查）
     * 仅在已确认授权后使用
     */
    fun executeInvocation(
        toolClass: String,
        methodName: String,
        args: Map<String, Any?> = emptyMap()
    ): ToolResult {
        return try {
            val tool = toolRegistry.getToolRaw(toolClass)
                ?: return ToolResult.Error("Tool not found: $toolClass", methodName)

            val method = findMethod(tool::class.java, methodName, args)
                ?: return ToolResult.Error(
                    "Method not found: $methodName with ${args.size} parameters",
                    methodName
                )

            method.isAccessible = true

            val result = if (method.parameterCount == 0) {
                method.invoke(tool)
            } else {
                val argsList = buildArgsList(method, args)
                method.invoke(tool, *argsList.toTypedArray())
            }

            ToolResult.Success(result, methodName)
        } catch (e: Exception) {
            ToolResult.Error("${e::class.simpleName}: ${e.message}", methodName)
        }
    }

    /**
     * 查找方法（Java反射）
     */
    private fun findMethod(clazz: Class<*>, methodName: String, args: Map<String, Any?>): Method? {
        return clazz.methods.find { method ->
            method.name == methodName &&
                    method.parameterCount == args.size &&
                    matchJavaParameters(method.parameterTypes, args) &&
                    !Modifier.isStatic(method.modifiers)
        }
    }

    /**
     * 匹配Java参数
     * 使用位置索引进行匹配（参数个数和类型兼容性）
     */
    private fun matchJavaParameters(paramTypes: Array<Class<*>>, args: Map<String, Any?>): Boolean {
        if (paramTypes.size != args.size) return false
        val argsList = args.values.toList()
        paramTypes.forEachIndexed { index, paramType ->
            val value = argsList[index]
            if (value != null && !paramType.isAssignableFrom(value::class.java)) {
                if (!canConvert(value, paramType)) {
                    return false
                }
            }
        }
        return true
    }

    /**
     * 构建参数列表
     * 使用位置索引匹配，按方法参数顺序从args中取值
     */
    private fun buildArgsList(method: Method, args: Map<String, Any?>): List<Any?> {
        val argsList = args.values.toList()
        return method.parameters.mapIndexed { index, param ->
            val argValue = argsList.getOrNull(index)
            convertArg(argValue, param.type)
        }
    }

    /**
     * 参数类型转换
     */
    private fun convertArg(value: Any?, targetType: Class<*>): Any? {
        if (value == null) return null

        return when {
            targetType.isInstance(value) -> value
            targetType == Int::class.javaObjectType && value is Number -> value.toInt()
            targetType == Long::class.javaObjectType && value is Number -> value.toLong()
            targetType == Double::class.javaObjectType && value is Number -> value.toDouble()
            targetType == Float::class.javaObjectType && value is Number -> value.toFloat()
            targetType == Boolean::class.javaObjectType && value is Number -> value.toInt() != 0
            targetType == String::class.java -> value.toString()
            else -> value
        }
    }

    /**
     * 检查是否能转换类型
     */
    private fun canConvert(value: Any?, targetType: Class<*>): Boolean {
        if (value == null) return true
        return try {
            convertArg(value, targetType) != null
        } catch (e: Exception) {
            false
        }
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
}
