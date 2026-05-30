package com.example.chat.core.agent.orchestrator

import android.content.Context
import android.util.Log
import com.example.chat.core.agent.infra.ContextCompressor
import com.example.chat.core.agent.model.AgentCallback
import com.example.chat.core.agent.model.AgentInput
import com.example.chat.core.agent.model.AgentOutput
import com.example.chat.core.agent.model.BaseAgent
import com.example.chat.core.agent.model.action.AgentAction
import com.example.chat.core.agent.model.action.ExecutionPlan
import com.example.chat.core.agent.model.action.ReActStep
import com.example.chat.core.agent.model.config.AgentConfig
import com.example.chat.core.agent.gateway.GatewayResult
import com.example.chat.core.agent.protocol.ProtocolRegistry
import com.example.chat.core.agent.protocol.markdown.MarkdownV1Protocol
import com.example.chat.core.agent.protocol.toolcall.PlannerToolCallProtocol
import com.example.chat.core.agent.protocol.toolcall.ToolCallV2Protocol
import com.example.chat.core.agent.skill.AgentSkillLoader
import com.example.chat.core.agent.skill.McpSkillGenerator
import com.example.chat.core.agent.sub.statemachine.SubAgentTermination
import com.example.chat.core.agent.tool.ToolExecutor
import com.example.chat.core.response.ResponseGenerator
import com.example.chat.core.response.ResponseToolCall
import com.example.chat.infra.service.accessibility.UITreeAccessibilityService
import com.google.gson.Gson
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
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
    private val gson: Gson
) : BaseAgent() {

    companion object {
        private const val FLOW_TAG = "AgentFlow"
    }

    override val id: String = "orchestrator_agent"
    override val name: String = "编排器Agent"
    override val description: String = "主编排器，通过规划、执行、评审三层完成复杂任务"

    private fun ensureProtocolsRegistered() {
        if (ProtocolRegistry.get("markdown-v1") == null) {
            val parser = OrchestratorOutputParser(gson)
            val markdownFormat = agentSkillLoader.loadSkill("orchestrator_markdown_output")
            ProtocolRegistry.register(MarkdownV1Protocol(parser, markdownFormat ?: ""))
        }

        val a11yEnabled = UITreeAccessibilityService.isServiceEnabled()
        val skillIds = agentSkillLoader.loadAvailableSkillEntries()
            .filter { skill ->
                when (skill.metadata.id) {
                    "device_control_a11y_agent" -> a11yEnabled
                    "device_control_vision_agent" -> !a11yEnabled
                    else -> true
                }
            }
            .map { it.metadata.id }
        val plannerFormatContent = agentSkillLoader.loadSkill("orchestrator_planner") ?: ""
        ProtocolRegistry.register(
            PlannerToolCallProtocol(
                availableSkillIds = skillIds,
                gson = gson,
                plannerFormatContent = plannerFormatContent
            )
        )

        val formatContent = agentSkillLoader.loadSkill("orchestrator_toolcall_format")
        ProtocolRegistry.register(
            ToolCallV2Protocol(
                availableSkillIds = skillIds,
                gson = gson,
                toolCallFormatContent = formatContent ?: ""
            )
        )
    }

    suspend fun run(
        input: AgentInput,
        config: AgentConfig,
        toolExecutionCallback: ResponseGenerator.ToolExecutionCallback? = null,
        agentCallback: AgentCallback? = null
    ): AgentOutput = withContext(Dispatchers.IO) {
        val steps = mutableListOf<ReActStep>()
        val allToolCalls = mutableListOf<ResponseToolCall>()
        var plannerTokens = 0
        var executorTokens = 0

        try {
            mcpSkillGenerator.refreshMcpSkills()
            ensureProtocolsRegistered()

            val executionProtocol = ProtocolRegistry.current()
            val planningProtocol = ProtocolRegistry.get("planner-toolcall-v2") ?: executionProtocol
            logD("当前协议: planner=${planningProtocol.version}, executor=${executionProtocol.version}")
            Log.d(FLOW_TAG, "run.start session=${input.sessionId} planner=${planningProtocol.version} executor=${executionProtocol.version} maxSteps=${config.terminationPolicy.maxSteps}")

            val scratchpad = mutableListOf<ReActStep>()
            val maxSteps = config.terminationPolicy.maxSteps
            val terminationChecker = TerminationChecker(config.terminationPolicy)
            val continuationManager = ContinuationManager()
            val notifier = DynamicIslandNotifier(gson)
            var replanCount = 0
            val maxReplans = 2

            // Phase 1: 批量规划 — 一次生成完整计划
            Log.i(FLOW_TAG, "══════ PLANNER START ══════")
            val compressedContext = contextCompressor.compress(scratchpad, config.contextCharBudget)
            var plan = planner.planBatch(input, config, compressedContext, planningProtocol)
            plannerTokens += plan.tokensUsed
            Log.i(FLOW_TAG, "══════ PLANNER END ══════ plannerTokens=$plannerTokens, steps=${plan.steps.size}, confidence=${plan.confidence}")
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

                val step = ReActStep(1, plan.thought, action, null, 0)
                steps.add(step)
                val output = AgentOutput(
                    finalAnswer = action.answer,  // 快速路径直接使用 Planner 的答案，不需要 stripEmojis
                    toolCalls = emptyList(),
                    steps = steps,
                    totalTokensUsed = plannerTokens,
                    plannerTokensUsed = plannerTokens,
                    executorTokensUsed = 0
                )
                agentCallback?.onFinish(output)
                return@withContext output
            }

            var globalStepIndex = 0
            var planStepCursor = 0

            while (planStepCursor < plan.steps.size && globalStepIndex < maxSteps) {
                ensureActive()
                globalStepIndex++
                val stepStart = System.currentTimeMillis()
                val plannedStep = plan.steps[planStepCursor]
                val action = plannedStep.action

                Log.d(FLOW_TAG, "step=$globalStepIndex planStep=${plannedStep.stepIndex} action=${action::class.simpleName} desc=${plannedStep.description.take(100)}")

                // Finish 步骤：直接结束
                if (action is AgentAction.Finish) {
                    val totalTokens = plannerTokens + executorTokens
                    Log.i(FLOW_TAG, "══════ EXECUTOR END (finish) ══════ executorTokens=$executorTokens")
                    Log.i(FLOW_TAG, "══════ SUMMARY ══════ plannerTokens=$plannerTokens executorTokens=$executorTokens total=$totalTokens")
                    // 使用最后一个成功执行步骤的 observation 作为真实结果
                    // planner 的 finish.answer 只是占位描述，不含实际数据
                    val lastObservation = scratchpad.lastOrNull { it.observation != null }?.observation
                    val finalAnswer = if (!lastObservation.isNullOrBlank()) {
                        lastObservation
                    } else {
                        action.answer
                    }
                    Log.d(FLOW_TAG, "step=$globalStepIndex plan.finish finalAnswer=${finalAnswer.take(160)}")
                    val step = ReActStep(globalStepIndex, plan.thought, action, null, System.currentTimeMillis() - stepStart)
                    steps.add(step)
                    val output = AgentOutput(
                        finalAnswer = ToolExecutor.stripEmojis(finalAnswer),
                        toolCalls = allToolCalls,
                        steps = steps,
                        totalTokensUsed = plannerTokens + executorTokens,
                        plannerTokensUsed = plannerTokens,
                        executorTokensUsed = executorTokens
                    )
                    agentCallback?.onFinish(output)
                    return@withContext output
                }

                // AskUser 步骤：直接返回
                if (action is AgentAction.AskUser) {
                    val totalTokens = plannerTokens + executorTokens
                    Log.i(FLOW_TAG, "══════ EXECUTOR END (ask_user) ══════ executorTokens=$executorTokens")
                    Log.i(FLOW_TAG, "══════ SUMMARY ══════ plannerTokens=$plannerTokens executorTokens=$executorTokens total=$totalTokens")
                    Log.d(FLOW_TAG, "step=$globalStepIndex plan.ask_user question=${action.question.take(100)}")
                    val step = ReActStep(globalStepIndex, plan.thought, action, null, System.currentTimeMillis() - stepStart)
                    steps.add(step)
                    val output = AgentOutput(
                        finalAnswer = action.question,
                        toolCalls = allToolCalls,
                        steps = steps,
                        totalTokensUsed = plannerTokens + executorTokens,
                        plannerTokensUsed = plannerTokens,
                        executorTokensUsed = executorTokens
                    )
                    agentCallback?.onFinish(output)
                    return@withContext output
                }

                // 执行当前步骤
                agentCallback?.onActionStart(globalStepIndex, action)
                notifier.onActionStart(action, toolExecutionCallback)

                val execution = executor.execute(
                    action = action,
                    thought = plannedStep.description,
                    confidence = plan.confidence,
                    protocolVersion = executionProtocol.version,
                    input = input,
                    config = config,
                    stepIndex = globalStepIndex,
                    continuationManager = continuationManager,
                    agentCallback = agentCallback,
                    toolExecutionCallback = toolExecutionCallback
                )

                executorTokens += execution.tokensUsed
                allToolCalls.addAll(execution.toolCalls)
                reviewer.recordExecutionOutcome(terminationChecker, execution)
                Log.d(FLOW_TAG, "  executor.step=$globalStepIndex tokens=${execution.tokensUsed} (累计 executorTokens=$executorTokens) success=${execution.success}")
                Log.d(FLOW_TAG, "  observation=${execution.observation.take(220)}")

                execution.gatewayResult?.let { gatewayResult ->
                    notifier.onActionResult(action, execution.observation, gatewayResult, toolExecutionCallback)
                }
                agentCallback?.onObservation(globalStepIndex, execution.observation)

                val step = ReActStep(globalStepIndex, plannedStep.description, action, execution.observation, System.currentTimeMillis() - stepStart)
                steps.add(step)
                scratchpad.add(step)

                // 执行失败时：区分"卡住"和"需要更多步骤"
                if (!execution.success && replanCount < maxReplans) {
                    // NEEDS_MORE_STEPS 不算失败，不 replan
                    val isRealFailure = execution.gatewayResult?.let { gr ->
                        (gr as? GatewayResult.Success)?.rawSubAgentResults?.any {
                            it.termination == SubAgentTermination.STUCK ||
                            it.termination == SubAgentTermination.FAILED
                        } ?: true
                    } ?: true

                    if (isRealFailure) {
                        replanCount++
                        Log.w(FLOW_TAG, "══════ REPLAN #$replanCount/$maxReplans ══════")
                        val replanContext = contextCompressor.compress(scratchpad, config.contextCharBudget)
                        plan = planner.planBatch(input, config, replanContext, planningProtocol)
                        plannerTokens += plan.tokensUsed
                        Log.i(FLOW_TAG, "══════ REPLAN END ══════ plannerTokens=$plannerTokens, steps=${plan.steps.size}")
                        planStepCursor = 0
                        continue
                    }
                    // else: NEEDS_MORE_STEPS，正常推进
                }

                planStepCursor++
            }

            // 所有步骤执行完毕但没有 Finish 步骤
            val totalTokens = plannerTokens + executorTokens
            Log.i(FLOW_TAG, "══════ EXECUTOR END ══════ executorTokens=$executorTokens")
            Log.i(FLOW_TAG, "══════ SUMMARY ══════ plannerTokens=$plannerTokens executorTokens=$executorTokens total=$totalTokens")
            logW("计划执行完毕但无 Finish 步骤, globalSteps=$globalStepIndex")
            val finalAnswer = ToolExecutor.stripEmojis(reviewer.fallbackOnMaxSteps(steps))
            AgentOutput(
                finalAnswer = finalAnswer,
                toolCalls = allToolCalls,
                steps = steps,
                totalTokensUsed = totalTokens,
                plannerTokensUsed = plannerTokens,
                executorTokensUsed = executorTokens
            )
        } catch (e: CancellationException) {
            logW("编排器被用户取消")
            val totalTokens = plannerTokens + executorTokens
            Log.w(FLOW_TAG, "run.cancelled steps=${steps.size} tokens=$totalTokens")
            AgentOutput(
                finalAnswer = "任务已取消",
                toolCalls = allToolCalls,
                steps = steps,
                totalTokensUsed = totalTokens,
                plannerTokensUsed = plannerTokens,
                executorTokensUsed = executorTokens
            )
        }
    }

}

