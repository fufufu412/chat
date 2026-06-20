package com.example.chat.core.agent.gateway.handler

import android.util.Log
import com.example.chat.core.agent.parser.JsonRepairer
import com.google.gson.Gson

/**
 * 从子 agent 的 summary 文本或工具的原始返回字符串中自动提取结构化 JSON 数据
 *
 * 提取策略（C2 弱化后）：
 * 1. **```json 代码块**：最强信号，LLM 显式声明这是 JSON 输出
 * 2. **整段是裸 JSON**：trim 后以 `{` 开头、以 `}` 结尾，且花括号平衡 → 整段当 JSON 解析
 *    （工具直出 JSON 的常见情况）
 * 3. 解析成功 → Map；失败 → emptyMap()
 *
 * **不再**做"自然语言中扫第一个 `{`"的兜底——会把对话文本里偶然的 `{...}` 错认为
 * 结构化数据。该路径的命中率低、误报率高，宁可放弃也不要污染下游。
 */
object OutputExtractor {

    private const val TAG = "OutputExtractor"
    private val CODE_BLOCK_REGEX = Regex("```json\\s*\\n?(.*?)\\n?```", RegexOption.DOT_MATCHES_ALL)

    /**
     * 从 summary 中提取结构化数据
     *
     * @return 提取到的 Map，无法提取时返回 emptyMap()
     */
    fun extract(summary: String, gson: Gson): Map<String, Any?> {
        if (summary.isBlank()) return emptyMap()

        val jsonText = extractJsonText(summary)
        if (jsonText == null) {
            // 仅当 summary 里有 '{' 时才告警，避免普通文本噪音
            if (summary.contains('{')) {
                Log.d(TAG, "未提取到 JSON：无 ```json 代码块且非纯 JSON 文本（len=${summary.length}）")
            }
            return emptyMap()
        }

        val repaired = repairJsonQuotes(jsonText)
        return try {
            @Suppress("UNCHECKED_CAST")
            val map = gson.fromJson(repaired, Map::class.java) as? Map<String, Any?>
            map ?: emptyMap()
        } catch (e: Exception) {
            Log.d(TAG, "JSON 解析失败，可能不含结构化数据: ${e.message}")
            emptyMap()
        }
    }

    /**
     * 从文本中提取 JSON 字符串
     *
     * C2 改造：去掉"扫描第一个 `{` 兜底"以避免误识别。仅识别两类强信号：
     *   1) ```json 代码块（LLM 显式标注）
     *   2) 整段去空白后以 `{` 开头、以 `}` 结尾（工具直出 JSON 的典型形态）
     */
    private fun extractJsonText(content: String): String? {
        // 1) ```json 代码块
        CODE_BLOCK_REGEX.find(content)?.let {
            return it.groupValues[1].trim()
        }
        // 2) 整段是裸 JSON（trim 后以 { 开头、以 } 结尾）
        val trimmed = content.trim()
        if (trimmed.startsWith('{') && trimmed.endsWith('}')) {
            // 用花括号平衡校验：避免被 "{... text } extra { ...}" 这种残缺结构骗过
            val balanced = JsonRepairer.extractBalancedSubstring(trimmed.toCharArray(), 0)
            // balanced == 整段（去空白后）才认为是合法的纯 JSON
            if (balanced != null && balanced.length == trimmed.length) {
                return trimmed
            }
        }
        return null
    }

    /**
     * 修复 JSON 中未转义的内部引号
     * 复用自 SubAgentOutputParser.repairJsonQuotes 的逻辑
     */
    private fun repairJsonQuotes(json: String): String {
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
}
