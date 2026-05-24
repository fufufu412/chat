package com.example.chat.core.agent.orchestrator

import android.util.Log
import com.example.chat.core.agent.model.AgentConfig
import com.example.chat.core.agent.model.AgentInput
import com.example.chat.core.agent.model.PlanResult
import com.example.chat.core.agent.infra.AgentLLMCaller
import com.example.chat.core.agent.infra.CompressedContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import javax.inject.Inject
import javax.inject.Singleton

/**
 * 主 agent 规划器
 *
 * 构建 prompt → 调 LLM → 解析输出 → 返回 PlanResult
 */
@Singleton
class OrchestratorPlanner @Inject constructor(
    private val promptBuilder: OrchestratorPromptBuilder,
    private val llmCaller: AgentLLMCaller,
    private val outputParser: OrchestratorOutputParser
) {
    companion object {
        private const val TAG = "OrchestratorPlanner"
        private const val MAX_RETRIES = 2
        private const val RETRY_DELAY_MS = 1000L
    }

    suspend fun plan(
        input: AgentInput,
        config: AgentConfig,
        compressedContext: CompressedContext,
        stepIndex: Int
    ): PlanResult = withContext(Dispatchers.IO) {
        Log.d(TAG, "=== Orchestrator Plan Step $stepIndex/${config.globalMaxSteps} ===")

        val systemPrompt = promptBuilder.buildSystemPrompt(
            role = input.role,
            maxSteps = config.globalMaxSteps,
            locationInfo = input.locationInfo
        )
        val userPrompt = promptBuilder.buildUserPrompt(
            userMessage = input.userMessage,
            conversationHistory = input.conversationContext,
            compressedContext = compressedContext,
            stepIndex = stepIndex
        )

        // 带重试的 LLM 调用
        var llmResult: AgentLLMCaller.LLMCallResult? = null
        for (attempt in 0..MAX_RETRIES) {
            llmResult = llmCaller.call(systemPrompt, userPrompt)
            if (llmResult != null) break
            if (attempt < MAX_RETRIES) {
                Log.w(TAG, "LLM 调用失败，第 ${attempt + 1} 次重试...")
                kotlinx.coroutines.delay(RETRY_DELAY_MS)
            }
        }

        if (llmResult == null) {
            Log.e(TAG, "LLM 调用失败（已重试 $MAX_RETRIES 次）")
            return@withContext PlanResult(
                thought = "抱歉，处理时遇到问题",
                action = null,
                tokensUsed = 0
            )
        }

        val parsed = outputParser.parse(llmResult.content)
        Log.d(TAG, "Orchestrator Thought: ${parsed.thought}, confidence: ${parsed.confidence}")

        PlanResult(
            thought = parsed.thought,
            action = parsed.action,
            tokensUsed = llmResult.tokensUsed,
            confidence = parsed.confidence
        )
    }
}
