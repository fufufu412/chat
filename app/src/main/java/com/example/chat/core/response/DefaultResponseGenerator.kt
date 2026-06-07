package com.example.chat.core.response

import com.example.chat.core.protocol.ToolDefinition
import com.example.chat.infra.logging.ChatLogger
import com.example.chat.infra.storage.PreferencesStorage
import com.example.chat.infra.storage.SecureStorage
import com.google.gson.Gson
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Response generator interface
 *
 * 简化后仅保留：
 * - ToolExecutionCallback（被 Agent/ChatCoordinator/UI 广泛引用）
 * - saveHttpLog（日志记录）
 */
interface ResponseGenerator {

    interface ToolExecutionCallback {
        fun onToolStart(toolName: String, arguments: String, serverId: String? = null)
        fun onToolResult(toolName: String, result: String, isError: Boolean, serverId: String? = null, invokeResult: com.example.chat.core.protocol.InvokeResult? = null)

        /** MCP App 工具执行成功后立即回调，供 UI 层即时渲染 WebView */
        fun onMcpAppReady(mcpAppUri: String, serverId: String?, serverName: String?) {}

        /** 图片生成完成后立即回调，供 UI 层即时显示图片消息 */
        fun onImageGenerated(imagePath: String) {}

        /** 文件创建完成后立即回调，供 UI 层即时显示文件卡片 */
        fun onFileCreated(filePath: String, fileName: String, fileType: String, fileSize: Long) {}

        /** 子 Agent 内部工具事件，携带 agent 身份，供灵动岛更新对应卡片的当前工具 */
        fun onSubAgentToolEvent(sessionId: String, agentId: String, toolName: String, isResult: Boolean, isError: Boolean) {}

        /** 单个子 Agent 执行完成，供灵动岛实时更新对应卡片（无需等待所有并行 agent 结束） */
        fun onSubAgentComplete(sessionId: String, agentId: String, success: Boolean, summary: String) {}
    }

    suspend fun saveHttpLog(
        messageId: String,
        requestUrl: String,
        requestMethod: String,
        responseStatusCode: Int,
        intentType: Any?,
        modelUsed: String,
        processingTimeMs: Long,
        tokensUsed: Int,
        toolCallSummary: String?,
        responseSummary: String?,
        roundType: String = "INITIAL_CALL",
        roundIndex: Int = 0,
        toolCalls: List<ResponseToolCall>? = null,
        requestBody: String? = null,
        responseBody: String? = null,
        requestBodyHash: String? = null,
        responseBodyHash: String? = null
    )
}

/**
 * DefaultResponseGenerator - 简化后的响应生成器
 * 仅负责日志记录，策略路由已移除
 */
@Singleton
class DefaultResponseGenerator @Inject constructor(
    private val context: android.content.Context,
    private val gson: Gson,
    private val secureStorage: SecureStorage,
    private val preferencesStorage: PreferencesStorage,
    private val chatLogger: ChatLogger,
    private val toolExecutionHandler: ToolExecutionHandler
) : ResponseGenerator {

    override suspend fun saveHttpLog(
        messageId: String,
        requestUrl: String,
        requestMethod: String,
        responseStatusCode: Int,
        intentType: Any?,
        modelUsed: String,
        processingTimeMs: Long,
        tokensUsed: Int,
        toolCallSummary: String?,
        responseSummary: String?,
        roundType: String,
        roundIndex: Int,
        toolCalls: List<ResponseToolCall>?,
        requestBody: String?,
        responseBody: String?,
        requestBodyHash: String?,
        responseBodyHash: String?
    ) {
        chatLogger.saveCompleteLog(
            messageId = messageId,
            requestUrl = requestUrl,
            requestMethod = requestMethod,
            requestBody = requestBody,
            responseStatusCode = responseStatusCode,
            responseBody = responseBody,
            intentType = intentType,
            modelUsed = modelUsed,
            processingTimeMs = processingTimeMs,
            tokensUsed = tokensUsed,
            toolCalls = toolCalls,
            responseSummary = responseSummary,
            roundType = roundType,
            roundIndex = roundIndex
        )
    }
}
