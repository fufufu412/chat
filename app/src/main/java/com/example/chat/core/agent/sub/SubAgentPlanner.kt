package com.example.chat.core.agent.sub

import android.util.Log
import com.example.chat.core.agent.model.action.AgentAction
import com.example.chat.core.agent.model.action.PlanResult
import com.example.chat.core.agent.model.subagent.SubAgentTask
import com.example.chat.core.agent.infra.AgentLLMCaller
import com.example.chat.core.agent.infra.CompressedContext
import com.example.chat.core.protocol.ToolDefinition
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

class SubAgentPlanner(
    private val promptBuilder: SubAgentPromptBuilder,
    private val llmCaller: AgentLLMCaller,
    private val outputParser: SubAgentOutputParser
) {
    companion object {
        private const val TAG = "SubAgentPlanner"
    }

    /**
     * 纯 ReAct 模式规划（短任务或 Plan 生成失败时使用）
     */
    suspend fun plan(
        task: SubAgentTask,
        tools: List<ToolDefinition>,
        compressedContext: CompressedContext,
        stepIndex: Int,
        statusContext: String? = null
    ): PlanResult = withContext(Dispatchers.IO) {
        Log.d(TAG, "=== SubAgent Plan Step $stepIndex/${task.maxSteps} ===")

        val systemPrompt = promptBuilder.buildSystemPrompt(task, tools, statusContext)
        val userPrompt = promptBuilder.buildUserPrompt(compressedContext, stepIndex)

        callAndParse(systemPrompt, userPrompt)
    }

    /**
     * Plan-Execute 模式规划：带 WorkingMemory 和当前 PlanStep 聚焦
     */
    suspend fun planWithMemory(
        task: SubAgentTask,
        tools: List<ToolDefinition>,
        compressedContext: CompressedContext,
        stepIndex: Int,
        memory: WorkingMemory,
        currentPlanStep: PlanStep?,
        statusContext: String? = null
    ): PlanResult = withContext(Dispatchers.IO) {
        Log.d(TAG, "=== SubAgent Plan Step $stepIndex/${task.maxSteps} [${currentPlanStep?.id ?: "react"}] ===")

        val systemPrompt = promptBuilder.buildSystemPrompt(task, tools, statusContext)
        val userPrompt = promptBuilder.buildExecuteUserPrompt(
            compressedContext, stepIndex, memory, currentPlanStep
        )

        callAndParse(systemPrompt, userPrompt)
    }

    /**
     * 暴露 system prompt 构建能力，供 PlanGenerator 复用工具列表信息
     */
    fun buildSystemPromptForPlan(
        task: SubAgentTask,
        tools: List<ToolDefinition>,
        statusContext: String? = null
    ): String = promptBuilder.buildSystemPrompt(task, tools, statusContext)

    private suspend fun callAndParse(systemPrompt: String, userPrompt: String): PlanResult {
        val llmResult = llmCaller.call(systemPrompt, userPrompt)
        if (llmResult == null) {
            Log.e(TAG, "LLM 调用失败")
            return PlanResult(
                action = AgentAction.Finish("工具执行遇到问题"),
                thought = "LLM 调用失败",
                tokensUsed = 0
            )
        }

        val parsed = outputParser.parse(llmResult.content)
        Log.d(TAG, "SubAgent Thought: ${parsed.thought}")

        return PlanResult(
            action = parsed.action ?: AgentAction.Finish(parsed.thought),
            thought = parsed.thought,
            tokensUsed = llmResult.tokensUsed
        )
    }
}
