package com.example.chat.infra.logging

import android.util.Log
import com.example.chat.core.response.ResponseToolCall
import com.example.chat.infra.storage.ChatDatabase
import com.example.chat.infra.storage.MessageLogEntity
import com.google.gson.Gson
import com.google.gson.JsonParser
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
 * 4. 自动处理base64图片数据，避免浪费存储空间
 */
@Singleton
class ChatLogger @Inject constructor(
    private val database: ChatDatabase
) {
    private val gson = Gson()
    private val scope = CoroutineScope(Dispatchers.IO + SupervisorJob())

    companion object {
        private const val TAG = "ChatLogger"

        // Base64 图片检测正则
        private val BASE64_IMAGE_PATTERN = Regex(
            """data:image/(jpeg|jpg|png|gif|webp|bmp);base64,[A-Za-z0-9+/=]{100,}"""
        )

        // JSON 中的 base64 字段模式（常见的图片字段名）
        private val IMAGE_FIELD_NAMES = listOf(
            "image", "image_url", "image_data", "image_base64", "content",
            "b64_json", "base64", "data", "url"
        )

        // 最大保留的 base64 长度（用于显示前几个字符）
        private const val MAX_BASE64_PREVIEW = 50
    }

    /**
     * 保存完整的HTTP请求日志
     * 这是主要的日志保存方法，一次性保存所有信息
     *
     * @param timestamp 事件发生的绝对时间戳（毫秒），调用时确定，不在协程内部取值
     * @param callerTag 调用方标签，用于区分并行步骤来源
     */
    fun saveCompleteLog(
        messageId: String,
        requestUrl: String,
        requestMethod: String,
        requestBody: String?,
        responseStatusCode: Int,
        responseBody: String?,
        intentType: Any? = null,
        modelUsed: String,
        processingTimeMs: Long,
        tokensUsed: Int,
        toolCalls: List<ResponseToolCall>? = null,
        responseSummary: String? = null,
        roundType: String = "INITIAL_CALL",
        roundIndex: Int = 0,
        timestamp: Long = System.currentTimeMillis(),
        callerTag: String = ""
    ) {
        Log.d(TAG, "========== saveCompleteLog called ==========")
        Log.d(TAG, "messageId: $messageId")
        Log.d(TAG, "requestUrl: $requestUrl")
        Log.d(TAG, "intentType: ${intentType?.toString() ?: "null"}")
        Log.d(TAG, "modelUsed: $modelUsed")
        Log.d(TAG, "tokensUsed: $tokensUsed")
        Log.d(TAG, "processingTimeMs: $processingTimeMs")
        Log.d(TAG, "roundType: $roundType")
        Log.d(TAG, "roundIndex: $roundIndex")

        scope.launch {
            try {
                Log.d(TAG, "开始处理日志数据...")
                // 处理 requestBody 中的 base64 图片数据
                val processedRequestBody = processRequestBody(requestBody)
                Log.d(TAG, "processedRequestBody length: ${processedRequestBody?.length ?: 0}")

                // 处理 responseBody 中的 base64 图片数据
                val processedResponseBody = processResponseBody(responseBody)
                Log.d(TAG, "processedResponseBody length: ${processedResponseBody?.length ?: 0}")

                val toolCallSummary = toolCalls?.joinToString(", ") { it.name }
                val toolCallsJson = toolCalls?.let { gson.toJson(it) }

                // 计算摘要（如果未提供）
                val finalResponseSummary = responseSummary ?: run {
                    when {
                        processedResponseBody.isNullOrBlank() -> null
                        else -> processedResponseBody.take(200)
                    }
                }

                val logEntity = MessageLogEntity(
                    id = UUID.randomUUID().toString(),
                    messageId = messageId,
                    timestamp = timestamp,
                    roundIndex = roundIndex,
                    roundType = roundType,
                    requestUrl = requestUrl,
                    requestMethod = requestMethod,
                    requestBody = processedRequestBody,
                    responseBody = processedResponseBody,
                    toolCallsJson = toolCallsJson,
                    toolCallSummary = toolCallSummary,
                    responseStatusCode = responseStatusCode,
                    responseSummary = finalResponseSummary,
                    intentType = when (intentType) {
                        is Enum<*> -> intentType.name
                        is String -> intentType
                        else -> intentType?.toString() ?: "UNKNOWN"
                    },
                    modelUsed = modelUsed,
                    processingTimeMs = processingTimeMs,
                    tokensUsed = tokensUsed,
                    requestBodyHash = requestBody?.let { computeHash(it) },
                    responseBodyHash = responseBody?.let { computeHash(it) },
                    callerTag = callerTag
                )

                Log.d(TAG, "准备插入数据库...")
                database.messageLogDao().insertLog(logEntity)
                Log.d(TAG, "✅ Log saved: messageId=$messageId, round=$roundIndex, type=$roundType, status=$responseStatusCode")
                Log.d(TAG, "   Original request size: ${requestBody?.length ?: 0} bytes")
                Log.d(TAG, "   Processed request size: ${processedRequestBody?.length ?: 0} bytes")
                Log.d(TAG, "   Original response size: ${responseBody?.length ?: 0} bytes")
                Log.d(TAG, "   Processed response size: ${processedResponseBody?.length ?: 0} bytes")
            } catch (e: Exception) {
                Log.e(TAG, "❌ Failed to save log: ${e.message}", e)
            }
        }
    }

    /**
     * 处理请求体中的 base64 图片数据
     * 将 base64 替换为简洁的占位符格式
     */
    private fun processRequestBody(body: String?): String? {
        if (body.isNullOrBlank()) return null

        return try {
            // 尝试解析为 JSON
            val jsonElement = JsonParser.parseString(body)

            if (jsonElement.isJsonObject) {
                val jsonObject = jsonElement.asJsonObject
                processJsonObject(jsonObject)
                gson.toJson(jsonObject)
            } else if (jsonElement.isJsonArray) {
                val jsonArray = jsonElement.asJsonArray
                processJsonArray(jsonArray)
                gson.toJson(jsonArray)
            } else {
                // 非 JSON，直接处理字符串中的 base64
                processBase64InString(body)
            }
        } catch (e: Exception) {
            // JSON 解析失败，直接处理字符串中的 base64
            processBase64InString(body)
        }
    }

    /**
     * 处理响应体中的 base64 图片数据
     */
    private fun processResponseBody(body: String?): String? {
        if (body.isNullOrBlank()) return null

        return try {
            val jsonElement = JsonParser.parseString(body)

            if (jsonElement.isJsonObject) {
                val jsonObject = jsonElement.asJsonObject
                processJsonObject(jsonObject)
                gson.toJson(jsonObject)
            } else if (jsonElement.isJsonArray) {
                val jsonArray = jsonElement.asJsonArray
                processJsonArray(jsonArray)
                gson.toJson(jsonArray)
            } else {
                processBase64InString(body)
            }
        } catch (e: Exception) {
            processBase64InString(body)
        }
    }

    /**
     * 处理 JSON 对象中的 base64 数据
     */
    private fun processJsonObject(jsonObject: com.google.gson.JsonObject) {
        for (entry in jsonObject.entrySet()) {
            val key = entry.key
            val value = entry.value

            when {
                // 如果值是字符串且可能是 base64 图片
                value.isJsonPrimitive && value.asJsonPrimitive.isString -> {
                    val stringValue = value.asString

                    // 检查是否是图片字段名
                    if (IMAGE_FIELD_NAMES.any { key.contains(it, ignoreCase = true) }) {
                        if (isBase64Image(stringValue)) {
                            // 替换为简洁格式
                            jsonObject.addProperty(key, createImagePlaceholder(stringValue))
                        }
                    }
                }

                // 如果值是嵌套对象
                value.isJsonObject -> {
                    processJsonObject(value.asJsonObject)
                }

                // 如果值是数组
                value.isJsonArray -> {
                    processJsonArray(value.asJsonArray)
                }
            }
        }
    }

    /**
     * 处理 JSON 数组中的 base64 数据
     */
    private fun processJsonArray(jsonArray: com.google.gson.JsonArray) {
        for (i in 0 until jsonArray.size()) {
            val element = jsonArray[i]

            when {
                element.isJsonObject -> {
                    processJsonObject(element.asJsonObject)
                }
                element.isJsonArray -> {
                    processJsonArray(element.asJsonArray)
                }
                element.isJsonPrimitive && element.asJsonPrimitive.isString -> {
                    val stringValue = element.asString
                    if (isBase64Image(stringValue)) {
                        jsonArray.set(i, com.google.gson.JsonPrimitive(createImagePlaceholder(stringValue)))
                    }
                }
            }
        }
    }

    /**
     * 处理字符串中的 base64 数据（非 JSON 格式）
     */
    private fun processBase64InString(text: String): String {
        return BASE64_IMAGE_PATTERN.replace(text) { matchResult ->
            val fullMatch = matchResult.value
            createImagePlaceholder(fullMatch)
        }
    }

    /**
     * 判断字符串是否是 base64 图片数据
     */
    private fun isBase64Image(text: String): Boolean {
        // 检查是否以 data:image 开头
        if (text.startsWith("data:image/")) {
            return true
        }

        // 检查是否是纯 base64（长字符串，只包含 base64 字符）
        if (text.length > 1000 && text.matches(Regex("^[A-Za-z0-9+/=]+$"))) {
            return true
        }

        return false
    }

    /**
     * 创建图片占位符
     * 格式: [IMAGE: format=jpeg, size=123KB, preview=abc...]
     */
    private fun createImagePlaceholder(base64Data: String): String {
        // 提取图片格式
        val format = extractImageFormat(base64Data)

        // 计算原始大小
        val base64Length = if (base64Data.startsWith("data:image/")) {
            // 移除 data:image/jpeg;base64, 前缀后的长度
            val prefixEnd = base64Data.indexOf(",") + 1
            base64Data.length - prefixEnd
        } else {
            base64Data.length
        }

        // base64 编码后的数据大小约为原始数据的 4/3
        // 所以原始二进制大小约为 base64 长度的 3/4
        val estimatedBytes = (base64Length * 3 / 4).toLong()
        val sizeKB = estimatedBytes / 1024

        // 保留前几个字符作为预览
        val preview = if (base64Data.startsWith("data:image/")) {
            val prefixEnd = base64Data.indexOf(",") + 1
            if (base64Data.length > prefixEnd + MAX_BASE64_PREVIEW) {
                base64Data.substring(prefixEnd, prefixEnd + MAX_BASE64_PREVIEW) + "..."
            } else {
                base64Data.substring(prefixEnd)
            }
        } else {
            if (base64Data.length > MAX_BASE64_PREVIEW) {
                base64Data.substring(0, MAX_BASE64_PREVIEW) + "..."
            } else {
                base64Data
            }
        }

        return "[IMAGE: format=$format, size=${sizeKB}KB, preview=$preview]"
    }

    /**
     * 从 base64 数据中提取图片格式
     */
    private fun extractImageFormat(base64Data: String): String {
        if (base64Data.startsWith("data:image/")) {
            val formatEnd = base64Data.indexOf(";")
            if (formatEnd > 11) {
                return base64Data.substring(11, formatEnd)
            }
        }
        return "unknown"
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

    /**
     * 保存底层 LLM 调用日志（由 LLMCallLoggingInterceptor 调用）
     *
     * 这是一个简化的日志保存方法，专门用于记录底层 LLM 调用的完整请求和响应。
     * 如果提供了 messageId，则关联到该消息；否则使用独立的日志 ID。
     *
     * @param timestamp LLM 调用开始时间戳（毫秒），调用时确定，不在协程内部取值
     * @param roundIndex 该 LLM 调用在同一消息中的轮次序号
     */
    fun saveLLMCallLog(
        messageId: String?,
        callerTag: String,
        requestUrl: String,
        requestMethod: String,
        requestBody: String?,
        responseStatusCode: Int,
        responseBody: String?,
        modelUsed: String,
        processingTimeMs: Long,
        tokensUsed: Int,
        success: Boolean,
        errorMessage: String? = null,
        timestamp: Long = System.currentTimeMillis(),
        roundIndex: Int = 0,
        spanId: String? = null,
        parentSpanId: String? = null
    ) {
        scope.launch {
            try {
                // 处理请求体和响应体中的 base64 图片数据
                val processedRequestBody = processRequestBody(requestBody)
                val processedResponseBody = processResponseBody(responseBody)

                // 从 responseBody 中提取 tool_calls（LLM 决定调用的工具列表）
                // 这是 UI 工具调用 tab 的数据源——LLM 决定调用什么工具，参数是什么
                val toolCallSummary = extractToolCallSummary(processedResponseBody)
                val toolCallsJson = extractToolCallsJson(processedResponseBody)

                // 如果提供了 messageId，使用它；否则生成独立的日志 ID
                val finalMessageId = messageId ?: "llm_${timestamp}_${UUID.randomUUID().toString().take(8)}"
                // 当有 spanId 时，使用它作为主键（与 TraceLogConsumer 保持一致）
                val logId = spanId ?: if (messageId != null) {
                    // 关联到消息的日志，使用唯一 ID
                    UUID.randomUUID().toString()
                } else {
                    // 独立的 LLM 调用日志，ID 和 messageId 相同
                    finalMessageId
                }

                // 确定深度：如果 parentSpanId 存在，深度为 1+（简化处理）
                val depth = if (parentSpanId != null) 1 else 0

                val logEntity = MessageLogEntity(
                    id = logId,
                    messageId = finalMessageId,
                    timestamp = timestamp,
                    roundIndex = roundIndex,
                    roundType = "LLM_CALL",
                    requestUrl = requestUrl,
                    requestMethod = requestMethod,
                    requestBody = processedRequestBody,
                    responseBody = processedResponseBody,
                    toolCallsJson = toolCallsJson,
                    toolCallSummary = toolCallSummary,
                    responseStatusCode = responseStatusCode,
                    responseSummary = if (success) "成功" else "失败: ${errorMessage ?: "未知错误"}",
                    intentType = callerTag,  // 使用 callerTag 作为 intentType
                    modelUsed = modelUsed,
                    processingTimeMs = processingTimeMs,
                    tokensUsed = tokensUsed,
                    requestBodyHash = requestBody?.let { computeHash(it) },
                    responseBodyHash = responseBody?.let { computeHash(it) },
                    callerTag = callerTag,
                    // Span 追踪字段
                    spanId = spanId ?: "",
                    parentSpanId = parentSpanId,
                    spanKind = "LLM_CALL",
                    depth = depth
                )

                database.messageLogDao().insertLog(logEntity)
                Log.d(TAG, "✅ LLM Call Log saved: messageId=$finalMessageId, caller=$callerTag, model=$modelUsed, tokens=$tokensUsed, time=${processingTimeMs}ms, round=$roundIndex, tools=${toolCallSummary ?: "none"}")
            } catch (e: Exception) {
                Log.e(TAG, "❌ Failed to save LLM call log: ${e.message}", e)
            }
        }
    }

    /**
     * 从 LLM 响应体中提取工具调用摘要
     *
     * OpenAI 兼容格式：response.choices[0].message.tool_calls[]，每个元素有 function.name
     */
    private fun extractToolCallSummary(responseBody: String?): String? {
        if (responseBody.isNullOrBlank()) return null
        return try {
            val jsonElement = JsonParser.parseString(responseBody)
            if (!jsonElement.isJsonObject) return null
            val obj = jsonElement.asJsonObject
            val choices = obj.getAsJsonArray("choices") ?: return null
            if (choices.size() == 0) return null
            val firstChoice = choices[0].asJsonObject
            val message = firstChoice.getAsJsonObject("message") ?: return null
            val toolCalls = message.getAsJsonArray("tool_calls") ?: return null
            if (toolCalls.size() == 0) return null
            toolCalls.joinToString(", ") { tc ->
                val function = tc.asJsonObject.getAsJsonObject("function")
                function?.get("name")?.asString ?: "unknown"
            }
        } catch (e: Exception) {
            null
        }
    }

    /**
     * 从 LLM 响应体中提取完整工具调用 JSON
     *
     * 返回结构化的 JSON 数组：[{name, arguments, id}, ...]
     * 用于 UI 工具调用 tab 展示
     */
    private fun extractToolCallsJson(responseBody: String?): String? {
        if (responseBody.isNullOrBlank()) return null
        return try {
            val jsonElement = JsonParser.parseString(responseBody)
            if (!jsonElement.isJsonObject) return null
            val obj = jsonElement.asJsonObject
            val choices = obj.getAsJsonArray("choices") ?: return null
            if (choices.size() == 0) return null
            val firstChoice = choices[0].asJsonObject
            val message = firstChoice.getAsJsonObject("message") ?: return null
            val toolCalls = message.getAsJsonArray("tool_calls") ?: return null
            if (toolCalls.size() == 0) return null
            // 构建符合 ResponseToolCall 数据结构的 JSON：
            // ResponseToolCall(id, name, arguments: String, result: String?, isSuccess: Boolean)
            val result = com.google.gson.JsonArray()
            toolCalls.forEach { tc ->
                val tcObj = tc.asJsonObject
                val item = com.google.gson.JsonObject()
                // id 字段（OpenAI 格式中必有）
                item.addProperty("id", tcObj.get("id")?.asString ?: "")
                // name 字段（嵌套在 function.name 中）
                val function = tcObj.getAsJsonObject("function")
                item.addProperty("name", function?.get("name")?.asString ?: "unknown")
                // arguments 字段：OpenAI 格式是 JSON 字符串，保持为字符串供 UI 解析显示
                val argsRaw = function?.get("arguments")
                item.addProperty(
                    "arguments",
                    when {
                        argsRaw == null -> "{}"
                        argsRaw.isJsonPrimitive && argsRaw.asJsonPrimitive.isString -> argsRaw.asString
                        else -> argsRaw.toString()
                    }
                )
                // result 和 isSuccess 在 LLM 响应中尚无值，由后续工具执行层填充
                item.add("result", com.google.gson.JsonNull.INSTANCE)
                item.addProperty("isSuccess", true)
                result.add(item)
            }
            if (result.size() == 0) null else gson.toJson(result)
        } catch (e: Exception) {
            Log.w(TAG, "Failed to extract tool calls JSON: ${e.message}")
            null
        }
    }
}
