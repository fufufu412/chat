package com.example.chat.core.chat

import com.example.chat.core.agent.model.AttachedFileInfo
import com.example.chat.core.response.Response
import com.example.chat.core.response.ResponseGenerator
import com.example.chat.core.role.BotRole
import com.example.chat.ui.chat.ChatUiMessage
import com.example.chat.ui.chat.QuotedMessage
import kotlinx.coroutines.flow.SharedFlow

/**
 * 聊天协调器接口
 * 职责：协调各 Manager，处理消息发送完整流程
 */
interface ChatCoordinator {
    /**
     * 处理用户消息的完整流程
     * 包括：意图识别、情绪分析、响应生成、工具调用
     *
     * @param skipExtraProcessing 是否跳过额外处理（情感分析、知识图谱检索/存储、日志保存）
     *                             用于悬浮窗快速对话场景，提升响应速度
     * @param saveLog 是否保存日志到数据库
     */
    suspend fun processUserMessage(
        text: String,
        imageUris: List<String> = emptyList(),
        attachedFiles: List<AttachedFileInfo> = emptyList(),
        quotedMessage: QuotedMessage? = null,
        sessionId: String,
        toolExecutionCallback: ResponseGenerator.ToolExecutionCallback? = null,
        skipExtraProcessing: Boolean = false,
        saveLog: Boolean = true
    ): Result<Response>

    /**
     * 处理 AI 主动发起的消息（如行程提醒、定时任务等）
     * 与用户消息不同，AI 主动消息：
     * - 不需要意图识别（已明确是提醒/任务类型）
     * - 不需要情绪分析（AI 主动发起，非响应用户）
     * - 使用专门的 prompt 模板
     *
     * @param role 发起消息的角色
     * @param promptKey prompt 模板 key（如 PromptRuntime.SCHEDULER_AI_REMINDER）
     * @param templateVariables 模板变量
     * @param sessionId 会话 ID
     * @param toolExecutionCallback 工具执行回调（可选）
     * @return 生成结果
     */
    suspend fun processProactiveMessage(
        role: BotRole,
        promptKey: String,
        templateVariables: Map<String, Any>,
        sessionId: String,
        toolExecutionCallback: ResponseGenerator.ToolExecutionCallback? = null
    ): Result<Response>

    /**
     * 处理 Bot 响应
     * 包括：消息分割、持久化、TTS、表情包自动发送
     */
    suspend fun processBotResponse(
        response: Response,
        sessionId: String,
        messageId: String
    ): Result<List<ChatUiMessage>>

    /**
     * Orchestrator 实时 token 推送：planner / executor 每步累加 token 时回调
     * UI 层订阅此 Flow 即可在顶栏实时刷新 token 占比。
     */
    val tokenTicks: SharedFlow<OrchestratorTokenTick>
}