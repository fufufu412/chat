package com.example.chat.core.agent.gateway

import com.example.chat.core.agent.model.config.AgentConfig
import com.example.chat.core.agent.gateway.handler.HandlerResult
import com.example.chat.core.agent.model.AgentCallback
import com.example.chat.core.agent.model.subagent.SubAgentResult
import com.example.chat.core.agent.protocol.AgentProtocol
import com.example.chat.core.agent.protocol.AgentRequest
import com.example.chat.core.agent.protocol.AgentResponse
import com.example.chat.core.agent.protocol.AgentResultEntry
import com.example.chat.core.agent.protocol.ProtocolRegistry
import com.example.chat.core.agent.protocol.RequestAction
import com.example.chat.core.agent.protocol.ResultStatus
import com.example.chat.core.response.ResponseGenerator

/**
 * Gateway 处理结果
 */
sealed class GatewayResult {
    /** 成功处理 */
    data class Success(
        val request: AgentRequest,
        val response: AgentResponse,
        val formattedObservation: String,
        val rawSubAgentResults: List<SubAgentResult> = emptyList()
    ) : GatewayResult()

    /** 协议解析失败 */
    data class ParseError(val message: String) : GatewayResult()

    /** Schema 验证失败 */
    data class ValidationError(val errors: List<String>) : GatewayResult()
}

/**
 * Agent 网关入口
 *
 * 处理流程：协议自动检测 → Schema 验证 → Handler 路由 → 响应格式化
 *
 * Phase 1：纯重构，行为不变。OrchestratorAgent 调用 gateway.process() 替代原有 action 分发逻辑。
 */
