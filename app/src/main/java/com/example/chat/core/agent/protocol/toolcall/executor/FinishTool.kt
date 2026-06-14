package com.example.chat.core.agent.protocol.toolcall.executor

import com.example.chat.core.agent.protocol.RequestAction
import com.example.chat.core.agent.protocol.toolcall.ActionDecoder
import com.example.chat.core.agent.protocol.toolcall.OrchestratorTool
import com.example.chat.core.agent.protocol.toolcall.ToolSchema
import com.example.chat.core.agent.protocol.toolcall.orchestratorFinishParams
import com.google.gson.Gson
import com.google.gson.JsonObject

/**
 * finish 工具：任务完成，返回最终答案给用户
 */
class FinishTool(
    private val gson: Gson = Gson()
) : OrchestratorTool {

    override val name: String = "finish"

    override fun definition() = ToolSchema.tool(name, "任务完成，返回最终答案给用户。当所有子任务完成且可以回答用户时调用。") {
        orchestratorFinishParams()
    }

    override fun decode(argsJson: String): RequestAction.Finish {
        val json = gson.fromJson(argsJson, JsonObject::class.java)
        return ActionDecoder.decodeFinish(json)
    }
}
