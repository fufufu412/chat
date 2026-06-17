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
     * @param userMessage 用户的原始消息，用于 LLM 未调用工具时的降级路径
     */
    fun decodeToPlan(toolCalls: List<ToolCall>?, content: String, userMessage: String = ""): ExecutionPlan? {
        // 降级：LLM 没有调用任何工具但 content 非空（常见于简单聊天场景，
        // 模型理解了 fast_finish 语义但选择了直接文本回复）。
        // 正确做法：丢弃 LLM 的直接文本回复，使用用户的原始问题传给润色器重新生成，
        // 而不是把 LLM 的回答当作"用户问题"（会导致润色器回答跑偏）
        if (toolCalls.isNullOrEmpty()) {
            if (content.isNotBlank()) {
                Log.w(TAG, "decodeToPlan: no toolCalls but content is non-blank, falling back to userMessage")
                val fallbackQuestion = userMessage.takeIf { it.isNotBlank() } ?: content.take(500)
                val questionWithPrefix = "【question】：${fallbackQuestion}"
                return ExecutionPlan(
                    steps = listOf(
                        com.example.chat.core.agent.model.action.PlannedStep(
                            stepIndex = 1,
                            action = com.example.chat.core.agent.model.action.AgentAction.Finish(questionWithPrefix),
                            description = "LLM未调用工具，降级为fast_finish",
                            expectedOutcome = "直接返回答案给用户"
                        )
                    ),
                    thought = "LLM直接文本回复（未调用fast_finish工具），使用用户原始问题",
                    confidence = 0.5f,
                    isFastPath = true
                )
            }
            Log.w(TAG, "decodeToPlan: toolCalls is null or empty, content is blank")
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
                    // 只传递原始问题，让润色器根据问题生成回答
                    val fastFinish = fastFinishTool.decode(toolCall.function.arguments)
                    Log.d(TAG, "Fast finish: question=${fastFinish.question.take(100)}")
                    // 使用前缀标记，让润色器识别这是 fastFinish 场景
                    val questionWithPrefix = "【question】：${fastFinish.question}"
                    ExecutionPlan(
                        steps = listOf(
                            com.example.chat.core.agent.model.action.PlannedStep(
                                stepIndex = 1,
                                action = com.example.chat.core.agent.model.action.AgentAction.Finish(questionWithPrefix),
                                description = "快速回答简单聊天问题",
                                expectedOutcome = "直接返回答案给用户"
                            )
                        ),
                        thought = fastFinish.question ?: "简单聊天问题，快速完成",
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
