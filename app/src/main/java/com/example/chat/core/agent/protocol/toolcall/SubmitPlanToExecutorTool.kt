package com.example.chat.core.agent.protocol.toolcall

import android.util.Log
import com.example.chat.core.agent.protocol.AgentSpec
import com.example.chat.core.agent.protocol.RequestAction
import com.example.chat.core.protocol.FunctionDefinition
import com.example.chat.core.protocol.ToolDefinition
import com.google.gson.Gson
import com.google.gson.JsonObject
import com.google.gson.reflect.TypeToken

/**
 * Planner 涓撶敤宸ュ叿锛氭彁浜や笅涓€姝ヨ鍒掔粰 Executor銆? *
 * 娉ㄦ剰锛氳繖涓伐鍏蜂笉鐩存帴鎵ц浠诲姟锛屽彧鎶婄粨鏋勫寲璁″垝瑙ｇ爜鎴?RequestAction锛岀湡姝ｆ淳鍙戜粛鐢?OrchestratorExecutor 璐熻矗銆? */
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

        return ToolDefinition(
            function = FunctionDefinition(
                name = name,
                description = "提交一个最小下一步计划给 Executor。Planner 只能调用此工具；缺少信息时，若可由现有能力安全获取，应先派发能力补全，不能直接询问用户。",
                parameters = mapOf(
                    "type" to "object",
                    "properties" to mapOf(
                        "action_type" to mapOf(
                            "type" to "string",
                            "enum" to listOf("spawn_agent", "spawn_parallel", "finish", "ask_user"),
                            "description" to "Executor 下一步动作类型。ask_user 只能用于没有可用能力能安全补全缺失信息的情况。"
                        ),
                        "skill_id" to mapOf("type" to "string", "description" to skillIdDesc),
                        "prompt" to mapOf("type" to "string", "description" to "给目标能力的最小自包含任务说明，必须在该能力边界内"),
                        "max_steps" to mapOf("type" to "integer", "description" to "子 Agent 最大步数", "default" to 10),
                        "agents" to mapOf(
                            "type" to "array",
                            "description" to "并行或 DAG 任务列表，仅 action_type=spawn_parallel 时使用；不要过度分配",
                            "items" to mapOf(
                                "type" to "object",
                                "properties" to mapOf(
                                    "id" to mapOf("type" to "string", "description" to "DAG 节点 ID，可选"),
                                    "skill_id" to mapOf("type" to "string", "description" to skillIdDesc),
                                    "prompt" to mapOf("type" to "string", "description" to "给该节点的能力边界内任务说明"),
                                    "max_steps" to mapOf("type" to "integer", "default" to 10),
                                    "depends_on" to mapOf(
                                        "type" to "array",
                                        "items" to mapOf("type" to "string"),
                                        "description" to "依赖的上游节点 ID"
                                    )
                                ),
                                "required" to listOf("skill_id", "prompt")
                            )
                        ),
                        "answer" to mapOf("type" to "string", "description" to "最终回答，仅 action_type=finish 时使用"),
                        "question" to mapOf("type" to "string", "description" to "澄清问题，仅 action_type=ask_user 且无法用现有能力补全缺失信息时使用"),
                        "options" to mapOf("type" to "array", "items" to mapOf("type" to "string")),
                        "context" to mapOf("type" to "string", "description" to "提问用户时的简短上下文"),
                        "confidence" to mapOf("type" to "number", "description" to "0 到 1 的置信度")
                    ),
                    "required" to listOf("action_type")
                )
            )
        )
    }

    override fun decode(argsJson: String): RequestAction {
        val json = gson.fromJson(argsJson, JsonObject::class.java)
        Log.d(TAG, "decode args=${argsJson.take(500)}")
        return when (val actionType = json.get("action_type")?.asString ?: "") {
            "spawn_agent" -> RequestAction.SpawnAgent(
                skillId = json.get("skill_id")?.asString ?: "",
                prompt = json.get("prompt")?.asString ?: "",
                maxSteps = json.get("max_steps")?.asInt ?: 10
            )
            "spawn_parallel" -> RequestAction.SpawnParallel(parseAgents(json))
            "finish" -> RequestAction.Finish(answer = json.get("answer")?.asString ?: "")
            "ask_user" -> RequestAction.AskUser(
                question = json.get("question")?.asString ?: "",
                options = json.getAsJsonArray("options")?.let {
                    gson.fromJson<List<String>>(it, object : TypeToken<List<String>>() {}.type)
                },
                context = json.get("context")?.asString
            )
            else -> throw IllegalArgumentException("Unsupported planner action_type: $actionType")
        }
    }

    private fun parseAgents(json: JsonObject): List<AgentSpec> {
        val agentsArray = json.getAsJsonArray("agents")
            ?: throw IllegalArgumentException("agents is required for spawn_parallel")
        return agentsArray.map { element ->
            val agentObj = element.asJsonObject
            val dependsOn = agentObj.getAsJsonArray("depends_on")?.let {
                gson.fromJson<List<String>>(it, object : TypeToken<List<String>>() {}.type)
            } ?: emptyList()
            AgentSpec(
                id = agentObj.get("id")?.asString,
                skillId = agentObj.get("skill_id")?.asString ?: "",
                prompt = agentObj.get("prompt")?.asString ?: "",
                maxSteps = agentObj.get("max_steps")?.asInt ?: 10,
                dependsOn = dependsOn
            )
        }
    }
}
