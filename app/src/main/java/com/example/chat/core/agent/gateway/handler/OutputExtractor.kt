package com.example.chat.core.agent.gateway.handler

import android.util.Log
import com.example.chat.core.agent.parser.JsonRepairer
import com.google.gson.Gson

/**
 * 从子 agent 的 summary 文本中自动提取结构化 JSON 数据
 *
 * 提取策略：
 * 1. 优先提取 ```json ... ``` 代码块
 * 2. 回退：花括号平衡扫描定位最外层 {...}（避免贪婪正则跨块吞并）
 * 3. 解析成功 → Map；失败 → emptyMap()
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

        val jsonText = extractJsonText(summary) ?: return emptyMap()
        val repaired = repairJsonQuotes(jsonText)

        return try {
            @Suppress("UNCHECKED_CAST")
            val map = gson.fromJson(repaired, Map::class.java) as? Map<String, Any?>
            map ?: emptyMap()
        } catch (e: Exception) {
            Log.d(TAG, "JSON 解析失败，summary 可能不含结构化数据: ${e.message}")
            emptyMap()
        }
    }

    /**
     * 从文本中提取 JSON 字符串
     *
     * 修复历史：之前用 `\{.*\}` 贪婪正则，多 JSON 块或含括号文本场景下
     * 跨块吞并出非法结构。现改用 JsonRepairer 的花括号平衡扫描，
     * 准确找到最外层 {...} 边界。
     */
    private fun extractJsonText(content: String): String? {
        // 优先：```json 代码块
        CODE_BLOCK_REGEX.find(content)?.let {
            return it.groupValues[1].trim()
        }
        // 回退：花括号平衡扫描
        val firstBrace = content.indexOf('{')
        if (firstBrace < 0) return null
        val balanced = JsonRepairer.extractBalancedSubstring(content.toCharArray(), firstBrace)
        return balanced?.trim()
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
