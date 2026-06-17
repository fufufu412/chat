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

    override fun definition() = ToolSchema.tool(name, "向用户提问以获取更多信息或确认。**这是最后手段**——仅在所有可用工具（包括 searchApp、launchApp、captureScreen、analyzeImage、getUITree、getCurrentPageInfo 等感知类工具）都无法获取所需信息时才使用。参数有多个合理选项时自己选择最合理的一个继续执行，禁止把不确定性抛给用户。调用后会暂停执行等待用户回复，**注意：用户消息中已隐含的偏好（如「帮我点外卖」「搜索一下」）不要重复询问**。") {
        askUserParams()
    }

    override fun decode(argsJson: String): SubAgentAction.AskUser {
        val json = gson.fromJson(argsJson, JsonObject::class.java)
        return ActionDecoder.decodeSubAgentAskUser(json)
    }
}
