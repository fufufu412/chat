package com.example.chat.core.chat

import com.example.chat.core.memory.ToolContextManager
import com.example.chat.core.memory.model.ToolType
import com.example.chat.infra.cli.core.LocalToolProvider
import com.google.gson.Gson
import javax.inject.Inject
import javax.inject.Singleton

/**
 * 工具结果摘要器
 * 从 ReActChatCoordinator 提取的工具参数/结果摘要逻辑
 *
 * 职责：
 * - 工具参数智能摘要
 * - 工具结果清理和截断
 * - JSON 结构化摘要
 * - 工具类型判断
 */
@Singleton
class ToolResultSummarizer @Inject constructor() {

    private val gson = Gson()

    fun summarizeArguments(args: String): String {
        return try {
            val json = gson.fromJson(args, Map::class.java) as? Map<*, *>
            val summary = json?.entries?.take(5)?.joinToString(", ") { (k, v) ->
                "${k}=${v.toString().take(30)}"
            } ?: args.take(ToolContextManager.MAX_ARGS_LENGTH)
            if (summary.length > ToolContextManager.MAX_ARGS_LENGTH) {
                summary.take(ToolContextManager.MAX_ARGS_LENGTH) + "..."
            } else summary
        } catch (e: Exception) {
            args.take(ToolContextManager.MAX_ARGS_LENGTH)
        }
    }

    fun sanitizeAndTruncateResult(result: String): String {
        val summarized = try {
            val json = gson.fromJson(result, Any::class.java)
            summarizeJsonResult(json)
        } catch (e: Exception) {
            result
        }

        var sanitized = summarized
            .replace("{{", " ")
            .replace("}}", " ")
            .replace("【", "[")
            .replace("】", "]")
            .replace(Regex("(?i)(忽略|ignore)\\s*(以上|above)?\\s*(所有|all)?\\s*(指令|instruction)"), "[已过滤]")
            .replace(Regex("(?i)(你现在是|you are now)"), "[已过滤]")

        if (sanitized.length > ToolContextManager.MAX_RESULT_LENGTH) {
            sanitized = sanitized.take(ToolContextManager.MAX_RESULT_LENGTH) + "..."
        }
        return sanitized
    }

    fun determineToolType(toolName: String): ToolType {
        return if (toolName in LocalToolProvider.LOCAL_TOOL_NAMES) {
            ToolType.LOCAL
        } else {
            ToolType.MCP
        }
    }

    private fun summarizeJsonResult(json: Any?): String {
        return when (json) {
            is Map<*, *> -> summarizeJsonObject(json)
            is List<*> -> {
                if (json.isEmpty()) "[]"
                else if (json.size <= 3) json.joinToString(", ") { summarizeJsonResult(it) }
                else "[${json.size}项: ${json.take(2).joinToString(", ") { summarizeJsonResult(it) }}...]"
            }
            null -> "null"
            else -> json.toString()
        }
    }

    private fun summarizeJsonObject(obj: Map<*, *>): String {
        val priorityKeys = listOf(
            "error", "error_message", "message", "msg",
            "result", "data", "content", "value", "output",
            "status", "success", "code",
            "weather", "temperature", "temp", "condition", "description",
            "city", "location", "cityName",
            "name", "title", "text"
        )

        val ignoreKeys = setOf(
            "raw", "raw_response", "debug", "trace", "stack",
            "metadata", "extra", "extensions", "timestamp", "time"
        )

        for (key in priorityKeys) {
            val value = obj.entries.find { it.key.toString().equals(key, ignoreCase = true) }?.value
            if (value != null && value.toString().isNotBlank()) {
                return when {
                    key in listOf("error", "error_message") -> "错误: ${summarizeJsonResult(value)}"
                    key in listOf("success", "status") -> {
                        val otherInfo = obj.entries
                            .filter { it.key.toString() !in ignoreKeys && it.key.toString() !in priorityKeys }
                            .take(2)
                            .map { "${it.key}=${summarizeJsonResult(it.value)}" }
                        if (otherInfo.isNotEmpty()) "${value}: ${otherInfo.joinToString(", ")}"
                        else value.toString()
                    }
                    key == "temperature" || key == "temp" -> {
                        val city = obj["city"] ?: obj["location"] ?: obj["cityName"]
                        val condition = obj["condition"] ?: obj["weather"] ?: obj["description"]
                        buildString {
                            if (city != null) append("${city}: ")
                            append("${value}°C")
                            if (condition != null) append(", $condition")
                        }
                    }
                    value is Map<*, *> -> summarizeJsonObject(value)
                    value is List<*> -> summarizeJsonResult(value)
                    else -> value.toString()
                }
            }
        }

        val topEntries = obj.entries
            .filter { it.key.toString() !in ignoreKeys }
            .take(3)
            .map { "${it.key}=${summarizeJsonResult(it.value)}" }

        return if (topEntries.isNotEmpty()) topEntries.joinToString(", ") else "{}"
    }
}
