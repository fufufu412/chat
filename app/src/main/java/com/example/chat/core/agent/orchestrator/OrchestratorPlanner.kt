package com.example.chat.core.agent.orchestrator

import android.util.Log
import com.example.chat.core.agent.model.action.AgentAction
import com.example.chat.core.agent.model.action.DecodeResult
import com.example.chat.core.agent.model.action.PlanResult
import com.example.chat.core.agent.model.config.AgentConfig
import com.example.chat.core.agent.model.AgentInput
import com.example.chat.core.agent.infra.AgentLLMCaller
import com.example.chat.core.agent.infra.CompressedContext
import com.example.chat.core.agent.protocol.AgentProtocol
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import javax.inject.Inject
import javax.inject.Singleton

/**
 * 主 agent 规划器
 *
 * 构建 prompt → 调 LLM → 通过协议统一解码 → 返回 PlanResult
 *
 * 协议策略模式消除了 if/else 分支：
 * - Markdown 模式和 Tool Call 模式统一走 protocol.decodeToResult()
 * - prompt 组装统一走 protocol.formatOutputSection() / promptContribution()
 */
@Singleton
class OrchestratorPlanner @Inject constructor(
    private val promptBuilder: OrchestratorPromptBuilder,
    private val llmCaller: AgentLLMCaller
) {
    companion object {
        private const val TAG = "OrchestratorPlanner"
        private const val MAX_RETRIES = 2
        private const val RETRY_DELAY_MS = 1000L
    }

    /**
     * @param protocol 当前协议实例（非空）
     */
    suspend fun plan(
        input: AgentInput,
        config: AgentConfig,
        compressedContext: CompressedContext,
        stepIndex: Int,
        protocol: AgentProtocol
    ): PlanResult = withContext(Dispatchers.IO) {
        Log.d(TAG, "=== Orchestrator Plan Step $stepIndex/${config.globalMaxSteps} ===")

        val systemPrompt = promptBuilder.buildSystemPrompt(
            role = input.role,
            maxSteps = config.globalMaxSteps,
            protocol = protocol,
            locationInfo = input.locationInfo,
            emotionContext = input.emotionContext,
            behaviorDescription = input.behaviorDescription,
            kgEnhancedContext = input.kgEnhancedContext
        )
        val userPrompt = promptBuilder.buildUserPrompt(
            userMessage = input.userMessage,
            conversationHistory = input.conversationContext,
            compressedContext = compressedContext,
            stepIndex = stepIndex
        )

        val tools = protocol.toolDefinitions()

        // 带重试的 LLM 调用（首次步骤携带用户图片）
        val imageBase64List = if (stepIndex == 1) input.imageBase64List else emptyList()
        var llmResult: AgentLLMCaller.LLMCallResult? = null
        for (attempt in 0..MAX_RETRIES) {
            llmResult = llmCaller.call(
                systemPrompt, userPrompt, tools, imageBase64List,
                maxTokens = AgentLLMCaller.ORCHESTRATOR_MAX_TOKENS,
                callerTag = "orchestrator"
            )
            if (llmResult != null) break
            if (attempt < MAX_RETRIES) {
                Log.w(TAG, "LLM 调用失败，第 ${attempt + 1} 次重试...")
                kotlinx.coroutines.delay(RETRY_DELAY_MS)
            }
        }

        if (llmResult == null) {
            Log.e(TAG, "LLM 调用失败（已重试 $MAX_RETRIES 次）")
            return@withContext PlanResult(
                action = AgentAction.Finish("抱歉，处理时遇到问题"),
                thought = "LLM 调用失败",
                tokensUsed = 0
            )
        }

        // 通过协议统一解码
        val decoded = protocol.decodeToResult(llmResult.toolCalls, llmResult.content)
        if (decoded != null) {
            Log.d(TAG, "解码成功: ${decoded.action::class.simpleName}")
            return@withContext PlanResult(
                action = decoded.action,
                thought = decoded.thought,
                tokensUsed = llmResult.tokensUsed,
                confidence = decoded.confidence
            )
        }

        // 解码失败，fallback 到 Finish
        Log.w(TAG, "协议解码失败，fallback 到 Finish")
        PlanResult(
            action = AgentAction.Finish(llmResult.content.take(500)),
            thought = llmResult.content,
            tokensUsed = llmResult.tokensUsed
        )
    }
}