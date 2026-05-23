package com.example.chat.core.agent.orchestrator

import android.util.Log
import com.example.chat.core.agent.model.AgentAction
import com.example.chat.core.agent.model.ToolScope
import com.google.gson.Gson
import com.google.gson.JsonObject
import javax.inject.Inject
import javax.inject.Singleton

/**
 * 主 agent 输出解析器
 *
 * 解析 LLM 输出为 spawn_agent / spawn_parallel / finish 动作。
 */
@Singleton
class OrchestratorOutputParser @Inject constructor(private val gson: Gson) {

    companion object {
        private const val TAG = "OrchestratorOutputParser"
    }

    data class ParsedOutput(val thought: String, val action: AgentAction?)

    fun parse(content: String): ParsedOutput {
        val jsonStr = extractJson(content)

        try {
            val json = gson.fromJson(jsonStr, JsonObject::class.java)
            return parseJsonObject(json, content)
        } catch (_: Exception) {}

        try {
            val repaired = repairJsonQuotes(jsonStr)
            val json = gson.fromJson(repaired, JsonObject::class.java)
            return parseJsonObject(json, content)
        } catch (e: Exception) {
            Log.w(TAG, "JSON 解析失败: ${e.message}")
        }

        val naturalText = content.substringBefore("{").trim()
        val fallbackAnswer = if (naturalText.length > 10) naturalText else "抱歉，我需要重新思考一下"
        return ParsedOutput(thought = fallbackAnswer, action = AgentAction.Finish(fallbackAnswer))
    }

    private fun parseJsonObject(json: JsonObject, originalContent: String): ParsedOutput {
        val thought = json.get("thought")?.asString ?: originalContent

        // 尝试嵌套格式: {"thought": "...", "action": {"type": "spawn_agent", ...}}
        val actionObj = try { json.getAsJsonObject("action") } catch (_: Exception) { null }

        if (actionObj != null) {
            val action = parseActionObject(actionObj, thought)
            if (action != null) return ParsedOutput(thought, action)
        }

        // 兼容扁平格式: {"action": "spawn_agent", "capability": "local", "prompt": "...", "max_steps": 5}
        val actionType = try { json.get("action")?.asString } catch (_: Exception) { null }
        if (actionType != null) {
            val action = parseFlatAction(json, actionType, thought)
            if (action != null) return ParsedOutput(thought, action)
        }

        return ParsedOutput(thought, null)
    }

    /**
     * 解析嵌套格式的 action 对象
     */
    private fun parseActionObject(actionObj: JsonObject, thought: String): AgentAction? {
        return when (actionObj.get("type")?.asString) {
            "spawn_agent" -> {
                val prompt = actionObj.get("prompt")?.asString ?: ""
                val scope = actionObj.get("tool_scope")?.asString
                    ?: actionObj.get("capability")?.asString
                    ?: actionObj.get("capacity_domain")?.asString ?: "all"
                val toolScope = ToolScope.fromString(scope)
                val maxSteps = actionObj.get("max_steps")?.asInt ?: 10
                AgentAction.SpawnAgent(prompt, toolScope, maxSteps)
            }
            "spawn_parallel" -> {
                val agentsArray = actionObj.getAsJsonArray("agents")
                val agents = agentsArray?.map { elem ->
                    val obj = elem.asJsonObject
                    val scope = obj.get("tool_scope")?.asString
                        ?: obj.get("capability")?.asString
                        ?: obj.get("capacity_domain")?.asString ?: "all"
                    AgentAction.SpawnAgent(
                        prompt = obj.get("prompt")?.asString ?: "",
                        toolScope = ToolScope.fromString(scope),
                        maxSteps = obj.get("max_steps")?.asInt ?: 10
                    )
                } ?: emptyList()
                AgentAction.SpawnParallel(agents)
            }
            "finish" -> {
                val answer = actionObj.get("answer")?.asString ?: thought
                AgentAction.Finish(answer)
            }
            else -> null
        }
    }

    /**
     * 解析扁平格式: {"action": "spawn_agent", "capability": "local", "prompt": "...", "max_steps": 5}
     */
    private fun parseFlatAction(json: JsonObject, actionType: String, thought: String): AgentAction? {
        return when (actionType) {
            "spawn_agent" -> {
                val prompt = json.get("prompt")?.asString ?: ""
                val scope = json.get("tool_scope")?.asString
                    ?: json.get("capability")?.asString
                    ?: json.get("capacity_domain")?.asString ?: "all"
                val toolScope = ToolScope.fromString(scope)
                val maxSteps = json.get("max_steps")?.asInt ?: 10
                AgentAction.SpawnAgent(prompt, toolScope, maxSteps)
            }
            "spawn_parallel" -> {
                val agentsArray = json.getAsJsonArray("agents")
                val agents = agentsArray?.map { elem ->
                    val obj = elem.asJsonObject
                    val scope = obj.get("tool_scope")?.asString
                        ?: obj.get("capability")?.asString
                        ?: obj.get("capacity_domain")?.asString ?: "all"
                    AgentAction.SpawnAgent(
                        prompt = obj.get("prompt")?.asString ?: "",
                        toolScope = ToolScope.fromString(scope),
                        maxSteps = obj.get("max_steps")?.asInt ?: 10
                    )
                } ?: emptyList()
                AgentAction.SpawnParallel(agents)
            }
            "finish" -> {
                val answer = json.get("answer")?.asString ?: thought
                AgentAction.Finish(answer)
            }
            else -> null
        }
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
