package com.example.chat.core.agent.parser

import android.util.Log
import com.google.gson.Gson
import com.google.gson.JsonArray
import com.google.gson.JsonObject

/**
 * 统一的 JSON 修复与容错解析工具
 *
 * 整合了分散在各模块的 JSON 修复逻辑：
 * - ArgsJsonParser.repairArgsJson（等号、单引号、无引号 key、尾部逗号）
 * - OrchestratorOutputParser.repairJsonQuotes（未转义内部引号）
 * - OutputExtractor.extractJsonText（从文本中提取 JSON 块）
 * - ExecuteToolsTool.repairMalformedJsonArray（畸形数组修复）
 * - ExecuteToolsTool.extractJsonObjects（逐对象提取兜底）
 *
 * 使用方式：
 * ```
 * val result = JsonRepairer.parseLenient(jsonString, gson)
 * when (result) {
 *     is JsonRepairer.ParseResult.Success -> result.value
 *     is JsonRepairer.ParseResult.Failure -> result.fallback
 * }
 * ```
 */
object JsonRepairer {

    private const val TAG = "JsonRepairer"

    /**
     * 解析结果密封类
     */
    sealed class ParseResult<T> {
        data class Success<T>(val value: T) : ParseResult<T>()
        data class Failure<T>(val error: String, val fallback: T) : ParseResult<T>()
    }

    // ==================== 高层 API ====================

    /**
     * 宽容解析 JSON 字符串为 Map（带自动修复）
     *
     * 解析链路：
     * 1. 直接解析
     * 2. 修复引号后重试
     * 3. 修复等号/单引号/无引号 key 后重试
     * 4. 全部失败返回 Failure
     */
    fun parseLenient(json: String, gson: Gson): ParseResult<Map<String, Any?>> {
        if (json.isBlank()) return ParseResult.Failure("空字符串", emptyMap())
        val trimmed = json.trim()

        // 第一次：直接解析
        tryParseAsMap(trimmed, gson)?.let { return ParseResult.Success(it) }

        // 第二次：修复引号后重试
        val quoteRepaired = repairJsonQuotes(trimmed)
        if (quoteRepaired != trimmed) {
            tryParseAsMap(quoteRepaired, gson)?.let { return ParseResult.Success(it) }
        }

        // 第三次：修复等号/单引号/无引号 key 后重试
        val fullyRepaired = repairArgsSyntax(quoteRepaired)
        if (fullyRepaired != quoteRepaired) {
            tryParseAsMap(fullyRepaired, gson)?.let { return ParseResult.Success(it) }
        }

        return ParseResult.Failure("JSON 解析失败（含修复尝试）", emptyMap())
    }

    /**
     * 宽容解析 JSON 字符串为 JsonObject
     */
    fun parseLenientJsonObject(json: String, gson: Gson): ParseResult<JsonObject?> {
        if (json.isBlank()) return ParseResult.Failure("空字符串", null)
        val trimmed = json.trim()

        // 直接解析
        tryParseAsJsonObject(trimmed, gson)?.let { return ParseResult.Success(it) }

        // 修复引号
        val quoteRepaired = repairJsonQuotes(trimmed)
        if (quoteRepaired != trimmed) {
            tryParseAsJsonObject(quoteRepaired, gson)?.let { return ParseResult.Success(it) }
        }

        // 修复语法
        val fullyRepaired = repairArgsSyntax(quoteRepaired)
        if (fullyRepaired != quoteRepaired) {
            tryParseAsJsonObject(fullyRepaired, gson)?.let { return ParseResult.Success(it) }
        }

        return ParseResult.Failure("JSON 解析失败", null)
    }

    /**
     * 宽容解析 LLM 输出的工具调用参数
     *
     * 针对 tool_call 的 args 字段，额外处理：
     * - 从文本中提取 JSON 块
     * - 坐标浮点数转整数
     */
    fun parseToolArgs(argsJson: String, gson: Gson): Map<String, Any?> {
        if (argsJson.isBlank()) return emptyMap()

        // 提取 JSON 块（可能被 markdown 包裹）
        val extracted = extractJsonBlock(argsJson)
        val result = parseLenient(extracted, gson)

        return when (result) {
            is ParseResult.Success -> result.value
            is ParseResult.Failure -> {
                Log.w(TAG, "工具参数解析失败: ${argsJson.take(200)}")
                result.fallback
            }
        }
    }

