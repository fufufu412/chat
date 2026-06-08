package com.example.chat.core.agent.orchestrator

import android.util.Log
import com.example.chat.core.agent.model.action.AgentAction
import com.example.chat.core.agent.model.config.ProtocolVersion
import com.example.chat.core.agent.parser.MarkdownActionParser
import com.example.chat.core.agent.parser.ProtocolVersionDetector
import com.google.gson.Gson
import com.google.gson.JsonObject
import javax.inject.Inject
import javax.inject.Singleton

/**
 * 主 agent 输出解析器
 *
 * 解析 LLM 输出为 spawn_agent / spawn_parallel / finish 动作。
 * Markdown 优先，JSON 回退。
 */
@Singleton
class OrchestratorOutputParser @Inject constructor(private val gson: Gson) {

    companion object {
        private const val TAG = "OrchestratorOutputParser"

        /**
         * 判断 answer 是否是占位描述而非真正的最终回复。
         *
         * 占位描述的特征：
         * - 包含 "根据...查询/获取" 等动作性描述
         * - 包含 "返回..." 等指令性描述
         * - 不包含实际的回答内容
         *
         * 共享逻辑：OrchestratorAgent 和 OrchestratorPlanner 都使用此方法。
         */
        fun isPlaceholderAnswer(answer: String): Boolean {
            val trimmed = answer.trim()
            if (trimmed.isEmpty()) return true

            val placeholderPatterns = listOf(
                "根据.*查询",
                "根据.*获取",
                "返回.*天气",
                "返回.*结果",
                "expected.outcome",
                "根据获取到的",
                "根据用户所在",
            )

            return placeholderPatterns.any { pattern ->
                trimmed.contains(Regex(pattern, RegexOption.IGNORE_CASE))
            }
        }
    }

    data class ParsedOutput(
        val thought: String,
        val action: AgentAction?,
        val confidence: Float? = null,
        /** 检测到的协议版本号（无版本字段时为 1） */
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
            Log.i(TAG, "检测到协议版本: v$detectedVersion")
        }

        // 版本兼容性校验
        val (isCompatible, diagnostic) = ProtocolVersionDetector.validateVersion(kv, detectedVersion)
        if (!isCompatible) {
            Log.w(TAG, "协议版本兼容性问题: $diagnostic")
            // 不直接返回 null，仍尝试解析（宽容策略）
        }

        // type 只取第一行，防止 YAML 列表内容被追加导致匹配失败
        val type = kv["type"]?.lines()?.firstOrNull()?.trim()
        if (type == null) {
            Log.w(TAG, "Markdown 解析失败: Action 段缺少 type 字段, keys=${kv.keys}, version=v$detectedVersion")
            return null
        }

        // 提取置信度：从 Action 区的 confidence 字段或从 Thought 中匹配
        val confidence = kv["confidence"]?.toFloatOrNull()
            ?: extractConfidenceFromThought(thought)

        val action = when (type) {
            "spawn_agent" -> {
                val prompt = kv["prompt"] ?: ""
                val maxSteps = kv["max_steps"]?.toIntOrNull() ?: 10
                val skillId = kv["skill_id"]
                AgentAction.SpawnAgent(prompt, maxSteps, skillId)
            }
            "spawn_parallel" -> {
                val subSections = MarkdownActionParser.parseSubSections(actionSection)
                val agents = subSections.map { sub ->
                    val dependsOnRaw = sub["depends_on"]?.trim() ?: ""
                    val dependsOn = if (dependsOnRaw.isNotEmpty()) {
                        dependsOnRaw.split(",").map { it.trim() }.filter { it.isNotEmpty() }
                    } else emptyList()
                    AgentAction.SpawnAgent(
                        prompt = sub["prompt"] ?: "",
                        maxSteps = sub["max_steps"]?.toIntOrNull() ?: 10,
                        skillId = sub["skill_id"],
                        agentId = sub["id"]?.trim(),
                        dependsOn = dependsOn
                    )
                }
                AgentAction.SpawnParallel(agents)
            }
            "finish" -> {
                val answer = kv["answer"] ?: thought
                AgentAction.Finish(answer)
            }
            "ask_user" -> {
                val question = kv["question"] ?: ""
                val options = kv["options"]?.split(",")?.map { it.trim() }?.filter { it.isNotEmpty() } ?: emptyList()
                val ctx = kv["context"] ?: ""
                AgentAction.AskUser(question, options, ctx)
            }
            else -> {
                // 未知 type：根据版本给出不同诊断
                if (detectedVersion > ProtocolVersion.CURRENT) {
                    Log.w(TAG, "未知 type='$type'，可能来自更高版本协议 v$detectedVersion（当前支持到 v${ProtocolVersion.CURRENT}）")
                } else {
                    Log.w(TAG, "未知 type='$type'，协议版本 v$detectedVersion")
                }
                null
            }
        }

