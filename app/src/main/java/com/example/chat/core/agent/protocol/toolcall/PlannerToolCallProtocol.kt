package com.example.chat.core.agent.protocol.toolcall

import android.util.Log
import com.example.chat.core.agent.model.action.ExecutionPlan
import com.example.chat.core.agent.model.action.DecodeResult
import com.example.chat.core.agent.protocol.AgentProtocol
import com.example.chat.core.agent.protocol.AgentRequest
import com.example.chat.core.agent.protocol.AgentResponse
import com.example.chat.core.agent.protocol.ResultStatus
import com.example.chat.core.agent.protocol.toolcall.planner.FastFinishTool
import com.example.chat.core.agent.protocol.toolcall.planner.SubmitExecutionPlanTool
import com.example.chat.core.protocol.ToolCall
import com.example.chat.core.protocol.ToolDefinition
import com.google.gson.Gson

/** Planner 专用 ToolCall 协议：只暴露 submit_execution_plan（批量规划模式）。 */
class PlannerToolCallProtocol(
    /** 可用的 skill_id 列表（供外部校验使用） */
    val availableSkillIds: List<String> = emptyList(),
    private val gson: Gson = Gson(),
    private val plannerFormatContent: String = ""
) : AgentProtocol {
    companion object {
        private const val TAG = "PlannerToolCallProtocol"
    }

    override val version: String = "planner-toolcall-v2"

    private val submitPlanTool = SubmitExecutionPlanTool(availableSkillIds, gson)
    private val fastFinishTool = FastFinishTool(gson)

    override fun decode(llmOutput: String): AgentRequest? = null

    override fun decodeToolCalls(toolCalls: List<ToolCall>, thought: String?): AgentRequest? {
        // 批量规划模式下不再通过此方法解码，使用 decodeToPlan() 代替
        return null
    }

    override fun formatInstructions(): String = plannerFormatContent.ifBlank {
        "Planner can call either submit_execution_plan (for complex tasks) or fast_finish (for simple chat). Do not write Markdown actions."
    }

    override fun toolDefinitions(): List<ToolDefinition> = listOf(
        submitPlanTool.definition(),
        fastFinishTool.definition()
    )

    override fun encodeResponse(response: AgentResponse): String {
        if (!response.success && response.error != null) return "执行失败: ${response.error}"
        return buildString {
            response.results.forEach { entry ->
                val status = when (entry.status) {
                    ResultStatus.SUCCESS -> "成功"
                    ResultStatus.FAILED -> "失败"
                    ResultStatus.TIMEOUT -> "超时"
                }
                appendLine("[$status] ${entry.summary}")
            }
        }.trimEnd()
    }

    override fun promptContribution(): String = ""

    override fun formatOutputSection(maxSteps: Int): String = ""

    override fun decodeToResult(toolCalls: List<ToolCall>?, content: String): DecodeResult? {
        // 批量规划模式下不再通过此方法解码，使用 decodeToPlan() 代替
        return null
    }

    /**
     * 解码为 ExecutionPlan（批量规划模式）
     * 支持两种工具：
     * 1. submit_execution_plan - 复杂任务的完整执行计划
     * 2. fast_finish - 简单聊天问题的快速回答
     *
     * @param userMessage 用户的原始消息（保留参数兼容性，当前未使用）
     */
    fun decodeToPlan(toolCalls: List<ToolCall>?, content: String, userMessage: String = ""): ExecutionPlan? {
        // LLM 没有调用任何工具：不再降级为 fast_finish，而是返回 null 触发重试。
        // 之前的降级逻辑会让 LLM 的不合规行为（纯文本回复）被纵容，
        // 现在改为强制要求 LLM 必须调用工具（fast_finish 或 submit_execution_plan）。
        if (toolCalls.isNullOrEmpty()) {
            Log.w(TAG, "decodeToPlan: LLM 未调用任何工具，返回 null 触发重试。content=${content.take(200)}")
            return null
        }
        val toolCall = toolCalls.first()
        Log.d(TAG, "decodeToPlan name=${toolCall.function.name}")
        Log.d(TAG, "decodeToPlan args length=${toolCall.function.arguments.length}")

        return try {
            when (toolCall.function.name) {
                submitPlanTool.name -> {
                    submitPlanTool.decode(toolCall.function.arguments)
                }
                fastFinishTool.name -> {
                    // 解码 fast_finish，转换为单步 Finish 的 ExecutionPlan
                    // 使用调用方传入的 userMessage（真实用户消息），而非 LLM 填写的 question 参数
                    // 原因：LLM 在重试场景下可能填写错误的 question（如历史消息），
                    // 而 userMessage 由 OrchestratorPlanner 从 input.userMessage 传入，始终正确
                    val fastFinish = fastFinishTool.decode(toolCall.function.arguments)
                    val effectiveQuestion = userMessage.ifBlank { fastFinish.question }
                    if (fastFinish.question != effectiveQuestion) {
                        Log.w(TAG, "Fast finish: LLM question 与真实用户消息不一致，已修正 " +
                            "llmQuestion=${fastFinish.question.take(60)} → effectiveQuestion=${effectiveQuestion.take(60)}")
                    }
                    Log.d(TAG, "Fast finish: question=${effectiveQuestion.take(100)}")
                    // 使用前缀标记，让润色器识别这是 fastFinish 场景
                    val questionWithPrefix = "【question】：${effectiveQuestion}"
                    ExecutionPlan(
                        steps = listOf(
                            com.example.chat.core.agent.model.action.PlannedStep(
                                stepIndex = 1,
                                action = com.example.chat.core.agent.model.action.AgentAction.Finish(questionWithPrefix),
                                description = "快速回答简单聊天问题",
                                expectedOutcome = "直接返回答案给用户"
                            )
                        ),
                        thought = effectiveQuestion,
                        confidence = 1.0f,
                        isFastPath = true  // 标记为快速路径
                    )
                }
                else -> {
                    Log.w(TAG, "Unexpected planner tool: ${toolCall.function.name}")
                    null
                }
            }
        } catch (e: Exception) {
            Log.e(TAG, "Failed to decode execution plan: ${e.message}", e)
            Log.e(TAG, "Exception type: ${e.javaClass.simpleName}")
            Log.e(TAG, "Stack trace:", e)
            null
        }
    }
}
