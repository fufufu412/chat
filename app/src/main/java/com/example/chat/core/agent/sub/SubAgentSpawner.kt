package com.example.chat.core.agent.sub

import android.util.Log
import com.example.chat.core.agent.humanassist.HumanAssistManager
import com.example.chat.core.agent.model.AgentCallback
import com.example.chat.core.agent.model.subagent.SubAgentResult
import com.example.chat.core.agent.model.subagent.SubAgentTask
import com.example.chat.core.error.AgentError
import com.example.chat.core.error.ErrorClassifier
import com.example.chat.core.error.ErrorContext
import com.example.chat.core.error.RetryExecutor
import com.example.chat.core.llm.LLMCaller
import com.example.chat.core.agent.skill.AgentSkillLoader
import com.example.chat.core.agent.infra.trace.AgentTracer
import com.example.chat.core.agent.sub.statemachine.SubAgentStatefulExecutor
import com.example.chat.core.agent.tool.ToolExecutor
import com.example.chat.core.agent.tool.ToolRegistry
import com.example.chat.core.prompt.PromptRuntime
import com.example.chat.core.response.ResponseGenerator
import com.google.gson.Gson
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.supervisorScope
import kotlinx.coroutines.withTimeoutOrNull
import javax.inject.Inject
import javax.inject.Singleton

/**
 * SubAgent 执行模式
 */
enum class ExecutionMode {
    /** 传统模式：使用原有 SubAgent.run() 循环 */
    LEGACY,
    /** 状态机模式：使用 SubAgentStatefulExecutor */
    STATE_MACHINE
}

