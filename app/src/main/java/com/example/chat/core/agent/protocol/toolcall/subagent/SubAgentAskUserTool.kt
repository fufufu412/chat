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

    override fun definition() = ToolSchema.tool(name, "向用户提问以获取关键参数或确认。**何时该用**：关键参数（影响结果方向、不可逆、涉及金额/账户/收件人/具体目标对象/文件等）有多个合理选项，且无法从用户消息或工具结果推断时，应当让用户决策。**何时不该用**：装饰性 / 可替代参数（歌曲、搜索词、配色、排序等）自己选最合理的一个；用户消息中已隐含的偏好（如「帮我点外卖」「搜索一下」）不要重复询问；遇到权限弹窗优先用 captureScreen+analyzeImage 或 getUITree 识别后自行处理；ask_user 不是用来汇报成功结果的——任务完成走 finish。调用后会暂停执行等待用户回复。") {
        askUserParams()
    }

    override fun decode(argsJson: String): SubAgentAction.AskUser {
        val json = gson.fromJson(argsJson, JsonObject::class.java)
        return ActionDecoder.decodeSubAgentAskUser(json)
    }
}
