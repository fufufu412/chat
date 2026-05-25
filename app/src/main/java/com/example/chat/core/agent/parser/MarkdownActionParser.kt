package com.example.chat.core.agent.parser

import android.util.Log
import com.example.chat.core.agent.model.config.ProtocolVersion
import com.google.gson.Gson

/**
 * Markdown 格式的 Agent 输出解析工具
 *
 * 解析 LLM 输出的 Markdown 结构化内容（## Thought / ## Action），
 * 替代 JSON 格式，提高容错性。
 */
object MarkdownActionParser {

    private const val TAG = "MarkdownActionParser"

    /** 已知的 Action 段 key 白名单（v2 全量字段集） */
    private val KNOWN_KEYS = setOf(
        "type", "prompt", "max_steps",
        "tool", "args", "answer",
        "skill_id", "confidence",
        "id", "depends_on",
        "question", "options", "context",
        ProtocolVersion.FIELD_NAME
    )

    private val KEY_PATTERN = Regex("^(${KNOWN_KEYS.joinToString("|")}):\\s*(.*)", RegexOption.IGNORE_CASE)

    /** 匹配 YAML 列表项格式："- known_key: value"，用于区分 YAML agent 列表和普通 markdown 列表 */
    private val YAML_LIST_ITEM_PATTERN = Regex("^-\\s+(${KNOWN_KEYS.joinToString("|")}):\\s*(.*)", RegexOption.IGNORE_CASE)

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

        // 用正则分割 ## 头部（负前瞻排除 ### 子段，避免 ### Agent N 被误切割）
        val sectionPattern = Regex("(?:^|\\n)##(?!#)\\s*", RegexOption.MULTILINE)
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
                // 遇到 YAML section header（如 "agents:"），停止多行值追加
                // 避免 spawn_parallel 的 agents 列表头被当作 type 的多行值
                if (trimmed.matches(Regex("^\\w+:\\s*$"))) break
                // 遇到 YAML 列表项（"- known_key: value"），停止 key-value 解析
                // 避免 spawn_parallel 的 agents 列表被当作多行值消费
                // 注意：只匹配 "- known_key:" 格式，不影响 markdown 列表（如 "- **天津**："）
                if (trimmed.startsWith("- ") && YAML_LIST_ITEM_PATTERN.matches(trimmed)) break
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
     * 解析 spawn_parallel 的子 agent 列表
     *
     * 支持两种格式：
     * 1. ### Agent N 子段格式（Markdown 风格）
     * 2. YAML 列表格式（agents: + - key: value）
     *
     * @return 每个子 agent 的 key-value 列表
     */
    fun parseSubSections(section: String): List<Map<String, String>> {
        // 优先尝试 ### 子段格式
        val subSectionPattern = Regex("(?:^|\\n)###\\s*", RegexOption.MULTILINE)
        val parts = subSectionPattern.split(section)

        if (parts.size > 1) {
            // 存在 ### 子段
            return parts
                .drop(1)
                .filter { it.trim().isNotEmpty() }
                .map { part ->
                    val contentAfterTitle = part.substringAfter("\n", part).trim()
                    parseKeyValues(contentAfterTitle)
                }
                .filter { it.isNotEmpty() }
        }

        // 回退：尝试 YAML 列表格式
        // agents:
        //   - skill_id: xxx
        //     prompt: "yyy"
        //     max_steps: 5
        return parseYamlAgentList(section)
    }

    /**
     * 解析 YAML 风格的 agent 列表
     *
     * 格式：以 "- " 开头的行标记新 agent 条目，
     * 后续缩进行为该条目的属性。
     */
    private fun parseYamlAgentList(section: String): List<Map<String, String>> {
        val agents = mutableListOf<Map<String, String>>()
        var currentAgent: MutableMap<String, String>? = null

        for (rawLine in section.lines()) {
            val trimmed = rawLine.trim()
            if (trimmed.isEmpty()) continue

            // 检测 YAML 列表项开头："- key: value"
            if (trimmed.startsWith("- ")) {
                // 保存上一个 agent
                currentAgent?.let { if (it.isNotEmpty()) agents.add(it) }
                currentAgent = mutableMapOf()

                // 解析 "- key: value" 中的第一个 key-value
                val itemContent = trimmed.removePrefix("- ").trim()
                parseYamlKeyValue(itemContent)?.let { (k, v) ->
                    currentAgent?.put(k, v)
                }
            } else if (currentAgent != null) {
                // 当前 agent 的后续属性行
                parseYamlKeyValue(trimmed)?.let { (k, v) ->
                    currentAgent?.put(k, v)
                }
            }
        }

        // 保存最后一个 agent
        currentAgent?.let { if (it.isNotEmpty()) agents.add(it) }

        return agents
    }

    /**
     * 解析单个 YAML key: value 对
     * 支持带引号和不带引号的值
     */
    private fun parseYamlKeyValue(line: String): Pair<String, String>? {
        val colonIndex = line.indexOf(':')
        if (colonIndex <= 0) return null

        val key = line.substring(0, colonIndex).trim().lowercase()
        if (key !in KNOWN_KEYS) return null

        var value = line.substring(colonIndex + 1).trim()
        // 去除引号包裹
        if ((value.startsWith("\"") && value.endsWith("\"")) ||
            (value.startsWith("'") && value.endsWith("'"))) {
            value = value.substring(1, value.length - 1)
        }

        return Pair(key, value)
    }

    /**
     * 从 Action 段的 key-value 中检测协议版本
     *
     * @return 版本号（无 protocol_version 字段时返回 DEFAULT = 1）
     */
    fun detectVersion(kvMap: Map<String, String>): Int {
        return ProtocolVersion.detect(kvMap)
    }

    /**
     * 检查解析出的字段是否与检测到的版本兼容
     *
     * 当出现当前版本不认识的 type 或字段组合时，可用于区分：
     * - "旧格式合法输出"（v1 输出无 DAG 字段 → 正常）
     * - "新格式解析失败"（v2 输出缺少必要字段 → 需要报错）
     *
     * @return Pair(isCompatible, diagnosticMessage)
     */
    fun validateVersion(kvMap: Map<String, String>, detectedVersion: Int): Pair<Boolean, String> {
        val type = kvMap["type"]?.lines()?.firstOrNull()?.trim()
        if (type == null) {
            return Pair(false, "Action 段缺少 type 字段")
        }

        // v2 特有的 type 在 v1 中出现 → 版本不匹配
        val v2OnlyTypes = setOf("ask_user")
        if (detectedVersion == 1 && type in v2OnlyTypes) {
            return Pair(false, "type=$type 属于 v2 协议，但输出未声明 protocol_version")
        }

        // DAG 字段在无版本声明时出现 → 警告但兼容
        if (detectedVersion == 1 && type == "spawn_parallel") {
            val hasDAGFields = kvMap.containsKey("id") || kvMap.containsKey("depends_on")
            if (hasDAGFields) {
                Log.w(TAG, "v1 输出中出现 DAG 字段（id/depends_on），按 v2 兼容处理")
                // 兼容处理：不报错，但记录日志
            }
        }

        return Pair(true, "版本 $detectedVersion 兼容")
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
