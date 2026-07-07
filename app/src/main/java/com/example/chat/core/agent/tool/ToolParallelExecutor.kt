package com.example.chat.core.agent.tool

import android.util.Log
import com.example.chat.core.agent.config.AgentConfigLoader
import com.example.chat.core.protocol.ToolCall
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.supervisorScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import javax.inject.Inject
import javax.inject.Singleton

/**
 * 单轮 tool_call 并行执行器。
 *
 * 职责：
 * 1. 根据 [ToolConcurrencyPolicy] 对 tool_call 分组；
 * 2. 同组非内建工具通过 `supervisorScope + async` 并发执行；
 * 3. 按原始 tool_call 顺序返回结果，保证 LLM 上下文顺序正确；
 * 4. 提供开关：配置 `parallel.enabled=false` 时退化为串行执行。
 *
 * 线程安全：
 * - [stateMessagesMutex] 用于保护 `ReactLoopState.messages` 的追加顺序；
 * - 工具实际执行由 [ToolDispatcher] / [ToolExecutor] 负责，其中设备写操作已被 [deviceMutex] 串行化。
 */
@Singleton
class ToolParallelExecutor @Inject constructor(
    private val toolDispatcher: ToolDispatcher
) {
    companion object {
        private const val TAG = "ToolParallelExecutor"
    }

    /**
     * 单个 tool_call 的执行结果。
     *
     * @property toolCall 原始 tool_call
     * @property result [ToolDispatcher] 的分发结果
     * @property startedAt 开始时间戳（System.currentTimeMillis）
     * @property durationMs 执行耗时
     */
    data class ToolExecution(
        val toolCall: ToolCall,
        val result: ToolDispatcher.DispatchResult,
        val startedAt: Long,
        val durationMs: Long
    )

    /**
     * 执行一轮 tool_call。
     *
     * @param toolCalls LLM 返回的 tool_call 列表（已过滤 null/empty）
     * @param config 并行执行配置
     * @param sessionId 会话 ID
     * @param onToolStart 工具开始回调（可选，用于 UI 进度）
     * @return 按 [toolCalls] 原始顺序排序的执行结果
     */
    suspend fun execute(
        toolCalls: List<ToolCall>,
        config: AgentConfigLoader.ParallelConfig,
        sessionId: String,
        onToolStart: (ToolCall) -> Unit = {}
    ): List<ToolExecution> {
        if (toolCalls.isEmpty()) return emptyList()

        if (!config.enabled || toolCalls.size == 1) {
            Log.d(TAG, "parallel disabled or single tool_call, execute sequentially")
            return executeSequential(toolCalls, sessionId, onToolStart)
        }

        val groups = ToolConcurrencyPolicy.group(toolCalls, config.writeConflictDetection)
        val results = mutableListOf<ToolExecution>()

        for (group in groups) {
            when (group) {
                is ToolConcurrencyPolicy.ToolGroup.Serial -> {
                    results.addAll(executeSequential(group.toolCalls, sessionId, onToolStart))
                }
                is ToolConcurrencyPolicy.ToolGroup.Concurrent -> {
                    results.addAll(executeConcurrent(group.toolCalls, config, sessionId, onToolStart))
                }
            }
        }

        // 按原始顺序回填
        return results.sortedBy { toolCalls.indexOf(it.toolCall) }
    }

    private suspend fun executeSequential(
        toolCalls: List<ToolCall>,
        sessionId: String,
        onToolStart: (ToolCall) -> Unit
    ): List<ToolExecution> {
        return toolCalls.map { toolCall ->
            onToolStart(toolCall)
            val startMs = System.currentTimeMillis()
            val result = toolDispatcher.dispatch(toolCall, sessionId)
            ToolExecution(toolCall, result, startMs, System.currentTimeMillis() - startMs)
        }
    }

    private suspend fun executeConcurrent(
        toolCalls: List<ToolCall>,
        config: AgentConfigLoader.ParallelConfig,
        sessionId: String,
        onToolStart: (ToolCall) -> Unit
    ): List<ToolExecution> {
        if (toolCalls.size == 1) {
            return executeSequential(toolCalls, sessionId, onToolStart)
        }

        val maxConcurrency = config.maxConcurrency.coerceAtLeast(1)
        Log.d(TAG, "concurrent group size=${toolCalls.size}, maxConcurrency=$maxConcurrency")

        return supervisorScope {
            // 使用 semaphore 风格的并发限制：先启动前 N 个，完成一个再启动一个
            val semaphore = kotlinx.coroutines.sync.Semaphore(maxConcurrency)
            toolCalls.map { toolCall ->
                async {
                    semaphore.withPermit {
                        onToolStart(toolCall)
                        val startMs = System.currentTimeMillis()
                        val result = try {
                            toolDispatcher.dispatch(toolCall, sessionId)
                        } catch (e: Exception) {
                            Log.e(TAG, "tool ${toolCall.function.name} failed: ${e.message}", e)
                            ToolDispatcher.DispatchResult.ToolResult(
                                toolName = toolCall.function.name,
                                result = ToolExecuteResult(
                                    text = "错误: 工具执行异常 - ${e.message}",
                                    isError = true
                                ),
                                skillId = null
                            )
                        }
                        ToolExecution(toolCall, result, startMs, System.currentTimeMillis() - startMs)
                    }
                }
            }.awaitAll()
        }
    }
}
