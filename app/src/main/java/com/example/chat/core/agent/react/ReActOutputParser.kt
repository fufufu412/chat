package com.example.chat.core.agent.react

import android.util.Log
import com.example.chat.core.agent.model.AgentAction
import com.google.gson.Gson
import com.google.gson.JsonObject
import javax.inject.Inject
import javax.inject.Singleton

/**
 * ReAct 输出解析器
 *
 * 将 LLM 原始文本解析为结构化的 thought + action。
 * 支持 JSON block、裸 JSON、自然语言 fallback。
 */
@Singleton
class ReActOutputParser @Inject constructor(private val gson: Gson) {

    companion object {
        private const val TAG = "ReActOutputParser"
    }

    data class ParsedReActOutput(val thought: String, val action: AgentAction?)

    fun parse(content: String): ParsedReActOutput {
        val jsonStr = extractJson(content)

        // 第一次尝试：标准 JSON 解析
        try {
            val json = gson.fromJson(jsonStr, JsonObject::class.java)
            return parseJsonObject(json, content)
        } catch (_: Exception) {
        }

        // 第二次尝试：修复 LLM 输出中未转义的引号后重试
        try {
            val repaired = repairJsonQuotes(jsonStr)
            val json = gson.fromJson(repaired, JsonObject::class.java)
            Log.d(TAG, "JSON 修复成功")
            return parseJsonObject(json, content)
        } catch (e: Exception) {
            Log.w(TAG, "JSON 解析失败: ${e.message}")
        }

        // Fallback：当做纯文本回答
        val naturalText = content.substringBefore("{").trim()
        val fallbackAnswer = if (naturalText.length > 10) naturalText else "抱歉，我需要重新思考一下"
        return ParsedReActOutput(thought = fallbackAnswer, action = AgentAction.Finish(fallbackAnswer))
    }

    private fun parseJsonObject(json: JsonObject, originalContent: String): ParsedReActOutput {
        val thought = json.get("thought")?.asString ?: originalContent
        val actionObj = json.getAsJsonObject("action")

        val action = if (actionObj != null) {
            val type = actionObj.get("type")?.asString
            when (type) {
                "delegate" -> {
                    val agent = actionObj.get("agent")?.asString ?: ""
                    val tool = actionObj.get("tool")?.asString ?: ""
                    val args = if (actionObj.has("args")) {
                        @Suppress("UNCHECKED_CAST")
                        gson.fromJson(actionObj.get("args"), Map::class.java) as? Map<String, Any?>
                            ?: emptyMap()
                    } else emptyMap()
                    AgentAction.Delegate(agent, tool, args)
                }
                "finish" -> {
                    val answer = actionObj.get("answer")?.asString
                        ?: actionObj.get("args")?.asJsonObject?.get("answer")?.asString
                        ?: thought
                    AgentAction.Finish(answer)
                }
                else -> null
            }
        } else null

        return ParsedReActOutput(thought, action)
    }

    /**
     * 修复 JSON 字符串值中未转义的双引号
     *
     * LLM 有时在 thought 等字段中输出未转义的引号，如:
     * "thought": "搜索关键词"奶茶"做准备"
     * 导致 Gson 解析失败。通过逐字符扫描检测并转义内部裸引号。
     */
    private fun repairJsonQuotes(json: String): String {
        val sb = StringBuilder(json)
        var i = 0
        var inString = false

        while (i < sb.length) {
            val c = sb[i]

            if (c == '\\' && i + 1 < sb.length) {
                i += 2
                continue
            }

            if (c == '"') {
                if (!inString) {
                    inString = true
                } else {
                    val afterQuote = sb.substring(i + 1).trimStart()
                    if (afterQuote.isEmpty() ||
                        afterQuote[0] in charArrayOf(',', '}', ']', ':')
                    ) {
                        inString = false
                    } else {
                        sb.replace(i, i + 1, "\\\"")
                        i += 2
                        continue
                    }
                }
            }

            i++
        }

        return sb.toString()
    }

    private fun extractJson(content: String): String {
        val codeBlockRegex = Regex("```json\\s*\\n?(.*?)\\n?```", RegexOption.DOT_MATCHES_ALL)
        codeBlockRegex.find(content)?.let { return it.groupValues[1].trim() }

        val jsonRegex = Regex("\\{.*}", RegexOption.DOT_MATCHES_ALL)
        jsonRegex.find(content)?.let { return it.value.trim() }

        return content
    }
}
