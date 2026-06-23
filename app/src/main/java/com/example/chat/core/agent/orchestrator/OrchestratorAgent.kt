package com.example.chat.core.agent.orchestrator

import android.content.Context
import android.util.Log
import com.example.chat.core.agent.infra.ContextCompressor
import com.example.chat.core.agent.infra.ObservationUtils
import com.example.chat.core.agent.model.AgentCallback
import com.example.chat.core.agent.model.AgentInput
import com.example.chat.core.agent.model.AgentOutput
import com.example.chat.core.agent.model.BaseAgent
import com.example.chat.core.agent.model.action.AgentAction
import com.example.chat.core.agent.model.action.ExecutionPlan
import com.example.chat.core.agent.model.action.PlannedStep
import com.example.chat.core.agent.model.action.ReActStep
import com.example.chat.core.agent.model.config.AgentConfig
import com.example.chat.core.agent.gateway.GatewayResult
import com.example.chat.core.agent.humanassist.AskUserReason
import com.example.chat.core.agent.humanassist.FailureDetector
import com.example.chat.core.agent.humanassist.HumanAssistManager
import com.example.chat.core.agent.protocol.ProtocolRegistry
import com.example.chat.core.agent.protocol.toolcall.PlannerToolCallProtocol
import com.example.chat.core.agent.skill.AgentSkillLoader
import com.example.chat.core.agent.skill.McpSkillGenerator
import com.example.chat.core.agent.sub.statemachine.SubAgentTermination
import com.example.chat.core.agent.tool.ToolExecutor
import com.example.chat.core.response.ResponseGenerator
import com.example.chat.core.response.ResponseToolCall
import com.example.chat.core.agent.infra.trace.AgentTracer
import com.example.chat.core.agent.infra.trace.SpanKind
import com.example.chat.infra.service.accessibility.UITreeAccessibilityService
import com.example.chat.infra.storage.PreferencesStorage
import com.google.gson.Gson
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.supervisorScope
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Main orchestration state machine.
 *
 * Architecture:
 * - Planner: no tools, decides the next protocol action.
 * - Executor: owns dispatch tools and executes planned actions.
 * - Reviewer: owns finish/termination/failure policy.
 */
