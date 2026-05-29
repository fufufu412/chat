package com.example.chat.core.agent.sub.protocol

import android.util.Log
import com.example.chat.core.agent.sub.model.SubAgentAction
import com.example.chat.core.agent.sub.model.ToolCallNode
import com.example.chat.core.protocol.FunctionDefinition
import com.example.chat.core.protocol.ToolDefinition
import com.google.gson.Gson
import com.google.gson.JsonArray
import com.google.gson.JsonObject
import com.google.gson.reflect.TypeToken

/**
 * execute_tools 元工具：规划并执行多个工具调用，支持 DAG 依赖关系
 *
 * schema 镜像编排器的 SpawnParallelTool 模式：
 * agents 数组 → tools 数组, skill_id → tool（工具名）
 */
class ExecuteToolsTool(
    private val gson: Gson = Gson()
) : SubAgentTool {

    companion object {
        private const val TAG = "ExecuteToolsTool"
    }

    override val name: String = "execute_tools"

    override fun definition(): ToolDefinition {
        return ToolDefinition(
            function = FunctionDefinition(
                name = name,
                description = "规划并执行多个工具调用，支持依赖关系。工具按依赖拓扑排序后分层并行执行。依赖节点的结果可通过 {{nodeId}} 在后续节点的 args 中引用。",
                parameters = mapOf(
                    "type" to "object",
                    "properties" to mapOf(
                        "tools" to mapOf(
                            "type" to "array",
                            "description" to "工具调用列表",
                            "items" to mapOf(
                                "type" to "object",
                                "properties" to mapOf(
                                    "id" to mapOf(
                                        "type" to "string",
                                        "description" to "节点 ID，供其他节点声明依赖和引用结果"
                                    ),
                                    "tool" to mapOf(
                                        "type" to "string",
                                        "description" to "要调用的工具名称"
                                    ),
                                    "args" to mapOf(
                                        "type" to "object",
                                        "description" to "工具参数"
                                    ),
                                    "depends_on" to mapOf(
                                        "type" to "array",
                                        "items" to mapOf("type" to "string"),
                                        "description" to "依赖的前置节点 ID 列表，前置节点完成后才执行本节点"
                                    )
                                ),
                                "required" to listOf("id", "tool", "args")
                            )
                        )
                    ),
                    "required" to listOf("tools")
                )
            )
        )
    }

    override fun decode(argsJson: String): SubAgentAction.ExecuteDAG {
        val json = gson.fromJson(argsJson, JsonObject::class.java)

        // 提取顶层的 id 和 tool（LLM 有时把这两个字段放错位置，放到了与 tools 同级）
        // 例如: {"tools": "[{\"args\": {...}}, ...]", "id": "search1", "tool": "bing_search"}
        val topLevelTool = json.get("tool")?.asString
        val topLevelId = json.get("id")?.asString

        val toolsArray = parseToolsArray(json)

        val rawNodes = toolsArray.map { element ->
            val obj = element.asJsonObject
            val dependsOnArray = obj.getAsJsonArray("depends_on")
            val dependsOn = if (dependsOnArray != null) {
                gson.fromJson<List<String>>(dependsOnArray, object : TypeToken<List<String>>() {}.type)
            } else {
                emptyList()
            }

            val argsObj = obj.getAsJsonObject("args")
            val args: Map<String, Any?> = if (argsObj != null) {
                gson.fromJson(argsObj, object : TypeToken<Map<String, Any?>>() {}.type)
            } else {
                emptyMap()
            }

            ToolCallNode(
                id = obj.get("id")?.asString ?: "",
                tool = obj.get("tool")?.asString ?: "",
                args = args,
                dependsOn = dependsOn
            )
        }

        // 兼容处理：LLM 可能将每个工具调用的字段拆分到两个相邻的 JSON 对象中
        // 例如: [{"args": {...}}, {"id": "...", "tool": "..."}, {"args": {...}}, {"id": "...", "tool": "..."}]
        // 需要智能合并：args-only 元素与紧随其后的 tool-only 元素合并
        var nodes = mergeSplitNodes(rawNodes)

        // 兼容处理：如果数组元素都缺少 tool，但顶层有 tool 字段，则用顶层值填充
        // 例如: {"tools": [{args1}, {args2}], "tool": "bing_search", "id": "search1"}
        if (topLevelTool != null && nodes.any { it.tool.isBlank() }) {
            Log.w(TAG, "数组元素缺少 tool 字段，使用顶层 tool=$topLevelTool 填充")
            nodes = nodes.mapIndexed { i, node ->
                if (node.tool.isBlank()) {
                    node.copy(
                        tool = topLevelTool,
                        id = node.id.ifBlank { topLevelId?.let { "${it}_$i" } ?: "node_$i" }
                    )
                } else {
                    node
                }
            }
        }

        // 最终补全：确保每个节点都有 id
        nodes = nodes.mapIndexed { i, node ->
            if (node.id.isBlank()) node.copy(id = "auto_$i") else node
        }

        // 过滤掉仍然没有 tool 的无效节点
        val validNodes = nodes.filter { it.tool.isNotBlank() }
        if (validNodes.isEmpty()) {
            throw IllegalArgumentException("execute_tools: 解析后无有效工具节点")
        }

        return SubAgentAction.ExecuteDAG(nodes = validNodes)
    }

    /**
     * 解析 tools 字段为 JsonArray
     *
     * 兼容多种 LLM 输出格式：
     * 1. 标准 JSON 数组
     * 2. 字符串格式的 JSON 数组（需要二次解析）
     * 3. 畸形 JSON 字符串（修复 → 逐对象提取）
     */
    private fun parseToolsArray(json: JsonObject): JsonArray {
        if (!json.has("tools")) {
            throw IllegalArgumentException("execute_tools: tools 字段缺失")
        }

        val toolsElement = json.get("tools")

        // 情况 1：标准 JSON 数组
        if (toolsElement.isJsonArray) {
            return toolsElement.asJsonArray
        }

        // 情况 2 & 3：字符串格式
        if (toolsElement.isJsonPrimitive && toolsElement.asJsonPrimitive.isString) {
            val toolsStr = toolsElement.asString
            Log.d(TAG, "tools 为字符串格式，长度=${toolsStr.length}，前200字符: ${toolsStr.take(200)}")

            // 2a. 先尝试直接解析
            try {
                return gson.fromJson(toolsStr, JsonArray::class.java)
            } catch (e: Exception) {
                Log.w(TAG, "tools 字符串直接解析失败: ${e.message}")
            }

            // 2b. 尝试修复畸形 JSON 后解析
            val repaired = repairMalformedJsonArray(toolsStr)
            if (repaired != null) {
                try {
                    return gson.fromJson(repaired, JsonArray::class.java)
                } catch (e: Exception) {
                    Log.w(TAG, "修复后仍然解析失败: ${e.message}")
                }
            }

            // 2c. 最后兜底：逐个提取花括号平衡的 JSON 对象
            val extracted = extractJsonObjects(toolsStr)
            if (extracted.size() > 0) {
                Log.i(TAG, "逐对象提取成功，提取到 ${extracted.size()} 个对象")
                return extracted
            }

            throw IllegalArgumentException("execute_tools: tools 字段解析失败，JSON 格式无法修复")
        }

        throw IllegalArgumentException("execute_tools: tools 字段类型错误，期望数组或字符串")
    }

    /**
     * 尝试修复 LLM 输出的畸形 JSON 数组
     *
     * 常见畸形模式：对象被拆分且缺少闭合花括号
     * 输入: [{"args": {"count": 10}, {"id": "s1", "tool": "search"}, ...]
     * 修复: [{"args": {"count": 10}}, {"id": "s1", "tool": "search"}, ...]
     *
     * 修复策略：追踪 {} 和 [] 嵌套深度，在逗号处检测花括号不平衡并补上缺失的 }
     * 仅当处于顶层数组内（bracketDepth == 1）时修复，避免误修复合法的嵌套数组
     */
    private fun repairMalformedJsonArray(input: String): String? {
        try {
            val chars = input.toCharArray()
            val result = StringBuilder()
            var braceDepth = 0    // {} 嵌套深度
            var bracketDepth = 0  // [] 嵌套深度
            var inString = false
            var escaped = false

            for (i in chars.indices) {
                val c = chars[i]

                if (escaped) {
                    escaped = false
                    result.append(c)
                    continue
                }

                if (c == '\\' && inString) {
                    escaped = true
                    result.append(c)
                    continue
                }

                if (c == '"') {
                    inString = !inString
                    result.append(c)
                    continue
                }

                if (inString) {
                    result.append(c)
                    continue
                }

                when (c) {
                    '[' -> {
                        bracketDepth++
                        result.append(c)
                    }
                    ']' -> {
                        // 遇到 ] 时，如果还有未关闭的 {} 且在顶层数组内，先补上
                        if (braceDepth > 0 && bracketDepth == 1) {
                            repeat(braceDepth) {
                                result.append('}')
                            }
                            braceDepth = 0
                        }
                        bracketDepth--
                        result.append(c)
                    }
                    '{' -> {
                        braceDepth++
                        result.append(c)
                    }
                    '}' -> {
                        braceDepth--
                        result.append(c)
                    }
                    ',' -> {
                        // 在逗号处检查：如果下一个非空白字符是 '{'，
                        // 且当前在顶层数组内（bracketDepth == 1）有未关闭的对象（braceDepth >= 1），
                        // 说明当前对象缺少闭合花括号，需要补上
                        val nextNonWhitespace = findNextNonWhitespace(chars, i + 1)
                        if (nextNonWhitespace != null && chars[nextNonWhitespace] == '{'
                            && braceDepth >= 1 && bracketDepth <= 1) {
                            // 补上缺失的闭合花括号，关闭到数组元素级别
                            repeat(braceDepth) {
                                result.append('}')
                            }
                            braceDepth = 0
                        }
                        result.append(c)
                    }
                    else -> result.append(c)
                }
            }

            val repaired = result.toString()
            if (repaired.trimStart().startsWith("[") && repaired.trimEnd().endsWith("]")) {
                Log.d(TAG, "JSON 修复成功")
                return repaired
            }
            return null
        } catch (e: Exception) {
            Log.w(TAG, "JSON 修复过程出错: ${e.message}")
            return null
        }
    }

    private fun findNextNonWhitespace(chars: CharArray, start: Int): Int? {
        for (i in start until chars.size) {
            if (!chars[i].isWhitespace()) return i
        }
        return null
    }

    /**
     * 智能合并被拆分的工具节点
     *
     * LLM token稳定性问题可能导致每个工具调用的字段拆分到两个相邻元素：
     * - 元素A: 只有 args，无 id 和 tool
     * - 元素B: 只有 id 和 tool，无 args
     *
     * 合并规则：
     * 1. 如果当前元素只有 args，下一个元素有 tool，则合并
     * 2. 如果元素完整（有 id 和 tool），直接保留
     * 3. 如果元素不完整且无法合并，跳过
     */
    private fun mergeSplitNodes(rawNodes: List<ToolCallNode>): List<ToolCallNode> {
        if (rawNodes.isEmpty()) return emptyList()

        val merged = mutableListOf<ToolCallNode>()
        var i = 0

        while (i < rawNodes.size) {
            val current = rawNodes[i]

            // 检查当前元素是否完整（有 tool 名称）
            if (current.tool.isNotBlank()) {
                // 完整元素，直接添加
                merged.add(current)
                i++
            } else {
                // 当前元素没有 tool，检查是否需要与下一个元素合并
                val next = rawNodes.getOrNull(i + 1)
                if (next != null && next.tool.isNotBlank()) {
                    // 合并：当前元素的 args + 下一个元素的 id 和 tool
                    merged.add(ToolCallNode(
                        id = next.id.ifBlank { "merged_$i" },
                        tool = next.tool,
                        args = if (current.args.isNotEmpty()) current.args else next.args,
                        dependsOn = next.dependsOn
                    ))
                    i += 2 // 跳过已合并的两个元素
                } else {
                    // 无法合并，保留（后续可能被顶层 tool 填充）
                    merged.add(current)
                    i++
                }
            }
        }

        return merged
    }

    /**
     * 从畸形字符串中逐个提取花括号平衡的 JSON 对象
     *
     * 不依赖整体 JSON 数组结构，而是扫描字符串找到每个 `{...}` 平衡块，
     * 逐个尝试 gson 解析。能解析的保留，不能的跳过。
     *
     * 这是最终兜底策略，能处理各种畸形模式：
     * - 缺少闭合花括号的拆分对象
     * - 数组结构损坏
     * - 多余逗号、缺少逗号等
     */
    private fun extractJsonObjects(input: String): JsonArray {
        val result = JsonArray()
        val chars = input.toCharArray()
        var i = 0

        while (i < chars.size) {
            // 跳过非 '{' 字符
            if (chars[i] != '{') {
                i++
                continue
            }

            // 找到从当前 '{' 开始的花括号平衡子串
            val objStr = extractBalancedBraces(chars, i)
            if (objStr != null) {
                try {
                    val obj = gson.fromJson(objStr, JsonObject::class.java)
                    result.add(obj)
                } catch (e: Exception) {
                    // 这个块不是合法 JSON 对象，跳过
                    Log.d(TAG, "提取的块解析失败，跳过: ${objStr.take(80)}")
                }
                // 跳过已处理的字符
                i += objStr.length
            } else {
                // 找不到平衡的闭合，跳过这个 '{'
                i++
            }
        }

        return result
    }

    /**
     * 从 chars[start] 的 '{' 开始，找到花括号平衡的完整子串
     * 正确处理字符串内的转义和嵌套
     *
     * @return 花括号平衡的子串，或 null（找不到匹配的 '}'）
     */
    private fun extractBalancedBraces(chars: CharArray, start: Int): String? {
        if (start >= chars.size || chars[start] != '{') return null

        var depth = 0
        var inString = false
        var escaped = false

        for (i in start until chars.size) {
            val c = chars[i]

            if (escaped) {
                escaped = false
                continue
            }

            if (c == '\\' && inString) {
                escaped = true
                continue
            }

            if (c == '"') {
                inString = !inString
                continue
            }

            if (inString) continue

            when (c) {
                '{' -> depth++
                '}' -> {
                    depth--
                    if (depth == 0) {
                        return String(chars, start, i - start + 1)
                    }
                }
            }
        }

        return null
    }
}
