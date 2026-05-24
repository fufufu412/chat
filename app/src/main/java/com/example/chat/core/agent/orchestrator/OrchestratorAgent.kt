package com.example.chat.core.agent.orchestrator

import android.content.Context
import com.example.chat.core.agent.BaseAgent
import com.example.chat.core.agent.model.AgentAction
import com.example.chat.core.agent.model.AgentCallback
import com.example.chat.core.agent.model.AgentConfig
import com.example.chat.core.agent.model.AgentInput
import com.example.chat.core.agent.model.AgentOutput
import com.example.chat.core.agent.model.ReActStep
import com.example.chat.core.agent.model.SubAgentTask
import com.example.chat.core.agent.model.TerminateReason
import com.example.chat.core.agent.model.TerminationDetector
import com.example.chat.core.agent.infra.CompressedContext
import com.example.chat.core.agent.infra.ContextCompressor
import com.example.chat.core.agent.infra.AgentSummarizer
import com.example.chat.core.agent.sub.SubAgentSpawner
import com.example.chat.core.agent.skill.McpSkillGenerator
import com.example.chat.core.response.ResponseGenerator
import com.example.chat.core.response.ResponseToolCall
import com.google.gson.Gson
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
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
    private val summarizer: AgentSummarizer,
    private val spawner: SubAgentSpawner,
    private val contextCompressor: ContextCompressor,
    private val mcpSkillGenerator: McpSkillGenerator,
    private val gson: Gson
) : BaseAgent() {

    override val id: String = "orchestrator_agent"
    override val name: String = "编排器Agent"
    override val description: String = "主编排器，通过委派子Agent完成复杂任务"

    suspend fun run(
        input: AgentInput,
        config: AgentConfig,
        toolExecutionCallback: ResponseGenerator.ToolExecutionCallback? = null,
        agentCallback: AgentCallback? = null
    ): AgentOutput = withContext(Dispatchers.IO) {
        // 刷新动态 MCP skill，确保与当前服务器状态同步
        mcpSkillGenerator.refreshMcpSkills()

        val steps = mutableListOf<ReActStep>()
        val allToolCalls = mutableListOf<ResponseToolCall>()
        var totalTokens = 0
        val scratchpad = mutableListOf<ReActStep>()
        val maxSteps = config.terminationPolicy.maxSteps
        val terminationDetector = TerminationDetector(config.terminationPolicy)

        for (stepIndex in 1..maxSteps) {
            val stepStart = System.currentTimeMillis()

            // 0. 上下文压缩：分层压缩执行记录
            val compressedContext = contextCompressor.compress(scratchpad)

            // 1. Plan（使用压缩后的上下文）
            val planResult = planner.plan(input, config, compressedContext, stepIndex)
            totalTokens += planResult.tokensUsed
            agentCallback?.onThought(stepIndex, planResult.thought)

            val action = planResult.action

            // 1.5 动态终止检测
            val actionSummary = when (action) {
                is AgentAction.SpawnAgent -> "spawn:${action.skillId ?: "unknown"}:${action.prompt.take(30)}"
                is AgentAction.SpawnParallel -> "parallel:${action.agents.size}"
                is AgentAction.Finish -> "finish"
                is AgentAction.ToolCall -> "tool:${action.tool}"
                null -> "null"
            }
            terminationDetector.recordAction(actionSummary)

            val terminateReason = terminationDetector.shouldTerminate(stepIndex, planResult.confidence)
            if (terminateReason != null && action !is AgentAction.Finish) {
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
                val completionContext = buildCompletionContext(scratchpad, answer)
                val finalAnswer = summarizer.summarize(completionContext, input.role, input.locationInfo)
                val output = AgentOutput(finalAnswer, allToolCalls, steps, totalTokens)
                agentCallback?.onFinish(output)
                return@withContext output
            }

            // 2. Finish 或无法解析
            if (action == null || action is AgentAction.Finish) {
                val answer = (action as? AgentAction.Finish)?.answer ?: planResult.thought
                val step = ReActStep(stepIndex, planResult.thought, action, null,
                    System.currentTimeMillis() - stepStart)
                steps.add(step)

                val completionContext = buildCompletionContext(scratchpad, answer)
                val finalAnswer = summarizer.summarize(completionContext, input.role, input.locationInfo)
                val output = AgentOutput(finalAnswer, allToolCalls, steps, totalTokens)
                agentCallback?.onFinish(output)
                return@withContext output
            }

            // 3. Execute: SpawnAgent or SpawnParallel
            agentCallback?.onActionStart(stepIndex, action)

            when (action) {
                is AgentAction.SpawnAgent -> {
                    val enrichedPrompt = enrichPromptWithContext(action.prompt, input)
                    // 如果 scratchpad 中有同 skillId 的前次执行记录，注入续接上下文
                    val continuationPrompt = injectContinuationContext(
                        enrichedPrompt, action.skillId, scratchpad
                    )
                    val task = SubAgentTask(
                        prompt = continuationPrompt,
                        maxSteps = action.maxSteps.coerceAtMost(config.subAgentMaxSteps),
                        timeoutMs = config.subAgentTimeoutMs,
                        skillId = action.skillId,
                        sessionId = input.sessionId
                    )

                    // 通知灵动岛：子智能体任务开始
                    toolExecutionCallback?.onToolStart("spawn_agent", gson.toJson(mapOf(
                        "prompt" to action.prompt.take(80),
                        "skill_id" to (action.skillId ?: "")
                    )))

                    val result = spawner.spawn(task, stepIndex, agentCallback, toolExecutionCallback)
                    totalTokens += result.tokensUsed
                    allToolCalls.addAll(result.toolCalls)

                    // 记录执行结果用于复合置信度评估
                    terminationDetector.recordOutcome(
                        TerminationDetector.StepOutcome(hasObservation = true, isSuccess = result.success)
                    )

                    val observation = result.summary

                    // 通知灵动岛：子智能体任务完成
                    toolExecutionCallback?.onToolResult(
                        "spawn_agent", observation.take(100), !result.success
                    )

                    agentCallback?.onObservation(stepIndex, observation)

                    val step = ReActStep(stepIndex, planResult.thought, action, observation,
                        System.currentTimeMillis() - stepStart)
                    steps.add(step)
                    scratchpad.add(step)
                }

                is AgentAction.SpawnParallel -> {
                    val tasks = action.agents.map { spawnAction ->
                        SubAgentTask(
                            prompt = enrichPromptWithContext(spawnAction.prompt, input),
                            maxSteps = spawnAction.maxSteps.coerceAtMost(config.subAgentMaxSteps),
                            timeoutMs = config.subAgentTimeoutMs,
                            skillId = spawnAction.skillId,
                            sessionId = input.sessionId
                        )
                    }

                    // 通知灵动岛：并行任务开始
                    val parallelPrompts = action.agents.map { it.prompt.take(40) }
                    toolExecutionCallback?.onToolStart("spawn_parallel", gson.toJson(mapOf(
                        "count" to tasks.size,
                        "prompts" to parallelPrompts
                    )))

                    val results = spawner.spawnParallel(tasks, stepIndex, agentCallback, toolExecutionCallback)
                    for (result in results) {
                        totalTokens += result.tokensUsed
                        allToolCalls.addAll(result.toolCalls)
                    }

                    // 记录执行结果用于复合置信度评估
                    terminationDetector.recordOutcome(
                        TerminationDetector.StepOutcome(
                            hasObservation = true,
                            isSuccess = results.all { it.success }
                        )
                    )

                    val observation = buildString {
                        val successCount = results.count { it.success }
                        val failCount = results.size - successCount
                        if (failCount > 0) {
                            appendLine("[并行结果] $successCount/${results.size} 成功，$failCount 失败")
                        }
                        results.forEachIndexed { index, result ->
                            val status = if (result.success) "✓" else "✗"
                            appendLine("[$status 子agent ${index + 1}] ${result.summary}")
                        }
                    }.trimEnd()

                    // 通知灵动岛：并行任务完成
                    val allSuccess = results.all { it.success }
                    toolExecutionCallback?.onToolResult(
                        "spawn_parallel", "${results.count { it.success }}/${results.size} 完成", !allSuccess
                    )

                    agentCallback?.onObservation(stepIndex, observation)

                    val step = ReActStep(stepIndex, planResult.thought, action, observation,
                        System.currentTimeMillis() - stepStart)
                    steps.add(step)
                    scratchpad.add(step)
                }

                else -> {
                    logW("Unexpected action type in orchestrator: ${action::class.simpleName}")
                    val step = ReActStep(stepIndex, planResult.thought, action, "错误: 不支持的动作类型",
                        System.currentTimeMillis() - stepStart)
                    steps.add(step)
                    scratchpad.add(step)
                }
            }
        }

        logW("超过最大步数 $maxSteps")
        val lastThought = steps.lastOrNull()?.thought ?: "抱歉，处理时间过长"
        val completionContext = buildCompletionContext(scratchpad, lastThought)
        val finalAnswer = summarizer.summarize(completionContext, input.role, input.locationInfo)
        AgentOutput(finalAnswer, allToolCalls, steps, totalTokens)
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

        // 注入位置信息
        input.locationInfo?.let { loc ->
            val parts = mutableListOf<String>()
            if (!loc.city.isNullOrEmpty()) parts.add("城市: ${loc.city}")
            if (!loc.address.isNullOrEmpty()) parts.add("地址: ${loc.address}")
            if (loc.latitude != 0.0 && loc.longitude != 0.0) {
                parts.add("经纬度: ${loc.latitude}, ${loc.longitude}")
            }
            if (parts.isNotEmpty()) {
                contextParts.add("用户当前位置：${parts.joinToString("，")}")
            }
        }

        return "$prompt\n\n## 上下文信息\n${contextParts.joinToString("\n")}"
    }

    /**
     * 注入续接上下文：当 scratchpad 中有同 skillId 的前次执行记录时，
     * 将其执行摘要追加到新 SubAgent 的 prompt，避免新 SubAgent 从头开始。
     *
     * 典型场景：设备操控 SubAgent 步数用尽（success=false），编排器决定续接，
     * 新 SubAgent 需要知道前次已完成的操作和当前屏幕状态。
     */
    private fun injectContinuationContext(
        prompt: String,
        skillId: String?,
        scratchpad: List<ReActStep>
    ): String {
        if (skillId.isNullOrEmpty() || scratchpad.isEmpty()) return prompt

        // 查找最近一次同 skillId 的 SpawnAgent 结果
        val previousResult = scratchpad.lastOrNull { step ->
            val action = step.action
            action is AgentAction.SpawnAgent
                    && action.skillId == skillId
                    && step.observation != null
        } ?: return prompt

        val observation = previousResult.observation ?: return prompt

        return buildString {
            append(prompt)
            appendLine()
            appendLine()
            appendLine("## 前次执行记录（同一任务的续接）")
            appendLine("上一次子代理已执行了以下操作但未完成（步数用尽），你需要基于当前屏幕状态继续，不要重复已完成的操作：")
            appendLine(observation.take(3000))
            appendLine()
            appendLine("**重要**：请先调用感知工具（如 getUITree）确认当前屏幕状态，再决定下一步操作。不要假设需要从头开始。")
        }
    }

    private fun buildCompletionContext(scratchpad: List<ReActStep>, finishAnswer: String): String {
        if (scratchpad.isEmpty()) return finishAnswer
        val sb = StringBuilder()
        sb.appendLine("## 已完成的操作步骤")
        for (step in scratchpad) {
            sb.appendLine("步骤${step.index}: ${step.thought}")
            if (step.observation != null) {
                sb.appendLine("执行结果: ${step.observation.take(3000)}")
            }
        }
        sb.appendLine()
        sb.appendLine("## 最终结论")
        sb.appendLine(finishAnswer)
        return sb.toString()
    }
}
