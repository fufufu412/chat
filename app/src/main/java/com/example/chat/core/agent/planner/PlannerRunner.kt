package com.example.chat.core.agent.planner

import android.util.Log
import com.example.chat.core.agent.context.ToolCallRecord
import com.example.chat.core.agent.model.AgentInput
import com.example.chat.core.agent.model.AgentOutput
import com.example.chat.core.agent.model.config.AgentConfig
import com.example.chat.core.agent.skill.SkillRegistry
import com.example.chat.core.agent.skill.SkillScope
import com.example.chat.core.agent.tool.ToolDispatcher
import com.example.chat.core.agent.tool.ToolRegistry
import com.example.chat.core.agent.tool.builtin.BuiltinToolDefinitions
import com.example.chat.core.agent.tool.builtin.BuiltinToolNames
import com.example.chat.core.llm.LLMCaller
import com.example.chat.core.protocol.APIMessage
import com.example.chat.core.protocol.ToolCall
import com.example.chat.core.protocol.ToolDefinition
import com.example.chat.core.response.ResponseToolCall
import com.google.gson.Gson
import com.google.gson.JsonObject
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Planner-First 单循环引擎（Hermes 风格 ReAct）。
 *
 * 与旧 [com.example.chat.core.agent.orchestrator.OrchestratorAgent] 的根本差异：
 * - **没有 plan-then-execute 两阶段**：每轮 LLM 自己决定下一步（finish / 工具 / delegate / ask_user）
 * - **没有 SubAgent 包装**：所有工具直接由 PlannerRunner 持有的 ToolDispatcher 执行
 * - **没有 submit_execution_plan 截断重试**：单工具调用截断 LLM 自然会重试
 *
 * 阶段 B.1（骨架版）：
 * - LLM ↔ tools 循环跑通，能完成「闲聊 / 单工具调用 / finish」三种基本场景
 * - 工具白名单 = 全量 LocalTool + MCP + 内建 (finish/ask_user/delegate_tasks)
 * - 暂不接入：lazy skill body 注入 / delegate_tasks / FailureDetector / HumanAssist / ContextSnapshot
 *
 * 后续阶段：
 * - C: lazy SKILL.md body + delegate_tasks
 * - D: FailureDetector + ContinuationManager + replan
 * - E: AgentChatCoordinator 接入（替换 OrchestratorAgent.run）
 * - G-I: ContextSnapshot + SystemPromptAssembler 取代 PlannerPromptBuilder
 */
