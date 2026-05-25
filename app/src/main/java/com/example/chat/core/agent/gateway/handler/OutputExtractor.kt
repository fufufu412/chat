package com.example.chat.core.agent.gateway.handler

import android.util.Log
import com.google.gson.Gson

/**
 * 从子 agent 的 summary 文本中自动提取结构化 JSON 数据
 *
 * 提取策略：
 * 1. 优先提取 ```json ... ``` 代码块
 * 2. 回退：正则匹配最外层 {...} JSON 对象
 * 3. 解析成功 → Map；失败 → emptyMap()
 */
object OutputExtractor {

    private const val TAG = "OutputExtractor"
    private val CODE_BLOCK_REGEX = Regex("```json\\s*\\n?(.*?)\\n?```", RegexOption.DOT_MATCHES_ALL)
    private val JSON_OBJECT_REGEX = Regex("\\{.*\\}", RegexOption.DOT_MATCHES_ALL)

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
     */
    private fun extractJsonText(content: String): String? {
        // 优先：```json 代码块
        CODE_BLOCK_REGEX.find(content)?.let {
            return it.groupValues[1].trim()
        }
        // 回退：匹配 {...}
        JSON_OBJECT_REGEX.find(content)?.let {
            return it.value.trim()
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
