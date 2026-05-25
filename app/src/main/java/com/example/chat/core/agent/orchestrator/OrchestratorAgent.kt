package com.example.chat.core.agent.orchestrator

import android.content.Context
import com.example.chat.core.agent.model.BaseAgent
import com.example.chat.core.agent.gateway.ActionRouter
import com.example.chat.core.agent.gateway.AgentGateway
import com.example.chat.core.agent.gateway.GatewayResult
import com.example.chat.core.agent.gateway.RequestValidator
import com.example.chat.core.agent.gateway.ResponseFormatter
import com.example.chat.core.agent.gateway.handler.AskUserHandler
import com.example.chat.core.agent.gateway.handler.DAGExecutor
import com.example.chat.core.agent.gateway.handler.FinishHandler
import com.example.chat.core.agent.gateway.handler.SpawnAgentHandler
import com.example.chat.core.agent.gateway.handler.SpawnParallelHandler
import com.example.chat.core.agent.model.action.AgentAction
import com.example.chat.core.agent.model.AgentCallback
import com.example.chat.core.agent.model.config.AgentConfig
import com.example.chat.core.agent.model.AgentInput
import com.example.chat.core.agent.model.AgentOutput
import com.example.chat.core.agent.model.action.ReActStep
import com.example.chat.core.agent.model.subagent.SubAgentResult
import com.example.chat.core.agent.model.config.TerminateReason
import com.example.chat.core.agent.model.config.TerminationDetector
import com.example.chat.core.agent.infra.ContextCompressor
import com.example.chat.core.agent.protocol.AgentRequest
import com.example.chat.core.agent.protocol.AgentSpec
import com.example.chat.core.agent.protocol.ProtocolRegistry
import com.example.chat.core.agent.protocol.RequestAction
import com.example.chat.core.agent.protocol.markdown.MarkdownV1Protocol
import com.example.chat.core.agent.protocol.toolcall.ToolCallV2Protocol
import com.example.chat.core.agent.sub.SubAgentSpawner
import com.example.chat.core.agent.skill.AgentSkillLoader
import com.example.chat.core.agent.skill.McpSkillGenerator
import com.example.chat.core.agent.tool.ToolExecutor
import com.example.chat.core.response.ResponseGenerator
import com.example.chat.core.response.ResponseToolCall
import com.google.gson.Gson
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import javax.inject.Inject
import javax.inject.Singleton

/**
 * 主编排器 Agent
 *
 * TAO 循环，决定 spawn_agent / spawn_parallel / finish。
 * 替代原 ReActAgent。
 */
