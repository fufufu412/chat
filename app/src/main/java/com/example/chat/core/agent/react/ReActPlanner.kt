package com.example.chat.core.agent.react

import android.util.Log
import com.example.chat.core.agent.executor.ToolExecutorAgent
import com.example.chat.core.agent.model.AgentConfig
import com.example.chat.core.agent.model.AgentInput
import com.example.chat.core.agent.model.PlanResult
import com.example.chat.core.agent.model.ReActStep
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import javax.inject.Inject
import javax.inject.Singleton

/**
 * ReAct 推理规划器
 *
 * 负责构建 prompt → 调 LLM → 解析输出 → 返回 PlanResult。
 * 不直接执行工具，只输出推理结果。
 */
@Singleton
class ReActPlanner @Inject constructor(
    private val promptBuilder: ReActPromptBuilder,
    private val llmCaller: ReActLLMCaller,
    private val outputParser: ReActOutputParser
) {
    companion object {
        private const val TAG = "ReActPlanner"
    }

    suspend fun plan(
        input: AgentInput,
        agents: List<ToolExecutorAgent>,
        config: AgentConfig,
        scratchpad: List<ReActStep>,
        stepIndex: Int
    ): PlanResult = withContext(Dispatchers.IO) {
        Log.d(TAG, "=== Plan Step $stepIndex/${config.globalMaxSteps} ===")

        val systemPrompt = promptBuilder.buildSystemPrompt(
            role = input.role,
            agents = agents,
            maxSteps = config.globalMaxSteps,
            locationInfo = input.locationInfo
        )
        val userPrompt = promptBuilder.buildUserPrompt(
            userMessage = input.userMessage,
            conversationHistory = input.conversationContext,
            scratchpad = scratchpad,
            stepIndex = stepIndex
        )

        val llmResult = llmCaller.call(systemPrompt, userPrompt)
        if (llmResult == null) {
            Log.e(TAG, "LLM 调用失败")
            return@withContext PlanResult(
                thought = "抱歉，处理时遇到问题",
                action = null,
                tokensUsed = 0
            )
        }

        val parsed = outputParser.parse(llmResult.content)
        Log.d(TAG, "Thought: ${parsed.thought}")

        PlanResult(
            thought = parsed.thought,
            action = parsed.action,
            tokensUsed = llmResult.tokensUsed
        )
    }
}
