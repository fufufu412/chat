package com.example.chat.infra.logging

import android.content.Context
import android.util.Log
import com.example.chat.core.intent.IntentResult
import com.example.chat.core.intent.IntentType
import com.example.chat.core.response.ResponseToolCall
import com.example.chat.infra.storage.ChatDatabase
import com.example.chat.infra.storage.MessageLogEntity
import com.google.gson.Gson
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton

/**
 * ChatLogger - 基于数据库的日志系统
 * 记录每次对话的请求、响应、意图和工具调用
 *
 * 使用 ThreadLocal 存储消息上下文，确保多线程安全
 */
@Singleton
class ChatLogger @Inject constructor(
    @ApplicationContext private val context: Context,
    private val database: ChatDatabase
) {
    private val gson = Gson()
    private val scope = CoroutineScope(Dispatchers.IO + SupervisorJob())

    companion object {
        private const val TAG = "ChatLogger"
    }

    /**
     * 消息上下文 - 使用 ThreadLocal 存储，确保线程安全
     */
    private data class MessageContext(
        val messageId: String,
        var requestBody: String? = null,
        var requestHeaders: Map<String, Any>? = null,
        val toolCalls: MutableList<ResponseToolCall> = mutableListOf(),
        var intentType: String = "",
        var modelUsed: String = "",
        val requestStartTime: Long = System.currentTimeMillis()
    )

    private val messageContext = ThreadLocal<MessageContext>()

    /**
     * 设置当前消息ID，开始新的日志记录
     */
    fun setCurrentMessageId(messageId: String) {
        messageContext.set(MessageContext(messageId))
        Log.d(TAG, "Started logging for message: $messageId")
    }

    /**
     * 记录意图识别结果
     */
    fun logIntent(userInput: String, intentResult: IntentResult) {
        messageContext.get()?.intentType = intentResult.intent.name
        Log.d(TAG, "Intent logged: ${intentResult.intent}, confidence: ${intentResult.confidence}")
    }

    /**
     * 记录对话上下文
     */
    fun logConversationContext(
        sessionId: String,
        messages: List<com.example.chat.ui.chat.ChatUiMessage>,
        intent: IntentType,
        botEmotionState: String,
        userEmotionState: String
    ) {
        Log.d(TAG, "Context logged - sessionId: $sessionId, intent: $intent")
    }

    /**
     * 记录 LLM 响应
     */
    fun logLLMResponse(responseText: String, hasToolCalls: Boolean, toolCallsCount: Int) {
        Log.d(TAG, "LLM Response logged - text length: ${responseText.length}, hasToolCalls: $hasToolCalls, count: $toolCallsCount")
    }

    /**
     * 记录请求发送
     */
    fun logRequest(url: String, method: String, headers: Map<String, Any>, body: String) {
        messageContext.get()?.let { ctx ->
            ctx.requestBody = body
            ctx.requestHeaders = headers
        }
        Log.d(TAG, "Request logged: $method $url")
    }

    /**
     * 记录响应接收
     */
    fun logResponse(
        statusCode: Int,
        headers: Map<String, Any>,
        body: String,
        modelUsed: String,
        tokensUsed: Int
    ) {
        val ctx = messageContext.get() ?: return
        val processingTime = System.currentTimeMillis() - ctx.requestStartTime
        ctx.modelUsed = modelUsed

        scope.launch {
            try {
                val logEntity = MessageLogEntity(
                    id = UUID.randomUUID().toString(),
                    messageId = ctx.messageId,
                    timestamp = System.currentTimeMillis(),
                    roundIndex = 0,
                    requestUrl = "",
                    requestMethod = "POST",
                    toolCallSummary = null,
                    responseStatusCode = statusCode,
                    responseSummary = body.take(200),
                    intentType = ctx.intentType,
                    modelUsed = modelUsed,
                    processingTimeMs = processingTime,
                    tokensUsed = tokensUsed,
                    toolCallsJson = if (ctx.toolCalls.isNotEmpty()) gson.toJson(ctx.toolCalls) else null,
                    requestBody = ctx.requestBody,
                    responseBody = body.take(5000),
                    requestBodyHash = null,
                    responseBodyHash = null
                )
                database.messageLogDao().insertLog(logEntity)
                Log.d(TAG, "Log saved to database for message: ${ctx.messageId}")
            } catch (e: Exception) {
                Log.e(TAG, "Failed to save log: ${e.message}", e)
            }
        }
    }

    /**
     * 记录工具调用开始
     */
    fun logToolCallStart(toolName: String, arguments: Map<String, Any?>) {
        Log.d(TAG, "Tool call start logged: $toolName")
    }

    /**
     * 记录工具调用结果
     */
    fun logToolCallResult(toolName: String, success: Boolean, result: String) {
        Log.d(TAG, "Tool call result logged: $toolName, success: $success")
    }

    /**
     * 记录批量工具调用完成
     */
    fun logToolCallsBatch(results: List<Pair<String, String>>) {
        Log.d(TAG, "Tool calls batch logged: ${results.size} calls")
    }

    /**
     * 记录工具调用
     */
    fun logToolCall(toolCall: ResponseToolCall) {
        messageContext.get()?.toolCalls?.add(toolCall)
        Log.d(TAG, "Tool call logged: ${toolCall.name}")
    }

    /**
     * 清除当前线程的消息上下文
     */
    fun clearCurrentContext() {
        messageContext.remove()
    }

    /**
     * 获取指定消息ID的日志
     */
    suspend fun getLogsForMessage(messageId: String): List<MessageLogEntity> {
        return database.messageLogDao().getLogsByMessage(messageId)
    }

    /**
     * 获取最近的所有日志
     */
    suspend fun getRecentLogs(): List<MessageLogEntity> {
        return database.messageLogDao().getRecentLogs()
    }

    /**
     * 清空指定消息的日志
     */
    suspend fun clearLogsForMessage(messageId: String) {
        database.messageLogDao().deleteLogsByMessage(messageId)
    }

    /**
     * 清空所有日志
     */
    suspend fun clearAllLogs() {
        database.messageLogDao().deleteAllLogs()
    }

    /**
     * 保存 HTTP 请求日志
     * 从 ResponseGenerator 迁移过来，遵循单一职责原则
     */
    suspend fun saveHttpLog(
        messageId: String,
        requestUrl: String,
        requestMethod: String,
        responseStatusCode: Int,
        intentType: com.example.chat.core.intent.IntentType,
        modelUsed: String,
        processingTimeMs: Long,
        tokensUsed: Int,
        toolCallSummary: String?,
        responseSummary: String?,
        roundIndex: Int,
        toolCalls: List<ResponseToolCall>?,
        requestBody: String?,
        responseBody: String?,
        requestBodyHash: String?,
        responseBodyHash: String?
    ) {
        try {
            val logEntity = MessageLogEntity(
                id = UUID.randomUUID().toString(),
                messageId = messageId,
                timestamp = System.currentTimeMillis(),
                roundIndex = roundIndex,
                requestUrl = requestUrl,
                requestMethod = requestMethod,
                toolCallSummary = toolCallSummary,
                responseStatusCode = responseStatusCode,
                responseSummary = responseSummary,
                intentType = intentType.name,
                modelUsed = modelUsed,
                processingTimeMs = processingTimeMs,
                tokensUsed = tokensUsed,
                toolCallsJson = toolCalls?.let { gson.toJson(it) },
                requestBody = requestBody,
                responseBody = responseBody,
                requestBodyHash = requestBodyHash,
                responseBodyHash = responseBodyHash
            )
            Log.d(TAG, "========== Saving HTTP Log ==========")
            Log.d(TAG, "MessageId: $messageId, Round: $roundIndex")
            Log.d(TAG, "URL: $requestUrl, Status: $responseStatusCode")
            Log.d(TAG, "Model: $modelUsed, Tokens: $tokensUsed")
            Log.d(TAG, "Tools: $toolCallSummary")
            database.messageLogDao().insertLog(logEntity)
            Log.d(TAG, "HTTP Log saved successfully!")
        } catch (e: Exception) {
            Log.e(TAG, "Failed to save HTTP log: ${e.message}", e)
        }
    }
}