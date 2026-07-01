package com.example.chat.infra.cag

import android.util.Log
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonElement
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Claude Code 任务状态注册表
 *
 * 关键设计：按 **sessionId** 索引（而非 taskId）。
 *
 * 原因：gateway 对 SendMessage 会创建**新 task**，Android 端 metadata.taskId 与
 * 后续 envelope 携带的 taskId 不一致（实际 trace 中 Android 发 e2fe34aa，gateway
 * 覆盖为 7fcd314f）。如果按 taskId 索引会导致永远收不到 envelope 终止信号。
 *
 * sessionId 在 Android 端固定，gateway 不会改，相对稳定。同 session 内所有
 * task 的事件都更新到同一个 state。
 *
 * 职责：
 * 1. 订阅 CagRouter.envelopes，按 sessionId 聚合事件 → 暴露 StateFlow<UiState>
 * 2. 提供 [awaitSessionCompletion] 挂起函数：按 sessionId 等待该 session 内的
 *    最后一个 task 终止，供 ClaudeCodeTool 同步等待异步任务结果
 *
 * 与 AgentEventService 的区别：
 * - AgentEventService 负责官方公众号 Activity 内的消息块（MessageBlock）渲染
 * - 本类负责 LLM 调用 ClaudeCodeTool 时的"工具内"状态——MCP App 卡片 + 工具返回值
 *   两者并行工作、互不依赖
 *
 * 生命周期：
 * - 单例；进程级持有最近 N=20 个 sessionId 的状态（环形淘汰）
 * - 任务完成或失败后保留状态供 MCP App 卡片查询；MCP App 关闭后可调 [clear] 释放
 */