@Singleton
class OrchestratorAgent @Inject constructor(
    @ApplicationContext private val context: Context,
    private val planner: OrchestratorPlanner,
    private val spawner: SubAgentSpawner,
    private val contextCompressor: ContextCompressor,
    private val agentSkillLoader: AgentSkillLoader,
    private val mcpSkillGenerator: McpSkillGenerator,
    private val gson: Gson
) : BaseAgent() {

    override val id: String = "orchestrator_agent"
    override val name: String = "编排器Agent"
    override val description: String = "主编排器，通过委派子Agent完成复杂任务"

    /** 确保协议已注册（幂等） */
    private fun ensureProtocolsRegistered() {
        if (ProtocolRegistry.get("markdown-v1") == null) {
            val parser = OrchestratorOutputParser(gson)
            ProtocolRegistry.register(MarkdownV1Protocol(parser))
        }
        if (ProtocolRegistry.get("toolcall-v2") == null) {
            val skillIds = agentSkillLoader.loadAllSkillEntries().map { it.metadata.id }
            val formatContent = agentSkillLoader.loadSkill("orchestrator_toolcall_format")
            ProtocolRegistry.register(
                ToolCallV2Protocol(
                    availableSkillIds = skillIds,
                    gson = gson,
                    formatSkillContent = formatContent
                )
            )
        }
    }

    /** Gateway 基础设施 */
    private val gateway: AgentGateway by lazy {
        ensureProtocolsRegistered()

        // 构建 Gateway 及其依赖
        val dagExecutor = DAGExecutor(spawner, gson)
        val spawnAgentHandler = SpawnAgentHandler(spawner)
        val spawnParallelHandler = SpawnParallelHandler(spawner, dagExecutor, gson)
        val finishHandler = FinishHandler()
        val askUserHandler = AskUserHandler()
        val router = ActionRouter(spawnAgentHandler, spawnParallelHandler, finishHandler, askUserHandler)
        val validator = RequestValidator()
        val responseFormatter = ResponseFormatter()
        AgentGateway(validator, router, responseFormatter)
    }

    suspend fun run(
        input: AgentInput,
        config: AgentConfig,
        toolExecutionCallback: ResponseGenerator.ToolExecutionCallback? = null,
        agentCallback: AgentCallback? = null
    ): AgentOutput = withContext(Dispatchers.IO) {
        val steps = mutableListOf<ReActStep>()
        val allToolCalls = mutableListOf<ResponseToolCall>()
        var totalTokens = 0

        try {
        // 确保协议已注册
        ensureProtocolsRegistered()

        // 刷新动态 MCP skill，确保与当前服务器状态同步
        mcpSkillGenerator.refreshMcpSkills()

        // 获取当前协议（优先使用最新注册的 ToolCallV2）
        val currentProtocol = ProtocolRegistry.current()
        logD("当前协议: ${currentProtocol.version}")

        val scratchpad = mutableListOf<ReActStep>()
        val maxSteps = config.terminationPolicy.maxSteps
        val terminationDetector = TerminationDetector(config.terminationPolicy)
        // 缓存子代理的完整执行步骤，用于续接时做分层压缩（而非文本截断）
        val subAgentStepsCache = mutableMapOf<String, List<ReActStep>>()

        for (stepIndex in 1..maxSteps) {
            // 取消检查：用户点击停止时快速退出
            ensureActive()

            val stepStart = System.currentTimeMillis()

            // 0. 上下文压缩：分层压缩执行记录
            val compressedContext = contextCompressor.compress(scratchpad, config.contextCharBudget)

            // 1. Plan（使用压缩后的上下文，传入当前协议）
            val planResult = planner.plan(input, config, compressedContext, stepIndex, currentProtocol)
            totalTokens += planResult.tokensUsed
            agentCallback?.onThought(stepIndex, planResult.thought)

            val action = planResult.action
            val toolCallRequest = planResult.request

            // 1.5 动态终止检测
            val actionSummary = if (toolCallRequest != null) {
                // Tool Call 模式：从 request.action 提取摘要
                when (val reqAction = toolCallRequest.action) {
                    is RequestAction.SpawnAgent -> "spawn:${reqAction.skillId}:${reqAction.prompt.take(30)}"
                    is RequestAction.SpawnParallel -> "parallel:${reqAction.agents.size}"
                    is RequestAction.AskUser -> "ask_user:${reqAction.question.take(30)}"
                    is RequestAction.Finish -> "finish"
                }
            } else {
                // Markdown 模式
                when (action) {
                    is AgentAction.SpawnAgent -> "spawn:${action.skillId ?: "unknown"}:${action.prompt.take(30)}"
                    is AgentAction.SpawnParallel -> "parallel:${action.agents.size}"
                    is AgentAction.AskUser -> "ask_user:${action.question.take(30)}"
                    is AgentAction.Finish -> "finish"
                    is AgentAction.ToolCall -> "tool:${action.tool}"
                    null -> "null"
                }
            }
            terminationDetector.recordAction(actionSummary)

            val isFinish = (toolCallRequest?.action is RequestAction.Finish) || (action is AgentAction.Finish)
            val terminateReason = terminationDetector.shouldTerminate(stepIndex, planResult.confidence)
            if (terminateReason != null && !isFinish) {
                val reason = when (terminateReason) {
                    is TerminateReason.ConfidenceReached ->
                        "置信度达标(${terminateReason.confidence})"
                    is TerminateReason.Stalled ->
                        "检测到原地踏步: ${terminateReason.repeatedAction}"
                    TerminateReason.MaxStepsReached ->
                        "已达最大步数"
                }
                logW("动态终止: $reason")
                val answer = planResult.thought
                val step = ReActStep(stepIndex, "[$reason] $answer", AgentAction.Finish(answer), null,
                    System.currentTimeMillis() - stepStart)
                steps.add(step)
                val finalAnswer = ToolExecutor.stripEmojis(answer)
                val output = AgentOutput(finalAnswer, allToolCalls, steps, totalTokens)
                agentCallback?.onFinish(output)
                return@withContext output
            }

            // 2. Finish 处理（两种模式统一）
            if (toolCallRequest?.action is RequestAction.Finish) {
                val answer = (toolCallRequest.action as RequestAction.Finish).answer
                val step = ReActStep(stepIndex, planResult.thought, AgentAction.Finish(answer), null,
                    System.currentTimeMillis() - stepStart)
                steps.add(step)
                val finalAnswer = ToolExecutor.stripEmojis(answer)
                val output = AgentOutput(finalAnswer, allToolCalls, steps, totalTokens)
                agentCallback?.onFinish(output)
                return@withContext output
            }
            if (action == null && toolCallRequest == null || action is AgentAction.Finish) {
                val answer = (action as? AgentAction.Finish)?.answer ?: planResult.thought
                val step = ReActStep(stepIndex, planResult.thought, action, null,
                    System.currentTimeMillis() - stepStart)
                steps.add(step)
                val finalAnswer = ToolExecutor.stripEmojis(answer)
                val output = AgentOutput(finalAnswer, allToolCalls, steps, totalTokens)
                agentCallback?.onFinish(output)
                return@withContext output
            }

            // 3. Execute: 通过 Gateway 分发执行
            // 构建 Gateway 请求：Tool Call 模式直接使用，Markdown 模式转换
            val request: AgentRequest
            if (toolCallRequest != null) {
                request = toolCallRequest
                // Tool Call 模式：从 request 推导 action 用于灵动岛通知
                val inferredAction = requestActionToAgentAction(toolCallRequest.action)
                agentCallback?.onActionStart(stepIndex, inferredAction)
                notifyDynamicIslandStart(inferredAction, toolExecutionCallback)
            } else {
                val converted = actionToRequest(action!!)
                if (converted == null) {
                    logW("Unexpected action type in orchestrator: ${action::class.simpleName}")
                    val step = ReActStep(stepIndex, planResult.thought, action, "错误: 不支持的动作类型",
                        System.currentTimeMillis() - stepStart)
                    steps.add(step)
                    scratchpad.add(step)
                    continue
                }
                request = converted
                agentCallback?.onActionStart(stepIndex, action)
                notifyDynamicIslandStart(action, toolExecutionCallback)
            }

            // Prompt 增强 lambda：捕获当前 input 和 stepsCache
            val isSpawnAgent = request.action is RequestAction.SpawnAgent
            val spawnSkillId = (request.action as? RequestAction.SpawnAgent)?.skillId
            val enrichPrompt: suspend (String) -> String = { prompt ->
                val enriched = enrichPromptWithContext(prompt, input)
                if (isSpawnAgent) {
                    injectContinuationContext(enriched, spawnSkillId, subAgentStepsCache)
                } else {
                    enriched
                }
            }

            // Gateway 分发
            val gatewayResult = gateway.processRequest(
                request = request,
                sessionId = input.sessionId,
                maxStepsPerAgent = config.subAgentMaxSteps,
                timeoutMs = config.subAgentTimeoutMs,
                parentStepIndex = stepIndex,
                callback = agentCallback,
                toolExecutionCallback = toolExecutionCallback,
                enrichPrompt = enrichPrompt
            )

            // 处理 Gateway 结果
            val observation: String
            when (gatewayResult) {
                is GatewayResult.Success -> {
                    // 累积 tokens 和 tool calls
                    for (result in gatewayResult.rawSubAgentResults) {
                        totalTokens += result.tokensUsed
                        allToolCalls.addAll(result.toolCalls)
                    }

                    // 更新子代理步骤缓存
                    val effectiveAction = action ?: toolCallRequest?.let { requestActionToAgentAction(it.action) }
                    if (effectiveAction != null) {
                        updateStepsCache(effectiveAction, gatewayResult.rawSubAgentResults, subAgentStepsCache)
                    }

                    // 记录执行结果用于复合置信度评估
                    terminationDetector.recordOutcome(
                        TerminationDetector.StepOutcome(
                            hasObservation = true,
                            isSuccess = gatewayResult.response.success
                        )
                    )

                    observation = gatewayResult.formattedObservation
                }
                is GatewayResult.ValidationError -> {
                    observation = "请求验证失败: ${gatewayResult.errors.joinToString("; ")}"
                }
                is GatewayResult.ParseError -> {
                    observation = "协议解析失败: ${gatewayResult.message}"
                }
            }

            // 灵动岛通知：完成
            val effectiveAction = action ?: toolCallRequest?.let { requestActionToAgentAction(it.action) }
            if (effectiveAction != null) {
                notifyDynamicIslandResult(effectiveAction, observation, gatewayResult, toolExecutionCallback)
            }

            agentCallback?.onObservation(stepIndex, observation)

            val step = ReActStep(stepIndex, planResult.thought, effectiveAction, observation,
                System.currentTimeMillis() - stepStart)
            steps.add(step)
            scratchpad.add(step)
        }

        logW("超过最大步数 $maxSteps")
        val lastThought = steps.lastOrNull()?.thought ?: "抱歉，处理时间过长"
        val finalAnswer = ToolExecutor.stripEmojis(lastThought)
        AgentOutput(finalAnswer, allToolCalls, steps, totalTokens)
        } catch (e: CancellationException) {
            logW("编排器被用户取消")
            AgentOutput("任务已取消", allToolCalls, steps, totalTokens)
        }
    }

    /**
     * 将 AgentAction 转换为 Gateway 统一的 AgentRequest
     */
    private fun actionToRequest(action: AgentAction): AgentRequest? {
        val requestAction = when (action) {
            is AgentAction.SpawnAgent -> RequestAction.SpawnAgent(
                skillId = action.skillId ?: "",
                prompt = action.prompt,
                maxSteps = action.maxSteps
            )
            is AgentAction.SpawnParallel -> RequestAction.SpawnParallel(
                agents = action.agents.map { agent ->
                    AgentSpec(
                        id = agent.agentId,
                        skillId = agent.skillId ?: "",
                        prompt = agent.prompt,
                        maxSteps = agent.maxSteps,
                        dependsOn = agent.dependsOn
                    )
                }
            )
            is AgentAction.AskUser -> RequestAction.AskUser(
                question = action.question,
                options = action.options,
                context = action.context
            )
            is AgentAction.Finish -> RequestAction.Finish(
                answer = action.answer
            )
            else -> return null
        }
        return AgentRequest(
            protocolVersion = "markdown-v1",
            thought = null,
            confidence = null,
            action = requestAction
        )
    }

    /**
     * RequestAction → AgentAction 反向映射
     *
     * Tool Call 模式下，PlanResult 只有 request 没有 action，
     * 灵动岛通知和步骤缓存需要 AgentAction，此方法做转换。
     */
    private fun requestActionToAgentAction(requestAction: RequestAction): AgentAction {
        return when (requestAction) {
            is RequestAction.SpawnAgent -> AgentAction.SpawnAgent(
                prompt = requestAction.prompt,
                maxSteps = requestAction.maxSteps,
                skillId = requestAction.skillId
            )
            is RequestAction.SpawnParallel -> AgentAction.SpawnParallel(
                agents = requestAction.agents.map { spec ->
                    AgentAction.SpawnAgent(
                        prompt = spec.prompt,
                        maxSteps = spec.maxSteps,
                        skillId = spec.skillId,
                        agentId = spec.id,
                        dependsOn = spec.dependsOn
                    )
                }
            )
            is RequestAction.Finish -> AgentAction.Finish(answer = requestAction.answer)
            is RequestAction.AskUser -> AgentAction.AskUser(
                question = requestAction.question,
                options = requestAction.options ?: emptyList(),
                context = requestAction.context ?: ""
            )
        }
    }

    /**
     * 灵动岛通知：动作开始
     */
    private fun notifyDynamicIslandStart(
        action: AgentAction,
        toolExecutionCallback: ResponseGenerator.ToolExecutionCallback?
    ) {
        when (action) {
            is AgentAction.SpawnAgent -> {
                toolExecutionCallback?.onToolStart("spawn_agent", gson.toJson(mapOf(
                    "prompt" to action.prompt.take(80),
                    "skill_id" to (action.skillId ?: "")
                )))
            }
            is AgentAction.SpawnParallel -> {
                val parallelPrompts = action.agents.map { it.prompt.take(40) }
                val hasDAG = action.agents.any { it.dependsOn.isNotEmpty() }
                toolExecutionCallback?.onToolStart("spawn_parallel", gson.toJson(mapOf(
                    "count" to action.agents.size,
                    "prompts" to parallelPrompts,
                    "has_dag" to hasDAG
                )))
            }
            is AgentAction.AskUser -> {
                toolExecutionCallback?.onToolStart("ask_user", gson.toJson(mapOf(
                    "question" to action.question.take(80)
                )))
            }
            else -> {}
        }
    }

    /**
     * 灵动岛通知：动作完成
     */
    private fun notifyDynamicIslandResult(
        action: AgentAction,
        observation: String,
        gatewayResult: GatewayResult,
        toolExecutionCallback: ResponseGenerator.ToolExecutionCallback?
    ) {
        val isError = gatewayResult !is GatewayResult.Success || !gatewayResult.response.success
        when (action) {
            is AgentAction.SpawnAgent -> {
                toolExecutionCallback?.onToolResult("spawn_agent", observation.take(100), isError)
            }
            is AgentAction.SpawnParallel -> {
                if (gatewayResult is GatewayResult.Success) {
                    val results = gatewayResult.rawSubAgentResults
                    val summary = "${results.count { it.success }}/${results.size} 完成"
                    toolExecutionCallback?.onToolResult("spawn_parallel", summary, isError)
                } else {
                    toolExecutionCallback?.onToolResult("spawn_parallel", observation.take(100), true)
                }
            }
            is AgentAction.AskUser -> {
                toolExecutionCallback?.onToolResult("ask_user", observation.take(100), isError)
            }
            else -> {}
        }
    }

    /**
     * 更新子代理步骤缓存：失败时保留供续接，成功时清除防止跨任务污染
     */
    private fun updateStepsCache(
        action: AgentAction,
        results: List<SubAgentResult>,
        cache: MutableMap<String, List<ReActStep>>
    ) {
        when (action) {
            is AgentAction.SpawnAgent -> {
                if (!action.skillId.isNullOrEmpty()) {
                    val result = results.firstOrNull()
                    if (result != null && !result.success && result.steps.isNotEmpty()) {
                        cache[action.skillId] = result.steps
                    } else {
                        cache.remove(action.skillId)
                    }
                }
            }
            is AgentAction.SpawnParallel -> {
                for ((index, result) in results.withIndex()) {
                    val skillId = action.agents.getOrNull(index)?.skillId
                    if (!skillId.isNullOrEmpty()) {
                        if (!result.success && result.steps.isNotEmpty()) {
                            cache[skillId] = result.steps
                        } else {
                            cache.remove(skillId)
                        }
                    }
                }
            }
            else -> {}
        }
    }

    /**
     * 将编排器已有的上下文信息（位置、时间等）自动追加到子代理 prompt
     *
     * 解决跨 skill 信息依赖问题：子代理不需要调用 getLocation 等工具，
     * 编排器直接把已知的上下文注入到 prompt 中。
     */
    private fun enrichPromptWithContext(prompt: String, input: AgentInput): String {
        val contextParts = mutableListOf<String>()

        // 注入当前时间
        val now = java.time.LocalDateTime.now()
        val formatter = java.time.format.DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm")
        val dayOfWeek = now.dayOfWeek.getDisplayName(java.time.format.TextStyle.FULL, java.util.Locale.CHINESE)
        contextParts.add("当前时间：${now.format(formatter)} $dayOfWeek")

        // 注入位置信息（暂时禁用，测试 askUser 集成）
        // input.locationInfo?.let { loc ->
        //     val parts = mutableListOf<String>()
        //     if (!loc.city.isNullOrEmpty()) parts.add("城市: ${loc.city}")
        //     if (!loc.address.isNullOrEmpty()) parts.add("地址: ${loc.address}")
        //     if (loc.latitude != 0.0 && loc.longitude != 0.0) {
        //         parts.add("经纬度: ${loc.latitude}, ${loc.longitude}")
        //     }
        //     if (parts.isNotEmpty()) {
        //         contextParts.add("用户当前位置：${parts.joinToString("，")}")
        //     }
        // }

        return "$prompt\n\n## 上下文信息\n${contextParts.joinToString("\n")}"
    }

    /**
     * 注入续接上下文：当 subAgentStepsCache 中有同 skillId 的前次执行步骤时，
     * 对其做分层压缩后追加到新 SubAgent 的 prompt，避免新 SubAgent 从头开始。
     *
     * 只保留工具调用（名称+参数+结果）和退出信息，不保留 LLM thought。
     * 压缩策略：
     * - ≤3 步：全部保留（observation 限 1000 字符）
     * - 4~6 步：早期工具调用精简（参数 60 字符 + 结果 200 字符），最近 2 步完整
     * - >6 步：最早步骤仅保留动作链，中间精简，最近 2 步完整
     */
    private fun injectContinuationContext(
        prompt: String,
        skillId: String?,
        stepsCache: Map<String, List<ReActStep>>
    ): String {
        if (skillId.isNullOrEmpty()) return prompt

        val previousSteps = stepsCache[skillId] ?: return prompt
        if (previousSteps.isEmpty()) return prompt

        // H2: 检测前次步骤中的重复失败模式，若检测到则注入"换策略"指令
        val failurePattern = detectFailurePattern(previousSteps)
        if (failurePattern != null) {
            return buildString {
                append(prompt)
                appendLine("\n\n## 前次执行失败摘要")
                appendLine("上一次子代理因重复失败未完成任务：$failurePattern")
                appendLine("**重要**：之前的方法已失败，你必须换用不同的策略。")
                appendLine("先用感知工具确认当前状态，再尝试新的操作路径。")
            }
        }

        val compressed = compressStepsForContinuation(previousSteps)

        return buildString {
            append(prompt)
            appendLine()
            appendLine()
            appendLine("## 前次执行记录（同类型子代理的续接）")
            appendLine("**注意**：以下是前次同类型子代理的执行记录。如果与你当前任务无关，请忽略并从头开始。")
            appendLine("上一次子代理已执行了以下操作但未完成（步数用尽），你需要基于当前屏幕状态继续，不要重复已完成的操作：")
            appendLine()
            appendLine(compressed)
            appendLine()
            appendLine("**重要**：请先调用感知工具（如 getUITree）确认当前屏幕状态，再决定下一步操作。不要假设需要从头开始。")
        }
    }

    /**
     * 对子代理的执行步骤做分层压缩，生成续接摘要
     *
     * 只保留工具调用+结果，不保留 LLM thought（对续接无用）。
     * 最后一步（无论是 Finish 还是工具调用）完整保留，作为退出时的状态。
     *
     * 三级压缩：
     * - 摘要层：最早步骤压缩为动作链（如 "launchApp()→getUITree()→tap()"）
     * - 精简层：中间步骤保留工具名+参数摘要+结果（200字符）
     * - 完整层：最近2不保留工具名+完整参数+结果（1000字符）
     */
    private fun compressStepsForContinuation(steps: List<ReActStep>): String {
        val sb = StringBuilder()

        if (steps.size <= 3) {
            // 少量步骤：全部保留工具信息
            for (step in steps) {
                appendStepFull(sb, step)
            }
            return sb.toString().trimEnd()
        }

        val keepRecent = 2
        val recentSteps = steps.takeLast(keepRecent)
        val earlierSteps = steps.dropLast(keepRecent)

        if (steps.size <= 6) {
            // 中等步数：早期精简 + 最近完整
            sb.appendLine("### 早期操作")
            for (step in earlierSteps) {
                appendStepCondensed(sb, step)
            }
        } else {
            // 大量步数：最早动作链 + 中间精简 + 最近完整
            val toSummarize = earlierSteps.dropLast(2)
            val middleSteps = earlierSteps.takeLast(2)

            sb.appendLine("### 动作链")
            sb.appendLine(toSummarize.joinToString("→") { describeAction(it) })
            sb.appendLine()
            sb.appendLine("### 中间操作")
            for (step in middleSteps) {
                appendStepCondensed(sb, step)
            }
        }

        sb.appendLine()
        sb.appendLine("### 最近操作")
        for (step in recentSteps) {
            appendStepFull(sb, step)
        }

        return sb.toString().trimEnd()
    }

    /** 完整输出一步：工具名+参数+结果（observation 限 1000 字符） */
    private fun appendStepFull(sb: StringBuilder, step: ReActStep) {
        val action = step.action
        when (action) {
            is AgentAction.ToolCall -> {
                sb.appendLine("- ${action.tool}(${formatArgs(action.args)})")
                step.observation?.let { obs ->
                    sb.appendLine("  → ${obs.take(1000)}")
                }
            }
            is AgentAction.Finish -> {
                sb.appendLine("- finish: ${action.answer}")
            }
            else -> {
                // SpawnAgent/SpawnParallel 不会出现在子代理步骤中，但防御性保留
                sb.appendLine("- ${describeAction(step)}")
                step.observation?.let { obs ->
                    sb.appendLine("  → ${obs.take(1000)}")
                }
            }
        }
    }

    /** 精简输出一步：工具名+参数摘要+结果（observation 限 200 字符，错误 400） */
    private fun appendStepCondensed(sb: StringBuilder, step: ReActStep) {
        val action = step.action
        when (action) {
            is AgentAction.ToolCall -> {
                sb.appendLine("- ${action.tool}(${formatArgs(action.args, maxLength = 60)})")
                step.observation?.let { obs ->
                    val isError = obs.startsWith("错误:") || obs.startsWith("错误：")
                    val limit = if (isError) 400 else 200
                    sb.appendLine("  → ${obs.take(limit)}")
                }
            }
            is AgentAction.Finish -> {
                sb.appendLine("- finish: ${action.answer.take(200)}")
            }
            else -> {
                sb.appendLine("- ${describeAction(step)}")
            }
        }
    }

    /** 格式化工具参数为简洁字符串 */
    private fun formatArgs(args: Map<String, Any?>, maxLength: Int = 200): String {
        val str = args.entries.joinToString(", ") { (k, v) ->
            val value = when (v) {
                is String -> "\"${v.take(50)}\""
                else -> v.toString()
            }
            "$k=$value"
        }
        return if (str.length > maxLength) str.take(maxLength) + "..." else str
    }

    /** 描述步骤中的动作，用于摘要和压缩输出 */
    private fun describeAction(step: ReActStep): String {
        return when (val action = step.action) {
            is AgentAction.ToolCall -> "${action.tool}()"
            is AgentAction.SpawnAgent -> "spawn(${action.skillId ?: "auto"})"
            is AgentAction.SpawnParallel -> "parallel(${action.agents.size})"
            is AgentAction.AskUser -> "ask_user()"
            is AgentAction.Finish -> "finish"
            null -> "think"
        }
    }

    /**
     * 检测前次执行步骤中的重复失败模式
     *
     * 返回失败描述（非 null 表示检测到重复失败），调用方据此注入"换策略"指令。
     * 检测规则：
     * - 最后 3 步中 ≥2 步是同一工具的错误结果
     * - 最后 3 步动作完全相同（重复循环）
     */
    private fun detectFailurePattern(steps: List<ReActStep>): String? {
        if (steps.size < 2) return null
        val recent = steps.takeLast(3)

        // 检测同一工具连续失败
        val errorSteps = recent.filter { step ->
            val obs = step.observation ?: ""
            obs.startsWith("错误:") || obs.startsWith("错误：") ||
                obs.contains("Error") || obs.contains("error:")
        }
        if (errorSteps.size >= 2) {
            val toolNames = errorSteps.mapNotNull { (it.action as? AgentAction.ToolCall)?.tool }
            if (toolNames.isNotEmpty() && toolNames.distinct().size == 1) {
                return "工具 ${toolNames.first()} 连续失败 ${errorSteps.size} 次"
            }
        }

        // 检测完全相同的动作重复
        if (recent.size >= 3) {
            val actionDescs = recent.map { describeAction(it) }
            if (actionDescs.distinct().size == 1) {
                return "连续 ${recent.size} 步执行相同操作: ${actionDescs.first()}"
            }
        }

        return null
    }
}
