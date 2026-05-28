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
import com.example.chat.core.agent.model.action.toRequestAction
import com.example.chat.core.agent.model.AgentCallback
import com.example.chat.core.agent.model.config.AgentConfig
import com.example.chat.core.agent.model.AgentInput
import com.example.chat.core.agent.model.AgentOutput
import com.example.chat.core.agent.model.action.ReActStep
import com.example.chat.core.agent.infra.ContextCompressor
import com.example.chat.core.agent.protocol.AgentRequest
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
 * 各职责委派给独立组件：
 * - [TerminationChecker] 动态终止检测
 * - [ContinuationManager] 子代理续接 + Prompt 增强
 * - [DynamicIslandNotifier] 灵动岛 UI 通知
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

    /** 确保协议已注册：markdown-v1 幂等，toolcall-v2 每次刷新以同步动态 skill */
    private fun ensureProtocolsRegistered() {
        if (ProtocolRegistry.get("markdown-v1") == null) {
            val parser = OrchestratorOutputParser(gson)
            val markdownFormat = agentSkillLoader.loadSkill("orchestrator_markdown_output")
            ProtocolRegistry.register(MarkdownV1Protocol(parser, markdownFormat ?: ""))
        }
        // 每次重新注册 toolcall-v2，确保 availableSkillIds 包含最新的动态 MCP skills
        val skillIds = agentSkillLoader.loadAllSkillEntries().map { it.metadata.id }
        val formatContent = agentSkillLoader.loadSkill("orchestrator_toolcall_format")
        ProtocolRegistry.register(
            ToolCallV2Protocol(
                availableSkillIds = skillIds,
                gson = gson,
                toolCallFormatContent = formatContent ?: ""
            )
        )
    }

    /** Gateway 基础设施 */
    private val gateway: AgentGateway by lazy {
        ensureProtocolsRegistered()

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
        mcpSkillGenerator.refreshMcpSkills()
        ensureProtocolsRegistered()

        val currentProtocol = ProtocolRegistry.current()
        logD("当前协议: ${currentProtocol.version}")

        val scratchpad = mutableListOf<ReActStep>()
        val maxSteps = config.terminationPolicy.maxSteps
        val terminationChecker = TerminationChecker(config.terminationPolicy)
        val continuationManager = ContinuationManager()
        val notifier = DynamicIslandNotifier(gson)

        for (stepIndex in 1..maxSteps) {
            ensureActive()
            val stepStart = System.currentTimeMillis()

            // 0. 上下文压缩
            val compressedContext = contextCompressor.compress(scratchpad, config.contextCharBudget)

            // 1. Plan（协议统一解码，PlanResult.action 非空）
            val planResult = planner.plan(input, config, compressedContext, stepIndex, currentProtocol)
            totalTokens += planResult.tokensUsed
            agentCallback?.onThought(stepIndex, planResult.thought)

            val action = planResult.action

            // 2. 动态终止检测
            terminationChecker.recordAction(action)
            val isFinish = action is AgentAction.Finish
            val terminateReason = terminationChecker.checkTermination(stepIndex, planResult.confidence)
            if (terminateReason != null && !isFinish) {
                val reason = terminationChecker.formatReason(terminateReason)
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

            // 3. Finish 处理 — 拦截"失败后直接 finish"（最多拦截 1 次）
            if (isFinish) {
                // 如果上一步子 agent 刚失败，不允许立即 finish，强制重规划
                if (stepIndex > 1) {
                    val lastStep = scratchpad.lastOrNull()
                    val lastWasAgentAction = lastStep?.action is AgentAction.SpawnAgent
                            || lastStep?.action is AgentAction.SpawnParallel
                    val lastFailed = lastWasAgentAction
                            && lastStep?.observation?.contains("失败") == true

                    if (lastFailed) {
                        logW("拦截失败后直接 finish，强制重规划 (step=$stepIndex)")
                        val step = ReActStep(stepIndex, planResult.thought, action,
                            "系统拦截：子代理刚刚失败，不允许直接结束。请分析失败原因，尝试替代方案或向用户清楚说明原因后再结束。",
                            System.currentTimeMillis() - stepStart)
                        steps.add(step)
                        scratchpad.add(step)
                        continue
                    }
                }

                val answer = (action as AgentAction.Finish).answer
                val step = ReActStep(stepIndex, planResult.thought, action, null,
                    System.currentTimeMillis() - stepStart)
                steps.add(step)
                val finalAnswer = ToolExecutor.stripEmojis(answer)
                val output = AgentOutput(finalAnswer, allToolCalls, steps, totalTokens)
                agentCallback?.onFinish(output)
                return@withContext output
            }

            // 4. Execute: 通过 Gateway 分发执行
            val requestAction = action.toRequestAction()
            if (requestAction == null) {
                logW("Unexpected action type in orchestrator: ${action::class.simpleName}")
                val step = ReActStep(stepIndex, planResult.thought, action, "错误: 不支持的动作类型",
                    System.currentTimeMillis() - stepStart)
                steps.add(step)
                scratchpad.add(step)
                continue
            }

            val request = AgentRequest(
                protocolVersion = currentProtocol.version,
                thought = planResult.thought,
                confidence = planResult.confidence,
                action = requestAction
            )

            agentCallback?.onActionStart(stepIndex, action)
            notifier.onActionStart(action, toolExecutionCallback)

            // Prompt 增强 lambda
            val isSpawnAgent = requestAction is RequestAction.SpawnAgent
            val enrichPrompt: suspend (String) -> String = { prompt ->
                if (isSpawnAgent) {
                    continuationManager.enrichPrompt(prompt, action, input)
                } else {
                    prompt
                }
            }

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

            // 5. 处理结果
            val observation: String
            when (gatewayResult) {
                is GatewayResult.Success -> {
                    for (result in gatewayResult.rawSubAgentResults) {
                        totalTokens += result.tokensUsed
                        allToolCalls.addAll(result.toolCalls)
                    }
                    continuationManager.updateCache(action, gatewayResult.rawSubAgentResults)
                    terminationChecker.recordOutcome(
                        hasObservation = true,
                        isSuccess = gatewayResult.response.success
                    )
                    observation = if (!gatewayResult.response.success) {
                        // 子 agent 失败 → 注入强制重规划提示，引导弱模型分析原因
                        "${gatewayResult.formattedObservation}\n\n" +
                        "⚠️ 子代理执行失败。你必须：\n" +
                        "1. 分析失败原因\n" +
                        "2. 如果是 skill 选择错误，换用其他 skill 重试\n" +
                        "3. 如果没有合适的 skill，用 finish 向用户清楚解释原因\n" +
                        "**禁止不加解释直接 finish**"
                    } else {
                        gatewayResult.formattedObservation
                    }
                }
                is GatewayResult.ValidationError -> {
                    observation = "请求验证失败: ${gatewayResult.errors.joinToString("; ")}"
                }
                is GatewayResult.ParseError -> {
                    observation = "协议解析失败: ${gatewayResult.message}"
                }
            }

            notifier.onActionResult(action, observation, gatewayResult, toolExecutionCallback)
            agentCallback?.onObservation(stepIndex, observation)

            val step = ReActStep(stepIndex, planResult.thought, action, observation,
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
}
