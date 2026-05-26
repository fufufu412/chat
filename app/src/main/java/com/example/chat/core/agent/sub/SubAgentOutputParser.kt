package com.example.chat.core.agent.sub

import android.util.Log
import com.example.chat.core.agent.model.action.AgentAction
import com.example.chat.core.agent.model.config.ProtocolVersion
import com.example.chat.core.agent.parser.ArgsJsonParser
import com.example.chat.core.agent.parser.MarkdownActionParser
import com.example.chat.core.agent.parser.ProtocolVersionDetector
import com.google.gson.Gson
import com.google.gson.JsonObject

class SubAgentOutputParser(private val gson: Gson) {

    companion object {
        private const val TAG = "SubAgentOutputParser"
    }

    data class ParsedOutput(
        val thought: String,
        val action: AgentAction?,
        /** 检测到的协议版本号 */
        val protocolVersion: Int = ProtocolVersion.DEFAULT
    )

    fun parse(content: String): ParsedOutput {
        // 优先 Markdown 格式
        if (MarkdownActionParser.isMarkdownFormat(content)) {
            val result = parseMarkdown(content)
            if (result != null) return result
        }

        // JSON 回退
        return parseJson(content)
    }

    // ── Markdown 解析 ──

    private fun parseMarkdown(content: String): ParsedOutput? {
        val (thought, actionSection) = MarkdownActionParser.extractSections(content)
        if (actionSection == null) {
            Log.w(TAG, "Markdown 解析失败: 未找到 ## Action 段, content=${content.take(200)}")
            return null
        }

        val kv = MarkdownActionParser.parseKeyValues(actionSection)

        // 检测协议版本
        val detectedVersion = ProtocolVersionDetector.detectVersion(kv)
        if (detectedVersion != ProtocolVersion.DEFAULT) {
            Log.d(TAG, "子代理输出协议版本: v$detectedVersion")
        }

        val type = kv["type"]
        if (type == null) {
            Log.w(TAG, "Markdown 解析失败: Action 段缺少 type 字段, keys=${kv.keys}, version=v$detectedVersion")
            return null
        }

        val action = when (type) {
            "tool_call" -> {
                val tool = kv["tool"] ?: ""
                val args = ArgsJsonParser.parseArgs(kv["args"] ?: "", gson)
                AgentAction.ToolCall(tool, args)
            }
            "finish" -> {
                val answer = kv["answer"] ?: thought
                AgentAction.Finish(answer)
            }
            else -> {
                if (detectedVersion > ProtocolVersion.CURRENT) {
                    Log.w(TAG, "子代理未知 type='$type'，可能来自更高版本协议 v$detectedVersion")
                }
                null
            }
        }

        return ParsedOutput(thought, action, detectedVersion)
    }

    // ── JSON 回退（保留原逻辑） ──

    private fun parseJson(content: String): ParsedOutput {
        val jsonStr = extractJson(content)

        try {
            val json = gson.fromJson(jsonStr, JsonObject::class.java)
            return parseJsonObject(json, content)
        } catch (e: Exception) {
            Log.d(TAG, "JSON 首次解析失败: ${e.message}")
        }

        try {
            val repaired = repairJsonQuotes(jsonStr)
            val json = gson.fromJson(repaired, JsonObject::class.java)
            return parseJsonObject(json, content)
        } catch (e: Exception) {
            Log.w(TAG, "JSON 修复后仍解析失败: ${e.message}")
        }

        // 两种解析器均失败，降级为 Finish（标记解析失败原因）
        Log.e(TAG, "输出解析全部失败，降级为 Finish。content=${content.take(300)}")
        val naturalText = content.substringBefore("{").trim()
        val fallbackAnswer = if (naturalText.length > 10) naturalText else "执行遇到问题，需要重新尝试"
        return ParsedOutput(thought = "[解析失败] $fallbackAnswer", action = AgentAction.Finish(fallbackAnswer))
    }

    private fun parseJsonObject(json: JsonObject, originalContent: String): ParsedOutput {
        val thought = json.get("thought")?.asString ?: originalContent
        val actionObj = json.getAsJsonObject("action")

        val action = if (actionObj != null) {
            when (actionObj.get("type")?.asString) {
                "tool_call" -> {
                    val tool = actionObj.get("tool")?.asString ?: ""
                    val args = if (actionObj.has("args")) {
                        @Suppress("UNCHECKED_CAST")
                        gson.fromJson(actionObj.get("args"), Map::class.java) as? Map<String, Any?>
                            ?: emptyMap()
                    } else emptyMap()
                    AgentAction.ToolCall(tool, args)
                }
                "finish" -> {
                    val answer = actionObj.get("answer")?.asString ?: thought
                    AgentAction.Finish(answer)
                }
                else -> null
            }
        } else null

        return ParsedOutput(thought, action)
    }

    private fun extractJson(content: String): String {
        val codeBlockRegex = Regex("```json\\s*\\n?(.*?)\\n?```", RegexOption.DOT_MATCHES_ALL)
        codeBlockRegex.find(content)?.let { return it.groupValues[1].trim() }
        val jsonRegex = Regex("\\{.*\\}", RegexOption.DOT_MATCHES_ALL)
        jsonRegex.find(content)?.let { return it.value.trim() }
        return content
    }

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