@Singleton
class SubAgentSpawner @Inject constructor(
    private val toolRegistry: ToolRegistry,
    private val toolExecutor: ToolExecutor,
    private val llmCaller: LLMCaller,
    private val agentSkillLoader: AgentSkillLoader,
    private val gson: Gson,
    private val promptRuntime: PromptRuntime,
    private val errorClassifier: ErrorClassifier,
    /** P1-网络-1: 注入 Hilt 单例 RetryExecutor，传递给 SubAgentStatefulExecutor */
    private val retryExecutor: RetryExecutor,
    private val tracer: AgentTracer
) {
    companion object {
        private const val TAG = "SubAgentSpawner"

        // 修复历史：原 var 无并发保护，并发 spawn 同一 session 在不同时刻
        // 可能读到不同 defaultExecutionMode，导致同一会话内 LEGACY/STATE_MACHINE
        // 混用。改为 @Volatile 保证单写多读下的可见性。
        /** 默认执行模式（可通过配置修改） */
        @Volatile
        var defaultExecutionMode: ExecutionMode = ExecutionMode.STATE_MACHINE

        /** 是否启用检查点功能（状态机模式下生效） */
        @Volatile
        var enableCheckpoint: Boolean = false
    }

    /**
     * 为指定 agent 包装回调：在原回调基础上额外发出 onSubAgentToolEvent，
     * 携带 sessionId + agentId，使灵动岛能把内部工具更新到对应卡片。
     */
    private fun wrapCallbackForAgent(
        cb: ResponseGenerator.ToolExecutionCallback?,
        sessionId: String,
        agentId: String
    ): ResponseGenerator.ToolExecutionCallback? {
        if (cb == null) return null
        return object : ResponseGenerator.ToolExecutionCallback by cb {
            override fun onToolStart(toolName: String, arguments: String, serverId: String?) {
                cb.onToolStart(toolName, arguments, serverId)
                cb.onSubAgentToolEvent(sessionId, agentId, toolName, isResult = false, isError = false)
            }

            override fun onToolResult(
                toolName: String,
                result: String,
                isError: Boolean,
                serverId: String?,
                invokeResult: com.example.chat.core.protocol.InvokeResult?
            ) {
                cb.onToolResult(toolName, result, isError, serverId, invokeResult)
                cb.onSubAgentToolEvent(sessionId, agentId, toolName, isResult = true, isError = isError)
            }

            // 透传系统 extra（LLM 不可见的元数据）
            override fun onToolExtra(
                toolName: String,
                extra: Map<String, Any?>
            ) {
                cb.onToolExtra(toolName, extra)
            }
        }
    }

    suspend fun spawn(
        task: SubAgentTask,
        parentStepIndex: Int = 0,
        callback: AgentCallback? = null,
        toolExecutionCallback: ResponseGenerator.ToolExecutionCallback? = null,
        executionMode: ExecutionMode = defaultExecutionMode
    ): SubAgentResult {
        Log.d(TAG, "Spawning sub-agent: skill=${task.skillId ?: "none"}, maxSteps=${task.maxSteps}, mode=$executionMode")
        callback?.onSubAgentStart(parentStepIndex, task)

        val result = tracer.trace("sub_agent:${task.skillId ?: "auto"}", attributes = mapOf(
            "skillId" to (task.skillId ?: ""),
            "maxSteps" to task.maxSteps,
            "mode" to executionMode.name
        )) {
            val promptBuilder = SubAgentPromptBuilder(gson, agentSkillLoader, promptRuntime)
            val toolDAGExecutor = ToolDAGExecutor(toolExecutor, gson)
            val reviewer = SubAgentReviewer()
            val wrappedCallback = wrapCallbackForAgent(toolExecutionCallback, task.sessionId, "agent_0")

            val innerResult = when (executionMode) {
            ExecutionMode.LEGACY -> {
                val subAgent = SubAgent(
                    task = task,
                    promptBuilder = promptBuilder,
                    llmCaller = llmCaller,
                    toolExecutor = toolExecutor,
                    toolRegistry = toolRegistry,
                    toolDAGExecutor = toolDAGExecutor,
                    reviewer = reviewer,
                    gson = gson,
                    toolExecutionCallback = wrappedCallback
                )

                withTimeoutOrNull(task.timeoutMs) {
                    subAgent.run(parentStepIndex, callback)
                } ?: SubAgentResult(
                    summary = "子 agent 执行超时（${task.timeoutMs / 1000}秒）",
                    success = false
                )
            }

            ExecutionMode.STATE_MACHINE -> {
                val executor = SubAgentStatefulExecutor(
                    task = task,
                    promptBuilder = promptBuilder,
                    llmCaller = llmCaller,
                    toolExecutor = toolExecutor,
                    toolRegistry = toolRegistry,
                    toolDAGExecutor = toolDAGExecutor,
                    reviewer = reviewer,
                    gson = gson,
                    toolExecutionCallback = wrappedCallback,
                    enableCheckpoint = enableCheckpoint,
                    retryExecutor = retryExecutor,
                    tracer = tracer
                )

                // v4: 外层超时增加 AskUser 等待余量（用户思考时间不应导致外层超时）
                // 内部的 BudgetController 已使用 effectiveElapsedMs（扣除暂停时长），
                // 外层只需兜底防止异常挂起。AskUser 默认 2 分钟 + 额外余量 30s
                val outerTimeoutMs = task.timeoutMs + HumanAssistManager.userResponseTimeoutMs + 30_000L
                val runResult = withTimeoutOrNull(outerTimeoutMs) {
                    executor.run(parentStepIndex, callback)
                }

                if (runResult != null) {
                    // 正常完成：run() 已经构建好最终结果
                    runResult
                } else {
                    // 超时触发：协程已被取消，但执行器实例的字段已落定可安全读取
                    val snapshot = executor.snapshotPartialResult(
                        com.example.chat.core.agent.sub.statemachine.TerminationReason.TIMEOUT
                    )
                    if (snapshot.toolCalls.isEmpty() && snapshot.steps.isEmpty()) {
                        SubAgentResult(
                            summary = "子 agent 执行超时（${task.timeoutMs / 1000}秒）",
                            success = false
                        )
                    } else {
                        Log.w(TAG, "Sub-agent 超时但保留了 ${snapshot.toolCalls.size} 个工具调用、${snapshot.steps.size} 步成果，termination=${snapshot.termination}")
                        snapshot
                    }
                }
            }
        }

        callback?.onSubAgentResult(parentStepIndex, innerResult)
        Log.d(TAG, "Sub-agent completed: success=${innerResult.success}, tokens=${innerResult.tokensUsed}")
        innerResult
        } // tracer.trace("sub_agent") 结束

        return result
    }

    suspend fun spawnParallel(
        tasks: List<SubAgentTask>,
        parentStepIndex: Int = 0,
        callback: AgentCallback? = null,
        toolExecutionCallback: ResponseGenerator.ToolExecutionCallback? = null,
        executionMode: ExecutionMode = defaultExecutionMode
    ): List<SubAgentResult> {
        Log.d(TAG, "Spawning ${tasks.size} parallel sub-agents, mode=$executionMode")
        callback?.onParallelStart(parentStepIndex, tasks)

        val results = supervisorScope {
            tasks.mapIndexed { index, task ->
                async {
                    val promptBuilder = SubAgentPromptBuilder(gson, agentSkillLoader, promptRuntime)
                    val toolDAGExecutor = ToolDAGExecutor(toolExecutor, gson)
                    val reviewer = SubAgentReviewer()
                    val wrappedCallback = wrapCallbackForAgent(toolExecutionCallback, task.sessionId, "agent_$index")

                    val result = try {
                        when (executionMode) {
                            ExecutionMode.LEGACY -> {
                                val subAgent = SubAgent(
                                    task = task,
                                    promptBuilder = promptBuilder,
                                    llmCaller = llmCaller,
                                    toolExecutor = toolExecutor,
                                    toolRegistry = toolRegistry,
                                    toolDAGExecutor = toolDAGExecutor,
                                    reviewer = reviewer,
                                    gson = gson,
                                    agentIndex = index,
                                    toolExecutionCallback = wrappedCallback
                                )

                                withTimeoutOrNull(task.timeoutMs) {
                                    subAgent.run(parentStepIndex, callback)
                                } ?: SubAgentResult(
                                    summary = "子 agent #$index 执行超时",
                                    success = false,
                                    agentIndex = index
                                )
                            }

                            ExecutionMode.STATE_MACHINE -> {
                                val executor = SubAgentStatefulExecutor(
                                    task = task,
                                    promptBuilder = promptBuilder,
                                    llmCaller = llmCaller,
                                    toolExecutor = toolExecutor,
                                    toolRegistry = toolRegistry,
                                    toolDAGExecutor = toolDAGExecutor,
                                    reviewer = reviewer,
                                    gson = gson,
                                    agentIndex = index,
                                    toolExecutionCallback = wrappedCallback,
                                    enableCheckpoint = enableCheckpoint,
                                    retryExecutor = retryExecutor
                                )

                                // v4: 外层超时增加 AskUser 等待余量
                                val outerTimeoutMs = task.timeoutMs + HumanAssistManager.userResponseTimeoutMs + 30_000L
                                val runResult = withTimeoutOrNull(outerTimeoutMs) {
                                    executor.run(parentStepIndex, callback)
                                }

                                if (runResult != null) {
                                    runResult
                                } else {
                                    // 超时：保留执行器已收集的中间成果供编排器续跑
                                    val snapshot = executor.snapshotPartialResult(
                                        com.example.chat.core.agent.sub.statemachine.TerminationReason.TIMEOUT
                                    )
                                    if (snapshot.toolCalls.isEmpty() && snapshot.steps.isEmpty()) {
                                        SubAgentResult(
                                            summary = "子 agent #$index 执行超时",
                                            success = false,
                                            agentIndex = index
                                        )
                                    } else {
                                        Log.w(TAG, "Parallel sub-agent #$index 超时但保留了 ${snapshot.toolCalls.size} 个工具调用、${snapshot.steps.size} 步成果，termination=${snapshot.termination}")
                                        snapshot
                                    }
                                }
                            }
                        }
                    } catch (e: kotlinx.coroutines.CancellationException) {
                        Log.d(TAG, "Parallel sub-agent #$index cancelled")
                        throw e
                    } catch (e: Exception) {
                        Log.e(TAG, "Parallel sub-agent #$index failed: ${e.message}", e)
                        errorClassifier.classify(e, ErrorContext.SubAgent(index))
                        SubAgentResult(
                            summary = "子 agent #$index 执行失败",
                            success = false,
                            agentIndex = index
                        )
                    }
                    toolExecutionCallback?.onSubAgentComplete(
                        task.sessionId, "agent_$index", result.success, result.summary.take(100)
                    )
                    result
                }
            }.awaitAll()
        }

        callback?.onParallelResult(parentStepIndex, results)
        Log.d(TAG, "Parallel sub-agents completed: ${results.count { it.success }}/${results.size} succeeded")
        return results
    }
}
