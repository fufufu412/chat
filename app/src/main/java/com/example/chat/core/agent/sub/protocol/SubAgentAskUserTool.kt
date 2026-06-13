package com.example.chat.core.agent.sub.protocol

import com.example.chat.core.agent.sub.model.SubAgentAction
import com.example.chat.core.protocol.FunctionDefinition
import com.example.chat.core.protocol.ToolDefinition
import com.google.gson.Gson
import com.google.gson.JsonObject
import com.google.gson.reflect.TypeToken

/**
 * SubAgent ask_user 元工具：向用户提问获取信息
 *
 * 子 Agent 在需要用户确认或获取无法自动获取的信息时使用。
 * 调用后会挂起等待用户回复，回复内容作为工具结果返回给子 Agent。
 */
class SubAgentAskUserTool(
    private val gson: Gson = Gson()
) : SubAgentTool {

    override val name: String = "ask_user"

    override fun definition(): ToolDefinition {
        return ToolDefinition(
            function = FunctionDefinition(
                name = name,
                description = "向用户提问以获取更多信息或确认。在所有可用工具都无法获取所需信息时，或者执行一个工具是遇到了多个可能的参数时可以进行使用。调用后会暂停执行等待用户回复。",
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
                            "description" to "可选的选项列表"
                        ),
                        "context" to mapOf(
                            "type" to "string",
                            "description" to "提问的背景说明"
                        )
                    ),
                    "required" to listOf("question")
                )
            )
        )
    }

    override fun decode(argsJson: String): SubAgentAction.AskUser {
        val json = gson.fromJson(argsJson, JsonObject::class.java)
        val optionsArray = json.getAsJsonArray("options")
        val options = if (optionsArray != null) {
            gson.fromJson<List<String>>(optionsArray, object : TypeToken<List<String>>() {}.type)
        } else {
            emptyList()
        }

        return SubAgentAction.AskUser(
            question = json.get("question")?.asString ?: "",
            options = options,
            context = json.get("context")?.asString ?: ""
        )
    }
}