@Singleton
class ClaudeCodeSessionRegistry @Inject constructor(
    private val router: CagRouter,
) {
    private val tag = "ClaudeCodeReg"
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    /** session 状态（按 sessionId 索引）。UI 卡片与 ClaudeCodeTool.awaitCompletion 共享。 */
    private val states = MutableStateFlow<Map<String, ClaudeCodeUiState>>(emptyMap())

    /** 异步收包协程：把匹配 sessionId 的 envelope 折叠成 UiState */
    @Volatile
    private var collectorStarted = false

    private fun ensureCollectorStarted() {
        if (collectorStarted) return
        synchronized(this) {
            if (collectorStarted) return
            collectorStarted = true
            scope.launch {
                router.envelopes.collect { env ->
                    val sessionId = env.sessionId?.toString() ?: return@collect
                    val taskId = env.taskId?.toString() ?: return@collect
                    applyEvent(sessionId, taskId, env)
                }
            }
        }
    }

    /**
     * 注册/激活一个 session 的状态。
     *
     * 工具调用前调一次，建立 sessionId → state 的映射。
     * 如果该 sessionId 已有 state，会**重置**为新参数（用于新 prompt 的独立追踪）。
     */
    fun registerTask(
        taskId: String,
        sessionId: String,
        agentType: AgentType,
        prompt: String,
    ): ClaudeCodeUiState {
        ensureCollectorStarted()
        val initial = ClaudeCodeUiState(
            taskId = taskId,
            sessionId = sessionId,
            agentType = agentType,
            prompt = prompt,
            phase = ClaudeCodePhase.Created,
            thinking = "",
            output = "",
            toolCalls = emptyList(),
        )
        states.value += (sessionId to initial)
        evictIfNeeded()
        return initial
    }

    /**
     * 读当前 sessionId 的状态（只读快照）
     */
    fun getState(sessionId: String): ClaudeCodeUiState? = states.value[sessionId]

    /**
     * 暴露给 MCP App 卡片轮询的 StateFlow（按 sessionId）
     */
    fun stateFlow(sessionId: String): StateFlow<ClaudeCodeUiState> {
        ensureCollectorStarted()
        val initialState = states.value[sessionId] ?: ClaudeCodeUiState(
            taskId = "", sessionId = sessionId, agentType = AgentType.Claude, prompt = "",
            phase = ClaudeCodePhase.Unknown,
        )
        val perTask = MutableStateFlow(initialState)
        val deriveScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        deriveScope.launch {
            states.collect { snap ->
                val s = snap[sessionId] ?: initialState
                perTask.value = s
            }
        }
        return perTask
    }

    /**
     * 阻塞等待 sessionId 内任务完成（任一 task 终止即返回）。
     *
     * 同 session 内多次 SendMessage 时，工具阻塞等的就是"该 session 内最近一个
     * task 终止"。如果用户在工具挂起期间又发了一次新任务，gateway 会发新 task
     * 事件，本方法会感知到 phase 变化。
     *
     * @param timeoutMs 超时（毫秒），超时返回 TerminalState.Timeout
     */
    suspend fun awaitSessionCompletion(
        sessionId: String,
        timeoutMs: Long = 600_000L,
    ): ClaudeCodeTerminal {
        ensureCollectorStarted()
        val deadline = System.currentTimeMillis() + timeoutMs
        while (true) {
            val snapshot = states.value[sessionId]
            val phase = snapshot?.phase
            when (phase) {
                ClaudeCodePhase.Completed -> return ClaudeCodeTerminal(
                    ClaudeCodePhase.Completed,
                    result = snapshot.output.takeIf { it.isNotBlank() }
                        ?: snapshot.toolCalls.lastOrNull()?.result?.toString(),
                )
                ClaudeCodePhase.Failed -> return ClaudeCodeTerminal(ClaudeCodePhase.Failed, error = snapshot.error)
                ClaudeCodePhase.Cancelled -> return ClaudeCodeTerminal(ClaudeCodePhase.Cancelled, error = "已取消")
                ClaudeCodePhase.Timeout -> return ClaudeCodeTerminal(ClaudeCodePhase.Timeout, error = "超时")
                else -> Unit
            }
            if (System.currentTimeMillis() > deadline) {
                return ClaudeCodeTerminal(ClaudeCodePhase.Timeout, error = "等待任务完成超时")
            }
            kotlinx.coroutines.delay(100)
        }
    }

    /**
     * 清除某个 sessionId 的状态（MCP App 卡片关闭后调用，避免内存泄漏）
     */
    fun clear(sessionId: String) {
        states.value -= sessionId
    }

    // ---------------------------------------------------------------------------
    // 内部：envelope → UiState
    // ---------------------------------------------------------------------------

    private fun applyEvent(sessionId: String, taskId: String, env: EventEnvelope) {
        val current = states.value[sessionId] ?: return
        // 记录最近 taskId（gateway 覆盖后的实际 taskId）
        val updated = when (val p = env.payload) {
            is EventPayload.TaskCreated -> current.copy(taskId = taskId, phase = ClaudeCodePhase.Created)
            is EventPayload.TaskQueued -> current.copy(taskId = taskId, phase = ClaudeCodePhase.Queued)
            is EventPayload.TaskStarted -> current.copy(
                taskId = taskId,
                phase = ClaudeCodePhase.Running,
                model = p.model ?: current.model,
            )
            is EventPayload.TaskThinking -> current.copy(
                taskId = taskId,
                thinking = appendDelta(current.thinking, p.message, p.isDelta),
            )
            is EventPayload.TaskOutput -> current.copy(
                taskId = taskId,
                output = appendDelta(current.output, p.content, p.isDelta),
            )
            is EventPayload.ToolCall -> current.copy(
                taskId = taskId,
                toolCalls = mergeToolCall(current.toolCalls, ToolCallEntry(
                    callId = p.callId, toolName = p.toolName, input = p.toolInput, result = null,
                ))
            )
            is EventPayload.ToolResult -> current.copy(
                taskId = taskId,
                toolCalls = mergeToolResult(current.toolCalls, p.callId, p.toolName, p.result)
            )
            is EventPayload.TaskCompleted -> current.copy(
                taskId = taskId,
                phase = ClaudeCodePhase.Completed,
                output = p.result?.takeIf { it.isNotBlank() } ?: current.output,
            )
            is EventPayload.TaskFailed -> current.copy(
                taskId = taskId,
                phase = ClaudeCodePhase.Failed,
                error = p.error,
            )
            is EventPayload.TaskCancelled -> current.copy(taskId = taskId, phase = ClaudeCodePhase.Cancelled)
            is EventPayload.TaskTimeout -> current.copy(taskId = taskId, phase = ClaudeCodePhase.Timeout)
            // 其余事件（PermissionRequest/Heartbeat/Presence 等）忽略
            else -> current
        }
        if (updated !== current) {
            states.value = states.value + (sessionId to updated)
        }
    }

    private fun appendDelta(existing: String, incoming: String, isDelta: Boolean): String {
        if (incoming.isEmpty()) return existing
        return if (isDelta) existing + incoming else incoming
    }

    private fun mergeToolCall(existing: List<ToolCallEntry>, incoming: ToolCallEntry): List<ToolCallEntry> {
        val idx = existing.indexOfLast { it.callId != null && it.callId == incoming.callId }
        return if (idx >= 0) {
            existing.toMutableList().also { it[idx] = existing[idx].copy(
                toolName = incoming.toolName, input = incoming.input ?: existing[idx].input,
            ) }
        } else {
            existing + incoming
        }
    }

    private fun mergeToolResult(
        existing: List<ToolCallEntry>,
        callId: String?,
        toolName: String,
        result: JsonElement,
    ): List<ToolCallEntry> {
        val idx = if (callId != null) existing.indexOfLast { it.callId == callId } else -1
        return if (idx >= 0) {
            existing.toMutableList().also { it[idx] = existing[idx].copy(result = result) }
        } else {
            existing + ToolCallEntry(callId = callId, toolName = toolName, input = null, result = result)
        }
    }

    private fun evictIfNeeded(maxRetained: Int = 20) {
        val map = states.value
        if (map.size <= maxRetained) return
        val keys = map.keys.sorted().takeLast(maxRetained).toSet()
        states.value = map.filterKeys { it in keys }
    }
}

// ---------------------------------------------------------------------------
// 数据模型（供 ClaudeCodeTool / MCP App 卡片共享）
// ---------------------------------------------------------------------------

enum class ClaudeCodePhase {
    Unknown, Created, Queued, Running, Completed, Failed, Cancelled, Timeout,
}

data class ToolCallEntry(
    val callId: String?,
    val toolName: String,
    val input: JsonElement?,
    val result: JsonElement?,
)

data class ClaudeCodeUiState(
    val taskId: String,
    val sessionId: String,
    val agentType: AgentType,
    val prompt: String,
    val phase: ClaudeCodePhase,
    val thinking: String = "",
    val output: String = "",
    val toolCalls: List<ToolCallEntry> = emptyList(),
    val model: String? = null,
    val error: String? = null,
) {
    val isTerminal: Boolean
        get() = phase in setOf(ClaudeCodePhase.Completed, ClaudeCodePhase.Failed,
            ClaudeCodePhase.Cancelled, ClaudeCodePhase.Timeout)
}

data class ClaudeCodeTerminal(
    val phase: ClaudeCodePhase,
    val result: String? = null,
    val error: String? = null,
)
