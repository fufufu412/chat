package com.example.chat.infra.localtool.core

import android.util.Log
import com.example.chat.ChatApplication
import com.example.chat.core.protocol.ToolDefinition
import com.example.chat.core.protocol.FunctionDefinition
import com.google.gson.Gson
import com.google.gson.annotations.SerializedName
import com.google.gson.reflect.TypeToken

/**
 * 本地工具提供者
 * 提供本机操作相关的工具定义，用于 Function Calling
 *
 * 工具定义从 assets/prompts/device_control_tools.json 加载
 */
object LocalToolProvider {
    private const val TAG = "LocalToolProvider"
    private const val TOOLS_FILE = "prompts/device_control_tools.json"

    // 缓存工具列表
    @Volatile
    private var toolsCache: List<ToolDefinition>? = null

    // 缓存工具名称集合
    @Volatile
    private var toolNamesCache: Set<String>? = null

    /**
     * 工具定义 JSON 数据类
     */
    private data class ToolDefinitionJson(
        val name: String,
        val description: String,
        val parameters: Map<String, Any>
    )

    /**
     * 工具列表 JSON 数据类
     */
    private data class ToolsFileJson(
        val tools: List<ToolDefinitionJson>
    )

    /**
     * 获取所有本地工具定义
     */
    fun getLocalTools(): List<ToolDefinition> {
        toolsCache?.let { return it }

        synchronized(this) {
            toolsCache?.let { return it }

            val tools = loadToolsFromJson()
            toolsCache = tools
            return tools
        }
    }

    /**
     * 从 JSON 文件加载工具定义
     */
    private fun loadToolsFromJson(): List<ToolDefinition> {
        return try {
            val context = ChatApplication.appContext
            val json = context.assets.open(TOOLS_FILE).bufferedReader().use { it.readText() }
            val gson = Gson()
            val toolsFile = gson.fromJson<ToolsFileJson>(json, object : TypeToken<ToolsFileJson>() {}.type)

            toolsFile.tools.map { toolJson ->
                ToolDefinition(
                    function = FunctionDefinition(
                        name = toolJson.name,
                        description = toolJson.description,
                        parameters = toolJson.parameters
                    )
                )
            }.also {
                Log.i(TAG, "Loaded ${it.size} device control tools from $TOOLS_FILE")
            }
        } catch (e: Exception) {
            Log.e(TAG, "Failed to load tools from $TOOLS_FILE", e)
            emptyList()
        }
    }

    /**
     * 根据工具名获取工具定义
     */
    fun getToolByName(name: String): ToolDefinition? {
        return getLocalTools().find { it.function.name == name }
    }

    /**
     * 本地工具名称集合
     */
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