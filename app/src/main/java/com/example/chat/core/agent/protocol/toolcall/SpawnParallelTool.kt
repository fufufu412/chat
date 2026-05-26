package com.example.chat.core.agent.protocol.toolcall

import com.example.chat.core.agent.protocol.AgentSpec
import com.example.chat.core.agent.protocol.RequestAction
import com.example.chat.core.protocol.FunctionDefinition
import com.example.chat.core.protocol.ToolDefinition
import com.google.gson.Gson
import com.google.gson.JsonObject
import com.google.gson.reflect.TypeToken

/**
 * spawn_parallel 工具：并行委派多个子代理执行任务
 *
 * 支持 DAG 依赖关系：通过 id 和 depends_on 声明执行顺序
 */
class SpawnParallelTool(
    private val gson: Gson = Gson()
) : OrchestratorTool {

    override val name: String = "spawn_parallel"

    override fun definition(): ToolDefinition {
        return ToolDefinition(
            function = FunctionDefinition(
                name = name,
                description = "并行委派多个子代理执行任务。支持 DAG 依赖关系：通过 id 和 depends_on 声明执行顺序。",
                parameters = mapOf(
                    "type" to "object",
                    "properties" to mapOf(
                        "agents" to mapOf(
                            "type" to "array",
                            "description" to "子代理列表",
                            "items" to mapOf(
                                "type" to "object",
                                "properties" to mapOf(
                                    "id" to mapOf(
                                        "type" to "string",
                                        "description" to "节点 ID，用于其他节点声明依赖（可选）"
                                    ),
                                    "skill_id" to mapOf(
                                        "type" to "string",
                                        "description" to "子代理使用的技能 ID"
                                    ),
                                    "prompt" to mapOf(
                                        "type" to "string",
                                        "description" to "给子代理的任务描述"
                                    ),
                                    "max_steps" to mapOf(
                                        "type" to "integer",
                                        "description" to "最大执行步数。简单查询=5, 中等操作=10, 设备自动化=20",
                                        "default" to 10
                                    ),
                                    "depends_on" to mapOf(
                                        "type" to "array",
                                        "items" to mapOf("type" to "string"),
                                        "description" to "依赖的前置节点 ID 列表，前置节点完成后结果注入到本节点 prompt"
                                    )
                                ),
                                "required" to listOf("skill_id", "prompt")
                            )
                        )
                    ),
                    "required" to listOf("agents")
                )
            )
        )
    }

    override fun decode(argsJson: String): RequestAction.SpawnParallel {
        val json = gson.fromJson(argsJson, JsonObject::class.java)
        val agentsArray = json.getAsJsonArray("agents")
            ?: throw IllegalArgumentException("agents 字段缺失")

        val agents = agentsArray.map { element ->
            val agentObj = element.asJsonObject
            val dependsOnArray = agentObj.getAsJsonArray("depends_on")
            val dependsOn = if (dependsOnArray != null) {
                gson.fromJson<List<String>>(dependsOnArray, object : TypeToken<List<String>>() {}.type)
            } else {
                emptyList()
            }

            AgentSpec(
                id = agentObj.get("id")?.asString,
                skillId = agentObj.get("skill_id")?.asString ?: "",
                prompt = agentObj.get("prompt")?.asString ?: "",
                maxSteps = agentObj.get("max_steps")?.asInt ?: 10,
                dependsOn = dependsOn
            )
        }

        return RequestAction.SpawnParallel(agents = agents)
    }
}
