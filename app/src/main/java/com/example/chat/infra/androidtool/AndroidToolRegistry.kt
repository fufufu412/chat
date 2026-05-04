package com.example.chat.infra.androidtool

import android.content.Context

/**
 * Android工具注册中心
 * 管理所有工具类的实例
 */
class AndroidToolRegistry private constructor(private val context: Context) {

    private val tools = mutableMapOf<String, Any>()

    init {
        registerDefaultTools()
    }

    companion object {
        @Volatile
        private var INSTANCE: AndroidToolRegistry? = null

        fun getInstance(context: Context): AndroidToolRegistry {
            return INSTANCE ?: synchronized(this) {
                INSTANCE ?: AndroidToolRegistry(context.applicationContext).also { INSTANCE = it }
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
inline fun <reified T : Any> AndroidToolRegistry.getToolOfType(): T? {
    return getTool(T::class.simpleName ?: return null)
}
