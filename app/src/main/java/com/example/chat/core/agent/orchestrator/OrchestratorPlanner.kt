package com.example.chat.core.agent.orchestrator

import android.util.Log
import com.example.chat.core.agent.model.action.AgentAction
import com.example.chat.core.agent.model.action.PlanResult
import com.example.chat.core.agent.model.config.AgentConfig
import com.example.chat.core.agent.model.AgentInput
import com.example.chat.core.agent.infra.AgentLLMCaller
import com.example.chat.core.agent.infra.CompressedContext
import com.example.chat.core.agent.model.action.ExecutionPlan
import com.example.chat.core.agent.model.action.PlannedStep
import com.example.chat.core.agent.protocol.AgentProtocol
import com.example.chat.core.agent.protocol.toolcall.PlannerToolCallProtocol
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class OrchestratorPlanner @Inject constructor(
    private val promptBuilder: OrchestratorPromptBuilder,
    private val llmCaller: AgentLLMCaller
) {
    companion object {
        private const val TAG = "OrchestratorPlanner"
    }

    /**
     * 批量规划模式：一次生成完整的多步执行计划
     */
    suspend fun planBatch(
        input: AgentInput,
        config: AgentConfig,
        compressedContext: CompressedContext,
        protocol: AgentProtocol
    ): ExecutionPlan = withContext(Dispatchers.IO) {
        Log.d(TAG, "=== Orchestrator Batch Planning (max ${config.globalMaxSteps} steps) ===")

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
            stepIndex = 1
        )

        val tools = protocol.toolDefinitions()
        Log.d(TAG, "planner.protocol=${protocol.version}, tools=${tools?.map { it.function.name }}")

        val llmResult = llmCaller.call(
            systemPrompt, userPrompt, tools, input.imageBase64List,
            maxTokens = AgentLLMCaller.ORCHESTRATOR_MAX_TOKENS,
            callerTag = "orchestrator:planner:batch"
        )

        if (llmResult == null) {
            Log.e(TAG, "LLM 调用失败")
            return@withContext ExecutionPlan(
                steps = listOf(
                    PlannedStep(
                        stepIndex = 1,
                        action = AgentAction.Finish("抱歉，处理时遇到问题"),
                        description = "LLM 调用失败"
                    )
                ),
                thought = "LLM 调用失败"
            )
        }

        Log.d(TAG, "planner.llm finishReason=${llmResult.finishReason}, toolCalls=${llmResult.toolCalls?.size ?: 0}, content=${llmResult.content.take(240)}")

        // 尝试解码为 ExecutionPlan
        if (protocol is PlannerToolCallProtocol) {
            val plan = protocol.decodeToPlan(llmResult.toolCalls, llmResult.content)
            if (plan != null) {
                Log.d(TAG, "解码成功: ${plan.steps.size} steps, confidence=${plan.confidence}")
                return@withContext plan.copy(tokensUsed = llmResult.tokensUsed)
            }
        }

        Log.w(TAG, "Planner tool-call decode failed; fallback to single finish step")
        Log.w(TAG, "planner.decode_failed toolCalls=${llmResult.toolCalls?.map { it.function.name }} content=${llmResult.content.take(400)}")

        ExecutionPlan(
            steps = listOf(
                PlannedStep(
                    stepIndex = 1,
                    action = AgentAction.Finish(llmResult.content.take(500)),
                    description = "解码失败，直接返回 LLM 输出"
                )
            ),
            thought = llmResult.content
        )
    }

    /**
     * 单步规划模式（保留用于向后兼容）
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
        Log.d(TAG, "planner.protocol=${protocol.version}, tools=${tools?.map { it.function.name }}")

        // Planner only receives submit_plan_to_executor; Executor owns real dispatch tools.
        val imageBase64List = if (stepIndex == 1) input.imageBase64List else emptyList()
        val llmResult = llmCaller.call(
            systemPrompt, userPrompt, tools, imageBase64List,
            maxTokens = AgentLLMCaller.ORCHESTRATOR_MAX_TOKENS,
            callerTag = "orchestrator:planner"
        )

        if (llmResult == null) {
            Log.e(TAG, "LLM 调用失败")
            return@withContext PlanResult(
                action = AgentAction.Finish("抱歉，处理时遇到问题"),
                thought = "LLM 调用失败",
                tokensUsed = 0
            )
        }

        Log.d(TAG, "planner.llm finishReason=${llmResult.finishReason}, toolCalls=${llmResult.toolCalls?.size ?: 0}, content=${llmResult.content.take(240)}")

        val decoded = protocol.decodeToResult(llmResult.toolCalls, llmResult.content)
        if (decoded != null) {
            Log.d(TAG, "解码成功: ${decoded.action::class.simpleName}")
            Log.d(TAG, "planner.decoded action=${decoded.action::class.simpleName}, confidence=${decoded.confidence}")
            return@withContext PlanResult(
                action = decoded.action,
                thought = decoded.thought,
                tokensUsed = llmResult.tokensUsed,
                confidence = decoded.confidence
            )
        }

        Log.w(TAG, "Planner tool-call decode failed; do not finish intermediate plan")
        Log.w(TAG, "planner.decode_failed toolCalls=${llmResult.toolCalls?.map { it.function.name }} content=${llmResult.content.take(400)}")
        PlanResult(
            action = AgentAction.AskUser(
                question = "我刚刚没有拿到有效的执行计划，要我重新试一次吗？",
                options = listOf("重新尝试", "取消"),
                context = llmResult.content.take(500)
            ),
            thought = llmResult.content,
            tokensUsed = llmResult.tokensUsed
        )
    }
}

