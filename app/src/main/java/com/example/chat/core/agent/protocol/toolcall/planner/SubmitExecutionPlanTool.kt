package com.example.chat.core.agent.protocol.toolcall.planner

import android.util.Log
import com.example.chat.core.agent.model.action.ExecutionPlan
import com.example.chat.core.agent.model.action.PlannedStep
import com.example.chat.core.agent.model.action.AgentAction
import com.example.chat.core.agent.protocol.toolcall.ActionDecoder
import com.example.chat.core.agent.protocol.toolcall.ActionDecoder.AgentActionFields
import com.example.chat.core.agent.protocol.toolcall.JsonExt.getFloat
import com.example.chat.core.agent.protocol.toolcall.JsonExt.getJsonArray
import com.example.chat.core.agent.protocol.toolcall.JsonExt.getString
import com.example.chat.core.agent.protocol.toolcall.JsonExt.getStringOrNull
import com.example.chat.core.agent.protocol.toolcall.ToolSchema
import com.example.chat.core.agent.protocol.toolcall.askUserParams
import com.example.chat.core.protocol.ToolDefinition
import com.google.gson.Gson
import com.google.gson.JsonArray
import com.google.gson.JsonObject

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

        /**
         * 解析 step_index 字段，兼容 LLM 偶发输出成数组的情况（如 [1, 1]）。
         *
         * 解析顺序：
         * 1. 字段缺失或为 null → 返回 fallback
         * 2. 字段是数字 → 返回数字
         * 3. 字段是数组 → 取第一个数字元素，否则 fallback
         * 4. 其它情况 → 返回 fallback
         */
        private fun parseStepIndex(stepObj: JsonObject, fallback: Int): Int {
            val element = stepObj.get("step_index") ?: return fallback
            if (element.isJsonNull) return fallback
            return when {
                element.isJsonPrimitive && element.asJsonPrimitive.isNumber -> element.asInt
                element.isJsonArray -> {
                    val arr = element.asJsonArray
                    val first = if (arr.size() >= 1) arr[0] else null
                    if (first != null && first.isJsonPrimitive && first.asJsonPrimitive.isNumber) {
                        first.asInt
                    } else {
                        fallback
                    }
                }
                else -> fallback
            }
        }
    }

    val name: String = "submit_execution_plan"

    fun definition(): ToolDefinition {
        val skillIdDesc = if (availableSkillIds.isNotEmpty()) {
            "可用的 skill_id。可选值：${availableSkillIds.joinToString(", ")}"
        } else {
            "可用的 skill_id"
        }

        return ToolSchema.tool(
            name,
            "提交一份完整的多步执行计划，一次调用包含所有步骤。steps 数组内每一项是一个步骤，通过 action_type 区分步骤类型；一个步骤只填与其类型匹配的字段，其它字段省略。"
        ) {
            array("steps", "执行步骤列表", required = true) {
                integer("step_index", "步骤索引，从 1 开始。可省略，省略时按数组顺序自动分配")
                enum("action_type", listOf("spawn_agent", "finish", "ask_user"), "动作类型", required = true)
                string("description", "该步骤的目的说明", required = true)
                string("skill_id", skillIdDesc)
                string("prompt", "给目标能力的任务说明，仅 action_type=spawn_agent 时使用")
                string("answer", "最终回答，仅 action_type=finish 时使用")
                askUserParams()
                string("expected_outcome", "该步骤的预期结果")
                array("depends_on", "依赖的前置步骤索引列表（整数）；无依赖留空数组或省略", itemsType = "integer")
            }
            string("thought", "整体规划思路")
            number("confidence", "0 到 1 的置信度")
        }
    }

    fun decode(argsJson: String): ExecutionPlan {
        Log.d(TAG, "decode args length=${argsJson.length}")

        val json = try {
            gson.fromJson(argsJson, JsonObject::class.java)
        } catch (e: Exception) {
            Log.e(TAG, "JSON parse failed: ${e.message}")
            Log.e(TAG, "Invalid JSON: ${argsJson}")
            throw IllegalArgumentException("Invalid JSON: ${e.message}", e)
        }

        // 兼容处理：steps 可能是 JsonArray，也可能是 JSON 字符串
        val stepsArray = when (val stepsElement = json.get("steps")) {
            is JsonArray -> stepsElement
            is com.google.gson.JsonPrimitive -> {
                // LLM 有时会将 steps 作为字符串返回，需要二次解析
                val stepsString = stepsElement.asString
                Log.d(TAG, "steps is string, parsing: ${stepsString.take(100)}...")
                gson.fromJson(stepsString, JsonArray::class.java)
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
                // 容错：部分模型会把 step_index 输出成数组（如 [1, 1]），此时取首元素
                val stepIndex = parseStepIndex(stepObj, fallback = index + 1)
                val actionType = stepObj.getStringOrNull("action_type")
                    ?: throw IllegalArgumentException("action_type is required in step $stepIndex")
                val description = stepObj.getStringOrNull("description")
                    ?: throw IllegalArgumentException("description is required in step $stepIndex")

                val actionFields = ActionDecoder.decodeAgentActionFields(stepObj, actionType, gson)
                val action = when (actionFields) {
                    is AgentActionFields.SpawnAgent -> AgentAction.SpawnAgent(
                        prompt = actionFields.prompt,
                        skillId = actionFields.skillId
                    )
                    is AgentActionFields.SpawnParallel -> {
                        val agents = actionFields.agents.map { item ->
                            AgentAction.SpawnAgent(
                                prompt = item.prompt,
                                skillId = item.skillId,
                                agentId = item.id,
                                dependsOn = item.dependsOn
                            )
                        }
                        AgentAction.SpawnParallel(agents)
                    }
                    is AgentActionFields.Finish -> AgentAction.Finish(actionFields.answer)
                    is AgentActionFields.AskUser -> AgentAction.AskUser(
                        question = actionFields.question,
                        options = actionFields.options,
                        context = actionFields.context
                    )
                }

                val expectedOutcome = stepObj.getStringOrNull("expected_outcome")
                val dependsOn = stepObj.getJsonArray("depends_on")?.let { arr ->
                    arr.mapNotNull { elem ->
                        when {
                            // 正常情况：整数 [1]
                            elem.isJsonPrimitive && elem.asJsonPrimitive.isNumber -> elem.asInt
                            // 容错：LLM 偶发输出嵌套数组 [[1]] 或 [[]]，取首元素
                            elem.isJsonArray -> {
                                val sub = elem.asJsonArray
                                if (sub.size() >= 1 && sub[0].isJsonPrimitive && sub[0].asJsonPrimitive.isNumber) {
                                    sub[0].asInt
                                } else {
                                    null // 空数组或非数字 → 跳过
                                }
                            }
                            else -> null
                        }
                    }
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

        val thought = json.getString("thought")
        val confidence = json.getFloat("confidence")

        Log.d(TAG, "decoded plan: ${steps.size} steps, confidence=$confidence, skipped=${skippedSteps.size}")
        return ExecutionPlan(steps, thought, confidence)
    }
}
