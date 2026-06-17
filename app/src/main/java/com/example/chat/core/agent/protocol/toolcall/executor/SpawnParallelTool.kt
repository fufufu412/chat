package com.example.chat.core.agent.protocol.toolcall.executor

import com.example.chat.core.agent.protocol.RequestAction
import com.example.chat.core.agent.protocol.toolcall.ActionDecoder
import com.example.chat.core.agent.protocol.toolcall.OrchestratorTool
import com.example.chat.core.agent.protocol.toolcall.ToolSchema
import com.example.chat.core.agent.protocol.toolcall.agentItem
import com.google.gson.Gson
import com.google.gson.JsonObject

/**
 * spawn_parallel 工具：并行委派多个子代理执行任务
 *
 * 支持 DAG 依赖关系：通过 id 和 depends_on 声明执行顺序
 */
class SpawnParallelTool(
    private val gson: Gson = Gson()
) : OrchestratorTool {

    override val name: String = "spawn_parallel"

    override fun definition() = ToolSchema.tool(name, "并行委派多个子代理执行任务。支持 DAG 依赖关系：通过 id 和 depends_on 声明执行顺序。") {
        array("agents", "子代理列表", required = true) {
            agentItem()
        }
    }

    override fun decode(argsJson: String): RequestAction.SpawnParallel {
        val json = gson.fromJson(argsJson, JsonObject::class.java)
        return ActionDecoder.decodeSpawnParallel(json, gson)
    }
}
