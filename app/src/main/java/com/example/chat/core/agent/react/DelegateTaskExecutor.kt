package com.example.chat.core.agent.react

import android.util.Log
import com.example.chat.core.agent.config.AgentConfigLoader
import com.example.chat.core.agent.infra.ObservationUtils
import com.example.chat.core.agent.model.AgentInput
import com.example.chat.core.agent.model.config.AgentConfig
import com.example.chat.core.agent.skill.SkillScope
import com.example.chat.core.agent.subagent.SubAgentFactory
import com.example.chat.core.agent.tool.DelegateTasksScheduler
import com.example.chat.core.protocol.ToolCall
import com.example.chat.core.response.ResponseGenerator
import com.google.gson.Gson
import com.google.gson.JsonObject
import javax.inject.Inject
import javax.inject.Singleton

/**
 * 子任务委派执行器（Hermes 风格拆分，对应 Hermes 的 delegate_task 工具执行）。
 *
 * 职责：
 * 1. 解析 delegate_tasks 参数
 * 2. 按 Kahn 拓扑分层并行执行子任务（v2：含 Semaphore 限流+状态机+重试+失败策略）
 * 3. 构建过滤后的 ContextSnapshot（子任务隔离）
 * 4. 支持 ${tasks.xxx.result} 数据流引用
 * 5. 聚合执行结果（DAGResult 格式化输出）
 *
 * 从 [ReactRunner] 抽取，供主循环和子代理复用。
 */
