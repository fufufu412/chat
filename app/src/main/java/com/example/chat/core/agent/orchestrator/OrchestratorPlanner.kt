package com.example.chat.core.agent.orchestrator

import android.util.Log
import com.example.chat.core.agent.model.config.AgentConfig
import com.example.chat.core.agent.model.AgentInput
import com.example.chat.core.agent.model.action.PlanResult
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
 * 构建 prompt → 调 LLM → 解析输出 → 返回 PlanResult
 *
 * 支持双模式：
 * - Tool Call 模式：携带 tools 定义调用 LLM，解析 tool_calls 响应
 * - Markdown 模式：传统文本解析（回退/兼容）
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

    /**
     * @param protocol 当前协议，非 null 且 toolDefinitions() 非 null 时启用 Tool Call 模式
     */
    suspend fun plan(
        input: AgentInput,
        config: AgentConfig,
        compressedContext: CompressedContext,
        stepIndex: Int,
        protocol: AgentProtocol? = null
    ): PlanResult = withContext(Dispatchers.IO) {
        Log.d(TAG, "=== Orchestrator Plan Step $stepIndex/${config.globalMaxSteps} ===")

        // Tool Call 模式：携带 formatInstructions 替换 Markdown 输出格式
        val toolCallFormatInstructions = if (protocol?.toolDefinitions() != null) {
            protocol.formatInstructions()
        } else {
            null
        }

        val systemPrompt = promptBuilder.buildSystemPrompt(
            role = input.role,
            maxSteps = config.globalMaxSteps,
            locationInfo = input.locationInfo,
            toolCallFormatInstructions = toolCallFormatInstructions,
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

        val tools = protocol?.toolDefinitions()

        // 带重试的 LLM 调用
        var llmResult: AgentLLMCaller.LLMCallResult? = null
        for (attempt in 0..MAX_RETRIES) {
            llmResult = llmCaller.call(systemPrompt, userPrompt, tools)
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

        // Tool Call 模式：LLM 返回了 tool_calls（以 toolCalls 非空为准，不严格依赖 finishReason）
        if (tools != null && !llmResult.toolCalls.isNullOrEmpty()) {
            Log.d(TAG, "Tool Call 模式命中，finishReason=${llmResult.finishReason}, 解码 ${llmResult.toolCalls.size} 个 tool_calls")
            val request = protocol.decodeToolCalls(llmResult.toolCalls, llmResult.content)
            if (request != null) {
                Log.d(TAG, "Tool Call 解码成功: ${request.action::class.simpleName}")
                return@withContext PlanResult(
                    thought = request.thought ?: llmResult.content.ifEmpty { "Tool Call 执行" },
                    action = null,
                    tokensUsed = llmResult.tokensUsed,
                    confidence = request.confidence,
                    request = request
                )
            }
            Log.w(TAG, "Tool Call 解码失败，回退到 Markdown 解析")
        }

        // Tool Call 模式回退日志
        if (tools != null && llmResult.finishReason != "tool_calls") {
            Log.w(TAG, "Tool Call 模式未生效 (finishReason=${llmResult.finishReason})，回退到 Markdown 解析")
        }

        // Markdown 模式（原有逻辑）
        val parsed = outputParser.parse(llmResult.content)
        Log.d(TAG, "Markdown 解析: thought=${parsed.thought.take(50)}, confidence=${parsed.confidence}")

        PlanResult(
            thought = parsed.thought,
            action = parsed.action,
            tokensUsed = llmResult.tokensUsed,
            confidence = parsed.confidence
        )
    }
}
