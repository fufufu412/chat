package com.example.chat.infra.logging

import android.util.Log
import com.example.chat.core.intent.IntentType
import com.example.chat.core.response.ResponseToolCall
import com.example.chat.infra.storage.ChatDatabase
import com.example.chat.infra.storage.MessageLogEntity
import com.google.gson.Gson
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton

/**
 * ChatLogger - 简化版日志系统
 * 
 * 设计原则：
 * 1. 每次对话调用直接创建完整的日志记录
 * 2. 不使用ThreadLocal，避免上下文丢失问题
 * 3. 确保requestBody和responseBody都能正确保存和显示
 */
@Singleton
class ChatLogger @Inject constructor(
    private val database: ChatDatabase
) {
    private val gson = Gson()
    private val scope = CoroutineScope(Dispatchers.IO + SupervisorJob())

    companion object {
        private const val TAG = "ChatLogger"
    }

    /**
     * 保存完整的HTTP请求日志
     * 这是主要的日志保存方法，一次性保存所有信息
     */
    fun saveCompleteLog(
        messageId: String,
        requestUrl: String,
        requestMethod: String,
        requestBody: String?,
        responseStatusCode: Int,
        responseBody: String?,
        intentType: IntentType,
        modelUsed: String,
        processingTimeMs: Long,
        tokensUsed: Int,
        toolCalls: List<ResponseToolCall>? = null,
        responseSummary: String? = null,
        roundIndex: Int = 0
    ) {
        scope.launch {
            try {
                val toolCallSummary = toolCalls?.joinToString(", ") { it.name }
                val toolCallsJson = toolCalls?.let { gson.toJson(it) }
                
                // 计算摘要（如果未提供）
                val finalResponseSummary = responseSummary ?: run {
                    when {
                        responseBody.isNullOrBlank() -> null
                        else -> responseBody.take(200)
                    }
                }

                val logEntity = MessageLogEntity(
                    id = UUID.randomUUID().toString(),
                    messageId = messageId,
                    timestamp = System.currentTimeMillis(),
                    roundIndex = roundIndex,
                    requestUrl = requestUrl,
                    requestMethod = requestMethod,
                    requestBody = requestBody,
                    responseBody = responseBody,
                    toolCallsJson = toolCallsJson,
                    toolCallSummary = toolCallSummary,
                    responseStatusCode = responseStatusCode,
                    responseSummary = finalResponseSummary,
                    intentType = intentType.name,
                    modelUsed = modelUsed,
                    processingTimeMs = processingTimeMs,
                    tokensUsed = tokensUsed,
                    requestBodyHash = requestBody?.let { computeHash(it) },
                    responseBodyHash = responseBody?.let { computeHash(it) }
                )

                database.messageLogDao().insertLog(logEntity)
                Log.d(TAG, "✅ Log saved: messageId=$messageId, round=$roundIndex, status=$responseStatusCode")
                Log.d(TAG, "   Request body size: ${requestBody?.length ?: 0} bytes")
                Log.d(TAG, "   Response body size: ${responseBody?.length ?: 0} bytes")
            } catch (e: Exception) {
                Log.e(TAG, "❌ Failed to save log: ${e.message}", e)
            }
        }
    }

    /**
     * 保存多轮对话的日志（带工具调用）
     * 用于MCP工具调用场景，保存每一轮的交互
     */
    fun saveMultiRoundLog(
        messageId: String,
        requestUrl: String,
        requestMethod: String,
        requestBody: String?,
        responseStatusCode: Int,
        responseBody: String?,
        intentType: IntentType,
        modelUsed: String,
        processingTimeMs: Long,
        tokensUsed: Int,
        toolCalls: List<ResponseToolCall>? = null,
        responseSummary: String? = null,
        roundIndex: Int,
        previousLogId: String? = null
    ) {
        saveCompleteLog(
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
            roundIndex = roundIndex
        )
    }

    /**
     * 获取指定消息的所有日志
     */
    suspend fun getLogsForMessage(messageId: String): List<MessageLogEntity> {
        return database.messageLogDao().getLogsByMessage(messageId)
    }

    /**
     * 获取最近的日志
     */
    suspend fun getRecentLogs(): List<MessageLogEntity> {
        return database.messageLogDao().getRecentLogs()
    }

    /**
     * 删除指定消息的日志
     */
    suspend fun deleteLogsForMessage(messageId: String) {
        database.messageLogDao().deleteLogsByMessage(messageId)
    }

    /**
     * 删除所有日志
     */
    suspend fun deleteAllLogs() {
        database.messageLogDao().deleteAllLogs()
    }

    /**
     * 获取日志总数
     */
    suspend fun getLogCount(): Int {
        return database.messageLogDao().getLogCount()
    }

    /**
     * 计算字符串的简单哈希（用于完整性校验）
     */
    private fun computeHash(input: String): String {
        return try {
            val bytes = input.toByteArray(Charsets.UTF_8)
            val digest = java.security.MessageDigest.getInstance("SHA-256")
            val hashBytes = digest.digest(bytes)
            hashBytes.take(8).joinToString("") { "%02x".format(it) }
        } catch (e: Exception) {
            input.hashCode().toString().take(16)
        }
    }

    /**
     * 格式化JSON字符串以便显示
     */
    fun formatJsonForDisplay(json: String?): String {
        if (json.isNullOrBlank()) return "No data available"
        
        return try {
            val parsed = com.google.gson.JsonParser.parseString(json)
            com.google.gson.GsonBuilder().setPrettyPrinting().create().toJson(parsed)
        } catch (e: Exception) {
            json
        }
    }
}