@Singleton
class PlannerRunner @Inject constructor(
    private val llmCaller: LLMCaller,
    private val toolRegistry: ToolRegistry,
    private val skillRegistry: SkillRegistry,
    private val toolDispatcher: ToolDispatcher,
    private val gson: Gson
) {
    companion object {
        private const val TAG = "PlannerRunner"
        private const val FLOW_TAG = "AgentFlow"

        /** 同一 finish call_id 的 placeholder（finish 不需要 tool_response 配对）*/
        private const val FINISH_FAKE_CALL_ID_PREFIX = "finish_"
    }

    private val promptBuilder = PlannerPromptBuilder()

    /**
     * 单轮对话主入口。
     *
     * @param input 用户消息 + 角色 + 会话上下文（multimodal 等）
     * @param config 终止策略 / token 预算等
     * @param messageId 当前 LLM 调用关联的消息 ID（供 tracer / 日志）
     * @return [AgentOutput] 含最终回复、工具调用记录、token 统计
     */
    suspend fun run(
        input: AgentInput,
        config: AgentConfig,
        messageId: String? = null,
        skillScope: SkillScope = SkillScope.ALL
    ): AgentOutput = withContext(Dispatchers.IO) {
        val agentStartedAt = System.currentTimeMillis()
        val state = PlannerLoopState()
        val maxIterations = config.terminationPolicy.maxSteps

        // 1. 构建初始 messages：[system, user]
        val skills = skillRegistry.listActive(skillScope)
        val systemPrompt = promptBuilder.build(
            roleName = input.role.name,
            rolePromptTemplate = input.role.promptTemplate,
            skills = skills
        )
        state.messages.add(APIMessage(role = "system", content = systemPrompt))
        state.messages.add(APIMessage(role = "user", content = input.userMessage))

        // 2. 构建工具白名单：全量工具 + 内建元工具
        val tools = buildToolDefinitions()

        Log.i(FLOW_TAG, "══════ PLANNER START ══════ session=${input.sessionId} maxIter=$maxIterations tools=${tools.size}")

        // 3. 主循环
        while (state.iterationCount < maxIterations) {
            currentCoroutineContext().ensureActive()
            state.iterationCount++

            val llmResult = llmCaller.callWithMessages(
                messages = state.messages,
                tools = tools,
                maxTokens = LLMCaller.ORCHESTRATOR_MAX_TOKENS,
                callerTag = "planner",
                messageId = messageId
            )

            if (llmResult == null) {
                Log.w(FLOW_TAG, "planner.llm_null iter=${state.iterationCount}")
                return@withContext buildFallbackOutput(
                    state,
                    agentStartedAt,
                    "抱歉，模型暂时无响应，请稍后重试。",
                    input
                )
            }

            state.totalTokensUsed += llmResult.tokensUsed
            state.maxPromptTokens = maxOf(state.maxPromptTokens, llmResult.promptTokens)

            val toolCalls = llmResult.toolCalls
            // 情况 A：LLM 直接返回文本（无工具调用）→ 当作 finish 处理
            if (toolCalls.isNullOrEmpty()) {
                val answer = llmResult.content.trim().ifEmpty { "（无回复内容）" }
                Log.i(FLOW_TAG, "planner.text_finish iter=${state.iterationCount} len=${answer.length}")
                return@withContext buildOutput(state, agentStartedAt, answer, input, isFastPath = true)
            }

            // 情况 B：LLM 返回工具调用 → 逐个 dispatch
            state.messages.add(APIMessage(
                role = "assistant",
                content = llmResult.content,
                toolCalls = toolCalls
            ))

            var finishedAnswer: String? = null
            for (toolCall in toolCalls) {
                currentCoroutineContext().ensureActive()
                val dispatchResult = toolDispatcher.dispatch(toolCall, input.sessionId)
                when (dispatchResult) {
                    is ToolDispatcher.DispatchResult.BuiltinIntercepted -> {
                        when (dispatchResult.name) {
                            BuiltinToolNames.FINISH -> {
                                finishedAnswer = parseFinishAnswer(dispatchResult.argumentsJson)
                                appendToolResponse(state, toolCall, "ok")
                            }
                            BuiltinToolNames.ASK_USER -> {
                                // 阶段 B.1：暂未接入 HumanAssistManager，先直接终止并把问题作为 finalAnswer
                                val question = parseAskUserQuestion(dispatchResult.argumentsJson)
                                finishedAnswer = question
                                appendToolResponse(state, toolCall, "（已向用户提问，等待回复）")
                            }
                            BuiltinToolNames.DELEGATE_TASKS -> {
                                // 阶段 C 接入；当前先返回提示让 LLM 重试或自行执行
                                Log.w(FLOW_TAG, "delegate_tasks not yet implemented in stage B, returning placeholder")
                                appendToolResponse(state, toolCall, "[delegate_tasks 尚未启用，请直接调用具体工具]")
                            }
                        }
                    }
                    is ToolDispatcher.DispatchResult.ToolResult -> {
                        val result = dispatchResult.result
                        val record = ToolCallRecord(
                            sequence = state.toolCallHistory.size + 1,
                            toolCallId = toolCall.id,
                            toolName = dispatchResult.toolName,
                            toolArgs = parseArgsForRecord(toolCall.function.arguments),
                            skillId = dispatchResult.skillId,
                            thought = llmResult.content,
                            observation = result.text,
                            success = !result.isError,
                            durationMs = 0L,
                            startedAt = System.currentTimeMillis(),
                            partialOutputs = result.structured
                        )
                        state.toolCallHistory.add(record)
                        if (!result.isError) state.consecutiveFailureCount = 0
                        else state.consecutiveFailureCount++

                        appendToolResponse(state, toolCall, result.text)
                    }
                }

                if (finishedAnswer != null) break
            }

            if (finishedAnswer != null) {
                Log.i(FLOW_TAG, "planner.finish iter=${state.iterationCount} tools=${state.toolCallHistory.size}")
                return@withContext buildOutput(state, agentStartedAt, finishedAnswer, input)
            }
        }

        // 达到最大迭代数 → fallback
        Log.w(FLOW_TAG, "planner.max_iter iter=${state.iterationCount} tools=${state.toolCallHistory.size}")
        buildFallbackOutput(
            state,
            agentStartedAt,
            "任务执行步数超出限制，请缩小范围或分步进行。",
            input
        )
    }

    // ───────────────────────── helpers ─────────────────────────

    private fun buildToolDefinitions(): List<ToolDefinition> {
        val realTools = toolRegistry.getAllToolDefinitions()
        return realTools + BuiltinToolDefinitions.all
    }

    private fun appendToolResponse(state: PlannerLoopState, toolCall: ToolCall, text: String) {
        state.messages.add(APIMessage(
            role = "tool",
            content = text,
            toolCallId = toolCall.id
        ))
    }

    private fun parseFinishAnswer(argsJson: String): String {
        return try {
            val obj = gson.fromJson(argsJson, JsonObject::class.java)
            obj.get("answer")?.asString?.trim().orEmpty().ifEmpty { "（任务完成）" }
        } catch (e: Exception) {
            Log.w(TAG, "Failed to parse finish.answer: ${e.message}")
            "（任务完成）"
        }
    }

    private fun parseAskUserQuestion(argsJson: String): String {
        return try {
            val obj = gson.fromJson(argsJson, JsonObject::class.java)
            obj.get("question")?.asString?.trim().orEmpty()
        } catch (e: Exception) {
            ""
        }
    }

    @Suppress("UNCHECKED_CAST")
    private fun parseArgsForRecord(argsJson: String): Map<String, Any?> {
        if (argsJson.isBlank()) return emptyMap()
        return try {
            gson.fromJson(argsJson, Map::class.java) as? Map<String, Any?> ?: emptyMap()
        } catch (e: Exception) {
            emptyMap()
        }
    }

    private fun buildOutput(
        state: PlannerLoopState,
        agentStartedAt: Long,
        answer: String,
        input: AgentInput,
        isFastPath: Boolean = false
    ): AgentOutput {
        val toolCalls = state.toolCallHistory.map { record ->
            ResponseToolCall(
                id = record.toolCallId,
                name = record.toolName,
                arguments = gson.toJson(record.toolArgs),
                result = record.observation,
                isSuccess = record.success
            )
        }
        return AgentOutput(
            finalAnswer = answer,
            toolCalls = toolCalls,
            steps = emptyList(),  // 阶段 B 暂不构造 ReActStep；阶段 E 接 Compat 时按需补
            totalTokensUsed = state.totalTokensUsed,
            plannerTokensUsed = state.totalTokensUsed,  // 单循环没有 planner/executor 之分
            executorTokensUsed = 0,
            contextPromptTokens = state.maxPromptTokens,
            isFastPath = isFastPath,
            question = input.userMessage,
            startedAt = agentStartedAt
        )
    }

    private fun buildFallbackOutput(
        state: PlannerLoopState,
        agentStartedAt: Long,
        answer: String,
        input: AgentInput
    ): AgentOutput = buildOutput(state, agentStartedAt, answer, input)
}
