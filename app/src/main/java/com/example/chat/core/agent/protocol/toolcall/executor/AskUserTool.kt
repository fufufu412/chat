package com.example.chat.core.agent.protocol.toolcall.executor

import com.example.chat.core.agent.protocol.RequestAction
import com.example.chat.core.agent.protocol.toolcall.ActionDecoder
import com.example.chat.core.agent.protocol.toolcall.OrchestratorTool
import com.example.chat.core.agent.protocol.toolcall.ToolSchema
import com.example.chat.core.agent.protocol.toolcall.askUserParams
import com.google.gson.Gson
import com.google.gson.JsonObject

/**
 * ask_user 工具：向用户提问获取更多信息
 *
 * 严格限制：仅在所有可用技能都无法获取所需信息时才使用
 */
class AskUserTool(
    private val gson: Gson = Gson()
) : OrchestratorTool {

    override val name: String = "ask_user"

    override fun definition() = ToolSchema.tool(name, "向用户提问以获取更多信息或确认。仅在所有可用技能都无法获取所需信息时才使用此工具（例如：如果有位置获取能力，不要问用户在哪个城市，而应该用 spawn_agent 委派获取）。这是最后手段。") {
        askUserParams()
    }

    override fun decode(argsJson: String): RequestAction.AskUser {
        val json = gson.fromJson(argsJson, JsonObject::class.java)
        return ActionDecoder.decodeAskUser(json)
    }
}