class AgentGateway(
    private val validator: RequestValidator,
    private val router: ActionRouter,
    private val responseFormatter: ResponseFormatter,
    private val observer: GatewayObserver = LogGatewayObserver()
) {

    /**
     * 网关主入口：接收 LLM 原始输出，返回格式化后的结果
     *
     * @param llmOutput LLM 原始输出文本
     * @param sessionId 会话 ID
     * @param maxStepsPerAgent 子代理最大步数（由 AgentConfig 决定）
     * @param timeoutMs 子代理超时时间
     * @param parentStepIndex 当前编排器步骤索引
     * @param callback 回调接口
     * @param toolExecutionCallback 工具执行回调（灵动岛等）
     * @param enrichPrompt 可选的 prompt 增强函数
     */
    suspend fun process(
        llmOutput: String,
        sessionId: String,
        maxStepsPerAgent: Int = AgentConfig.DEFAULT_SUB_AGENT_MAX_STEPS,
        timeoutMs: Long = 180_000,
        parentStepIndex: Int = 0,
        callback: AgentCallback? = null,
        toolExecutionCallback: ResponseGenerator.ToolExecutionCallback? = null,
        enrichPrompt: (suspend (String) -> String)? = null,
        messageId: String? = null
    ): GatewayResult {
        // 1. 协议自动检测 + 解码
        val detected = ProtocolRegistry.autoDetect(llmOutput) ?: return fallbackParse(llmOutput)

        val (protocol, request) = detected
        observer.onRequestReceived(llmOutput.length, protocol.version)

        // 2. Schema 验证
        val validation = validator.validate(request)
        observer.onValidationResult(validation)
        if (!validation.isValid) {
            return GatewayResult.ValidationError(validation.errors)
        }

        // 3. 路由到 Handler 执行
        val actionType = request.action::class.simpleName ?: "Unknown"
        observer.onHandlerStart(actionType)

        val startTime = System.currentTimeMillis()
        val handlerResult = router.route(
            request = request,
            sessionId = sessionId,
            maxStepsPerAgent = maxStepsPerAgent,
            timeoutMs = timeoutMs,
            parentStepIndex = parentStepIndex,
            callback = callback,
            toolExecutionCallback = toolExecutionCallback,
            enrichPrompt = enrichPrompt,
            messageId = messageId
        )
        val durationMs = System.currentTimeMillis() - startTime

        observer.onHandlerComplete(actionType, handlerResult.response, durationMs)

        // 4. 格式化响应
        val formatted = responseFormatter.format(handlerResult.response, protocol)

        return GatewayResult.Success(
            request = request,
            response = handlerResult.response,
            formattedObservation = formatted,
            rawSubAgentResults = handlerResult.rawSubAgentResults
        )
    }

    /**
     * 预解析入口：接收已解析的 AgentRequest，跳过协议检测步骤
     *
     * 适用场景：OrchestratorAgent 已通过 Planner 解析了 LLM 输出，
     * 需要直接将 AgentAction → AgentRequest 传入 Gateway 执行验证 + 路由。
     *
     * Phase 2 时，当 LLM 输出格式迁移到 tool-call 模式，
     * 可以切换到 process() 方法使用 ProtocolRegistry 自动检测。
     */
    suspend fun processRequest(
        request: AgentRequest,
        sessionId: String,
        maxStepsPerAgent: Int = AgentConfig.DEFAULT_SUB_AGENT_MAX_STEPS,
        timeoutMs: Long = 180_000,
        parentStepIndex: Int = 0,
        callback: AgentCallback? = null,
        toolExecutionCallback: ResponseGenerator.ToolExecutionCallback? = null,
        enrichPrompt: (suspend (String) -> String)? = null,
        messageId: String? = null
    ): GatewayResult {
        observer.onRequestReceived(0, request.protocolVersion)

        // 1. Schema 验证
        val validation = validator.validate(request)
        observer.onValidationResult(validation)
        if (!validation.isValid) {
            return GatewayResult.ValidationError(validation.errors)
        }

        // 2. 路由到 Handler 执行
        val actionType = request.action::class.simpleName ?: "Unknown"
        observer.onHandlerStart(actionType)

        val startTime = System.currentTimeMillis()
        val handlerResult = router.route(
            request = request,
            sessionId = sessionId,
            maxStepsPerAgent = maxStepsPerAgent,
            timeoutMs = timeoutMs,
            parentStepIndex = parentStepIndex,
            callback = callback,
            toolExecutionCallback = toolExecutionCallback,
            enrichPrompt = enrichPrompt,
            messageId = messageId
        )
        val durationMs = System.currentTimeMillis() - startTime

        observer.onHandlerComplete(actionType, handlerResult.response, durationMs)

        // 3. 格式化响应（使用当前协议）
        val protocol = ProtocolRegistry.get(request.protocolVersion) ?: ProtocolRegistry.current()
        val formatted = responseFormatter.format(handlerResult.response, protocol)

        return GatewayResult.Success(
            request = request,
            response = handlerResult.response,
            formattedObservation = formatted,
            rawSubAgentResults = handlerResult.rawSubAgentResults
        )
    }

    /**
     * Fallback：当所有协议都无法解析时，
     * 如果 LLM 输出看起来像直接回答（无格式标记），包装为 Finish
     */
    private fun fallbackParse(llmOutput: String): GatewayResult {
        val trimmed = llmOutput.trim()
        if (trimmed.length > 10 && !trimmed.contains("## Thought") && !trimmed.contains("## Action")) {
            observer.onError("parse", "Fallback: 将无格式输出包装为 Finish")

            val request = AgentRequest(
                protocolVersion = "fallback",
                thought = null,
                confidence = null,
                action = RequestAction.Finish(answer = trimmed)
            )
            val response = AgentResponse(
                success = true,
                results = listOf(
                    AgentResultEntry(
                        agentId = null,
                        skillId = "",
                        summary = trimmed,
                        status = ResultStatus.SUCCESS
                    )
                )
            )

            return GatewayResult.Success(
                request = request,
                response = response,
                formattedObservation = trimmed
            )
        }

        return GatewayResult.ParseError("LLM 输出无法解析为任何已知协议格式")
    }
}
