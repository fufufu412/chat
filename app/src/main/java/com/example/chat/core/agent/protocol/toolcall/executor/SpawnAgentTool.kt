package com.example.chat.core.agent.protocol.toolcall.executor

import com.example.chat.core.agent.protocol.RequestAction
import com.example.chat.core.agent.protocol.toolcall.ActionDecoder
import com.example.chat.core.agent.protocol.toolcall.OrchestratorTool
import com.example.chat.core.agent.protocol.toolcall.ToolSchema
import com.example.chat.core.protocol.ToolDefinition
import com.google.gson.Gson
import com.google.gson.JsonObject

/**
 * spawn_agent 工具：委派单个子代理执行任务
 *
 * @param availableSkillIds 当前可用的 skill ID 列表，注入到参数描述中
 */
class SpawnAgentTool(
    private val availableSkillIds: List<String> = emptyList(),
    private val gson: Gson = Gson()
) : OrchestratorTool {

    override val name: String = "spawn_agent"

    override fun definition(): ToolDefinition {
        val skillIdDesc = if (availableSkillIds.isNotEmpty()) {
            "子代理使用的技能 ID。可选值: ${availableSkillIds.joinToString(", ")}"
        } else {
            "子代理使用的技能 ID"
        }

        return ToolSchema.tool(name, "委派单个子代理执行任务。子代理将根据指定的技能独立完成任务并返回结果。") {
            string("skill_id", skillIdDesc, required = true)
            string("prompt", "给子代理的详细任务描述，应包含足够的上下文信息", required = true)
            integer("max_steps", "子代理最大执行步数。简单查询=5, 中等操作=10, 设备自动化=20", default = 10)
        }
    }

    override fun decode(argsJson: String): RequestAction.SpawnAgent {
        val json = gson.fromJson(argsJson, JsonObject::class.java)
        return ActionDecoder.decodeSpawnAgent(json)
    }
}
