package com.example.chat.core.agent.sub.protocol

import com.example.chat.core.agent.sub.model.SubAgentAction
import com.example.chat.core.protocol.FunctionDefinition
import com.example.chat.core.protocol.ToolDefinition
import com.google.gson.Gson
import com.google.gson.JsonObject

/**
 * SubAgent finish 元工具：任务完成，返回最终答案
 */
class SubAgentFinishTool(
    private val gson: Gson = Gson()
) : SubAgentTool {

    override val name: String = "finish"

    override fun definition(): ToolDefinition {
        return ToolDefinition(
            function = FunctionDefinition(
                name = name,
                description = "任务完成，返回最终结果。当任务目标已达成时调用此工具，answer 中包含关键结果数据。",
                parameters = mapOf(
                    "type" to "object",
                    "properties" to mapOf(
                        "answer" to mapOf(
                            "type" to "string",
                            "description" to "任务执行结果的完整描述"
                        )
                    ),
                    "required" to listOf("answer")
                )
            )
        )
    }

    override fun decode(argsJson: String): SubAgentAction.Finish {
        val json = gson.fromJson(argsJson, JsonObject::class.java)
        return SubAgentAction.Finish(
            answer = json.get("answer")?.asString ?: ""
        )
    }
}