@Singleton
class DelegateTaskExecutor @Inject constructor(
    private val gson: Gson,
    private val subAgentFactory: SubAgentFactory,
    private val agentConfigLoader: AgentConfigLoader,
    private val preferencesStorage: com.example.chat.infra.storage.PreferencesStorage
) {
    companion object {
        private const val FLOW_TAG = "AgentFlow"
        /** 数据流引用正则：${tasks.xxx.result} */
        private val DATAFLOW_REF_REGEX = Regex("""\$\{tasks\.(\w+)\.result\}""")
    }

    /** DelegateTasksScheduler 无状态，直接实例化（与旧 ReactRunner 一致） */
    private val delegateScheduler = DelegateTasksScheduler()

    /**
     * 解析并执行 delegate_tasks 元工具。
     *
     * 每个子任务执行 = 由 [SubAgentFactory] 创建 [com.example.chat.core.agent.subagent.SubAgent] 后执行，
     * 共享 LLMCaller / ToolRegistry / SkillRegistry / Dispatcher。
     * 子任务的 ContextSnapshot 隔离（不复用父任务的 message history）。
     *
     * @param parentDepth 父代理深度，用于计算子代理深度
     * @param runnerRun ReactRunner.run 方法引用（避免循环依赖）
     * @param toolExecutionCallback UI 进度回调（透传给子代理，确保 MCP App WebView 收到 toolInput/toolResult 通知）
     */
    suspend fun execute(
        argsJson: String,
        input: AgentInput,
        config: AgentConfig,
        messageId: String?,
        parentSkillScope: SkillScope,
        parentSnapshot: ContextSnapshot,
        state: ReactLoopState,
        parentDepth: Int,
        runnerRun: suspend (AgentInput, AgentConfig, String?, SkillScope, ContextSnapshot, Int, ResponseGenerator.ToolExecutionCallback?) -> com.example.chat.core.agent.model.AgentOutput,
        toolExecutionCallback: ResponseGenerator.ToolExecutionCallback? = null
    ): String {
        val delegationConfig = agentConfigLoader.effectiveDelegationConfig(preferencesStorage)
        val tasks = parseDelegateTasks(argsJson, delegationConfig)
        if (tasks.isEmpty()) return "[delegate_tasks 调用为空，跳过执行]"

        Log.i(FLOW_TAG, "delegate.start count=${tasks.size} maxChildren=${delegationConfig.maxChildren}")

        val dagResult = try {
            delegateScheduler.execute(
                tasks = tasks,
                maxChildren = delegationConfig.maxChildren
            ) { task, upstreams ->
                executeSingleDelegated(
                    task = task,
                    upstreams = upstreams,
                    input = input,
                    config = config,
                    messageId = messageId,
                    parentSkillScope = parentSkillScope,
                    parentSnapshot = parentSnapshot,
                    parentDepth = parentDepth,
                    delegationConfig = delegationConfig,
                    runnerRun = runnerRun,
                    toolExecutionCallback = toolExecutionCallback
                )
            }
        } catch (e: IllegalArgumentException) {
            Log.w(FLOW_TAG, "delegate.invalid_dag: ${e.message}")
            return "[delegate_tasks 拓扑错误：${e.message}]"
        }

        // 累加 tokens
        val tokensFromDelegates = dagResult.outcomes.sumOf { it.tokensUsed }
        state.totalTokensUsed += tokensFromDelegates

        // 格式化 DAGResult
        return formatDAGResult(dagResult)
    }

    /**
     * 子任务继承父快照的稳定层，清除属于父轮次的 ephemeral / multimodal 层，
     * 避免子任务被无关上下文干扰。
     *
     * ✅ Phase 4: 子 context 替换取代手动逐字段 null。
     * 新增域只需确保该域在合适的子 context 中（EphemeralContext / MultimodalContext），
     * 无需同步更新此方法。
     */
    fun buildFilteredSnapshot(parentSnapshot: ContextSnapshot): ContextSnapshot {
        return parentSnapshot.copy(
            ephemeral = EphemeralContext(),
            multimodal = MultimodalContext()
        )
    }

    // ─── 内部方法 ───

    /**
     * 数据流引用替换：将 ${tasks.xxx.result} 替换为上游任务的 summary。
     *
     * 如果 prompt 中不包含占位符，则回退到旧逻辑（文本拼接上游产出）。
     */
    private fun replaceDataflowReferences(
        prompt: String,
        upstreams: Map<String, DelegateTasksScheduler.TaskOutcome>
    ): String {
        if (!DATAFLOW_REF_REGEX.containsMatchIn(prompt)) return prompt
        return DATAFLOW_REF_REGEX.replace(prompt) { match ->
            val taskId = match.groupValues[1]
            upstreams[taskId]?.summary?.take(500) ?: "[上游任务 $taskId 无结果]"
        }
    }

    /**
     * 格式化 DAGResult 为可读文本。
     *
     * 输出格式：
     * ```
     * delegate_tasks 执行结果（3/5 成功，1 跳过，1 失败，耗时 12.3s）：
     * - [✓] a: 搜索完成
     * - [✗] c: API 限流
     * - [⊘] d: 已跳过（依赖任务 c 失败）
     * ```
     */
    private fun formatDAGResult(dagResult: DelegateTasksScheduler.DAGResult): String {
        val total = dagResult.outcomes.size
        val durationSec = String.format("%.1f", dagResult.totalDurationMs / 1000.0)
        return buildString(capacity = 1024) {
            appendLine("delegate_tasks 执行结果（${dagResult.successCount}/$total 成功，${dagResult.skippedCount} 跳过，${dagResult.failureCount} 失败，耗时 ${durationSec}s）：")
            dagResult.outcomes.forEach { o ->
                val status = when (o.state) {
                    DelegateTasksScheduler.TaskState.COMPLETED -> "✓"
                    DelegateTasksScheduler.TaskState.FAILED -> "✗"
                    DelegateTasksScheduler.TaskState.SKIPPED -> "⊘"
                    else -> "?"
                }
                val retrySuffix = if (o.retryCount > 0) "（重试 ${o.retryCount} 次）" else ""
                appendLine("- [$status] ${o.id}: ${o.summary.take(400)}$retrySuffix")
            }
        }
    }

    private suspend fun executeSingleDelegated(
        task: DelegateTasksScheduler.Task,
        upstreams: Map<String, DelegateTasksScheduler.TaskOutcome>,
        input: AgentInput,
        config: AgentConfig,
        messageId: String?,
        parentSkillScope: SkillScope,
        parentSnapshot: ContextSnapshot,
        parentDepth: Int,
        delegationConfig: AgentConfigLoader.DelegationConfig,
        runnerRun: suspend (AgentInput, AgentConfig, String?, SkillScope, ContextSnapshot, Int, ResponseGenerator.ToolExecutionCallback?) -> com.example.chat.core.agent.model.AgentOutput,
        toolExecutionCallback: ResponseGenerator.ToolExecutionCallback? = null
    ): DelegateTasksScheduler.TaskOutcome {
        val taskStartedAt = System.currentTimeMillis()

        // 1. 构建有效 prompt：先替换数据流引用，再回退到文本拼接
        val effectivePrompt = buildEffectivePrompt(task, upstreams)

        val subInput = input.copy(userMessage = effectivePrompt)
        val subScope = if (task.skillId != null) {
            SkillScope.only(task.skillId)
        } else parentSkillScope

        val subSnapshot = buildFilteredSnapshot(parentSnapshot)
        val subAgent = subAgentFactory.create(
            parentDepth = parentDepth,
            delegationConfig = delegationConfig,
            taskTimeoutMs = task.timeoutMs,
            runDelegate = { subInput, subConfig, subMsgId, subScope, subSnapshot, subDepth, subCallback ->
                runnerRun(subInput, subConfig, subMsgId, subScope, subSnapshot, subDepth, subCallback)
            }
        )
        val output = subAgent.run(subInput, config, messageId, subScope, subSnapshot, toolExecutionCallback)

        val hasFailedTool = output.toolCalls.any { !it.isSuccess }
        val hasFailureInAnswer = ObservationUtils.hasFailureSignal(output.finalAnswer)
        val success = !hasFailedTool && !hasFailureInAnswer && output.finalAnswer.isNotBlank()

        return DelegateTasksScheduler.TaskOutcome(
            id = task.id,
            summary = output.finalAnswer,
            success = success,
            tokensUsed = output.totalTokensUsed,
            state = if (success) DelegateTasksScheduler.TaskState.COMPLETED else DelegateTasksScheduler.TaskState.FAILED,
            retryCount = 0,  // 由 executeWithRetry 填充实际重试次数
            durationMs = System.currentTimeMillis() - taskStartedAt
        )
    }

    /**
     * 构建子任务的有效 prompt。
     *
     * 优先使用数据流引用替换（${tasks.xxx.result}），
     * 如果 prompt 中无占位符则回退到旧逻辑（文本拼接上游产出）。
     */
    private fun buildEffectivePrompt(
        task: DelegateTasksScheduler.Task,
        upstreams: Map<String, DelegateTasksScheduler.TaskOutcome>
    ): String {
        // 先尝试数据流引用替换
        val replaced = replaceDataflowReferences(task.prompt, upstreams)
        if (replaced != task.prompt) return replaced

        // 回退：文本拼接上游产出（旧逻辑兼容）
        if (upstreams.isEmpty()) return task.prompt
        return buildString {
            appendLine("## 上游任务产出")
            upstreams.forEach { (id, o) -> appendLine("- $id: ${o.summary.take(500)}") }
            appendLine()
            appendLine("## 你的任务")
            append(task.prompt)
        }
    }

    /**
     * 解析 delegate_tasks 参数。
     *
     * v2 增强：支持 max_retries / timeout_ms / failure_strategy 字段，
     * 缺失时用 DelegationConfig 全局默认值填充。
     */
    @Suppress("UNCHECKED_CAST")
    private fun parseDelegateTasks(
        argsJson: String,
        delegationConfig: AgentConfigLoader.DelegationConfig
    ): List<DelegateTasksScheduler.Task> {
        if (argsJson.isBlank()) return emptyList()
        return try {
            val obj = gson.fromJson(argsJson, JsonObject::class.java)
            val rawArray = obj.getAsJsonArray("tasks") ?: return emptyList()
            rawArray.mapNotNull { el ->
                val o = el.asJsonObject
                val id = o.get("id")?.asString?.trim().orEmpty()
                val prompt = o.get("prompt")?.asString?.trim().orEmpty()
                if (id.isEmpty() || prompt.isEmpty()) return@mapNotNull null
                val skillId = o.get("skill_id")?.takeIf { !it.isJsonNull }?.asString?.takeIf { it.isNotBlank() }
                val dependsOn = o.getAsJsonArray("depends_on")?.mapNotNull { it.asString } ?: emptyList()

                // v2 新增字段：优先从 JSON 读取，缺失则用全局默认值
                val maxRetries = o.get("max_retries")?.takeIf { !it.isJsonNull }?.asInt
                    ?: delegationConfig.defaultMaxRetries
                val timeoutMs = o.get("timeout_ms")?.takeIf { !it.isJsonNull }?.asLong
                    ?: 0L  // 0 表示用全局 defaultTimeoutMs（由 SubAgentFactory 处理）
                val failureStrategyStr = o.get("failure_strategy")?.takeIf { !it.isJsonNull }?.asString?.trim()
                val failureStrategy = parseFailureStrategy(failureStrategyStr, delegationConfig.defaultFailureStrategy)

                DelegateTasksScheduler.Task(
                    id = id,
                    prompt = prompt,
                    skillId = skillId,
                    dependsOn = dependsOn,
                    maxRetries = maxRetries,
                    timeoutMs = timeoutMs,
                    failureStrategy = failureStrategy
                )
            }
        } catch (e: Exception) {
            Log.w("DelegateTaskExecutor", "Failed to parse delegate_tasks args: ${e.message}")
            emptyList()
        }
    }

    /**
     * 解析失败策略字符串。
     *
     * @param value JSON 中的 failure_strategy 字段值
     * @param default 默认值（来自 DelegationConfig）
     * @return 对应的 FailureStrategy 枚举
     */
    private fun parseFailureStrategy(
        value: String?,
        default: String
    ): DelegateTasksScheduler.FailureStrategy {
        if (value.isNullOrBlank()) {
            return try {
                DelegateTasksScheduler.FailureStrategy.valueOf(default)
            } catch (_: IllegalArgumentException) {
                DelegateTasksScheduler.FailureStrategy.PROPAGATE
            }
        }
        return try {
            DelegateTasksScheduler.FailureStrategy.valueOf(value.uppercase())
        } catch (_: IllegalArgumentException) {
            Log.w("DelegateTaskExecutor", "Unknown failure_strategy: $value, fallback to PROPAGATE")
            DelegateTasksScheduler.FailureStrategy.PROPAGATE
        }
    }
}
