package com.example.chat.core.agent.protocol.toolcall.subagent

import com.example.chat.core.agent.protocol.toolcall.ActionDecoder
import com.example.chat.core.agent.protocol.toolcall.ToolSchema
import com.example.chat.core.agent.protocol.toolcall.subAgentFinishParams
import com.example.chat.core.agent.sub.model.SubAgentAction
import com.google.gson.Gson
import com.google.gson.JsonObject

/**
 * SubAgent finish 元工具：任务完成，返回最终答案
 */
class SubAgentFinishTool(
    private val gson: Gson = Gson()
) : SubAgentTool {

    override val name: String = "finish"

    override fun definition() = ToolSchema.tool(name, "任务完成，返回最终结果。当任务目标已达成时调用此工具。answer 只写 1–3 句关键结论（如核心数值、最终状态），不要把工具返回的原始数据再用自然语言重述一遍——完整数据系统会自动从工具结果中保留。answer 直接写事实，不要写「任务完成 / 已为你 / 已完成 / 查询结果如下 / 以下是」等汇报式开头或元叙述。") {
        subAgentFinishParams()
    }

    override fun decode(argsJson: String): SubAgentAction.Finish {
        val json = gson.fromJson(argsJson, JsonObject::class.java)
        return ActionDecoder.decodeSubAgentFinish(json)
    }
}
