package com.example.chat.core.agent.sub

import android.util.Log
import com.example.chat.core.agent.model.AgentCallback
import com.example.chat.core.agent.model.subagent.SubAgentResult
import com.example.chat.core.agent.model.subagent.SubAgentTask
import com.example.chat.core.agent.infra.AgentLLMCaller
import com.example.chat.core.agent.skill.AgentSkillLoader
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
    }

    suspend fun spawn(
        task: SubAgentTask,
        parentStepIndex: Int = 0,
        callback: AgentCallback? = null,
        toolExecutionCallback: ResponseGenerator.ToolExecutionCallback? = null
    ): SubAgentResult {
        Log.d(TAG, "Spawning sub-agent: skill=${task.skillId ?: "none"}, maxSteps=${task.maxSteps}")
        callback?.onSubAgentStart(parentStepIndex, task)

        val promptBuilder = SubAgentPromptBuilder(gson, agentSkillLoader, promptRuntime)
        val toolDAGExecutor = ToolDAGExecutor(toolExecutor, gson)
        val reviewer = SubAgentReviewer()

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

        val result = withTimeoutOrNull(task.timeoutMs) {
            subAgent.run(parentStepIndex, callback)
        } ?: SubAgentResult(
            summary = "子 agent 执行超时（${task.timeoutMs / 1000}秒）",
            success = false
        )

        callback?.onSubAgentResult(parentStepIndex, result)
        Log.d(TAG, "Sub-agent completed: success=${result.success}, tokens=${result.tokensUsed}")
        return result
    }

    suspend fun spawnParallel(
        tasks: List<SubAgentTask>,
        parentStepIndex: Int = 0,
        callback: AgentCallback? = null,
        toolExecutionCallback: ResponseGenerator.ToolExecutionCallback? = null
    ): List<SubAgentResult> {
        Log.d(TAG, "Spawning ${tasks.size} parallel sub-agents")
        callback?.onParallelStart(parentStepIndex, tasks)

        val results = coroutineScope {
            tasks.mapIndexed { index, task ->
                async {
                    val promptBuilder = SubAgentPromptBuilder(gson, agentSkillLoader, promptRuntime)
                    val toolDAGExecutor = ToolDAGExecutor(toolExecutor, gson)
                    val reviewer = SubAgentReviewer()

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

                    try {
                        withTimeoutOrNull(task.timeoutMs) {
                            subAgent.run(parentStepIndex, callback)
                        } ?: SubAgentResult(
                            summary = "子 agent #$index 执行超时",
                            success = false,
                            agentIndex = index
                        )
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
