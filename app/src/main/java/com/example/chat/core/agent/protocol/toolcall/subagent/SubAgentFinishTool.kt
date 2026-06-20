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

    override fun definition() = ToolSchema.tool(name, "任务完成，返回最终结果。当任务目标已达成时调用此工具。answer 必须包含完整的任务结果（如关键数据、摘要、结论），不要只写简短描述。所有结果信息直接写在 answer 中。answer 直接写事实/数据本身，不要写「任务完成 / 已为你 / 已完成 / 查询结果如下 / 以下是」等汇报式开头或元叙述。") {
        subAgentFinishParams()
    }

    override fun decode(argsJson: String): SubAgentAction.Finish {
        val json = gson.fromJson(argsJson, JsonObject::class.java)
        return ActionDecoder.decodeSubAgentFinish(json)
    }
}