@Singleton
class OrchestratorAgent @Inject constructor(
    @ApplicationContext private val context: Context,
    private val planner: OrchestratorPlanner,
    private val executor: OrchestratorExecutor,
    private val reviewer: OrchestratorReviewer,
    private val contextCompressor: ContextCompressor,
    private val agentSkillLoader: AgentSkillLoader,
    private val mcpSkillGenerator: McpSkillGenerator,
    private val preferencesStorage: PreferencesStorage,
    private val tracer: AgentTracer,
    private val gson: Gson
) : BaseAgent() {

    companion object {
        private const val FLOW_TAG = "AgentFlow"
        /** replan prompt 中最多注入的资产条数（避免 prompt 过长） */
        private const val MAX_ASSETS_IN_PROMPT = 8

        /**
         * 选择最终回复文本。
         *
         * 批量规划模式下，finish 步骤的 answer 由 Planner 在执行前盲写，无法包含子代理的真实结果。
         * 因此：当 finish 的前一步是成功的子代理执行（spawn_agent/spawn_parallel）且有非空 observation 时，
         * 优先采用真实 observation，避免 Planner 盲写答案（包括"没拿到数据"之类的悲观文案）覆盖真实数据。
         * 其余情况维持原有逻辑：非占位的 answer 优先，否则回退 observation。
         *
         * 注意：observation 文本中由 ToolCallV2Protocol 注入的内部标签（[成功 子agent xxx] 等）
         * 通过 ObservationUtils.stripInternalLabels 统一剥离，避免泄漏给用户。
         */
        internal fun selectFinalAnswer(
            plannerAnswer: String,
            isPlaceholder: Boolean,
            lastAction: AgentAction?,
            lastObservation: String?
        ): String {
            val lastWasSuccessfulAgent =
                (lastAction is AgentAction.SpawnAgent || lastAction is AgentAction.SpawnParallel) &&
                    !lastObservation.isNullOrBlank() &&
                    !ObservationUtils.hasFailureSignal(lastObservation)
            return when {
                lastWasSuccessfulAgent && !lastObservation.isNullOrBlank() -> ObservationUtils.stripInternalLabels(lastObservation)
                plannerAnswer.isNotBlank() && !isPlaceholder -> plannerAnswer
                !lastObservation.isNullOrBlank() -> ObservationUtils.stripInternalLabels(lastObservation)
                else -> plannerAnswer
            }
        }
    }

    override val id: String = "orchestrator_agent"
    override val name: String = "编排器Agent"
    override val description: String = "主编排器，通过规划、执行、评审三层完成复杂任务"

    /** 上次注册协议时的 skillIds 缓存，避免每次 run() 都重复创建协议实例 */
    @Volatile
    private var lastRegisteredSkillIds: List<String>? = null

    /**
     * 强制下次 run() 重新注册协议（Planner / ToolCall）。
     *
     * 调用场景：用户在 [com.example.chat.ui.settings.skill.SkillsActivity] 启用/禁用/删除
     * skill 后，下一次编排必须看到新的可用 skill 列表，否则协议仍引用旧的 availableSkillIds。
     */
    fun invalidateProtocolCache() {
        lastRegisteredSkillIds = null
    }

    private fun ensureProtocolsRegistered() {
        // 计算当前可用 skill 列表（依赖无障碍服务状态）
        val a11yEnabled = UITreeAccessibilityService.isServiceEnabled()
        val skillIds = agentSkillLoader.loadAvailableSkillEntries()
            .filter { skill ->
                when (skill.skillDir) {
                    "device_control_a11y" -> a11yEnabled
                    "device_control_vision" -> !a11yEnabled
                    else -> true
                }
            }
            .map { it.skillDir }

        // 仅在 skill 列表变化时重新注册 Planner 协议
        if (skillIds == lastRegisteredSkillIds) return

        // Planner 专用协议：注入 orchestrator_planner.md 内容指导 LLM 生成执行计划
        // 注意：orchestrator_planner.md 位于 assets/prompts/orchestrator/，不是 skill 目录，
        // 必须直接从 assets 读取，不能用 AgentSkillLoader.loadSkill
        val plannerFormatContent = readPromptAsset("orchestrator_planner.md")
        ProtocolRegistry.register(
            PlannerToolCallProtocol(
                availableSkillIds = skillIds,
                gson = gson,
                plannerFormatContent = plannerFormatContent
            )
        )

        lastRegisteredSkillIds = skillIds
        Log.d(FLOW_TAG, "协议已注册/更新: skillIds=${skillIds.size} 个")
    }

    /**
     * 从 assets/prompts/orchestrator/ 读取提示词 md 文件
     */
    private fun readPromptAsset(filename: String): String = try {
        context.assets.open("prompts/orchestrator/$filename").bufferedReader().use { it.readText() }
    } catch (e: Exception) {
        Log.w(FLOW_TAG, "加载 prompts/orchestrator/$filename 失败: ${e.message}")
        ""
    }

    suspend fun run(
        input: AgentInput,
        config: AgentConfig,
        toolExecutionCallback: ResponseGenerator.ToolExecutionCallback? = null,
        agentCallback: AgentCallback? = null,
        messageId: String? = null
    ): AgentOutput = withContext(Dispatchers.IO) {
        tracer.trace("orchestrator", traceId = messageId, attributes = mapOf(
            "sessionId" to (input.sessionId ?: ""),
            "userMessage" to input.userMessage.take(100)
        )) {
            // 同步 AskUser 超时配置到 HumanAssistManager
            HumanAssistManager.userResponseTimeoutMs = preferencesStorage.askUserTimeoutSeconds * 1000L

            val steps = mutableListOf<ReActStep>()
            val allToolCalls = mutableListOf<ResponseToolCall>()
        val agentStartedAt = System.currentTimeMillis()

        val ctx = TierExecutionState(
            steps = steps,
            scratchpad = mutableListOf(),
            stateSignatures = mutableListOf(),
            allToolCalls = allToolCalls
        )

        // P0: 全局超时保护 — 超过 orchestratorTimeoutMs 后返回降级结果
        val timedResult = withTimeoutOrNull(config.orchestratorTimeoutMs) {
            runInternal(input, config, toolExecutionCallback, agentCallback, messageId,
                steps, allToolCalls, ctx, agentStartedAt)
        }

        if (timedResult != null) {
            timedResult
        } else {
            // 超时：用已收集的 steps 构建降级结果（steps/allToolCalls/ctx 由 runInternal 内部修改，引用类型因此可见）
            Log.w(FLOW_TAG, "══════ ORCHESTRATOR TIMEOUT (${config.orchestratorTimeoutMs}ms) ══════ steps=${steps.size} tokens=${ctx.executorTokens}")
            val fallbackAnswer = ToolExecutor.stripEmojis(
                if (steps.isNotEmpty()) reviewer.fallbackOnMaxSteps(steps)
                else "抱歉，任务执行超时，请稍后重试。"
            )
            AgentOutput(
                finalAnswer = fallbackAnswer,
                toolCalls = allToolCalls,
                steps = steps,
                totalTokensUsed = ctx.executorTokens,
                plannerTokensUsed = 0,
                executorTokensUsed = ctx.executorTokens,
                contextPromptTokens = 0,
                startedAt = agentStartedAt
            )
        }
        } // tracer.trace("orchestrator") 结束
    }

    /**
     * run() 的核心逻辑，被 withTimeoutOrNull 包裹。
     * 提取为独立方法以便超时后能读取外层的 steps/allToolCalls/ctx 等可变状态。
     */
    private suspend fun runInternal(
        input: AgentInput,
        config: AgentConfig,
        toolExecutionCallback: ResponseGenerator.ToolExecutionCallback?,
        agentCallback: AgentCallback?,
        messageId: String?,
        steps: MutableList<ReActStep>,
        allToolCalls: MutableList<ResponseToolCall>,
        ctx: TierExecutionState,
        agentStartedAt: Long
    ): AgentOutput {
        var plannerTokens = 0
        var maxPlannerPromptTokens = 0

        try {
            mcpSkillGenerator.refreshMcpSkills()
            ensureProtocolsRegistered()

            val executionProtocol = ProtocolRegistry.current()
            val planningProtocol = ProtocolRegistry.get("planner-toolcall-v2") ?: executionProtocol
            logD("当前协议: planner=${planningProtocol.version}, executor=${executionProtocol.version}")
            Log.d(FLOW_TAG, "run.start session=${input.sessionId} planner=${planningProtocol.version} executor=${executionProtocol.version} maxSteps=${config.terminationPolicy.maxSteps}")
            val maxSteps = config.terminationPolicy.maxSteps
            val terminationChecker = TerminationChecker(config.terminationPolicy)
            val continuationManager = ContinuationManager(gson)
            val notifier = DynamicIslandNotifier(gson)

            // Phase 1: 批量规划 — 一次生成完整计划
            Log.i(FLOW_TAG, "══════ PLANNER START ══════")
            notifier.onPlanningStart(input.sessionId, toolExecutionCallback)
            val compressedContext = contextCompressor.compressByToken(ctx.scratchpad, config.contextTokenBudget)
            var plan = tracer.trace("planner", attributes = mapOf(
                "sessionId" to (input.sessionId ?: "")
            )) {
                planner.planBatch(input, config, compressedContext, planningProtocol, messageId)
            }
            plannerTokens += plan.tokensUsed
            maxPlannerPromptTokens = maxOf(maxPlannerPromptTokens, plan.promptTokens)
            agentCallback?.onPlannerFinish(plan.tokensUsed, plannerTokens)
            Log.i(FLOW_TAG, "══════ PLANNER END ══════ plannerTokens=$plannerTokens, steps=${plan.steps.size}, confidence=${plan.confidence}")
            notifier.onPlanningEnd(input.sessionId, plan.steps, toolExecutionCallback)
            plan.steps.forEachIndexed { i, s ->
                Log.d(FLOW_TAG, "  plan[$i] action=${s.action::class.simpleName} desc=${s.description.take(80)}")
            }
            agentCallback?.onThought(0, plan.thought)

            // Phase 2: 按计划逐步执行
            Log.i(FLOW_TAG, "══════ EXECUTOR START ══════")

            // 快速路径：简单聊天问题直接返回，跳过 Executor
            if (plan.isFastPath && plan.isDirectFinish()) {
                val action = plan.steps.first().action as AgentAction.Finish
                Log.i(FLOW_TAG, "══════ FAST PATH: 跳过 Executor，直接返回答案 ══════")
                Log.i(FLOW_TAG, "══════ EXECUTOR END (fast_finish) ══════ executorTokens=0")
                Log.i(FLOW_TAG, "══════ SUMMARY ══════ plannerTokens=$plannerTokens executorTokens=0 total=$plannerTokens")
                Log.d(FLOW_TAG, "fast_finish answer=${action.answer.take(160)}")

                val step = ReActStep(1, plan.thought, action, null, 0, agentStartedAt)
                steps.add(step)
                val output = AgentOutput(
                    finalAnswer = action.answer,  // 快速路径直接使用 Planner 的答案，不需要 stripEmojis
                    toolCalls = emptyList(),
                    steps = steps,
                    totalTokensUsed = plannerTokens,
                    plannerTokensUsed = plannerTokens,
                    executorTokensUsed = 0,
                    contextPromptTokens = maxPlannerPromptTokens,
                    isFastPath = true,
                    question = input.userMessage,  // 传递用户的原始问题
                    startedAt = agentStartedAt
                )
                Log.d(FLOW_TAG, "AgentOutput(fastPath): contextPromptTokens=$maxPlannerPromptTokens")
                agentCallback?.onFinish(output)
                return output
            }

            var globalStepIndex = 0

            // 按 DAG 依赖分层：同层步骤可并行执行，层间屏障同步
            var tiers = StepDAGScheduler.schedule(plan.steps)
            Log.d(FLOW_TAG, "DAG 分层: ${tiers.size} 层")

            var tierCursor = 0
            tierLoop@ while (tierCursor < tiers.size && globalStepIndex < maxSteps) {
                currentCoroutineContext().ensureActive()
                val tier = tiers[tierCursor]

                // ── 终止步骤处理（Finish）──
                val terminalStep = tier.firstOrNull { it.isTerminal() }
                if (terminalStep != null) {
                    globalStepIndex++
                    val stepStart = System.currentTimeMillis()
                    val action = terminalStep.action

                    if (action is AgentAction.Finish) {
                        val totalTokens = plannerTokens + ctx.executorTokens
                        Log.i(FLOW_TAG, "══════ EXECUTOR END (finish) ══════ executorTokens=${ctx.executorTokens}")
                        Log.i(FLOW_TAG, "══════ SUMMARY ══════ plannerTokens=$plannerTokens executorTokens=${ctx.executorTokens} total=$totalTokens")
                        val lastStep = ctx.scratchpad.lastOrNull { it.observation != null }
                        val finalAnswer = selectFinalAnswer(
                            plannerAnswer = action.answer,
                            isPlaceholder = OrchestratorOutputParser.isPlaceholderAnswer(action.answer),
                            lastAction = lastStep?.action,
                            lastObservation = lastStep?.observation
                        )
                        Log.d(FLOW_TAG, "step=$globalStepIndex plan.finish finalAnswer=${finalAnswer.take(160)}")
                        val step = ReActStep(globalStepIndex, plan.thought, action, null, System.currentTimeMillis() - stepStart, stepStart)
                        steps.add(step)
                        val output = AgentOutput(
                            finalAnswer = ToolExecutor.stripEmojis(finalAnswer),
                            toolCalls = allToolCalls,
                            steps = steps,
                            totalTokensUsed = totalTokens,
                            plannerTokensUsed = plannerTokens,
                            executorTokensUsed = ctx.executorTokens,
                            contextPromptTokens = maxPlannerPromptTokens,
                            question = input.userMessage,  // 传递用户的原始问题
                            startedAt = agentStartedAt
                        )
                        Log.d(FLOW_TAG, "AgentOutput(finish): contextPromptTokens=$maxPlannerPromptTokens")
                        agentCallback?.onFinish(output)
                        return output
                    }

                }

                // ── 同层步骤并行执行 ──
                Log.d(FLOW_TAG, "执行层 $tierCursor: ${tier.size} 个步骤 [${tier.map { it.stepIndex }}]")

                val tierResults: List<TierStepResult> = if (tier.size == 1) {
                    // 单步骤层：直接串行执行（避免不必要的协程开销）
                    val plannedStep = tier.first()
                    val myStepIndex = ++globalStepIndex
                    val stepStart = System.currentTimeMillis()
                    val action = plannedStep.action
                    val stepId = "step${plannedStep.stepIndex}"

                    Log.d(FLOW_TAG, "step=$myStepIndex planStep=${plannedStep.stepIndex} stepId=$stepId action=${action::class.simpleName}")
                    agentCallback?.onActionStart(myStepIndex, action)
                    notifier.onActionStart(action, input.sessionId, toolExecutionCallback)

                    val execution = tracer.trace("step:$stepId", attributes = mapOf(
                        "action" to action::class.simpleName.orEmpty(),
                        "stepIndex" to myStepIndex
                    )) {
                        executor.execute(
                            action = action, thought = plannedStep.description,
                            confidence = plan.confidence, protocolVersion = executionProtocol.version,
                            input = input, config = config, stepIndex = myStepIndex, stepId = stepId,
                            continuationManager = continuationManager, agentCallback = agentCallback,
                            toolExecutionCallback = toolExecutionCallback, messageId = messageId
                        )
                    }
                    listOf(TierStepResult(plannedStep, execution, myStepIndex, stepStart))
                } else {
                    // 多步骤层：并行执行（supervisorScope：单个步骤失败不影响兄弟步骤）
                    val stepIndexBase = globalStepIndex
                    supervisorScope {
                        tier.mapIndexed { indexInTier, plannedStep ->
                            val myStepIndex = stepIndexBase + indexInTier + 1
                            async {
                                val stepStart = System.currentTimeMillis()
                                val action = plannedStep.action
                                val stepId = "step${plannedStep.stepIndex}"

                                Log.d(FLOW_TAG, "step=$myStepIndex planStep=${plannedStep.stepIndex} stepId=$stepId action=${action::class.simpleName} [并行]")
                                agentCallback?.onActionStart(myStepIndex, action)
                                notifier.onActionStart(action, input.sessionId, toolExecutionCallback)

                                try {
                                    val execution = tracer.trace("step:$stepId", attributes = mapOf(
                                        "action" to action::class.simpleName.orEmpty(),
                                        "stepIndex" to myStepIndex,
                                        "parallel" to true
                                    )) {
                                        executor.execute(
                                            action = action, thought = plannedStep.description,
                                            confidence = plan.confidence, protocolVersion = executionProtocol.version,
                                            input = input, config = config, stepIndex = myStepIndex, stepId = stepId,
                                            continuationManager = continuationManager, agentCallback = agentCallback,
                                            toolExecutionCallback = toolExecutionCallback, messageId = messageId
                                        )
                                    }
                                    TierStepResult(plannedStep, execution, myStepIndex, stepStart)
                                } catch (e: CancellationException) {
                                    throw e  // 协程取消不吞掉
                                } catch (e: Exception) {
                                    Log.e(FLOW_TAG, "步骤 $myStepIndex 执行异常: ${e.message}", e)
                                    TierStepResult(
                                        plannedStep,
                                        OrchestratorExecutor.ExecutionResult(
                                            gatewayResult = null,
                                            observation = "执行异常: ${e.message}",
                                            success = false
                                        ),
                                        myStepIndex,
                                        stepStart
                                    )
                                }
                            }
                        }.map { it.await() }
                    }.also { globalStepIndex = stepIndexBase + tier.size }
                }

                // ── 屏障点 + 失败检测 + replan（提取到 processTierAndHandleFailures） ──
                val processResult = processTierAndHandleFailures(
                    tierResults = tierResults,
                    tierCursor = tierCursor,
                    plan = plan,
                    ctx = ctx,
                    input = input,
                    config = config,
                    planningProtocol = planningProtocol,
                    terminationChecker = terminationChecker,
                    notifier = notifier,
                    toolExecutionCallback = toolExecutionCallback,
                    agentCallback = agentCallback,
                    messageId = messageId,
                    plannerTokens = plannerTokens,
                    maxPlannerPromptTokens = maxPlannerPromptTokens,
                    agentStartedAt = agentStartedAt,
                    continuationManager = continuationManager
                )

                when (processResult) {
                    is TierProcessResult.Terminate -> return processResult.output
                    is TierProcessResult.Replan -> {
                        plan = processResult.newPlan
                        plannerTokens += plan.tokensUsed
                        maxPlannerPromptTokens = maxOf(maxPlannerPromptTokens, plan.promptTokens)
                        agentCallback?.onPlannerFinish(plan.tokensUsed, plannerTokens)
                        tiers = processResult.newTiers
                        tierCursor = 0
                        continue@tierLoop
                    }
                    is TierProcessResult.Continue -> { /* 继续下一层 */ }
                }

                tierCursor++
            }

            // 所有步骤执行完毕但没有 Finish 步骤
            val totalTokens = plannerTokens + ctx.executorTokens
            Log.i(FLOW_TAG, "══════ EXECUTOR END ══════ executorTokens=${ctx.executorTokens}")
            Log.i(FLOW_TAG, "══════ SUMMARY ══════ plannerTokens=$plannerTokens executorTokens=${ctx.executorTokens} total=$totalTokens")
            logW("计划执行完毕但无 Finish 步骤, globalSteps=$globalStepIndex")
            val finalAnswer = ToolExecutor.stripEmojis(reviewer.fallbackOnMaxSteps(steps))
            Log.d(FLOW_TAG, "AgentOutput(noFinish): contextPromptTokens=$maxPlannerPromptTokens")
            return AgentOutput(
                finalAnswer = finalAnswer,
                toolCalls = allToolCalls,
                steps = steps,
                totalTokensUsed = totalTokens,
                plannerTokensUsed = plannerTokens,
                executorTokensUsed = ctx.executorTokens,
                contextPromptTokens = maxPlannerPromptTokens,
                startedAt = agentStartedAt
            )
        } catch (e: CancellationException) {
            logW("编排器被用户取消")
            val totalTokens = plannerTokens + ctx.executorTokens
            Log.w(FLOW_TAG, "run.cancelled steps=${steps.size} tokens=$totalTokens")
            throw e
        }
    }

    // isPlaceholderAnswer() 已移至 OrchestratorOutputParser.companion object 共享

    /**
     * 层处理结果（用于 processTierAndHandleFailures 的返回值）
     */
    private sealed class TierProcessResult {
        /** 继续执行下一层 */
        object Continue : TierProcessResult()
        /** 需要 replan（已更新 plan/tiers，调用方应 tierCursor=0 + continue） */
        data class Replan(val newPlan: ExecutionPlan, val newTiers: List<List<PlannedStep>>) : TierProcessResult()
        /** 终止并返回结果（用户未响应 FailureDetector） */
        data class Terminate(val output: AgentOutput) : TierProcessResult()
    }

    /**
     * 处理层执行结果 + 失败检测 + replan 决策
     *
     * 从 run() 的层循环中提取，减少主循环的复杂度。
     *
     * @return TierProcessResult 指示下一步操作
     */
    private suspend fun processTierAndHandleFailures(
        tierResults: List<TierStepResult>,
        tierCursor: Int,
        plan: ExecutionPlan,
        ctx: TierExecutionState,
        input: AgentInput,
        config: AgentConfig,
        planningProtocol: com.example.chat.core.agent.protocol.AgentProtocol,
        terminationChecker: TerminationChecker,
        notifier: DynamicIslandNotifier,
        toolExecutionCallback: ResponseGenerator.ToolExecutionCallback?,
        agentCallback: AgentCallback?,
        messageId: String?,
        plannerTokens: Int,
        maxPlannerPromptTokens: Int,
        agentStartedAt: Long,
        continuationManager: ContinuationManager
    ): TierProcessResult {
        var tierHasFailure = false
        var failedStepIndex = -1
        var failureObservation = ""
        /** v3：首个失败的 ExecutionResult，用于 retriable 决策与 replan prompt */
        var firstFailedExecution: OrchestratorExecutor.ExecutionResult? = null

        for (result in tierResults) {
            val execution = result.execution
            val plannedStep = result.plannedStep
            val action = plannedStep.action

            ctx.executorTokens += execution.tokensUsed
            ctx.allToolCalls.addAll(execution.toolCalls)
            agentCallback?.onExecutorStepFinish(result.stepIndex, execution.tokensUsed, ctx.executorTokens)
            reviewer.recordExecutionOutcome(terminationChecker, execution)
            Log.d(FLOW_TAG, "  executor.step=${result.stepIndex} tokens=${execution.tokensUsed} (累计 executorTokens=${ctx.executorTokens}) success=${execution.success} partialOutputs=${execution.partialOutputs.size}")
            Log.d(FLOW_TAG, "  observation=${execution.observation.take(220)}")

            execution.gatewayResult?.let { gatewayResult ->
                notifier.onActionResult(action, input.sessionId, execution.observation, gatewayResult, toolExecutionCallback)
            }
            agentCallback?.onObservation(result.stepIndex, execution.observation)

            val step = ReActStep(result.stepIndex, plannedStep.description, action, execution.observation, System.currentTimeMillis() - result.stepStart, result.stepStart)
            ctx.steps.add(step)
            ctx.scratchpad.add(step)
            ctx.stateSignatures.add(FailureDetector.extractSignature(execution.observation))

            if (!execution.success && !tierHasFailure) {
                val isRealFailure = execution.gatewayResult?.let { gr ->
                    (gr as? GatewayResult.Success)?.rawSubAgentResults?.any {
                        // v4: WAITING_USER 不是真失败，是等待用户输入
                        it.termination == SubAgentTermination.STUCK ||
                            it.termination == SubAgentTermination.FAILED
                    } ?: true
                } ?: true
                // v4: 如果子代理是因为 WAITING_USER 终止，不视为失败
                val isWaitingUser = execution.gatewayResult?.let { gr ->
                    (gr as? GatewayResult.Success)?.rawSubAgentResults?.any {
                        it.termination == SubAgentTermination.WAITING_USER
                    } ?: false
                } ?: false
                if (isRealFailure && !isWaitingUser) {
                    tierHasFailure = true
                    failedStepIndex = plan.steps.indexOf(plannedStep)
                    failureObservation = execution.observation
                    firstFailedExecution = execution
                }
            }
        }

        // FailureDetector 检查
        val totalTokens = plannerTokens + ctx.executorTokens
        val detectionResult = FailureDetector.detect(
            steps = ctx.steps,
            stateSignatures = ctx.stateSignatures
        )

        if (detectionResult.detected) {
            Log.w(FLOW_TAG, "FailureDetector 检测到异常: ${detectionResult.reason}")
            val userResponse = HumanAssistManager.askUser(
                sessionId = input.sessionId,
                reason = detectionResult.reason ?: AskUserReason.LOOP_DETECTED,
                question = detectionResult.message,
                options = emptyList(),
                context = "当前层: $tierCursor"
            )

            if (userResponse != null) {
                // v4: 用户干预触发的 replan 不消耗 maxReplanCount 配额
                // 用户主动提供指导是外部输入，不应被策略性错误的配额限制
                val isUserIntervention = true  // FailureDetector 检测 + 用户回复 = 用户干预
                if (isUserIntervention || ctx.replanCount < config.maxReplanCount) {
                    if (!isUserIntervention) ctx.replanCount++
                    // P1-数据-1: replan 前递增 epoch，避免新计划 stepId 覆盖前轮 stepResultCache
                    continuationManager.replanReset()
                    val replanType = if (isUserIntervention) "USER_INTERVENTION" else "STRATEGIC"
                    Log.w(FLOW_TAG, "══════ REPLAN ($replanType) strategicCount=${ctx.replanCount}/${config.maxReplanCount} ══════")
                    val userFeedbackContext = buildString {
                        appendLine("## 用户干预")
                        appendLine("**检测到的问题**：${detectionResult.message}")
                        appendLine("**用户建议**：$userResponse")
                        appendLine()
                        appendLine("**要求**：请根据用户的建议调整执行策略。")
                    }
                    val replanContext = contextCompressor.compressByToken(ctx.scratchpad, config.contextTokenBudget)
                    val replanInput = input.copy(userMessage = input.userMessage + "\n\n" + userFeedbackContext)
                    val newPlan = planner.planBatch(replanInput, config, replanContext, planningProtocol, messageId)
                    val newTiers = StepDAGScheduler.schedule(newPlan.steps)
                    return TierProcessResult.Replan(newPlan, newTiers)
                }
            } else {
                Log.w(FLOW_TAG, "用户未响应 FailureDetector 提示，终止任务")
                val output = AgentOutput(
                    finalAnswer = detectionResult.message,
                    toolCalls = ctx.allToolCalls,
                    steps = ctx.steps,
                    totalTokensUsed = totalTokens,
                    plannerTokensUsed = plannerTokens,
                    executorTokensUsed = ctx.executorTokens,
                    contextPromptTokens = maxOf(maxPlannerPromptTokens, plan.promptTokens),
                    startedAt = agentStartedAt
                )
                agentCallback?.onFinish(output)
                return TierProcessResult.Terminate(output)
            }
        }

        // 失败时 replan
        if (tierHasFailure && ctx.replanCount < config.maxReplanCount) {
            val failure = firstFailedExecution?.failure

            // v3 新增：retriable TRANSIENT 错误走「快速续跑」而非 replan
            // - partialOutputs 已经在 ContinuationManager.updateCache 中缓存
            // - 让 DAG 调度自然回到该 step，由工具自身的重试机制或 LLM 自适应处理
            // - 关键收益：节省一次完整 planBatch LLM 调用（通常 5-15s + 几百 token）
            // P1 修复：添加连续 TRANSIENT 退避上限，防止网络持续波动导致无限循环
            val MAX_CONSECUTIVE_TRANSIENT = 3
            if (failure?.retriable == true &&
                failure.category == com.example.chat.core.agent.model.subagent.SubAgentFailure.Category.TRANSIENT &&
                ctx.consecutiveTransientCount < MAX_CONSECUTIVE_TRANSIENT
            ) {
                ctx.consecutiveTransientCount++
                Log.w(FLOW_TAG, "══════ FAST RETRY (TRANSIENT) ${failure.toolName} [${ctx.consecutiveTransientCount}/$MAX_CONSECUTIVE_TRANSIENT] ══════")
                Log.w(FLOW_TAG, "  rawError=${failure.rawError.take(200)}")
                Log.w(FLOW_TAG, "  partialOutputs 已缓存到 ContinuationManager，下次 spawn_agent 自动注入")
                // 不调 replan，直接返回 Continue，让调度器继续执行下一层
                // 部分产出会通过 ContinuationManager 在下次同 skill spawn 时注入 prompt
                return TierProcessResult.Continue
            }

            // 连续 TRANSIENT 超限：降级为 replan（让 Planner 换策略）
            if (failure?.category == com.example.chat.core.agent.model.subagent.SubAgentFailure.Category.TRANSIENT &&
                ctx.consecutiveTransientCount >= MAX_CONSECUTIVE_TRANSIENT
            ) {
                Log.w(FLOW_TAG, "══════ TRANSIENT 退避: 连续 $MAX_CONSECUTIVE_TRANSIENT 次瞬态错误，降级为 replan ══════")
                // 重置计数器，后续 replan 后如果再出现 TRANSIENT 可以重新快速续跑
                ctx.consecutiveTransientCount = 0
            } else {
                // 非 TRANSIENT 失败：重置 TRANSIENT 计数器
                ctx.consecutiveTransientCount = 0
            }

            // 非 TRANSIENT 失败：走 replan，但 prompt 注入资产清单
            ctx.replanCount++
            // P1-数据-1: replan 前递增 epoch，避免新计划 stepId 覆盖前轮 stepResultCache
            continuationManager.replanReset()
            Log.w(FLOW_TAG, "══════ REPLAN #${ctx.replanCount}/${config.maxReplanCount} ══════")
            val assetInventory = renderAssetInventory(
                continuationManager,
                firstFailedExecution,
                plan.steps.getOrNull(failedStepIndex.coerceAtLeast(0))
            )
            val replanContext = contextCompressor.compressByToken(ctx.scratchpad, config.contextTokenBudget)
            val replanInput = input.copy(
                userMessage = buildReplanPrompt(
                    originalMessage = input.userMessage,
                    failedPlan = plan,
                    failedStepIndex = failedStepIndex.coerceAtLeast(0),
                    failureReason = failureObservation,
                    assetInventory = assetInventory,
                    failure = failure
                )
            )
            val newPlan = planner.planBatch(replanInput, config, replanContext, planningProtocol, messageId)
            val newTiers = StepDAGScheduler.schedule(newPlan.steps)
            return TierProcessResult.Replan(newPlan, newTiers)
        }

        return TierProcessResult.Continue
    }

    /**
     * 渲染资产清单：收集失败步骤关联的 partialOutputs 并格式化为 Markdown
     *
     * 来源：
     * 1) 当前失败步骤的 partialOutputs（最直接）
     * 2) 失败步骤对应 skillId 缓存的资产（跨步骤复用）
     * 3) 任何 step 维度的 stepPartialOutputsCache（按 stepId 查）
     */
    private fun renderAssetInventory(
        continuationManager: ContinuationManager,
        failedExecution: OrchestratorExecutor.ExecutionResult?,
        failedStep: com.example.chat.core.agent.model.action.PlannedStep?
    ): String {
        if (failedExecution == null) return ""

        // 来源 1：当前失败的 ExecutionResult 自身带的 partialOutputs
        val ownOutputs = failedExecution.partialOutputs
        if (ownOutputs.isNotEmpty()) {
            // 直接渲染，不走 cache
            return ownOutputs
                .filter { it.reusable }
                .sortedByDescending { it.confidence }
                .take(MAX_ASSETS_IN_PROMPT)
                .joinToString("\n\n") { it.renderForPrompt() }
        }

        // 来源 2：从 ContinuationManager 拉（按 skill 或 step）
        val skillId = (failedStep?.action as? com.example.chat.core.agent.model.action.AgentAction.SpawnAgent)?.skillId
        val stepId = failedStep?.let { "step${it.stepIndex}" }
        return continuationManager.buildAssetInventory(
            skillId = skillId,
            stepId = stepId,
            maxAssets = MAX_ASSETS_IN_PROMPT
        )
    }

    /**
     * 构建 replan 提示词：注入上一版计划、已完成的产出、失败原因与修复建议
     *
     * v3 改造：
     * - 在「失败说明」之前注入「已完成产出」清单，让 Planner 看到已有资产
     * - 根据 SubAgentFailure.category 给出更具体的修复建议
     * - 强调「不要重复已完成的工作」
     */
    private fun buildReplanPrompt(
        originalMessage: String,
        failedPlan: ExecutionPlan,
        failedStepIndex: Int,
        failureReason: String,
        assetInventory: String = "",
        failure: com.example.chat.core.agent.model.subagent.SubAgentFailure? = null
    ): String {
        val failedStep = failedPlan.steps.getOrNull(failedStepIndex)
        val stepDesc = failedStep?.let {
            "步骤 ${it.stepIndex}: ${it.description} (${it.action::class.simpleName})"
        } ?: "步骤 ${failedStepIndex + 1}"

        return buildString {
            appendLine(originalMessage)
            appendLine()

            // v3 新增：资产清单
            if (assetInventory.isNotBlank()) {
                appendLine("## 已完成的产出（请基于这些产出调整计划，不要重新执行已完成的工作）")
                appendLine(assetInventory)
                appendLine()
            }

            appendLine("## 上一版计划执行失败")
            appendLine("**原计划**：")
            failedPlan.steps.forEachIndexed { index, step ->
                val marker = when {
                    index == failedStepIndex -> "❌"
                    index < failedStepIndex -> "✅"
                    else -> "⏸"
                }
                appendLine("$marker 步骤 ${step.stepIndex}: ${step.description}")
            }
            appendLine()
            appendLine("**失败位置**：$stepDesc")
            appendLine("**失败类型**：${failure?.category ?: "UNKNOWN"}")
            appendLine("**失败原因**：${failureReason.take(500)}")
            if (failure?.replanHint?.isNotBlank() == true) {
                appendLine("**修复建议**：${failure.replanHint}")
            }
            appendLine()
            appendLine("**要求**：请基于「已完成的产出」调整执行计划，避免重复已完成的工作。")
        }
    }

    // === 层执行结果数据类 ===

    private data class TierStepResult(
        val plannedStep: PlannedStep,
        val execution: OrchestratorExecutor.ExecutionResult,
        val stepIndex: Int,
        val stepStart: Long
    )

    /**
     * 层执行可变状态容器：封装 run() 循环中的可变状态，
     * 供 processTierAndHandleFailures() 使用，避免过长参数列表。
     *
     * 注意：此类包含 var 字段，是可变的执行状态而非不可变上下文。
     */
    private data class TierExecutionState(
        val steps: MutableList<ReActStep>,
        val scratchpad: MutableList<ReActStep>,
        val stateSignatures: MutableList<FailureDetector.StateSignature>,
        val allToolCalls: MutableList<ResponseToolCall>,
        var executorTokens: Int = 0,
        var replanCount: Int = 0,
        /** P1: 连续 TRANSIENT 快速续跑计数，超过上限后走 replan 防止无限循环 */
        var consecutiveTransientCount: Int = 0
    )
}

