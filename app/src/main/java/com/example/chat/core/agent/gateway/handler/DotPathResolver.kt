package com.example.chat.core.agent.gateway.handler

import android.util.Log
import com.google.gson.Gson

/**
 * 点路径解析器
 *
 * 从 Map<String, Any?> 中按 "a.b.c" 或 "a[0].b" 路径取值。
 * 用于 DAG 节点间结构化结果传递，支持 {{nodeId.output.field}} 占位符解析。
 */
object DotPathResolver {

    private const val TAG = "DotPathResolver"
    private val ARRAY_INDEX_PATTERN = Regex("^(\\w+)\\[(\\d+)]$")

    /**
     * 按点路径从 data 中取值
     *
     * @param path 点分隔路径，如 "temp"、"wind.speed"、"items[0].name"
     * @param data 数据源
     * @return 找到的值，找不到返回 null
     */
    fun resolve(path: String, data: Map<String, Any?>): Any? {
        val segments = path.split(".")
        var current: Any? = data

        for (segment in segments) {
            if (current == null) return null

            val arrayMatch = ARRAY_INDEX_PATTERN.matchEntire(segment)
            if (arrayMatch != null) {
                // 形如 items[0]：先从 Map 取 key，再从 List 取 index
                val key = arrayMatch.groupValues[1]
                val index = arrayMatch.groupValues[2].toInt()
                current = (current as? Map<*, *>)?.get(key)
                current = (current as? List<*>)?.getOrNull(index)
            } else {
                // 普通 key
                current = (current as? Map<*, *>)?.get(segment)
            }
        }

        return current
    }

    /**
     * 按点路径取值并转为字符串
     *
     * - Map/List → JSON 字符串
     * - Number/Boolean/其他 → toString()
     * - null/找不到 → 空字符串
     */
    fun resolveAsString(path: String, data: Map<String, Any?>, gson: Gson): String {
        val value = resolve(path, data) ?: return ""
        return when (value) {
            is Map<*, *>, is List<*> -> gson.toJson(value)
            is Number -> {
                // 避免 Gson 把整数解析为 Double 后输出 "25.0"
                if (value is Double && value == value.toLong().toDouble()) {
                    value.toLong().toString()
                } else {
                    value.toString()
                }
            }
            else -> value.toString()
        }
    }

    /**
     * P1-数据-4: 统一 NodeOutput 路径解析逻辑
     *
     * 合并 ContinuationManager / DAGExecutor / DataflowDAGExecutor / ToolDAGExecutor
     * 中的重复 resolvePath 方法。
     *
     * @param path 路径表达式：
     *   - 空或 "result" → summary
     *   - "output" → 完整 output JSON（空则 fallback 到 summary）
     *   - "output.xxx" → DotPathResolver 从 output 中取值（空则 fallback）
     *   - "metadata.xxx" → DotPathResolver 从 metadata 中取值
     *   - 其他 → fallback
     * @param nodeOutput 节点输出
     * @param gson JSON 序列化器
     * @param fallback 解析失败时的降级值（默认 nodeOutput.summary）
     */
    fun resolveNodeOutputPath(
        path: String,
        nodeOutput: NodeOutput,
        gson: Gson,
        fallback: String = nodeOutput.summary
    ): String {
        return when {
            path.isEmpty() || path == "result" -> fallback
            path == "output" -> {
                if (nodeOutput.output.isEmpty()) {
                    Log.w(TAG, "占位符 miss: 路径 'output' 但 nodeOutput.output 为空，fallback→summary (len=${fallback.length})")
                    fallback
                } else {
                    gson.toJson(nodeOutput.output)
                }
            }
            path.startsWith("output.") -> {
                val subPath = path.removePrefix("output.")
                val value = resolveAsString(subPath, nodeOutput.output, gson)
                if (value.isEmpty()) {
                    Log.w(TAG, "占位符 miss: 路径 'output.$subPath' 在 output 中找不到 (output keys=${nodeOutput.output.keys})，fallback→summary")
                    fallback
                } else {
                    value
                }
            }
            path.startsWith("metadata.") -> {
                val subPath = path.removePrefix("metadata.")
                resolveAsString(subPath, nodeOutput.metadata, gson)
            }
            else -> {
                Log.w(TAG, "占位符 miss: 未识别的路径前缀 '$path'，fallback→summary")
                fallback
            }
        }
    }
}
