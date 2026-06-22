package com.example.chat.infra.cli.core.registry

import android.annotation.SuppressLint
import android.content.Context
import com.example.chat.infra.cli.tools.AccessibilityTool
import com.example.chat.infra.cli.tools.DeviceTool
import com.example.chat.infra.cli.tools.SystemTool
import com.example.chat.infra.cli.tools.NetworkTool
import com.example.chat.infra.cli.tools.AppTool
import com.example.chat.infra.cli.tools.ScheduleTool
import com.example.chat.infra.cli.tools.ScreenshotTool
import com.example.chat.infra.cli.tools.VisionTool
import com.example.chat.infra.cli.tools.LocationTool
import com.example.chat.infra.cli.tools.DeviceControlTool
import com.example.chat.infra.cli.tools.ShellTool
import com.example.chat.infra.cli.tools.HumanAssistTool
import com.example.chat.infra.cli.tools.FileTool
import com.example.chat.infra.cli.tools.ImageGenerateTool
import com.example.chat.infra.cli.tools.MemoryTool
import com.example.chat.infra.cli.tools.SkillGeneratorTool
import com.example.chat.infra.cli.tools.TermuxTool
import com.example.chat.infra.llm.LLMProviderFactory
import com.example.chat.infra.storage.PreferencesStorage
import com.example.chat.infra.storage.SecureStorage

/**
 * Android工具注册中心
 * 管理所有工具类的实例
 */
class LocalToolRegistry private constructor(
    private val context: Context,
    private val llmProviderFactory: LLMProviderFactory
) {

    private val tools = mutableMapOf<String, Any>()

    init {
        registerDefaultTools()
    }

    companion object {
        @SuppressLint("StaticFieldLeak")
        @Volatile
        private var INSTANCE: LocalToolRegistry? = null

        fun getInstance(context: Context, llmProviderFactory: LLMProviderFactory): LocalToolRegistry {
            return INSTANCE ?: synchronized(this) {
                INSTANCE ?: LocalToolRegistry(context.applicationContext, llmProviderFactory).also { INSTANCE = it }
            }
        }
    }

    /**
     * 注册默认的工具类
     */
    private fun registerDefaultTools() {
        register("DeviceTool", DeviceTool(context))
        register("SystemTool", SystemTool(context))
        register("NetworkTool", NetworkTool(context))
        register("AppTool", AppTool(context))
        register("ScheduleTool", ScheduleTool(context))
        register("ScreenshotTool", ScreenshotTool(context))
        register("VisionTool", VisionTool(context, PreferencesStorage(context), SecureStorage(context), llmProviderFactory))
        register("LocationTool", LocationTool(context))
        register("ShellTool", ShellTool(context))
        register("DeviceControlTool", DeviceControlTool(context))
        register("AccessibilityTool", AccessibilityTool(context))
        register("HumanAssistTool", HumanAssistTool(context))
        register("ImageGenerateTool", ImageGenerateTool(context))
        register("FileTool", FileTool(context))
        register("TermuxTool", TermuxTool(context, PreferencesStorage(context)))
        register("MemoryTool", MemoryTool(context))
        register("SkillGeneratorTool", SkillGeneratorTool(context))
    }

    /**
     * 注册一个工具实例
     */
    fun register(name: String, tool: Any) {
        tools[name] = tool
    }

    /**
     * 获取指定名称的工具实例
     */
    @Suppress("UNCHECKED_CAST")
    fun <T> getTool(name: String): T? {
        return tools[name] as? T
    }

    /**
     * 获取指定名称的工具实例（不进行类型转换）
     */
    fun getToolRaw(name: String): Any? {
        return tools[name]
    }

    /**
     * 注销指定名称的工具
     */
    fun unregister(name: String): Boolean {
        return tools.remove(name) != null
    }

    /**
     * 获取所有已注册的工具名称
     */
    fun getRegisteredToolNames(): List<String> {
        return tools.keys.toList()
    }

    /**
     * 检查指定工具是否已注册
     */
    fun isToolRegistered(name: String): Boolean {
        return tools.containsKey(name)
    }

    /**
     * 清空所有已注册的工具
     */
    fun clear() {
        tools.clear()
    }

    /**
     * 获取工具数量
     */
    fun getToolCount(): Int {
        return tools.size
    }
}

/**
 * 扩展函数：便捷获取工具实例
 */
inline fun <reified T : Any> LocalToolRegistry.getToolOfType(): T? {
    return getTool(T::class.simpleName ?: return null)
}