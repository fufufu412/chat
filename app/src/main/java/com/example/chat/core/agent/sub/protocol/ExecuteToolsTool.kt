package com.example.chat.core.agent.sub.protocol

import com.example.chat.core.agent.sub.model.SubAgentAction
import com.example.chat.core.agent.sub.model.ToolCallNode
import com.example.chat.core.protocol.FunctionDefinition
import com.example.chat.core.protocol.ToolDefinition
import com.google.gson.Gson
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
        val toolsArray = json.getAsJsonArray("tools")
            ?: throw IllegalArgumentException("execute_tools: tools 字段缺失")

        val nodes = toolsArray.map { element ->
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
                id = obj.get("id")?.asString ?: "node_${toolsArray.indexOf(element)}",
                tool = obj.get("tool")?.asString ?: "",
                args = args,
                dependsOn = dependsOn
            )
        }

        return SubAgentAction.ExecuteDAG(nodes = nodes)
    }
}