    /**
     * 宽容解析 JSON 数组（带畸形修复）
     *
     * 解析链路：
     * 1. 直接解析
     * 2. 修复引号后重试
     * 3. 修复畸形数组结构后重试
     * 4. 逐对象提取兜底
     */
    fun parseLenientJsonArray(json: String, gson: Gson): ParseResult<JsonArray> {
        if (json.isBlank()) return ParseResult.Failure("空字符串", JsonArray())
        val trimmed = json.trim()

        // 第一次：直接解析
        tryParseAsJsonArray(trimmed, gson)?.let { return ParseResult.Success(it) }

        // 第二次：修复引号
        val quoteRepaired = repairJsonQuotes(trimmed)
        if (quoteRepaired != trimmed) {
            tryParseAsJsonArray(quoteRepaired, gson)?.let { return ParseResult.Success(it) }
        }

        // 第三次：修复畸形数组
        val arrayRepaired = repairMalformedArray(quoteRepaired)
        if (arrayRepaired != null && arrayRepaired != quoteRepaired) {
            tryParseAsJsonArray(arrayRepaired, gson)?.let { return ParseResult.Success(it) }
        }

        // 第四次：逐对象提取兜底
        val objects = extractBalancedObjects(quoteRepaired, gson)
        if (objects.size() > 0) {
            Log.d(TAG, "逐对象提取成功: ${objects.size()} 个对象")
            return ParseResult.Success(objects)
        }

        return ParseResult.Failure("JSON 数组解析失败", JsonArray())
    }

    // ==================== 提取 ====================

    /**
     * 从文本中提取 JSON 块
     *
     * 策略：
     * 1. 优先提取 ```json ... ``` 代码块
     * 2. 回退匹配最外层 {...} JSON 对象
     * 3. 都找不到则返回原文
     */
    fun extractJsonBlock(content: String): String {
        // 优先：```json 代码块
        val codeBlockRegex = Regex("```json\\s*\\n?(.*?)\\n?```", RegexOption.DOT_MATCHES_ALL)
        codeBlockRegex.find(content)?.let { return it.groupValues[1].trim() }

        // 回退：匹配 {...}
        val jsonRegex = Regex("\\{.*\\}", RegexOption.DOT_MATCHES_ALL)
        jsonRegex.find(content)?.let { return it.value.trim() }

        return content
    }

    // ==================== 修复策略 ====================

    /**
     * 修复 JSON 中未转义的内部引号
     *
     * 问题：LLM 可能在字符串值中输出未转义的双引号
     * 示例：{"text": "He said "hello""} → {"text": "He said \"hello\""}
     *
     * 算法：逐字符扫描，通过引号后下一个非空白字符判断是字符串结束引号还是内容引号
     */
    fun repairJsonQuotes(json: String): String {
        val sb = StringBuilder(json)
        var i = 0
        var inString = false
        while (i < sb.length) {
            val c = sb[i]
            if (c == '\\' && i + 1 < sb.length) { i += 2; continue }
            if (c == '"') {
                if (!inString) {
                    inString = true
                } else {
                    val afterQuote = sb.substring(i + 1).trimStart()
                    if (afterQuote.isEmpty() || afterQuote[0] in charArrayOf(',', '}', ']', ':')) {
                        inString = false
                    } else {
                        sb.replace(i, i + 1, "\\\"")
                        i += 2; continue
                    }
                }
            }
            i++
        }
        return sb.toString()
    }

    /**
     * 修复 LLM 常见的 JSON 语法错误
     *
     * - `{x=540, y=88}` → `{"x": 540, "y": 88}`（等号写法）
     * - `{'key': 'value'}` → `{"key": "value"}`（单引号）
     * - `{x: 540}` → `{"x": 540}`（无引号 key）
     * - `{"x": 540,}` → `{"x": 540}`（尾部逗号）
     * - `540.0` → `540`（坐标浮点数转整数）
     */
    fun repairArgsSyntax(raw: String): String {
        var s = raw

        // 1. 等号写法修复：{x=540, y=88} → {"x":540, "y":88}
        if (s.contains("=") && !s.contains(":")) {
            s = s.replace(Regex("(\\w+)\\s*=\\s*"), "\"$1\": ")
        }

        // 2. 单引号 → 双引号（仅当没有双引号时）
        if (s.contains("'") && !s.contains("\"")) {
            s = s.replace("'", "\"")
        }

        // 3. 无引号 key 修复：{x: 540, y: 88} → {"x": 540, "y": 88}
        s = s.replace(Regex("(?<=\\{|,)\\s*(\\w+)\\s*:")) { match ->
            " \"${match.groupValues[1]}\":"
        }

        // 4. 去掉尾部逗号：, } → }  /  , ] → ]
        s = s.replace(Regex(",\\s*}"), " }")
        s = s.replace(Regex(",\\s*]"), " ]")

        // 5. 坐标浮点数转整数：540.0 → 540（仅整数值的 .0）
        s = s.replace(Regex("(:\\s*)(\\d+)\\.0(?=\\s*[,}])")) { match ->
            "${match.groupValues[1]}${match.groupValues[2]}"
        }

        return s
    }

