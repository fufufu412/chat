package com.example.chat.core.agent.protocol.toolcall

import com.example.chat.core.agent.protocol.RequestAction
import com.example.chat.core.protocol.FunctionDefinition
import com.example.chat.core.protocol.ToolDefinition
import com.google.gson.Gson
import com.google.gson.JsonObject
import com.google.gson.reflect.TypeToken

/**
 * ask_user 工具：向用户提问获取更多信息
 *
 * 严格限制：仅在所有可用技能都无法获取所需信息时才使用
 */
class AskUserTool(
    private val gson: Gson = Gson()
) : OrchestratorTool {

    override val name: String = "ask_user"

    override fun definition(): ToolDefinition {
        return ToolDefinition(
            function = FunctionDefinition(
                name = name,
                description = "向用户提问以获取更多信息或确认。仅在所有可用技能都无法获取所需信息时才使用此工具（例如：如果有位置获取能力，不要问用户在哪个城市，而应该用 spawn_agent 委派获取）。这是最后手段。",
                parameters = mapOf(
                    "type" to "object",
                    "properties" to mapOf(
                        "question" to mapOf(
                            "type" to "string",
                            "description" to "向用户提出的问题"
                        ),
                        "options" to mapOf(
                            "type" to "array",
                            "items" to mapOf("type" to "string"),
                            "description" to "可选的选项列表（可选）"
                        ),
                        "context" to mapOf(
                            "type" to "string",
                            "description" to "提问的背景说明（可选）"
                        )
                    ),
                    "required" to listOf("question")
                )
            )
        )
    }

    override fun decode(argsJson: String): RequestAction.AskUser {
        val json = gson.fromJson(argsJson, JsonObject::class.java)
        val optionsArray = json.getAsJsonArray("options")
        val options = if (optionsArray != null) {
            gson.fromJson<List<String>>(optionsArray, object : TypeToken<List<String>>() {}.type)
        } else {
            null
        }

        return RequestAction.AskUser(
            question = json.get("question")?.asString ?: "",
            options = options,
            context = json.get("context")?.asString
        )
    }
}
