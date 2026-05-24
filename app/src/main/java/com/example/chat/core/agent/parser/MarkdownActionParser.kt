package com.example.chat.core.agent.parser

import android.util.Log
import com.google.gson.Gson

/**
 * Markdown 格式的 Agent 输出解析工具
 *
 * 解析 LLM 输出的 Markdown 结构化内容（## Thought / ## Action），
 * 替代 JSON 格式，提高容错性。
 */
object MarkdownActionParser {

    private const val TAG = "MarkdownActionParser"

    /** 已知的 Action 段 key 白名单 */
    private val KNOWN_KEYS = setOf(
        "type", "prompt", "max_steps",
        "tool", "args", "answer",
        "skill_id", "confidence"
    )

    private val KEY_PATTERN = Regex("^(${KNOWN_KEYS.joinToString("|")}):\\s*(.*)", RegexOption.IGNORE_CASE)

    /**
     * 检测内容是否为 Markdown 格式
     * 先剥离代码围栏，避免被 ```markdown ... ``` 包裹时漏检
     */
    fun isMarkdownFormat(content: String): Boolean {
        val cleaned = stripCodeFences(content)
        return cleaned.contains("## Thought") ||
                cleaned.contains("##Thought") ||
                cleaned.contains("## Action") ||
                cleaned.contains("##Action")
    }

    /**
     * 从内容中提取 Thought 和 Action 两个 section
     *
     * @return Pair(thought, actionSectionContent) — thought 可能为空串
     */
    fun extractSections(content: String): Pair<String, String?> {
        val cleaned = stripCodeFences(content)

        // 用正则分割 ## 头部
        val sectionPattern = Regex("(?:^|\\n)##\\s*", RegexOption.MULTILINE)
        val parts = sectionPattern.split(cleaned)

        var thought = ""
        var actionContent: String? = null

        for (part in parts) {
            val trimmed = part.trim()
            when {
                trimmed.startsWith("Thought", ignoreCase = true) -> {
                    thought = trimmed.substringAfter("\n").trim()
                    // 如果 Thought 头和内容在同一行（如 "Thought: xxx"）
                    if (thought.isEmpty()) {
                        val afterColon = trimmed.substringAfter(":", "").trim()
                        if (afterColon.isNotEmpty()) thought = afterColon
                    }
                }
                trimmed.startsWith("Action", ignoreCase = true) -> {
                    actionContent = trimmed.substringAfter("\n").trim()
                    if (actionContent.isEmpty()) {
                        val afterColon = trimmed.substringAfter(":", "").trim()
                        if (afterColon.isNotEmpty()) actionContent = afterColon
                    }
                }
            }
        }

        return Pair(thought, actionContent)
    }

    /**
     * 解析 Action section 中的 key: value 对
     *
     * 支持多行值：prompt 和 answer 的值可以跨多行，
     * 直到遇到下一个已知 key 或 ### 子段或段落结束。
     */
    fun parseKeyValues(section: String): Map<String, String> {
        val result = mutableMapOf<String, String>()
        var currentKey: String? = null
        var currentValue = StringBuilder()

        for (line in section.lines()) {
            val trimmed = line.trim()

            // 遇到 ### 子段头部，停止 key-value 解析
            if (trimmed.startsWith("### ")) break

            val match = KEY_PATTERN.matchEntire(trimmed)
            if (match != null) {
                // 保存之前的 key-value
                if (currentKey != null) {
                    result[currentKey] = currentValue.toString().trim()
                }
                currentKey = match.groupValues[1].lowercase()
                currentValue = StringBuilder(match.groupValues[2])
            } else if (currentKey != null && trimmed.isNotEmpty()) {
                // 多行值追加
                currentValue.append("\n").append(trimmed)
            }
        }

        // 保存最后一个 key-value
        if (currentKey != null) {
            result[currentKey] = currentValue.toString().trim()
        }

        return result
    }

    /**
     * 解析 spawn_parallel 的 ### Agent N 子段
     *
     * @return 每个子 agent 的 key-value 列表
     */
    fun parseSubSections(section: String): List<Map<String, String>> {
        val subSectionPattern = Regex("(?:^|\\n)###\\s*", RegexOption.MULTILINE)
        val parts = subSectionPattern.split(section)

        return parts
            .drop(1) // 第一段是 ### 之前的内容（type: spawn_parallel 等）
            .filter { it.trim().isNotEmpty() }
            .map { part ->
                // 跳过子段标题行（如 "Agent 1"）
                val contentAfterTitle = part.substringAfter("\n", part).trim()
                parseKeyValues(contentAfterTitle)
            }
            .filter { it.isNotEmpty() }
    }

    /** 参数解析失败时的错误标记 key */
    const val ARGS_PARSE_ERROR_KEY = "__args_parse_error__"

    /**
     * 安全解析 args JSON 字符串为 Map
     * 解析失败时返回含 ARGS_PARSE_ERROR_KEY 标记的 Map，而非空 Map，
     * 让上层能区分"无参数"和"参数格式错误"
     */
    fun parseArgs(argsJson: String, gson: Gson): Map<String, Any?> {
        if (argsJson.isBlank()) return emptyMap()
        val trimmed = argsJson.trim()
        return try {
            @Suppress("UNCHECKED_CAST")
            gson.fromJson(trimmed, Map::class.java) as? Map<String, Any?> ?: emptyMap()
        } catch (e: Exception) {
            Log.w(TAG, "args JSON 解析失败: ${e.message}, raw: ${trimmed.take(200)}")
            mapOf(ARGS_PARSE_ERROR_KEY to "参数格式错误，原始内容: ${trimmed.take(100)}")
        }
    }

    /**
     * 剥离外层代码块围栏（```markdown ... ``` 或 ``` ... ```）
     */
    private fun stripCodeFences(content: String): String {
        val trimmed = content.trim()
        val fencePattern = Regex("^```(?:markdown)?\\s*\\n?(.*?)\\n?```$", RegexOption.DOT_MATCHES_ALL)
        fencePattern.find(trimmed)?.let { return it.groupValues[1].trim() }
        return trimmed
    }
}