    /**
     * 修复畸形 JSON 数组结构
     *
     * 问题：LLM 可能输出花括号不平衡的数组元素
     * 示例：[{"args": {"count": 10}, {"id": "s1", "tool": "search"}]
     * 修复：[{"args": {"count": 10}}, {"id": "s1", "tool": "search"}]
     *
     * 算法：追踪 {} 和 [] 嵌套深度，在逗号处检测花括号不平衡并补上缺失的 }
     */
    fun repairMalformedArray(input: String): String? {
        try {
            val chars = input.toCharArray()
            val result = StringBuilder()
            var braceDepth = 0
            var bracketDepth = 0
            var inString = false
            var escaped = false

            for (i in chars.indices) {
                val c = chars[i]

                if (escaped) {
                    escaped = false
                    result.append(c)
                    continue
                }

                if (c == '\\' && inString) {
                    escaped = true
                    result.append(c)
                    continue
                }

                if (c == '"') {
                    inString = !inString
                    result.append(c)
                    continue
                }

                if (inString) {
                    result.append(c)
                    continue
                }

                when (c) {
                    '[' -> {
                        bracketDepth++
                        result.append(c)
                    }
                    ']' -> {
                        if (braceDepth > 0 && bracketDepth == 1) {
                            repeat(braceDepth) { result.append('}') }
                            braceDepth = 0
                        }
                        bracketDepth--
                        result.append(c)
                    }
                    '{' -> {
                        braceDepth++
                        result.append(c)
                    }
                    '}' -> {
                        braceDepth--
                        result.append(c)
                    }
                    ',' -> {
                        val nextNonWs = findNextNonWhitespace(chars, i + 1)
                        if (nextNonWs != null && chars[nextNonWs] == '{'
                            && braceDepth >= 1 && bracketDepth <= 1) {
                            repeat(braceDepth) { result.append('}') }
                            braceDepth = 0
                        }
                        result.append(c)
                    }
                    else -> result.append(c)
                }
            }

            val repaired = result.toString()
            if (repaired.trimStart().startsWith("[") && repaired.trimEnd().endsWith("]")) {
                return repaired
            }
            return null
        } catch (e: Exception) {
            Log.w(TAG, "JSON 数组修复出错: ${e.message}")
            return null
        }
    }

    /**
     * 从畸形字符串中逐个提取花括号平衡的 JSON 对象
     *
     * 最终兜底策略：不依赖整体 JSON 结构，扫描字符串找到每个 {...} 平衡块，
     * 逐个尝试解析，能解析的保留，不能的跳过。
     */
    fun extractBalancedObjects(input: String, gson: Gson): JsonArray {
        val result = JsonArray()
        val chars = input.toCharArray()
        var i = 0

        while (i < chars.size) {
            if (chars[i] != '{') { i++; continue }

            val objStr = extractBalancedSubstring(chars, i)
            if (objStr != null) {
                try {
                    val obj = gson.fromJson(objStr, JsonObject::class.java)
                    result.add(obj)
                } catch (_: Exception) {
                    // 不是合法 JSON 对象，跳过
                }
                i += objStr.length
            } else {
                i++
            }
        }

        return result
    }

    // ==================== 底层工具 ====================

    /**
     * 从 chars[start] 的 '{' 开始，找到花括号平衡的完整子串
     */
    fun extractBalancedSubstring(chars: CharArray, start: Int): String? {
        if (start >= chars.size || chars[start] != '{') return null

        var depth = 0
        var inString = false
        var escaped = false

        for (i in start until chars.size) {
            val c = chars[i]

            if (escaped) { escaped = false; continue }
            if (c == '\\' && inString) { escaped = true; continue }
            if (c == '"') { inString = !inString; continue }
            if (inString) continue

            when (c) {
                '{' -> depth++
                '}' -> {
                    depth--
                    if (depth == 0) return String(chars, start, i - start + 1)
                }
            }
        }
        return null
    }

    private fun findNextNonWhitespace(chars: CharArray, start: Int): Int? {
        for (i in start until chars.size) {
            if (!chars[i].isWhitespace()) return i
        }
        return null
    }

    // ==================== 内部解析 ====================

    private fun tryParseAsMap(json: String, gson: Gson): Map<String, Any?>? {
        return try {
            @Suppress("UNCHECKED_CAST")
            gson.fromJson(json, Map::class.java) as? Map<String, Any?>
        } catch (_: Exception) {
            null
        }
    }

    private fun tryParseAsJsonObject(json: String, gson: Gson): JsonObject? {
        return try {
            gson.fromJson(json, JsonObject::class.java)
        } catch (_: Exception) {
            null
        }
    }

    private fun tryParseAsJsonArray(json: String, gson: Gson): JsonArray? {
        return try {
            gson.fromJson(json, JsonArray::class.java)
        } catch (_: Exception) {
            null
        }
    }
}
