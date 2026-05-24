package com.example.chat.infra.cli.core

import android.util.Log
import com.example.chat.core.protocol.ToolDefinition
import com.example.chat.infra.cli.core.registry.GeneratedToolRegistryBridge
import com.google.gson.Gson
import com.google.gson.reflect.TypeToken

/**
 * 本地工具提供者
 * 工具定义由 KSP 编译期从 @ToolMethod 注解自动生成
 */
object LocalToolProvider {
    private const val TAG = "LocalToolProvider"

    @Volatile
    private var toolsCache: List<ToolDefinition>? = null

    @Volatile
    private var toolNamesCache: Set<String>? = null

    fun getLocalTools(): List<ToolDefinition> {
        toolsCache?.let { return it }

        synchronized(this) {
            toolsCache?.let { return it }

            val tools = loadTools()
            toolsCache = tools
            return tools
        }
    }

    private fun loadTools(): List<ToolDefinition> {
        return try {
            val json = GeneratedToolRegistryBridge.getToolDefinitionsJson()
            val gson = Gson()
            val tools: List<ToolDefinition> = gson.fromJson(json, object : TypeToken<List<ToolDefinition>>() {}.type)
            Log.i(TAG, "Loaded ${tools.size} tools from GeneratedToolRegistry")
            tools
        } catch (e: Exception) {
            Log.e(TAG, "Failed to load tools from GeneratedToolRegistry", e)
            emptyList()
        }
    }

    fun getToolByName(name: String): ToolDefinition? {
        return getLocalTools().find { it.function.name == name }
    }

    val LOCAL_TOOL_NAMES: Set<String>
        get() {
            toolNamesCache?.let { return it }

            synchronized(this) {
                toolNamesCache?.let { return it }

                val names = getLocalTools().map { it.function.name }.toSet()
                toolNamesCache = names
                return names
            }
        }
}
