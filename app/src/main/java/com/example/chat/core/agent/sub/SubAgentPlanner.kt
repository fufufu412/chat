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

        val llmResult = llmCaller.call(systemPrompt, userPrompt)
        if (llmResult == null) {
            Log.e(TAG, "LLM 调用失败")
            return@withContext PlanResult(
                action = AgentAction.Finish("工具执行遇到问题"),
                thought = "LLM 调用失败",
                tokensUsed = 0
            )
        }

        val parsed = outputParser.parse(llmResult.content)
        Log.d(TAG, "SubAgent Thought: ${parsed.thought}")

        PlanResult(
            action = parsed.action ?: AgentAction.Finish(parsed.thought),
            thought = parsed.thought,
            tokensUsed = llmResult.tokensUsed
        )
    }
}
