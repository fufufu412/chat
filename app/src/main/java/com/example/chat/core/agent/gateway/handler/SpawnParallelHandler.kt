package com.example.chat.core.agent.gateway.handler

import android.util.Log
import com.example.chat.core.agent.model.AgentCallback
import com.example.chat.core.agent.model.config.AgentConfig
import com.example.chat.core.agent.model.subagent.SubAgentResult
import com.example.chat.core.agent.model.subagent.SubAgentTask
import com.example.chat.core.agent.protocol.AgentResponse
import com.example.chat.core.agent.protocol.AgentResultEntry
import com.example.chat.core.agent.protocol.RequestAction
import com.example.chat.core.agent.protocol.ResultStatus
import com.example.chat.core.agent.sub.SubAgentSpawner
import com.example.chat.core.response.ResponseGenerator
import com.example.chat.infra.storage.PreferencesStorage
import com.google.gson.Gson

/**
 * 处理 SpawnParallel 动作：纯并行或 DAG 模式
 */
class SpawnParallelHandler(
    private val spawner: SubAgentSpawner,
    private val dagExecutor: DAGExecutor,
    private val dataflowDAGExecutor: DataflowDAGExecutor,
    private val gson: Gson,
    private val config: AgentConfig = AgentConfig(),
    private val preferencesStorage: PreferencesStorage? = null
) {
    companion object {
        private const val TAG = "SpawnParallelHandler"
    }

    /**
     * @param action SpawnParallel 动作
     * @param sessionId 会话 ID
     * @param maxStepsPerAgent 每个 agent 的最大步数上限
     * @param timeoutMs 每个 agent 的超时时间
     * @param parentStepIndex 父步骤索引
     * @param callback 回调接口
     * @param toolExecutionCallback 工具执行回调
     * @param enrichPrompt 可选的 prompt 增强函数
     * @return 路由结果
     */
    suspend fun handle(
        action: RequestAction.SpawnParallel,
        sessionId: String,
        maxStepsPerAgent: Int = AgentConfig.DEFAULT_SUB_AGENT_MAX_STEPS,
        timeoutMs: Long = 180_000,
        parentStepIndex: Int = 0,
        callback: AgentCallback? = null,
        toolExecutionCallback: ResponseGenerator.ToolExecutionCallback? = null,
        enrichPrompt: (suspend (String) -> String)? = null
    ): HandlerResult {
        return try {
            val hasDAG = action.agents.any { it.dependsOn.isNotEmpty() }

            val results = if (!hasDAG) {
                Log.d(TAG, "纯并行执行 ${action.agents.size} 个子代理")
                val tasks = action.agents.map { agent ->
                    val prompt = if (enrichPrompt != null) {
                        enrichPrompt(agent.prompt)
                    } else {
                        agent.prompt
                    }
                    val effectiveMaxSteps = SpawnAgentHandler.resolveMaxSteps(agent.skillId, maxStepsPerAgent)
                    SubAgentTask(
                        prompt = prompt,
                        maxSteps = effectiveMaxSteps,
                        timeoutMs = timeoutMs,
                        skillId = agent.skillId,
                        sessionId = sessionId,
                        // P1-Token-4: 透传配置的上下文预算和输出限制
                        contextBudget = config.subAgentContextWindowBudget,
                        maxOutputTokens = config.subAgentMaxOutputTokens,
                        modelId = preferencesStorage?.currentModelId,
                        provider = preferencesStorage?.currentProvider
                    )
                }
                spawner.spawnParallel(tasks, parentStepIndex, callback, toolExecutionCallback)
            } else {
                // DAG 模式：根据配置选择执行器
                if (config.enableDataflowDAG) {
                    Log.d(TAG, "数据流 DAG 模式执行 ${action.agents.size} 个子代理")
                    dataflowDAGExecutor.execute(
                        agents = action.agents,
                        sessionId = sessionId,
                        maxStepsPerAgent = maxStepsPerAgent,
                        timeoutMs = timeoutMs,
                        parentStepIndex = parentStepIndex,
                        callback = callback,
                        toolExecutionCallback = toolExecutionCallback,
                        enrichPrompt = enrichPrompt
                    )
                } else {
                    Log.d(TAG, "传统 DAG 模式执行 ${action.agents.size} 个子代理")
                    dagExecutor.execute(
                        agents = action.agents,
                        sessionId = sessionId,
                        maxStepsPerAgent = maxStepsPerAgent,
                        timeoutMs = timeoutMs,
                        parentStepIndex = parentStepIndex,
                        callback = callback,
                        toolExecutionCallback = toolExecutionCallback,
                        enrichPrompt = enrichPrompt
                    )
                }
            }

            val entries = results.mapIndexed { index, result ->
                val agent = action.agents.getOrNull(index)
                // 优先使用 SubAgent 自身聚合的结构化 output（aggregateStructuredOutput 已把工具字段提升到顶层），
                // 仅在 output 为空时才 fallback 到 OutputExtractor 从 summary 文本里猜测。
                // 与 DAGExecutor / DataflowDAGExecutor 保持一致。
                val output = if (result.output.isNotEmpty()) {
                    result.output
                } else {
                    OutputExtractor.extract(result.summary, gson)
                }
                AgentResultEntry(
                    agentId = agent?.id,
                    skillId = agent?.skillId ?: "",
                    summary = result.summary,
                    output = output,
                    metadata = mapOf(
                        "success" to result.success,
                        "tokensUsed" to result.tokensUsed,
                        "stepCount" to result.steps.size
                    ),
                    status = if (result.success) ResultStatus.SUCCESS else ResultStatus.FAILED
                )
            }

            HandlerResult(
                response = AgentResponse(
                    success = entries.any { it.status == ResultStatus.SUCCESS },
                    results = entries
                ),
                rawSubAgentResults = results
            )
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.e(TAG, "SpawnParallel 执行异常", e)
            HandlerResult(
                AgentResponse(
                    success = false,
                    results = emptyList(),
                    error = "并行执行异常: ${e.message}"
                )
            )
        }
    }
}
