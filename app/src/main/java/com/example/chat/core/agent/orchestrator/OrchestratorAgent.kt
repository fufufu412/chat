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
import com.example.chat.core.agent.model.SubAgentResult
import com.example.chat.core.agent.model.TerminateReason
import com.example.chat.core.agent.model.TerminationDetector
import com.example.chat.core.agent.infra.ContextCompressor
import com.example.chat.core.agent.humanassist.AskUserReason
import com.example.chat.core.agent.humanassist.HumanAssistManager
import com.example.chat.core.agent.sub.SubAgentSpawner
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
        val steps = mutableListOf<ReActStep>()
        val allToolCalls = mutableListOf<ResponseToolCall>()
        var totalTokens = 0

        try {
        // 刷新动态 MCP skill，确保与当前服务器状态同步
        mcpSkillGenerator.refreshMcpSkills()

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

            // 1. Plan（使用压缩后的上下文）
            val planResult = planner.plan(input, config, compressedContext, stepIndex)
            totalTokens += planResult.tokensUsed
            agentCallback?.onThought(stepIndex, planResult.thought)

            val action = planResult.action

            // 1.5 动态终止检测
            val actionSummary = when (action) {
                is AgentAction.SpawnAgent -> "spawn:${action.skillId ?: "unknown"}:${action.prompt.take(30)}"
                is AgentAction.SpawnParallel -> "parallel:${action.agents.size}"
                is AgentAction.AskUser -> "ask_user:${action.question.take(30)}"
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
                val finalAnswer = ToolExecutor.stripEmojis(answer)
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

                val finalAnswer = ToolExecutor.stripEmojis(answer)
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
                        enrichedPrompt, action.skillId, subAgentStepsCache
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

                    // 缓存子代理的完整执行步骤：失败时保留供续接，成功时清除防止跨任务污染
                    if (!action.skillId.isNullOrEmpty()) {
                        if (!result.success && result.steps.isNotEmpty()) {
                            subAgentStepsCache[action.skillId] = result.steps
                        } else {
                            subAgentStepsCache.remove(action.skillId)
                        }
                    }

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
                    // DAG 分层执行：按依赖关系拓扑排序，分层并行执行
                    val agents = action.agents
                    val hasDAG = agents.any { it.dependsOn.isNotEmpty() }

                    // 通知灵动岛：并行任务开始
                    val parallelPrompts = agents.map { it.prompt.take(40) }
                    toolExecutionCallback?.onToolStart("spawn_parallel", gson.toJson(mapOf(
                        "count" to agents.size,
                        "prompts" to parallelPrompts,
                        "has_dag" to hasDAG
                    )))

                    val results: List<SubAgentResult>
                    if (!hasDAG) {
                        // 无依赖关系，保持原有全并行逻辑
                        val tasks = agents.map { spawnAction ->
                            SubAgentTask(
                                prompt = enrichPromptWithContext(spawnAction.prompt, input),
                                maxSteps = spawnAction.maxSteps.coerceAtMost(config.subAgentMaxSteps),
                                timeoutMs = config.subAgentTimeoutMs,
                                skillId = spawnAction.skillId,
                                sessionId = input.sessionId
                            )
                        }
                        results = spawner.spawnParallel(tasks, stepIndex, agentCallback, toolExecutionCallback)
                    } else {
                        // DAG 模式：拓扑排序分层执行
                        results = executeDAGParallel(
                            agents, input, config, stepIndex, agentCallback, toolExecutionCallback
                        )
                    }

                    for ((index, result) in results.withIndex()) {
                        totalTokens += result.tokensUsed
                        allToolCalls.addAll(result.toolCalls)
                        // 并行子代理也写入缓存：失败保留供续接，成功清除防污染
                        val skillId = agents.getOrNull(index)?.skillId
                        if (!skillId.isNullOrEmpty()) {
                            if (!result.success && result.steps.isNotEmpty()) {
                                subAgentStepsCache[skillId] = result.steps
                            } else {
                                subAgentStepsCache.remove(skillId)
                            }
                        }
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
                        if (hasDAG) {
                            appendLine("[DAG模式] 按依赖关系分层执行")
                        }
                        results.forEachIndexed { index, result ->
                            val status = if (result.success) "成功" else "失败"
                            val agentId = agents.getOrNull(index)?.agentId ?: "#${index + 1}"
                            appendLine("[${status} 子agent $agentId] ${result.summary}")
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

                is AgentAction.AskUser -> {
                    toolExecutionCallback?.onToolStart("ask_user", gson.toJson(mapOf(
                        "question" to action.question.take(80)
                    )))

                    val userResponse = HumanAssistManager.askUser(
                        sessionId = input.sessionId,
                        reason = AskUserReason.AGENT_ASK,
                        question = action.question,
                        options = action.options,
                        context = action.context
                    )

                    val observation = if (userResponse != null) {
                        "用户回复: $userResponse"
                    } else {
                        "用户未回复（超时或跳过）"
                    }

                    toolExecutionCallback?.onToolResult("ask_user", observation.take(100), userResponse == null)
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
        val finalAnswer = ToolExecutor.stripEmojis(lastThought)
        AgentOutput(finalAnswer, allToolCalls, steps, totalTokens)
        } catch (e: CancellationException) {
            logW("编排器被用户取消")
            AgentOutput("任务已取消", allToolCalls, steps, totalTokens)
        }
    }

    /**
     * DAG 分层执行：对有依赖关系的 spawn_parallel 进行拓扑排序，按层并行执行。
     *
     * 执行流程：
     * 1. 拓扑排序，将 agents 分为多层（同层内无依赖可并行）
     * 2. 逐层执行：每层并行 spawn，完成后收集结果
     * 3. 下游 agent 的 prompt 中 {{agentId.result}} 占位符被替换为上游结果
     *
     * 返回结果的顺序与输入 agents 的顺序一致。
     */
    private suspend fun executeDAGParallel(
        agents: List<AgentAction.SpawnAgent>,
        input: AgentInput,
        config: AgentConfig,
        stepIndex: Int,
        agentCallback: AgentCallback?,
        toolExecutionCallback: ResponseGenerator.ToolExecutionCallback?
    ): List<SubAgentResult> {
        // 构建 ID → 索引映射
        val idToIndex = mutableMapOf<String, Int>()
        agents.forEachIndexed { index, agent ->
            agent.agentId?.let { idToIndex[it] = index }
        }

        // 拓扑排序（Kahn 算法）
        val inDegree = IntArray(agents.size)
        val dependents = Array(agents.size) { mutableListOf<Int>() } // dependents[i] = 被 i 阻塞的节点列表

        agents.forEachIndexed { index, agent ->
            for (depId in agent.dependsOn) {
                val depIndex = idToIndex[depId]
                if (depIndex != null) {
                    inDegree[index]++
                    dependents[depIndex].add(index)
                } else {
                    logW("DAG 依赖 '$depId' 未找到对应 agent，忽略")
                }
            }
        }

        // 分层
        val layers = mutableListOf<List<Int>>()
        val ready = mutableListOf<Int>()
        for (i in agents.indices) {
            if (inDegree[i] == 0) ready.add(i)
        }

        val visited = mutableSetOf<Int>()
        while (ready.isNotEmpty()) {
            val layer = ready.toList()
            layers.add(layer)
            ready.clear()
            visited.addAll(layer)

            for (nodeIndex in layer) {
                for (dep in dependents[nodeIndex]) {
                    inDegree[dep]--
                    if (inDegree[dep] == 0) ready.add(dep)
                }
            }
        }

        // 检测循环依赖
        if (visited.size < agents.size) {
            val unvisited = agents.indices.filter { it !in visited }
            logW("DAG 检测到循环依赖，涉及节点: ${unvisited.map { agents[it].agentId ?: "#$it" }}")
            // 将循环节点放入最后一层强制执行
            layers.add(unvisited)
        }

        logI("DAG 分层结果: ${layers.size} 层, 分布: ${layers.map { it.size }}")

        // 逐层执行，收集结果
        val resultArray = arrayOfNulls<SubAgentResult>(agents.size)
        val resultMap = mutableMapOf<String, String>() // agentId → result summary

        for ((layerIndex, layer) in layers.withIndex()) {
            logI("DAG 执行第 ${layerIndex + 1}/${layers.size} 层, 包含 ${layer.size} 个 agent")

            val tasks = layer.map { agentIndex ->
                val agent = agents[agentIndex]
                // 替换 prompt 中的依赖占位符
                var prompt = agent.prompt
                for (depId in agent.dependsOn) {
                    val depResult = resultMap[depId] ?: ""
                    prompt = prompt.replace("{{${depId}.result}}", depResult)
                    // 兼容无 .result 后缀的写法
                    prompt = prompt.replace("{{${depId}}}", depResult)
                }

                SubAgentTask(
                    prompt = enrichPromptWithContext(prompt, input),
                    maxSteps = agent.maxSteps.coerceAtMost(config.subAgentMaxSteps),
                    timeoutMs = config.subAgentTimeoutMs,
                    skillId = agent.skillId,
                    sessionId = input.sessionId
                )
            }

            val layerResults = spawner.spawnParallel(tasks, stepIndex, agentCallback, toolExecutionCallback)

            // 收集本层结果
            for ((i, agentIndex) in layer.withIndex()) {
                val result = layerResults.getOrNull(i) ?: SubAgentResult(
                    summary = "子 agent 结果缺失", success = false
                )
                resultArray[agentIndex] = result

                // 存入 resultMap 供下游使用
                val agentId = agents[agentIndex].agentId
                if (agentId != null) {
                    resultMap[agentId] = result.summary
                }
            }
        }

        // 按原始顺序返回
        return resultArray.map { it ?: SubAgentResult(summary = "未执行", success = false) }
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
