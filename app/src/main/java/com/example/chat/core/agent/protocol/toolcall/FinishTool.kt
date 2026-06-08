package com.example.chat.core.agent.protocol.toolcall

import com.example.chat.core.agent.protocol.RequestAction
import com.example.chat.core.protocol.FunctionDefinition
import com.example.chat.core.protocol.ToolDefinition
import com.google.gson.Gson
import com.google.gson.JsonObject

/**
 * finish 工具：任务完成，返回最终答案给用户
 */
class FinishTool(
    private val gson: Gson = Gson()
) : OrchestratorTool {

    override val name: String = "finish"

    override fun definition(): ToolDefinition {
        return ToolDefinition(
            function = FunctionDefinition(
                name = name,
                description = "任务完成，返回最终答案给用户。当所有子任务完成且可以回答用户时调用。",
                parameters = mapOf(
                    "type" to "object",
                    "properties" to mapOf(
                        "answer" to mapOf(
                            "type" to "string",
                            "description" to "返回给用户的最终答案"
                        ),
                        "question" to mapOf(
                            "type" to "string",
                            "description" to "用户的原始问题，用于上下文理解"
                        )
                    ),
                    "required" to listOf("answer")
                )
            )
        )
    }

    override fun decode(argsJson: String): RequestAction.Finish {
        val json = gson.fromJson(argsJson, JsonObject::class.java)
        return RequestAction.Finish(
            answer = json.get("answer")?.asString ?: "",
            question = json.get("question")?.asString
        )
    }
}