        return ParsedOutput(thought, action, confidence, detectedVersion)
    }

    /**
     * 从 Thought 文本中提取置信度数值
     * 支持格式：confidence: 0.95 / 置信度: 0.9 / [confidence=0.85]
     */
    private fun extractConfidenceFromThought(thought: String): Float? {
        val patterns = listOf(
            Regex("""confidence\s*[:=]\s*([\d.]+)""", RegexOption.IGNORE_CASE),
            Regex("""置信度\s*[:：=]\s*([\d.]+)"""),
            Regex("""\[confidence\s*=\s*([\d.]+)]""", RegexOption.IGNORE_CASE)
        )
        for (pattern in patterns) {
            pattern.find(thought)?.groupValues?.get(1)?.toFloatOrNull()?.let {
                if (it in 0f..1f) return it
            }
        }
        return null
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

        Log.e(TAG, "输出解析全部失败，降级为 Finish。content=${content.take(300)}")
        val naturalText = content.substringBefore("{").trim()
        val fallbackAnswer = if (naturalText.length > 10) naturalText else "抱歉，我需要重新思考一下"
        return ParsedOutput(thought = "[解析失败] $fallbackAnswer", action = AgentAction.Finish(fallbackAnswer))
    }

    private fun parseJsonObject(json: JsonObject, originalContent: String): ParsedOutput {
        // 兼容大小写 key: thought / Thought
        val thought = json.get("thought")?.asString
            ?: json.get("Thought")?.asString
            ?: originalContent

        // 获取 action 字段（兼容大小写，也兼容 "type" 作为 action key）
        val actionKey = when {
            json.has("action") -> "action"
            json.has("Action") -> "Action"
            json.has("type") -> "type"
            json.has("Type") -> "Type"
            else -> null
        }

        if (actionKey != null) {
            // 尝试嵌套格式: {"thought": "...", "action": {"type": "spawn_agent", ...}}
            val actionObj = try { json.getAsJsonObject(actionKey) } catch (_: Exception) { null }
            if (actionObj != null) {
                val action = parseActionObject(actionObj, thought)
                if (action != null) return ParsedOutput(thought, action)
            }

            // 兼容扁平格式: {"action": "spawn_agent", "capability": "local", "prompt": "...", "max_steps": 5}
            val actionType = try { json.get(actionKey)?.asString } catch (_: Exception) { null }
            if (actionType != null) {
                val action = parseFlatAction(json, actionType, thought)
                if (action != null) return ParsedOutput(thought, action)
            }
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
                val maxSteps = actionObj.get("max_steps")?.asInt ?: 10
                val skillId = actionObj.get("skill_id")?.asString
                AgentAction.SpawnAgent(prompt, maxSteps, skillId)
            }
            "spawn_parallel" -> {
                val agentsArray = actionObj.getAsJsonArray("agents")
                val agents = agentsArray?.map { elem ->
                    val obj = elem.asJsonObject
                    val dependsOnArr = obj.getAsJsonArray("depends_on")
                    val dependsOn = dependsOnArr?.map { it.asString } ?: emptyList()
                    AgentAction.SpawnAgent(
                        prompt = obj.get("prompt")?.asString ?: "",
                        maxSteps = obj.get("max_steps")?.asInt ?: 10,
                        skillId = obj.get("skill_id")?.asString,
                        agentId = obj.get("id")?.asString,
                        dependsOn = dependsOn
                    )
                } ?: emptyList()
                AgentAction.SpawnParallel(agents)
            }
            "finish" -> {
                val answer = actionObj.get("answer")?.asString ?: thought
                AgentAction.Finish(answer)
            }
            "ask_user" -> {
                val question = actionObj.get("question")?.asString ?: ""
                val options = actionObj.getAsJsonArray("options")?.map { it.asString } ?: emptyList()
                val ctx = actionObj.get("context")?.asString ?: ""
                AgentAction.AskUser(question, options, ctx)
            }
            else -> null
        }
    }

    /**
     * 解析扁平格式，兼容两种变体:
     * - {"action": "spawn_agent", "capability": "local", "prompt": "...", "max_steps": 5}
     * - {"action": "spawn_agent", "params": {"capability": "local", "prompt": "...", "max_steps": 15}}
     */
    private fun parseFlatAction(json: JsonObject, actionType: String, thought: String): AgentAction? {
        // 兼容 params 嵌套: 如果存在 params 对象，将其字段合并到顶层查找
        val params = try { json.getAsJsonObject("params") } catch (_: Exception) { null }

        fun getString(vararg keys: String): String? {
            for (key in keys) {
                json.get(key)?.asString?.let { return it }
                params?.get(key)?.asString?.let { return it }
            }
            return null
        }

        fun getInt(key: String, altKey: String? = null, default: Int): Int {
            json.get(key)?.asInt?.let { return it }
            params?.get(key)?.asInt?.let { return it }
            if (altKey != null) {
                json.get(altKey)?.asInt?.let { return it }
                params?.get(altKey)?.asInt?.let { return it }
            }
            return default
        }

        return when (actionType) {
            "spawn_agent" -> {
                val prompt = getString("prompt", "Prompt") ?: ""
                val maxSteps = getInt("max_steps", "MaxSteps", 10)
                val skillId = getString("skill_id", "SkillId")
                AgentAction.SpawnAgent(prompt, maxSteps, skillId)
            }
            "spawn_parallel" -> {
                val agentsArray = json.getAsJsonArray("agents")
                    ?: params?.getAsJsonArray("agents")
                val agents = agentsArray?.map { elem ->
                    val obj = elem.asJsonObject
                    val dependsOnArr = try { obj.getAsJsonArray("depends_on") } catch (_: Exception) { null }
                    val dependsOn = dependsOnArr?.map { it.asString } ?: emptyList()
                    AgentAction.SpawnAgent(
                        prompt = obj.get("prompt")?.asString ?: "",
                        maxSteps = obj.get("max_steps")?.asInt ?: 10,
                        skillId = obj.get("skill_id")?.asString,
                        agentId = obj.get("id")?.asString,
                        dependsOn = dependsOn
                    )
                } ?: emptyList()
                AgentAction.SpawnParallel(agents)
            }
            "finish" -> {
                val answer = getString("answer", "Answer") ?: thought
                AgentAction.Finish(answer)
            }
            "ask_user" -> {
                val question = getString("question", "Question") ?: ""
                val optionsStr = getString("options", "Options") ?: ""
                val options = optionsStr.split(",").map { it.trim() }.filter { it.isNotEmpty() }
                val ctx = getString("context", "Context") ?: ""
                AgentAction.AskUser(question, options, ctx)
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
