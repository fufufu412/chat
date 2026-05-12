package com.example.chat.core.chat

import com.example.chat.core.response.Response
import com.example.chat.core.response.GenerationRequest
import com.example.chat.core.response.ResponseGenerator
import com.example.chat.ui.chat.ChatUiMessage
import com.example.chat.ui.chat.QuotedMessage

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
        quotedMessage: QuotedMessage? = null,
        sessionId: String,
        toolExecutionCallback: ResponseGenerator.ToolExecutionCallback? = null,
        skipExtraProcessing: Boolean = false,
        saveLog: Boolean = true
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
}