package com.example.chat.core.agent.gateway

import com.example.chat.core.agent.model.AgentCallback
import com.example.chat.core.agent.model.config.AgentConfig
import com.example.chat.core.agent.gateway.handler.AskUserHandler
import com.example.chat.core.agent.gateway.handler.FinishHandler
import com.example.chat.core.agent.gateway.handler.HandlerResult
import com.example.chat.core.agent.gateway.handler.SpawnAgentHandler
import com.example.chat.core.agent.gateway.handler.SpawnParallelHandler
import com.example.chat.core.agent.protocol.AgentRequest
import com.example.chat.core.agent.protocol.AgentResponse
import com.example.chat.core.agent.protocol.RequestAction
import com.example.chat.core.response.ResponseGenerator

/**
 * 动作路由器：按 RequestAction 类型分发到对应 Handler
 */
class ActionRouter(
    private val spawnAgentHandler: SpawnAgentHandler,
    private val spawnParallelHandler: SpawnParallelHandler,
    private val finishHandler: FinishHandler,
    private val askUserHandler: AskUserHandler
) {

    /**
     * 路由请求到对应 Handler
     *
     * @param request 统一请求体
     * @param sessionId 会话 ID
     * @param maxStepsPerAgent 每个子代理最大步数
     * @param timeoutMs 子代理超时时间
     * @param parentStepIndex 父步骤索引
     * @param callback 回调接口
     * @param toolExecutionCallback 工具执行回调（灵动岛等）
     * @param enrichPrompt 可选的 prompt 增强函数
     * @param messageId 消息 ID，用于关联日志
     */
    suspend fun route(
        request: AgentRequest,
        sessionId: String,
        maxStepsPerAgent: Int = AgentConfig.DEFAULT_SUB_AGENT_MAX_STEPS,
        timeoutMs: Long = 180_000,
        parentStepIndex: Int = 0,
        callback: AgentCallback? = null,
        toolExecutionCallback: ResponseGenerator.ToolExecutionCallback? = null,
        enrichPrompt: (suspend (String) -> String)? = null,
        messageId: String? = null
    ): HandlerResult {
        return when (val action = request.action) {
            is RequestAction.SpawnAgent -> spawnAgentHandler.handle(
                action = action,
                sessionId = sessionId,
                maxSteps = maxStepsPerAgent,
                timeoutMs = timeoutMs,
                parentStepIndex = parentStepIndex,
                callback = callback,
                toolExecutionCallback = toolExecutionCallback,
                enrichPrompt = enrichPrompt,
                messageId = messageId
            )
            is RequestAction.SpawnParallel -> spawnParallelHandler.handle(
                action = action,
                sessionId = sessionId,
                maxStepsPerAgent = maxStepsPerAgent,
                timeoutMs = timeoutMs,
                parentStepIndex = parentStepIndex,
                callback = callback,
                toolExecutionCallback = toolExecutionCallback,
                enrichPrompt = enrichPrompt
            )
            is RequestAction.Finish -> HandlerResult(finishHandler.handle(action))
            is RequestAction.AskUser -> HandlerResult(askUserHandler.handle(action, sessionId))
        }
    }
}
