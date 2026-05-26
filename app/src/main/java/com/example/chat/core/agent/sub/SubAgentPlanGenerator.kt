package com.example.chat.core.agent.sub

import android.util.Log
import com.example.chat.core.agent.infra.AgentLLMCaller
import com.example.chat.core.agent.model.subagent.SubAgentTask
import com.example.chat.core.protocol.ToolDefinition
import com.google.gson.Gson
import com.google.gson.JsonArray
import com.google.gson.JsonObject
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * 子代理计划生成器：调用 LLM 生成结构化执行计划
 * 仅在 maxSteps >= 5 时启用，短任务跳过计划阶段
 */
class SubAgentPlanGenerator(
    private val llmCaller: AgentLLMCaller,
    private val gson: Gson
) {
    companion object {
        private const val TAG = "SubAgentPlanGenerator"
        /** 启用 Plan 模式的最小步数阈值 */
        const val PLAN_MODE_THRESHOLD = 5
    }

    /**
     * 生成初始执行计划
     * @return 计划步骤列表，失败时返回空列表（回退到纯 ReAct）
     */
    suspend fun generatePlan(
        task: SubAgentTask,
        tools: List<ToolDefinition>
    ): List<PlanStep> = withContext(Dispatchers.IO) {
        val systemPrompt = buildPlanSystemPrompt(tools)
        val userPrompt = buildPlanUserPrompt(task)

        val result = llmCaller.call(systemPrompt, userPrompt)
        if (result == null) {
            Log.e(TAG, "计划生成 LLM 调用失败，回退到纯 ReAct")
            return@withContext emptyList()
        }

        val steps = parsePlanOutput(result.content)
        Log.d(TAG, "生成计划: ${steps.size} 步")
        steps
    }

    /**
     * 重新规划：基于当前 WorkingMemory 中的失败记录和已完成步骤，生成新的剩余计划
     */
    suspend fun replan(
        task: SubAgentTask,
        tools: List<ToolDefinition>,
        memory: WorkingMemory
    ): List<PlanStep> = withContext(Dispatchers.IO) {
        val systemPrompt = buildPlanSystemPrompt(tools)
        val userPrompt = buildReplanUserPrompt(task, memory)

        val result = llmCaller.call(systemPrompt, userPrompt)
        if (result == null) {
            Log.e(TAG, "Replan LLM 调用失败")
            return@withContext emptyList()
        }

        val steps = parsePlanOutput(result.content)
        Log.d(TAG, "Replan 生成: ${steps.size} 步")
        steps
    }

    private fun buildPlanSystemPrompt(tools: List<ToolDefinition>): String {
        val sb = StringBuilder()
        sb.appendLine("你是一个任务规划专家。根据任务描述和可用工具，生成一个简洁的执行计划。")
        sb.appendLine()
        sb.appendLine("## 可用工具")
        for (tool in tools) {
            sb.appendLine("- ${tool.function.name}: ${tool.function.description}")
        }
        sb.appendLine()
        sb.appendLine(PLAN_OUTPUT_FORMAT)
        return sb.toString()
    }

    private fun buildPlanUserPrompt(task: SubAgentTask): String {
        return """## 任务
${task.prompt}

请生成执行计划（JSON 数组），每步应是一个原子操作（1~3 次工具调用可完成）。
步骤数控制在 3~6 步。"""
    }

    private fun buildReplanUserPrompt(task: SubAgentTask, memory: WorkingMemory): String {
        val sb = StringBuilder()
        sb.appendLine("## 原始任务")
        sb.appendLine(task.prompt)
        sb.appendLine()
        sb.appendLine("## 已完成的步骤")
        for (step in memory.plan.filter { it.status == PlanStepStatus.COMPLETED }) {
            sb.appendLine("- ${step.description} → ${step.result}")
        }
        sb.appendLine()
        sb.appendLine("## 失败的步骤")
        for (fa in memory.failedAttempts) {
            sb.appendLine("- ${fa.stepId}: ${fa.tool} 失败，原因: ${fa.reason}")
        }
        sb.appendLine()
        sb.appendLine("请基于以上信息，生成剩余步骤的新计划。避免重复已失败的路径。")
        return sb.toString()
    }

    /**
     * 解析 LLM 输出的计划 JSON
     * 支持格式: [{"id":"step_1","description":"...","tools_hint":["tool1"]}]
     */
    private fun parsePlanOutput(content: String): List<PlanStep> {
        try {
            // 提取 JSON 数组
            val jsonStr = extractJsonArray(content) ?: return emptyList()
            val array = gson.fromJson(jsonStr, JsonArray::class.java) ?: return emptyList()

            return array.mapIndexed { index, element ->
                val obj = element.asJsonObject
                PlanStep(
                    id = obj.get("id")?.asString ?: "step_${index + 1}",
                    description = obj.get("description")?.asString ?: "步骤 ${index + 1}",
                    toolsHint = parseToolsHint(obj)
                )
            }
        } catch (e: Exception) {
            Log.w(TAG, "计划解析失败: ${e.message}, content=${content.take(200)}")
            return emptyList()
        }
    }

    private fun parseToolsHint(obj: JsonObject): List<String> {
        val hint = obj.get("tools_hint") ?: return emptyList()
        if (!hint.isJsonArray) return emptyList()
        return hint.asJsonArray.map { it.asString }
    }

    private fun extractJsonArray(content: String): String? {
        // 尝试从 ```json ... ``` 中提取
        val codeBlock = Regex("```json\\s*\\n?(.*?)\\n?```", RegexOption.DOT_MATCHES_ALL)
        codeBlock.find(content)?.let { return it.groupValues[1].trim() }
        // 直接查找 JSON 数组
        val arrayRegex = Regex("\\[.*]", RegexOption.DOT_MATCHES_ALL)
        arrayRegex.find(content)?.let { return it.value.trim() }
        return null
    }

    private val PLAN_OUTPUT_FORMAT = """## 输出格式
输出一个 JSON 数组，每个元素包含：
- id: 步骤标识（如 "step_1"）
- description: 步骤描述（简洁明确）
- tools_hint: 预期使用的工具名列表（仅提示，执行时可调整）

示例：
```json
[
  {"id": "step_1", "description": "启动目标应用", "tools_hint": ["launchApp"]},
  {"id": "step_2", "description": "获取界面并定位目标元素", "tools_hint": ["getUITree"]},
  {"id": "step_3", "description": "点击目标元素", "tools_hint": ["tap"]}
]
```

规则：
1. 每步应是一个原子操作（1~3 次工具调用可完成）
2. 步骤数控制在 3~6 步
3. 步骤描述要具体，不要泛泛而谈"""
}
