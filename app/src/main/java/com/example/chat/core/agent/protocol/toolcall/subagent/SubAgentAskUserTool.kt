package com.example.chat.core.agent.protocol.toolcall.subagent

import com.example.chat.core.agent.protocol.toolcall.ActionDecoder
import com.example.chat.core.agent.protocol.toolcall.ToolSchema
import com.example.chat.core.agent.protocol.toolcall.askUserParams
import com.example.chat.core.agent.sub.model.SubAgentAction
import com.google.gson.Gson
import com.google.gson.JsonObject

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

    override fun definition() = ToolSchema.tool(name, "向用户提问以获取更多信息或确认。在所有可用工具都无法获取所需信息时，或者执行一个工具是遇到了多个可能的参数时可以进行使用。调用后会暂停执行等待用户回复。") {
        askUserParams()
    }

    override fun decode(argsJson: String): SubAgentAction.AskUser {
        val json = gson.fromJson(argsJson, JsonObject::class.java)
        return ActionDecoder.decodeSubAgentAskUser(json)
    }
}
