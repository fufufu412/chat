package com.example.chat.core.agent.react

import android.util.Log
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
 * 2. 按 Kahn 拓扑分层并行执行子任务
 * 3. 构建过滤后的 ContextSnapshot（子任务隔离）
 * 4. 聚合执行结果
 *
 * 从 [ReactRunner] 抽取，供主循环和子代理复用。
 */
@Singleton
class DelegateTaskExecutor @Inject constructor(
    private val gson: Gson,
    private val subAgentFactory: SubAgentFactory
) {
    companion object {
        private const val FLOW_TAG = "AgentFlow"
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
        val tasks = parseDelegateTasks(argsJson)
        if (tasks.isEmpty()) return "[delegate_tasks 调用为空，跳过执行]"

        Log.i(FLOW_TAG, "delegate.start count=${tasks.size}")
        val outcomes = try {
            delegateScheduler.execute(tasks) { task, upstreams ->
                executeSingleDelegated(
                    task = task,
                    upstreams = upstreams,
                    input = input,
                    config = config,
                    messageId = messageId,
                    parentSkillScope = parentSkillScope,
                    parentSnapshot = parentSnapshot,
                    parentDepth = parentDepth,
                    runnerRun = runnerRun,
                    toolExecutionCallback = toolExecutionCallback
                )
            }
        } catch (e: IllegalArgumentException) {
            Log.w(FLOW_TAG, "delegate.invalid_dag: ${e.message}")
            return "[delegate_tasks 拓扑错误：${e.message}]"
        }

        // 累加 tokens
        val tokensFromDelegates = outcomes.sumOf { it.tokensUsed }
        state.totalTokensUsed += tokensFromDelegates

        // 聚合 summary
        return buildString(capacity = 1024) {
            appendLine("delegate_tasks 执行结果：")
            outcomes.forEach { o ->
                val status = if (o.success) "✓" else "✗"
                appendLine("- [$status] ${o.id}: ${o.summary.take(400)}")
            }
        }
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

    private suspend fun executeSingleDelegated(
        task: DelegateTasksScheduler.Task,
        upstreams: Map<String, DelegateTasksScheduler.TaskOutcome>,
        input: AgentInput,
        config: AgentConfig,
        messageId: String?,
        parentSkillScope: SkillScope,
        parentSnapshot: ContextSnapshot,
        parentDepth: Int,
        runnerRun: suspend (AgentInput, AgentConfig, String?, SkillScope, ContextSnapshot, Int, ResponseGenerator.ToolExecutionCallback?) -> com.example.chat.core.agent.model.AgentOutput,
        toolExecutionCallback: ResponseGenerator.ToolExecutionCallback? = null
    ): DelegateTasksScheduler.TaskOutcome {
        // 拼接 prompt：原始 prompt + 上游产出
        val effectivePrompt = if (upstreams.isEmpty()) {
            task.prompt
        } else buildString {
            appendLine("## 上游任务产出")
            upstreams.forEach { (id, o) -> appendLine("- $id: ${o.summary.take(500)}") }
            appendLine()
            appendLine("## 你的任务")
            append(task.prompt)
        }

        val subInput = input.copy(userMessage = effectivePrompt)
        val subScope = if (task.skillId != null) {
            SkillScope.only(task.skillId)
        } else parentSkillScope

        val subSnapshot = buildFilteredSnapshot(parentSnapshot)
        val subAgent = subAgentFactory.create(parentDepth) { subInput, subConfig, subMsgId, subScope, subSnapshot, subDepth, subCallback ->
            runnerRun(subInput, subConfig, subMsgId, subScope, subSnapshot, subDepth, subCallback)
        }
        val output = subAgent.run(subInput, config, messageId, subScope, subSnapshot, toolExecutionCallback)

        val hasFailedTool = output.toolCalls.any { !it.isSuccess }
        val hasFailureInAnswer = ObservationUtils.hasFailureSignal(output.finalAnswer)
        val success = !hasFailedTool && !hasFailureInAnswer && output.finalAnswer.isNotBlank()

        return DelegateTasksScheduler.TaskOutcome(
            id = task.id,
            summary = output.finalAnswer,
            success = success,
            tokensUsed = output.totalTokensUsed
        )
    }

    @Suppress("UNCHECKED_CAST")
    private fun parseDelegateTasks(argsJson: String): List<DelegateTasksScheduler.Task> {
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
                DelegateTasksScheduler.Task(
                    id = id,
                    prompt = prompt,
                    skillId = skillId,
                    dependsOn = dependsOn
                )
            }
        } catch (e: Exception) {
            Log.w("DelegateTaskExecutor", "Failed to parse delegate_tasks args: ${e.message}")
            emptyList()
        }
    }
}
