package com.example.chat.core.agent.protocol.toolcall.executor

import android.util.Log
import com.example.chat.core.agent.protocol.RequestAction
import com.example.chat.core.agent.protocol.toolcall.ActionDecoder
import com.example.chat.core.agent.protocol.toolcall.OrchestratorTool
import com.example.chat.core.agent.protocol.toolcall.ToolSchema
import com.example.chat.core.agent.protocol.toolcall.agentItem
import com.example.chat.core.agent.protocol.toolcall.askUserParams
import com.example.chat.core.protocol.ToolDefinition
import com.google.gson.Gson
import com.google.gson.JsonObject

/**
 * Planner 专用工具：提交下一步计划给 Executor。
 *
 * 注意：这个工具不直接执行任务，只把结构化计划解码为 RequestAction，真正派发由 OrchestratorExecutor 负责。
 */
class SubmitPlanToExecutorTool(
    private val availableSkillIds: List<String> = emptyList(),
    private val gson: Gson = Gson()
) : OrchestratorTool {
    companion object {
        private const val TAG = "SubmitPlanTool"
    }

    override val name: String = "submit_plan_to_executor"

    override fun definition(): ToolDefinition {
        val skillIdDesc = if (availableSkillIds.isNotEmpty()) {
            "Executor 可派发的 skill_id。可选值：${availableSkillIds.joinToString(", ")}"
        } else {
            "Executor 可派发的 skill_id"
        }

        return ToolSchema.tool(name, "提交一个最小下一步计划给 Executor。Planner 只能调用此工具；缺少信息时，若可由现有能力安全获取，应先派发能力补全，不能直接询问用户。") {
            enum("action_type", listOf("spawn_agent", "spawn_parallel", "finish", "ask_user"), "Executor 下一步动作类型。ask_user 只能用于没有可用能力能安全补全缺失信息的情况。", required = true)
            string("skill_id", skillIdDesc)
            string("prompt", "给目标能力的最小自包含任务说明，必须在该能力边界内")
            integer("max_steps", "子 Agent 最大步数", default = 10)
            array("agents", "并行或 DAG 任务列表，仅 action_type=spawn_parallel 时使用；不要过度分配") {
                agentItem(skillIdDesc)
            }
            string("answer", "最终回答，仅 action_type=finish 时使用")
            askUserParams()
            number("confidence", "0 到 1 的置信度")
        }
    }

    override fun decode(argsJson: String): RequestAction {
        val json = gson.fromJson(argsJson, JsonObject::class.java)
        Log.d(TAG, "decode args length=${argsJson.length}")
        return ActionDecoder.decodeByActionType(json, gson)
    }
}
