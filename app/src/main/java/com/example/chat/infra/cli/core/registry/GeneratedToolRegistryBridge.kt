package com.example.chat.infra.cli.core.registry

import android.util.Log

/**
 * KSP 生成代码的桥接访问器
 *
 * 通过反射加载 GeneratedToolRegistry，避免编译期直接依赖生成类。
 * 首次编译时生成类不存在，自动降级为空数据；编译通过后 KSP 生成代码，后续访问正常。
 */
object GeneratedToolRegistryBridge {

    private const val TAG = "ToolRegistryBridge"
    private const val GENERATED_CLASS = "com.example.chat.generated.GeneratedToolRegistry"

    data class DisplayEntry(val title: String, val description: String, val category: String)

    /**
     * 参数展示信息
     * @param name 参数名（JSON 字段名）
     * @param description 参数中文描述
     * @param jsonType JSON Schema 类型
     */
    data class ParamDisplayEntry(val name: String, val description: String, val jsonType: String)

    val methodToClass: Map<String, String> by lazy { loadMethodToClass() }
    val displayInfo: Map<String, DisplayEntry> by lazy { loadDisplayInfo() }
    val paramDisplayInfo: Map<String, List<ParamDisplayEntry>> by lazy { loadParamDisplayInfo() }

    /**
     * 方法名 → MCP App UI 资源 URI 映射
     * 仅包含声明了 @ToolMethod(mcpAppUri="...") 的方法
     */
    val mcpAppUri: Map<String, String> by lazy { loadMcpAppUri() }

    fun getToolDefinitionsJson(): String {
        return try {
            val clazz = Class.forName(GENERATED_CLASS)
            val method = clazz.getDeclaredMethod("getToolDefinitionsJson")
            val instance = clazz.getDeclaredField("INSTANCE").get(null)
            method.invoke(instance) as String
        } catch (e: Exception) {
            Log.w(TAG, "GeneratedToolRegistry not available, returning empty JSON")
            "[]"
        }
    }

    @Suppress("UNCHECKED_CAST")
    private fun loadMethodToClass(): Map<String, String> {
        return try {
            val clazz = Class.forName(GENERATED_CLASS)
            val instance = clazz.getDeclaredField("INSTANCE").get(null)
            val field = clazz.getDeclaredMethod("getMethodToClass")
            field.invoke(instance) as Map<String, String>
        } catch (e: Exception) {
            Log.w(TAG, "GeneratedToolRegistry not available for methodToClass")
            emptyMap()
        }
    }

    @Suppress("UNCHECKED_CAST")
    private fun loadDisplayInfo(): Map<String, DisplayEntry> {
        return try {
            val clazz = Class.forName(GENERATED_CLASS)
            val instance = clazz.getDeclaredField("INSTANCE").get(null)
            val method = clazz.getDeclaredMethod("getDisplayInfo")
            val rawMap = method.invoke(instance) as Map<String, Any>

            rawMap.mapValues { (_, value) ->
                val entryClass = value.javaClass
                val title = entryClass.getDeclaredMethod("getTitle").invoke(value) as String
                val description = entryClass.getDeclaredMethod("getDescription").invoke(value) as String
                val category = entryClass.getDeclaredMethod("getCategory").invoke(value) as String
                DisplayEntry(title, description, category)
            }
        } catch (e: Exception) {
            Log.w(TAG, "GeneratedToolRegistry not available for displayInfo")
            emptyMap()
        }
    }

    @Suppress("UNCHECKED_CAST")
    private fun loadParamDisplayInfo(): Map<String, List<ParamDisplayEntry>> {
        return try {
            val clazz = Class.forName(GENERATED_CLASS)
            val instance = clazz.getDeclaredField("INSTANCE").get(null)
            val method = clazz.getDeclaredMethod("getParamDisplayInfo")
            val rawMap = method.invoke(instance) as Map<String, Any>

            rawMap.mapValues { (_, value) ->
                val entryList = value as List<Any>
                entryList.map { entry ->
                    val entryClass = entry.javaClass
                    val name = entryClass.getDeclaredMethod("getName").invoke(entry) as String
                    val description = entryClass.getDeclaredMethod("getDescription").invoke(entry) as String
                    val jsonType = entryClass.getDeclaredMethod("getJsonType").invoke(entry) as String
                    ParamDisplayEntry(name, description, jsonType)
                }
            }
        } catch (e: Exception) {
            Log.w(TAG, "GeneratedToolRegistry not available for paramDisplayInfo")
            emptyMap()
        }
    }

    @Suppress("UNCHECKED_CAST")
    private fun loadMcpAppUri(): Map<String, String> {
        return try {
            val clazz = Class.forName(GENERATED_CLASS)
            val instance = clazz.getDeclaredField("INSTANCE").get(null)
            val method = clazz.getDeclaredMethod("getMcpAppUri")
            method.invoke(instance) as Map<String, String>
        } catch (e: Exception) {
            Log.w(TAG, "GeneratedToolRegistry not available for mcpAppUri")
            emptyMap()
        }
    }
}
