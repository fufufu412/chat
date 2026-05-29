package com.example.chat.core.agent.sub

import android.util.Log
import com.example.chat.core.agent.model.AgentCallback
import com.example.chat.core.agent.model.subagent.SubAgentResult
import com.example.chat.core.agent.model.subagent.SubAgentTask
import com.example.chat.core.agent.infra.AgentLLMCaller
import com.example.chat.core.agent.skill.AgentSkillLoader
import com.example.chat.core.agent.sub.statemachine.SubAgentStatefulExecutor
import com.example.chat.core.agent.tool.ToolExecutor
import com.example.chat.core.agent.tool.ToolRegistry
import com.example.chat.core.prompt.PromptRuntime
import com.example.chat.core.response.ResponseGenerator
import com.google.gson.Gson
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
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
    private val llmCaller: AgentLLMCaller,
    private val agentSkillLoader: AgentSkillLoader,
    private val gson: Gson,
    private val promptRuntime: PromptRuntime
) {
    companion object {
        private const val TAG = "SubAgentSpawner"

        /** 默认执行模式（可通过配置修改） */
        var defaultExecutionMode: ExecutionMode = ExecutionMode.STATE_MACHINE

        /** 是否启用检查点功能（状态机模式下生效） */
        var enableCheckpoint: Boolean = false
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

        val promptBuilder = SubAgentPromptBuilder(gson, agentSkillLoader, promptRuntime)
        val toolDAGExecutor = ToolDAGExecutor(toolExecutor, gson)
        val reviewer = SubAgentReviewer()

        val result = when (executionMode) {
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
                    toolExecutionCallback = toolExecutionCallback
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
                    toolExecutionCallback = toolExecutionCallback,
                    enableCheckpoint = enableCheckpoint
                )

                withTimeoutOrNull(task.timeoutMs) {
                    executor.run(parentStepIndex, callback)
                } ?: SubAgentResult(
                    summary = "子 agent 执行超时（${task.timeoutMs / 1000}秒）",
                    success = false
                )
            }
        }

        callback?.onSubAgentResult(parentStepIndex, result)
        Log.d(TAG, "Sub-agent completed: success=${result.success}, tokens=${result.tokensUsed}")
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

        val results = coroutineScope {
            tasks.mapIndexed { index, task ->
                async {
                    val promptBuilder = SubAgentPromptBuilder(gson, agentSkillLoader, promptRuntime)
                    val toolDAGExecutor = ToolDAGExecutor(toolExecutor, gson)
                    val reviewer = SubAgentReviewer()

                    try {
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
                                    toolExecutionCallback = toolExecutionCallback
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
                                    toolExecutionCallback = toolExecutionCallback,
                                    enableCheckpoint = enableCheckpoint
                                )

                                withTimeoutOrNull(task.timeoutMs) {
                                    executor.run(parentStepIndex, callback)
                                } ?: SubAgentResult(
                                    summary = "子 agent #$index 执行超时",
                                    success = false,
                                    agentIndex = index
                                )
                            }
                        }
                    } catch (e: Exception) {
                        Log.e(TAG, "Parallel sub-agent #$index failed: ${e.message}", e)
                        SubAgentResult(
                            summary = "子 agent #$index 执行失败: ${e.message}",
                            success = false,
                            agentIndex = index
                        )
                    }
                }
            }.awaitAll()
        }

        callback?.onParallelResult(parentStepIndex, results)
        Log.d(TAG, "Parallel sub-agents completed: ${results.count { it.success }}/${results.size} succeeded")
        return results
    }
}
