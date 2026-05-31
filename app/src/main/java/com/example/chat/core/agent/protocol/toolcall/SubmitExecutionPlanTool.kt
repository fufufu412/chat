package com.example.chat.core.agent.protocol.toolcall

import android.util.Log
import com.example.chat.core.agent.model.action.ExecutionPlan
import com.example.chat.core.agent.model.action.PlannedStep
import com.example.chat.core.agent.model.action.AgentAction
import com.example.chat.core.protocol.FunctionDefinition
import com.example.chat.core.protocol.ToolDefinition
import com.google.gson.Gson
import com.google.gson.JsonObject
import com.google.gson.reflect.TypeToken

/**
 * Planner 专用工具：提交完整的多步执行计划
 *
 * 与 SubmitPlanToExecutorTool 的区别：
 * - 旧工具：每次提交一个 action（单步规划）
 * - 新工具：一次提交多个 steps（批量规划）
 */
class SubmitExecutionPlanTool(
    private val availableSkillIds: List<String> = emptyList(),
    private val gson: Gson = Gson()
) {
    companion object {
        private const val TAG = "SubmitExecutionPlanTool"
    }

    val name: String = "submit_execution_plan"

    fun definition(): ToolDefinition {
        val skillIdDesc = if (availableSkillIds.isNotEmpty()) {
            "可用的 skill_id。可选值：${availableSkillIds.joinToString(", ")}"
        } else {
            "可用的 skill_id"
        }

        return ToolDefinition(
            function = FunctionDefinition(
                name = name,
                description = "提交一个完整的多步执行计划。Planner 必须一次性规划所有步骤，Executor 将按顺序执行。",
                parameters = mapOf(
                    "type" to "object",
                    "properties" to mapOf(
                        "steps" to mapOf(
                            "type" to "array",
                            "description" to "执行步骤列表，按顺序执行",
                            "items" to mapOf(
                                "type" to "object",
                                "properties" to mapOf(
                                    "step_index" to mapOf(
                                        "type" to "integer",
                                        "description" to "步骤索引，从 1 开始。可选，如果不提供则自动按顺序分配"
                                    ),
                                    "action_type" to mapOf(
                                        "type" to "string",
                                        "enum" to listOf("spawn_agent", "spawn_parallel", "finish", "ask_user"),
                                        "description" to "动作类型"
                                    ),
                                    "description" to mapOf(
                                        "type" to "string",
                                        "description" to "该步骤的目的和说明"
                                    ),
                                    "skill_id" to mapOf(
                                        "type" to "string",
                                        "description" to skillIdDesc
                                    ),
                                    "prompt" to mapOf(
                                        "type" to "string",
                                        "description" to "给目标能力的任务说明"
                                    ),
                                    "max_steps" to mapOf(
                                        "type" to "integer",
                                        "description" to "子 Agent 最大步数",
                                        "default" to 10
                                    ),
                                    "agents" to mapOf(
                                        "type" to "array",
                                        "description" to "并行任务列表，仅 action_type=spawn_parallel 时使用",
                                        "items" to mapOf(
                                            "type" to "object",
                                            "properties" to mapOf(
                                                "id" to mapOf("type" to "string"),
                                                "skill_id" to mapOf("type" to "string"),
                                                "prompt" to mapOf("type" to "string"),
                                                "max_steps" to mapOf("type" to "integer", "default" to 10),
                                                "depends_on" to mapOf(
                                                    "type" to "array",
                                                    "items" to mapOf("type" to "string")
                                                )
                                            ),
                                            "required" to listOf("skill_id", "prompt")
                                        )
                                    ),
                                    "answer" to mapOf(
                                        "type" to "string",
                                        "description" to "最终回答，仅 action_type=finish 时使用"
                                    ),
                                    "question" to mapOf(
                                        "type" to "string",
                                        "description" to "澄清问题，仅 action_type=ask_user 时使用"
                                    ),
                                    "options" to mapOf(
                                        "type" to "array",
                                        "items" to mapOf("type" to "string")
                                    ),
                                    "context" to mapOf("type" to "string"),
                                    "expected_outcome" to mapOf(
                                        "type" to "string",
                                        "description" to "该步骤的预期结果"
                                    ),
                                    "depends_on" to mapOf(
                                        "type" to "array",
                                        "items" to mapOf("type" to "integer"),
                                        "description" to "依赖的前置步骤索引列表"
                                    )
                                ),
                                "required" to listOf("action_type", "description")
                            )
                        ),
                        "thought" to mapOf(
                            "type" to "string",
                            "description" to "整体规划思路"
                        ),
                        "confidence" to mapOf(
                            "type" to "number",
                            "description" to "0 到 1 的置信度"
                        )
                    ),
                    "required" to listOf("steps", "thought")
                )
            )
        )
    }

    fun decode(argsJson: String): ExecutionPlan {
        Log.d(TAG, "decode args length=${argsJson.length}")
        Log.d(TAG, "decode args full=${argsJson}")

        val json = try {
            gson.fromJson(argsJson, JsonObject::class.java)
        } catch (e: Exception) {
            Log.e(TAG, "JSON parse failed: ${e.message}")
            Log.e(TAG, "Invalid JSON: ${argsJson}")
            throw IllegalArgumentException("Invalid JSON: ${e.message}", e)
        }

        // 兼容处理：steps 可能是 JsonArray，也可能是 JSON 字符串
        val stepsArray = when (val stepsElement = json.get("steps")) {
            is com.google.gson.JsonArray -> stepsElement
            is com.google.gson.JsonPrimitive -> {
                // LLM 有时会将 steps 作为字符串返回，需要二次解析
                val stepsString = stepsElement.asString
                Log.d(TAG, "steps is string, parsing: ${stepsString.take(100)}...")
                gson.fromJson(stepsString, com.google.gson.JsonArray::class.java)
            }
            null -> throw IllegalArgumentException("steps is required")
            else -> throw IllegalArgumentException("steps must be array or string, got ${stepsElement.javaClass.simpleName}")
        }

        val steps = mutableListOf<PlannedStep>()
        val skippedSteps = mutableListOf<String>()

        stepsArray.forEachIndexed { index, element ->
            try {
                val stepObj = element.asJsonObject
                // 优先使用 LLM 提供的 step_index，如果没有则自动分配（从 1 开始）
                val stepIndex = stepObj.get("step_index")?.asInt ?: (index + 1)
                val actionType = stepObj.get("action_type")?.asString
                    ?: throw IllegalArgumentException("action_type is required in step $stepIndex")
                val description = stepObj.get("description")?.asString
                    ?: throw IllegalArgumentException("description is required in step $stepIndex")

                val action = when (actionType) {
                    "spawn_agent" -> {
                        val prompt = stepObj.get("prompt")?.asString
                        if (prompt.isNullOrBlank()) {
                            throw IllegalArgumentException("prompt is required and cannot be empty for spawn_agent")
                        }
                        AgentAction.SpawnAgent(
                            prompt = prompt,
                            maxSteps = stepObj.get("max_steps")?.asInt ?: 10,
                            skillId = stepObj.get("skill_id")?.asString
                        )
                    }
                    "spawn_parallel" -> {
                        val agentsArray = stepObj.getAsJsonArray("agents")
                            ?: throw IllegalArgumentException("agents is required for spawn_parallel")
                        val agents = agentsArray.map { agentElement ->
                            val agentObj = agentElement.asJsonObject
                            val dependsOn = agentObj.getAsJsonArray("depends_on")?.let {
                                gson.fromJson<List<String>>(it, object : TypeToken<List<String>>() {}.type)
                            } ?: emptyList()
                            AgentAction.SpawnAgent(
                                prompt = agentObj.get("prompt")?.asString ?: "",
                                maxSteps = agentObj.get("max_steps")?.asInt ?: 10,
                                skillId = agentObj.get("skill_id")?.asString,
                                agentId = agentObj.get("id")?.asString,
                                dependsOn = dependsOn
                            )
                        }
                        AgentAction.SpawnParallel(agents)
                    }
                    "finish" -> {
                        val answer = stepObj.get("answer")?.asString
                        if (answer.isNullOrBlank()) {
                            throw IllegalArgumentException("answer is required and cannot be empty for finish")
                        }
                        AgentAction.Finish(answer)
                    }
                    "ask_user" -> AgentAction.AskUser(
                        question = stepObj.get("question")?.asString ?: "",
                        options = stepObj.getAsJsonArray("options")?.let {
                            gson.fromJson<List<String>>(it, object : TypeToken<List<String>>() {}.type)
                        } ?: emptyList(),
                        context = stepObj.get("context")?.asString ?: ""
                    )
                    else -> throw IllegalArgumentException("Unsupported action_type: $actionType")
                }

                val expectedOutcome = stepObj.get("expected_outcome")?.asString
                val dependsOn = stepObj.getAsJsonArray("depends_on")?.let {
                    gson.fromJson<List<Int>>(it, object : TypeToken<List<Int>>() {}.type)
                } ?: emptyList()

                steps.add(PlannedStep(
                    stepIndex = stepIndex,
                    action = action,
                    description = description,
                    expectedOutcome = expectedOutcome,
                    dependsOn = dependsOn
                ))
            } catch (e: Exception) {
                // 容错：单步解码失败不影响其他步骤
                val stepDesc = "step ${index + 1}"
                Log.w(TAG, "Failed to decode $stepDesc: ${e.message}", e)
                skippedSteps.add("$stepDesc (${e.message})")
            }
        }

        if (steps.isEmpty()) {
            Log.e(TAG, "All steps failed to decode, skipped: $skippedSteps")
            throw IllegalArgumentException("All steps failed to decode: ${skippedSteps.joinToString("; ")}")
        }

        if (skippedSteps.isNotEmpty()) {
            Log.w(TAG, "Decoded ${steps.size} steps successfully, skipped ${skippedSteps.size}: $skippedSteps")
        }

        val thought = json.get("thought")?.asString ?: ""
        val confidence = json.get("confidence")?.asFloat

        Log.d(TAG, "decoded plan: ${steps.size} steps, confidence=$confidence, skipped=${skippedSteps.size}")
        return ExecutionPlan(steps, thought, confidence)
    }
}
