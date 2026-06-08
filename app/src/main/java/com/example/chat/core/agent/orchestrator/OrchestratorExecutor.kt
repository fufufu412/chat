package com.example.chat.core.agent.orchestrator

import android.util.Log
import com.example.chat.core.agent.gateway.ActionRouter
import com.example.chat.core.agent.gateway.AgentGateway
import com.example.chat.core.agent.gateway.GatewayResult
import com.example.chat.core.agent.gateway.RequestValidator
import com.example.chat.core.agent.gateway.ResponseFormatter
import com.example.chat.core.agent.gateway.handler.AskUserHandler
import com.example.chat.core.agent.gateway.handler.DAGExecutor
import com.example.chat.core.agent.gateway.handler.DataflowDAGExecutor
import com.example.chat.core.agent.gateway.handler.FinishHandler
import com.example.chat.core.agent.gateway.handler.SpawnAgentHandler
import com.example.chat.core.agent.gateway.handler.SpawnParallelHandler
import com.example.chat.core.agent.model.AgentCallback
import com.example.chat.core.agent.model.AgentInput
import com.example.chat.core.agent.model.action.AgentAction
import com.example.chat.core.agent.model.action.toRequestAction
import com.example.chat.core.agent.model.config.AgentConfig
import com.example.chat.core.agent.protocol.AgentRequest
import com.example.chat.core.agent.protocol.RequestAction
import com.example.chat.core.agent.sub.statemachine.SubAgentTermination
import com.example.chat.core.agent.sub.SubAgentSpawner
import com.example.chat.core.response.ResponseGenerator
import com.example.chat.core.response.ResponseToolCall
import com.google.gson.Gson
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class OrchestratorExecutor @Inject constructor(
    private val spawner: SubAgentSpawner,
    private val gson: Gson
) {
    companion object {
        private const val TAG = "OrchestratorExecutor"
        private const val FAILURE_REPLAN_HINT = "子代理执行失败。Reviewer 应判断是否重试、重新规划或向用户解释明确原因。禁止无解释直接结束。"
    }

    data class ExecutionResult(
        val gatewayResult: GatewayResult?,
        val observation: String,
        val toolCalls: List<ResponseToolCall> = emptyList(),
        val tokensUsed: Int = 0,
        val success: Boolean = false,
        val executable: Boolean = true
    )

    /**
     * 根据传入的 config 创建 Gateway 实例
     *
     * 每次 execute() 调用时创建，确保使用调用方传入的配置
     * （而非硬编码默认值）。Gateway 及其 Handler 均为无状态轻量对象，
     * 创建开销可忽略。
     */
    private fun createGateway(config: AgentConfig): AgentGateway {
        val dagExecutor = DAGExecutor(spawner, gson, config)
        val dataflowDAGExecutor = DataflowDAGExecutor(spawner, gson, config)
        val spawnAgentHandler = SpawnAgentHandler(spawner, config)
        val spawnParallelHandler = SpawnParallelHandler(spawner, dagExecutor, dataflowDAGExecutor, gson, config)
        val finishHandler = FinishHandler()
        val askUserHandler = AskUserHandler()
        val router = ActionRouter(spawnAgentHandler, spawnParallelHandler, finishHandler, askUserHandler)
        return AgentGateway(RequestValidator(), router, ResponseFormatter())
    }

    suspend fun execute(
        action: AgentAction,
        thought: String,
        confidence: Float?,
        protocolVersion: String,
        input: AgentInput,
        config: AgentConfig,
        stepIndex: Int,
        stepId: String?,
        continuationManager: ContinuationManager,
        agentCallback: AgentCallback?,
        toolExecutionCallback: ResponseGenerator.ToolExecutionCallback?,
        messageId: String? = null
    ): ExecutionResult {
        val requestAction = action.toRequestAction()
            ?: return ExecutionResult(
                gatewayResult = null,
                observation = "错误: 不支持的动作类型 ${action::class.simpleName}",
                executable = false
            )

        Log.d(TAG, "execute.start step=$stepIndex action=${action::class.simpleName} request=${requestAction::class.simpleName} session=${input.sessionId}")

        val request = AgentRequest(
            protocolVersion = protocolVersion,
            thought = thought,
            confidence = confidence,
            action = requestAction
        )

        val enrichPrompt: suspend (String) -> String = { prompt ->
            if (requestAction is RequestAction.SpawnAgent) {
                continuationManager.enrichPrompt(prompt, stepId, action, input)
            } else {
                prompt
            }
        }

        val gatewayResult = createGateway(config).processRequest(
            request = request,
            sessionId = input.sessionId,
            maxStepsPerAgent = config.subAgentMaxSteps,
            timeoutMs = config.subAgentTimeoutMs,
            parentStepIndex = stepIndex,
            callback = agentCallback,
            toolExecutionCallback = toolExecutionCallback,
            enrichPrompt = enrichPrompt,
            messageId = messageId
        )

        Log.d(TAG, "execute.gateway result=${gatewayResult::class.simpleName}")
        return toExecutionResult(action, gatewayResult, continuationManager, stepId)
    }

    private fun toExecutionResult(
        action: AgentAction,
        gatewayResult: GatewayResult,
        continuationManager: ContinuationManager,
        stepId: String?
    ): ExecutionResult {
        return when (gatewayResult) {
            is GatewayResult.Success -> {
                continuationManager.updateCache(stepId, action, gatewayResult.rawSubAgentResults)
                val toolCalls = gatewayResult.rawSubAgentResults.flatMap { it.toolCalls }
                val tokensUsed = gatewayResult.rawSubAgentResults.sumOf { it.tokensUsed }

                // 使用 termination 精确判断
                val hasNeedsMoreSteps = gatewayResult.rawSubAgentResults.any {
                    it.termination == SubAgentTermination.NEEDS_MORE_STEPS
                }

                val observation = when {
                    hasNeedsMoreSteps ->
                        gatewayResult.formattedObservation + "\n\n[注意：子代理步数用尽但仍在推进中]"
                    !gatewayResult.response.success ->
                        gatewayResult.formattedObservation + "\n\n" + FAILURE_REPLAN_HINT
                    else ->
                        gatewayResult.formattedObservation
                }

                // success 判断也考虑 NEEDS_MORE_STEPS（视为部分成功，不触发 replan）
                val effectiveSuccess = gatewayResult.response.success ||
                    gatewayResult.rawSubAgentResults.all {
                        it.termination == SubAgentTermination.NEEDS_MORE_STEPS ||
                        it.termination == SubAgentTermination.SUCCEEDED ||
                        it.termination == null // 向后兼容
                    }

                Log.d(TAG, "execute.success responseSuccess=${gatewayResult.response.success} effectiveSuccess=$effectiveSuccess subAgents=${gatewayResult.rawSubAgentResults.size} tokens=$tokensUsed tools=${toolCalls.size}")
                ExecutionResult(
                    gatewayResult = gatewayResult,
                    observation = observation,
                    toolCalls = toolCalls,
                    tokensUsed = tokensUsed,
                    success = effectiveSuccess
                )
            }
            is GatewayResult.ValidationError -> {
                Log.w(TAG, "execute.validation_error errors=${gatewayResult.errors}")
                ExecutionResult(
                gatewayResult = gatewayResult, observation = "请求验证失败: ${gatewayResult.errors.joinToString("; ")}",
                success = false
                )
            }
            is GatewayResult.ParseError -> {
                Log.w(TAG, "execute.parse_error message=${gatewayResult.message}")
                ExecutionResult(
                gatewayResult = gatewayResult, observation = "协议解析失败: ${gatewayResult.message}",
                success = false
                )
            }
        }
    }
}

