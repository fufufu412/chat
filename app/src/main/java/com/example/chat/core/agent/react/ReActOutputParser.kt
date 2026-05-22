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
        return try {
            val jsonStr = extractJson(content)
            val json = gson.fromJson(jsonStr, JsonObject::class.java)

            val thought = json.get("thought")?.asString ?: content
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

            ParsedReActOutput(thought, action)
        } catch (e: Exception) {
            Log.w(TAG, "JSON 解析失败: ${e.message}")
            val naturalText = content.substringBefore("{").trim()
            val fallbackAnswer = if (naturalText.length > 10) naturalText else "抱歉，我需要重新思考一下"
            ParsedReActOutput(thought = fallbackAnswer, action = AgentAction.Finish(fallbackAnswer))
        }
    }

    private fun extractJson(content: String): String {
        val codeBlockRegex = Regex("```json\\s*\\n?(.*?)\\n?```", RegexOption.DOT_MATCHES_ALL)
        codeBlockRegex.find(content)?.let { return it.groupValues[1].trim() }

        val jsonRegex = Regex("\\{.*}", RegexOption.DOT_MATCHES_ALL)
        jsonRegex.find(content)?.let { return it.value.trim() }

        return content
    }
}
