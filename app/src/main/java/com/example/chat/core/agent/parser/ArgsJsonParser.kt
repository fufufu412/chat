package com.example.chat.core.agent.parser

import android.util.Log
import com.google.gson.Gson

/**
 * JSON 参数解析 + 自动修复工具
 *
 * 从 MarkdownActionParser 提取，负责：
 * - 解析 LLM 输出的 args JSON 字符串
 * - 自动修复常见格式错误（等号、单引号、尾部逗号等）
 */
object ArgsJsonParser {

    private const val TAG = "ArgsJsonParser"

    /** 参数解析失败时的错误标记 key */
    const val ARGS_PARSE_ERROR_KEY = "__args_parse_error__"

    /**
     * 安全解析 args JSON 字符串为 Map
     * 解析失败时先尝试自动修复常见格式错误，修复后仍失败才标记错误。
     */
    fun parseArgs(argsJson: String, gson: Gson): Map<String, Any?> {
        if (argsJson.isBlank()) return emptyMap()
        val trimmed = argsJson.trim()

        // 第一次：直接解析
        tryParseJson(trimmed, gson)?.let { return it }

        // 第二次：自动修复后重试
        val repaired = repairArgsJson(trimmed)
        if (repaired != trimmed) {
            Log.d(TAG, "args 自动修复: $trimmed → $repaired")
            tryParseJson(repaired, gson)?.let { return it }
        }

        Log.w(TAG, "args JSON 解析失败（含修复尝试）: ${trimmed.take(200)}")
        return mapOf(ARGS_PARSE_ERROR_KEY to "参数格式错误，原始内容: ${trimmed.take(100)}")
    }

    private fun tryParseJson(json: String, gson: Gson): Map<String, Any?>? {
        return try {
            @Suppress("UNCHECKED_CAST")
            gson.fromJson(json, Map::class.java) as? Map<String, Any?>
        } catch (e: Exception) {
            null
        }
    }

    /**
     * 自动修复 LLM 常见的 JSON 格式错误：
     * - `{x=540, y=88}` → `{"x": 540, "y": 88}`（等号写法）
     * - `{'key': 'value'}` → `{"key": "value"}`（单引号）
     * - `{"x": 540,}` → `{"x": 540}`（尾部逗号）
     * - `{"x": 540.0, "y": 88.0}` → `{"x": 540, "y": 88}`（坐标浮点数转整数）
     */
    private fun repairArgsJson(raw: String): String {
        var s = raw

        // 1. 等号写法修复：{x=540, y=88} → {"x":540, "y":88}
        if (s.contains("=") && !s.contains(":")) {
            s = s.replace(Regex("(\\w+)\\s*=\\s*"), "\"$1\": ")
        }

        // 2. 单引号 → 双引号
        if (s.contains("'") && !s.contains("\"")) {
            s = s.replace("'", "\"")
        }

        // 3. 无引号 key 修复：{x: 540, y: 88} → {"x": 540, "y": 88}
        s = s.replace(Regex("(?<=\\{|,)\\s*(\\w+)\\s*:")) { match ->
            " \"${match.groupValues[1]}\":"
        }

        // 4. 去掉尾部逗号：, } → }
        s = s.replace(Regex(",\\s*}"), " }")
        s = s.replace(Regex(",\\s*]"), " ]")

        // 5. 坐标浮点数转整数：540.0 → 540（仅整数值的 .0）
        s = s.replace(Regex("(:\\s*)(\\d+)\\.0(?=\\s*[,}])")) { match ->
            "${match.groupValues[1]}${match.groupValues[2]}"
        }

        return s
    }
}
