package com.example.chat.core.agent.orchestrator

import android.util.Log
import com.example.chat.core.agent.model.action.AgentAction
import com.example.chat.core.agent.model.action.PlanResult
import com.example.chat.core.agent.model.config.AgentConfig
import com.example.chat.core.agent.model.AgentInput
import com.example.chat.core.llm.LLMCaller
import com.example.chat.core.llm.ContextWindowGuard
import com.example.chat.core.agent.infra.CompressedContext
import com.example.chat.core.role.ModelContextWindowMap
import com.example.chat.infra.storage.PreferencesStorage
import com.example.chat.core.agent.model.action.ExecutionPlan
import com.example.chat.core.agent.model.action.PlannedStep
import com.example.chat.core.agent.protocol.AgentProtocol
import com.example.chat.core.agent.protocol.toolcall.PlannerToolCallProtocol
import com.example.chat.core.error.ErrorContext
import com.example.chat.core.error.RetryExecutor
import com.example.chat.core.protocol.APIMessage
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class OrchestratorPlanner @Inject constructor(
    private val promptBuilder: OrchestratorPromptBuilder,
    private val llmCaller: LLMCaller,
    private val preferencesStorage: PreferencesStorage,
    /** P1-网络-2: 注入 Hilt 单例 RetryExecutor，包裹 LLM 调用应对网络抖动 */
    private val retryExecutor: RetryExecutor
) {
    companion object {
        private const val TAG = "OrchestratorPlanner"
        /** 批量规划解码失败时的最大重试次数*/
        private const val PLAN_MAX_ATTEMPTS = 3
    }

    /**
     * 批量规划模式：一次生成完整的多步执行计划
     */
    suspend fun planBatch(
        input: AgentInput,
        config: AgentConfig,
        compressedContext: CompressedContext,
        protocol: AgentProtocol,
        messageId: String? = null
    ): ExecutionPlan = withContext(Dispatchers.IO) {
        Log.d(TAG, "=== Orchestrator Batch Planning (max ${config.globalMaxSteps} steps) ===")

        val systemPrompt = promptBuilder.buildSystemPrompt(
            role = input.role,
            maxSteps = config.globalMaxSteps,
            protocol = protocol,
            locationInfo = input.locationInfo
        )

        // 使用多轮对话格式构建 messages
        val contextWindow = ModelContextWindowMap.getContextWindow(
            preferencesStorage.currentModelId ?: "",
            preferencesStorage.currentProvider
        )
        val orchestratorMaxTokens = preferencesStorage.orchestratorMaxTokens
        val messages = promptBuilder.buildMessages(
            systemPrompt = systemPrompt,
            userMessage = input.userMessage,
            conversationHistory = input.conversationContext,
            compressedContext = compressedContext,
            stepIndex = 1,
            imageFilePaths = input.imageFilePaths,
            attachedFilePaths = input.attachedFilePaths,
            contextWindow = contextWindow,
            maxOutputTokens = orchestratorMaxTokens
        )

        // 估算消息列表的总 token 数，作为上下文窗口占用量的可靠来源
        // 优先于 API 返回的 promptTokens（部分中转 API 的 usage 不准确）
        val estimatedPromptTokens = messages.sumOf { ContextWindowGuard.estimateMessageTokens(it.content) }

        val tools = protocol.toolDefinitions()
        Log.d(TAG, "planner.protocol=${protocol.version}, tools=${tools?.map { it.function.name }}")

        // MiniMax-M3 偶发返回残缺的 submit_execution_plan 参数（如仅 {"steps": ），
        // 原因：模型在 content 中输出思考过程消耗大量 token，导致 tool_call arguments 被截断。
        // 此时 finishReason 可能报告为 tool_calls 而非 length（API 行为不一致），
        // LLMCaller 已做修正：completionTokens >= maxTokens 时强制 finishReason=length。
        // 解码失败若直接兜底会产生空白最终回复，故这里最多尝试 PLAN_MAX_ATTEMPTS 次。
        // 截断重试时会增大 maxTokens，避免反复因 token 不足而截断。
        var lastResult: LLMCaller.LLMCallResult? = null
        var lastNoToolCallContent: String? = null  // 记录 LLM 未调用工具时的文本内容，用于重试提示
        var lastTruncatedContent: String? = null   // 记录截断时的 content，用于重试提醒 LLM 不要输出文本
        var adaptiveMaxTokens = preferencesStorage.orchestratorMaxTokens  // 自适应 maxTokens，截断时增大
        // maxTokens 增大上限：与用户配置的 orchestratorMaxTokens 联动（2 倍），同时不超过模型上下文窗口剩余空间
        val maxTokenCap = minOf(
            preferencesStorage.orchestratorMaxTokens * 2,
            (contextWindow - estimatedPromptTokens).coerceAtLeast(preferencesStorage.orchestratorMaxTokens)
        )
        repeat(PLAN_MAX_ATTEMPTS) { attempt ->
            // 构建重试时的 messages：根据上次失败原因注入不同提醒
            val retryMessages = when {
                attempt > 0 && lastNoToolCallContent != null ->
                    buildRetryMessagesWithToolCallReminder(messages, lastNoToolCallContent)
                attempt > 0 && lastTruncatedContent != null ->
                    buildRetryMessagesWithTruncationReminder(messages, lastTruncatedContent)
                else -> messages
            }

            // P1-网络-2: 用 RetryExecutor 包裹单次 LLM 调用，让 TRANSIENT 错误自动重试
            val llmResult = retryExecutor.execute(ErrorContext.LLM) { _ ->
                llmCaller.callWithMessages(
                    retryMessages, tools,
                    maxTokens = adaptiveMaxTokens,
                    callerTag = "orchestrator:planner:batch",
                    messageId = messageId
                )
            }.getOrNull()
            if (llmResult == null) {
                Log.e(TAG, "LLM 调用失败 (attempt ${attempt + 1}/$PLAN_MAX_ATTEMPTS)")
                return@repeat
            }
            lastResult = llmResult
            Log.d(TAG, "planner.llm finishReason=${llmResult.finishReason}, toolCalls=${llmResult.toolCalls?.size ?: 0}, content=${llmResult.content.take(240)}")

            if (protocol is PlannerToolCallProtocol) {
                // 截断前置检测：当 finishReason=length 或 completionTokens 接近上限时，
                // tool_call arguments 必然不完整，跳过 decodeToPlan 避免无意义的异常堆栈
                val isTruncated = llmResult.finishReason == "length"
                    || llmResult.completionTokens >= adaptiveMaxTokens * 0.9

                if (isTruncated && adaptiveMaxTokens < maxTokenCap) {
                    val newMaxTokens = minOf(adaptiveMaxTokens * 2, maxTokenCap)
                    Log.w(TAG, "检测到输出截断 (finishReason=${llmResult.finishReason}, " +
                        "completionTokens=${llmResult.completionTokens}, maxTokens=$adaptiveMaxTokens)，" +
                        "增大 maxTokens 为 $newMaxTokens 重试")
                    adaptiveMaxTokens = newMaxTokens
                    lastNoToolCallContent = null  // 截断不是"未调用工具"，不需要工具调用提醒
                    // 截断时如果 content 非空，说明 LLM 浪费 token 在文本输出上，重试时需提醒
                    lastTruncatedContent = llmResult.content.takeIf { it.isNotBlank() }
                } else {
                    // 非截断场景（前置检测通过）：正常解码
                    val plan = protocol.decodeToPlan(llmResult.toolCalls, llmResult.content, input.userMessage)
                    if (plan != null) {
                        Log.d(TAG, "解码成功: ${plan.steps.size} steps, confidence=${plan.confidence}")
                        val validatedPlan = validatePlan(plan, protocol)
                        val effectivePromptTokens = maxOf(estimatedPromptTokens, llmResult.promptTokens)
                        Log.d(TAG, "promptTokens: estimated=$estimatedPromptTokens, api=${llmResult.promptTokens}, effective=$effectivePromptTokens")
                        return@withContext validatedPlan.copy(
                            tokensUsed = llmResult.tokensUsed,
                            promptTokens = effectivePromptTokens
                        )
                    }

                    // 后置截断检测：前置检测未识别但 decodeToPlan 失败，
                    // 检查 toolCall.arguments 是否像截断的 JSON（如 {"steps": ），
                    // 这是 API/模型层面截断的典型表现（finishReason=tool_calls 但 arguments 不完整）
                    val hasTruncatedArgs = llmResult.toolCalls?.any { tc ->
                        looksLikeTruncatedJson(tc.function.arguments)
                    } == true
                    if (hasTruncatedArgs && adaptiveMaxTokens < maxTokenCap) {
                        val newMaxTokens = minOf(adaptiveMaxTokens * 2, maxTokenCap)
                        Log.w(TAG, "后置检测: tool_call arguments JSON 截断 " +
                            "(args=${llmResult.toolCalls?.firstOrNull()?.function?.arguments?.take(50)}...)，" +
                            "增大 maxTokens 为 $newMaxTokens 重试")
                        adaptiveMaxTokens = newMaxTokens
                        lastNoToolCallContent = null
                        // 截断时如果 content 非空，说明 LLM 浪费 token 在文本输出上，重试时需提醒
                        lastTruncatedContent = llmResult.content.takeIf { it.isNotBlank() }
                    } else if (llmResult.toolCalls.isNullOrEmpty() && llmResult.content.isNotBlank()) {
                        // 解码失败：区分"未调用工具"和"调用了工具但解析失败"
                        lastNoToolCallContent = llmResult.content
                    } else {
                        lastNoToolCallContent = null
                        lastTruncatedContent = null
                    }
                }
            }
            Log.w(TAG, "Planner 解码失败 (attempt ${attempt + 1}/$PLAN_MAX_ATTEMPTS) " +
                "toolCalls=${llmResult.toolCalls?.map { it.function.name }} content=${llmResult.content.take(400)}")
        }

        // 全部尝试失败：降级为非空回复，避免出现空白/崩溃的最终回答
        val fallbackContent = lastResult?.content?.take(500).orEmpty()
        val fallbackAnswer = fallbackContent.ifBlank {
            "抱歉，我没能正确理解并规划这个任务，请换种说法再试一次。"
        }
        Log.w(TAG, "Planner tool-call decode failed after $PLAN_MAX_ATTEMPTS attempts; fallback blank=${fallbackContent.isBlank()}")
        ExecutionPlan(
            steps = listOf(
                PlannedStep(
                    stepIndex = 1,
                    action = AgentAction.Finish(fallbackAnswer),
                    description = "解码失败，降级回复"
                )
            ),
            thought = lastResult?.content ?: "规划解码失败",
            promptTokens = estimatedPromptTokens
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
        protocol: AgentProtocol,
        messageId: String? = null
    ): PlanResult = withContext(Dispatchers.IO) {
        Log.d(TAG, "=== Orchestrator Plan Step $stepIndex/${config.globalMaxSteps} ===")

        val systemPrompt = promptBuilder.buildSystemPrompt(
            role = input.role,
            maxSteps = config.globalMaxSteps,
            protocol = protocol,
            locationInfo = input.locationInfo
        )

        // 使用多轮对话格式构建 messages
        val imageFilePaths = if (stepIndex == 1) input.imageFilePaths else emptyList()
        val attachedFilePaths = if (stepIndex == 1) input.attachedFilePaths else emptyList()
        val contextWindow2 = ModelContextWindowMap.getContextWindow(
            preferencesStorage.currentModelId ?: "",
            preferencesStorage.currentProvider
        )
        val orchestratorMaxTokens = preferencesStorage.orchestratorMaxTokens
        val messages = promptBuilder.buildMessages(
            systemPrompt = systemPrompt,
            userMessage = input.userMessage,
            conversationHistory = input.conversationContext,
            compressedContext = compressedContext,
            stepIndex = stepIndex,
            imageFilePaths = imageFilePaths,
            attachedFilePaths = attachedFilePaths,
            contextWindow = contextWindow2,
            maxOutputTokens = orchestratorMaxTokens
        )

        val tools = protocol.toolDefinitions()
        Log.d(TAG, "planner.protocol=${protocol.version}, tools=${tools?.map { it.function.name }}")

        val llmResult = retryExecutor.execute(ErrorContext.LLM) { _ ->
            llmCaller.callWithMessages(
                messages, tools,
                maxTokens = preferencesStorage.orchestratorMaxTokens,
                callerTag = "orchestrator:planner",
                messageId = messageId
            )
        }.getOrNull()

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

    /**
     * 构建重试时的 messages 列表，注入"必须调用工具"的强制提示。
     *
     * 当 LLM 未调用任何工具（纯文本回复）时，将 LLM 的原始回复作为 assistant message，
     * 然后追加一条 user message 明确告知必须调用工具。这利用了多轮对话的上下文，
     * 让 LLM 意识到自己的错误并纠正行为。
     *
     * @param originalMessages 原始 messages 列表
     * @param lastContent LLM 上次的纯文本回复内容
     * @return 注入了强制提示的新 messages 列表
     */
    private fun buildRetryMessagesWithToolCallReminder(
        originalMessages: List<APIMessage>,
        lastContent: String
    ): List<APIMessage> {
        val retryMessages = originalMessages.toMutableList()
        // 注入 LLM 上次的纯文本回复，让它看到自己没有调用工具
        retryMessages.add(APIMessage(role = "assistant", content = lastContent.take(500)))
        // 追加强制提示
        retryMessages.add(APIMessage(
            role = "user",
            content = "你刚才没有调用任何工具，这是不允许的。你必须调用 fast_finish 或 submit_execution_plan 工具。" +
                "简单闲聊请调用 fast_finish，需要执行任务请调用 submit_execution_plan。" +
                "禁止在文本中直接回复用户。"
        ))
        Log.d(TAG, "重试时注入工具调用提醒: lastContent=${lastContent.take(100)}")
        return retryMessages
    }

    /**
     * 构建重试时的 messages 列表，注入"不要在 content 中输出文本"的提醒。
     *
     * 当 LLM 在 content 中输出了大量文本，导致 tool_call arguments 被截断时，
     * 将 LLM 的原始回复作为 assistant message，然后追加提醒让 LLM 把 token 留给工具参数。
     *
     * @param originalMessages 原始 messages 列表
     * @param lastContent LLM 上次在 content 中输出的文本
     * @return 注入了截断提醒的新 messages 列表
     */
    private fun buildRetryMessagesWithTruncationReminder(
        originalMessages: List<APIMessage>,
        lastContent: String
    ): List<APIMessage> {
        val retryMessages = originalMessages.toMutableList()
        // 注入 LLM 上次的回复（包含 content 文本和被截断的 tool_call），让它看到问题
        retryMessages.add(APIMessage(role = "assistant", content = lastContent.take(500)))
        // 追加截断提醒
        retryMessages.add(APIMessage(
            role = "user",
            content = "你刚才在文本回复中浪费了 token，导致工具调用参数被截断。" +
                "请直接调用工具，不要在文本中输出任何内容。" +
                "把所有 token 留给工具调用的参数（arguments），确保参数 JSON 完整。"
        ))
        Log.d(TAG, "重试时注入截断提醒: lastContent=${lastContent.take(100)}")
        return retryMessages
    }

    /**
     * 校验计划的合法性
     *
     * 检查项：
     * 1. spawn_agent 的 prompt 不能为空
     * 2. finish 的 answer 不能为空或占位描述
     * 3. skill_id 在白名单内（如果协议提供了白名单）
     *
     * 不合格的步骤会被移除，如果所有步骤都不合格则返回一个 AskUser 步骤
     */
    private fun validatePlan(plan: ExecutionPlan, protocol: AgentProtocol): ExecutionPlan {
        val availableSkillIds = if (protocol is PlannerToolCallProtocol) {
            protocol.availableSkillIds.toSet()
        } else {
            emptySet()
        }

        val validSteps = mutableListOf<PlannedStep>()
        val invalidReasons = mutableListOf<String>()

        for (step in plan.steps) {
            val reason = when (val action = step.action) {
                is AgentAction.SpawnAgent -> {
                    when {
                        action.prompt.isBlank() -> "步骤 ${step.stepIndex}: spawn_agent 的 prompt 为空"
                        action.skillId != null && availableSkillIds.isNotEmpty()
                            && action.skillId !in availableSkillIds ->
                            "步骤 ${step.stepIndex}: skill_id '${action.skillId}' 不在白名单内"
                        else -> null
                    }
                }
                is AgentAction.Finish -> {
                    // 仅校验 answer 是否为空，不再校验是否为"占位描述"。
                    // 原因：多步计划中 finish 的 answer 是描述性的（Planner 无法预知执行结果），
                    // 运行时 selectFinalAnswer() 已有正确逻辑——当前一步是成功的子代理执行时，
                    // 优先使用真实 observation 而非 plannerAnswer，无需在规划阶段提前拦截。
                    if (action.answer.isBlank()) "步骤 ${step.stepIndex}: finish 的 answer 为空"
                    else null
                }
                is AgentAction.AskUser -> {
                    if (action.question.isBlank()) "步骤 ${step.stepIndex}: ask_user 的 question 为空"
                    else null
                }
                else -> null
            }

            if (reason != null) {
                Log.w(TAG, "校验失败: $reason")
                invalidReasons.add(reason)
            } else {
                validSteps.add(step)
            }
        }

        if (validSteps.isEmpty()) {
            Log.e(TAG, "所有步骤都不合格，返回 AskUser 步骤。原因: ${invalidReasons.joinToString("; ")}")
            return ExecutionPlan(
                steps = listOf(
                    PlannedStep(
                        stepIndex = 1,
                        action = AgentAction.AskUser(
                            question = "我生成的计划有问题，需要重新规划吗？",
                            options = listOf("重新规划", "取消"),
                            context = "校验失败原因：${invalidReasons.joinToString("; ")}"
                        ),
                        description = "计划校验失败"
                    )
                ),
                thought = plan.thought
            )
        }

        if (invalidReasons.isNotEmpty()) {
            Log.w(TAG, "移除了 ${invalidReasons.size} 个不合格步骤，保留 ${validSteps.size} 个有效步骤")
        }

        return plan.copy(steps = validSteps)
    }

    // isPlaceholderAnswer() 已移至 OrchestratorOutputParser.companion object 共享

    /**
     * 检测 JSON 字符串是否像被截断的
     *
     * 典型截断模式：以 { 开头但不以 } 结尾，或以 [ 开头但不以 ] 结尾。
     * 例如 MiniMax-M3 截断的 submit_execution_plan 参数：{"steps":
     */
    private fun looksLikeTruncatedJson(json: String): Boolean {
        val trimmed = json.trim()
        if (trimmed.isEmpty()) return false
        return (trimmed.startsWith("{") && !trimmed.endsWith("}"))
            || (trimmed.startsWith("[") && !trimmed.endsWith("]"))
    }
}

