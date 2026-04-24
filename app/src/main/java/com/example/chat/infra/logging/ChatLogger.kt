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

    // 当前活跃的消息ID
    private var currentMessageId: String? = null
    private var currentRequestBody: String? = null
    private var currentRequestHeaders: Map<String, Any>? = null
    private var currentToolCalls: MutableList<ResponseToolCall> = mutableListOf()
    private var currentIntentType: String = ""
    private var currentModelUsed: String = ""
    private var requestStartTime: Long = 0

    /**
     * 设置当前消息ID，开始新的日志记录
     */
    fun setCurrentMessageId(messageId: String) {
        currentMessageId = messageId
        currentToolCalls.clear()
        currentIntentType = ""
        currentModelUsed = ""
        currentRequestBody = null
        currentRequestHeaders = null
        requestStartTime = System.currentTimeMillis()
        Log.d(TAG, "Started logging for message: $messageId")
    }

    /**
     * 记录意图识别结果
     */
    fun logIntent(userInput: String, intentResult: IntentResult) {
        currentIntentType = intentResult.intent.name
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
        currentRequestBody = body
        currentRequestHeaders = headers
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
        val processingTime = System.currentTimeMillis() - requestStartTime
        currentModelUsed = modelUsed

        scope.launch {
            try {
                val logEntity = MessageLogEntity(
                    id = UUID.randomUUID().toString(),
                    messageId = currentMessageId ?: "",
                    timestamp = System.currentTimeMillis(),
                    roundIndex = 0,
                    requestUrl = "",
                    requestMethod = "POST",
                    toolCallSummary = null,
                    responseStatusCode = statusCode,
                    responseSummary = body.take(200),
                    intentType = currentIntentType,
                    modelUsed = modelUsed,
                    processingTimeMs = processingTime,
                    tokensUsed = tokensUsed,
                    toolCallsJson = if (currentToolCalls.isNotEmpty()) gson.toJson(currentToolCalls) else null,
                    requestBody = currentRequestBody,
                    responseBody = body.take(5000),
                    requestBodyHash = null,
                    responseBodyHash = null
                )
                database.messageLogDao().insertLog(logEntity)
                Log.d(TAG, "Log saved to database for message: $currentMessageId")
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
        currentToolCalls.add(toolCall)
        Log.d(TAG, "Tool call logged: ${toolCall.name}")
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
}