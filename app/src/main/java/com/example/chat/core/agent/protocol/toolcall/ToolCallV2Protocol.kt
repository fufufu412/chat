package com.example.chat.core.agent.protocol.toolcall

import android.util.Log
import com.example.chat.core.agent.model.action.DecodeResult
import com.example.chat.core.agent.model.action.toAgentAction
import com.example.chat.core.agent.protocol.AgentProtocol
import com.example.chat.core.agent.protocol.AgentRequest
import com.example.chat.core.agent.protocol.AgentResponse
import com.example.chat.core.agent.protocol.ResultStatus
import com.example.chat.core.agent.protocol.toolcall.executor.AskUserTool
import com.example.chat.core.agent.protocol.toolcall.executor.FinishTool
import com.example.chat.core.agent.protocol.toolcall.executor.SpawnAgentTool
import com.example.chat.core.agent.protocol.toolcall.executor.SpawnParallelTool
import com.example.chat.core.protocol.ToolCall
import com.example.chat.core.protocol.ToolDefinition
import com.google.gson.Gson

/**
 * V2 Tool Call 协议实现
 *
 * 使用 OpenAI function calling 格式，LLM 直接输出结构化 tool_calls。
 * 消除 Markdown 解析的脆弱性，提供精确的参数校验。
 *
 * @param availableSkillIds 当前可用的 skill ID 列表，注入到 spawn_agent 的参数描述中
 * @param toolCallFormatContent 从 orchestrator_toolcall_format.md 加载的格式说明内容
 */
class ToolCallV2Protocol(
    private val availableSkillIds: List<String> = emptyList(),
    private val gson: Gson = Gson(),
    private val toolCallFormatContent: String = ""
) : AgentProtocol {

    companion object {
        private const val TAG = "ToolCallV2Protocol"

        /** 内置默认值，仅在 skill 文件加载失败时使用 */
        private const val DEFAULT_FORMAT_INSTRUCTIONS = """## 输出方式：Tool Calling（强制）
你必须通过调用工具（function calling）来执行操作，不要在文本中输出 ## Action 或 Markdown 格式的指令。
每一步只调用一个工具。在 content 中输出你的分析思考（Thought），然后调用对应的工具。"""
    }

    override val version: String = "toolcall-v2"

    /** 注册的工具列表，按 name 索引 */
    private val tools: Map<String, OrchestratorTool> = buildTools()

    private fun buildTools(): Map<String, OrchestratorTool> {
        val toolList = listOf(
            SpawnAgentTool(availableSkillIds, gson),
            SpawnParallelTool(gson),
            FinishTool(gson),
            AskUserTool(gson)
        )
        return toolList.associateBy { it.name }
    }

    /** V2 不解析文本输出 */
    override fun decode(llmOutput: String): AgentRequest? = null

    /**
     * 解码 LLM 返回的 tool_calls 为统一 AgentRequest
     *
     * 取第一个 tool_call，查找对应的 OrchestratorTool 进行解码
     */
    override fun decodeToolCalls(toolCalls: List<ToolCall>, thought: String?): AgentRequest? {
        if (toolCalls.isEmpty()) return null

        val toolCall = toolCalls.first()
        val functionName = toolCall.function.name
        val argsJson = toolCall.function.arguments

        Log.d(TAG, "解码 tool_call: $functionName, args length: ${argsJson.length}")

        val tool = tools[functionName]
        if (tool == null) {
            Log.w(TAG, "未知工具: $functionName, 已注册工具: ${tools.keys}")
            return null
        }

        val action = try {
            tool.decode(argsJson)
        } catch (e: Exception) {
            Log.e(TAG, "tool_call 参数解析失败: $functionName", e)
            return null
        }

        return AgentRequest(
            protocolVersion = version,
            thought = thought,
            confidence = null,
            action = action
        )
    }

    /**
     * Tool Call 模式的格式说明
     *
     * 优先使用从 skill 文件加载的内容，回退到内置默认值。
     * 可用技能列表动态追加。
     */
    override fun formatInstructions(): String {
        val base = toolCallFormatContent.ifEmpty { DEFAULT_FORMAT_INSTRUCTIONS }
        return if (availableSkillIds.isNotEmpty()) {
            "$base\n\n## 可用技能 (skill_id)\n${availableSkillIds.joinToString("\n") { "- $it" }}"
        } else {
            base
        }
    }

    override fun promptContribution(): String = formatInstructions()

    /** Tool Call 模式不需要模板内的 Markdown 格式说明 */
    override fun formatOutputSection(maxSteps: Int): String = ""

    override fun decodeToResult(toolCalls: List<ToolCall>?, content: String): DecodeResult? {
        if (toolCalls.isNullOrEmpty()) return null
        val request = decodeToolCalls(toolCalls, null) ?: return null
        val agentAction = request.action.toAgentAction()
        return DecodeResult(
            action = agentAction,
            thought = request.thought ?: content.ifEmpty { "" },
            confidence = request.confidence
        )
    }

    /**
     * 返回所有已注册工具的定义
     */
    override fun toolDefinitions(): List<ToolDefinition> {
        return tools.values.map { it.definition() }
    }

    override fun encodeResponse(response: AgentResponse): String {
        if (!response.success && response.error != null) {
            return "执行失败: ${response.error}"
        }

        return buildString {
            val successCount = response.results.count { it.status == ResultStatus.SUCCESS }
            val failCount = response.results.size - successCount

            if (response.results.size > 1 && failCount > 0) {
                appendLine("[并行结果] $successCount/${response.results.size} 成功，$failCount 失败")
            }

            response.results.forEach { entry ->
                val status = when (entry.status) {
                    ResultStatus.SUCCESS -> "成功"
                    ResultStatus.FAILED -> "失败"
                    ResultStatus.TIMEOUT -> "超时"
                }
                val agentLabel = entry.agentId ?: entry.skillId
                appendLine("[$status 子agent $agentLabel] ${entry.summary}")
            }
        }.trimEnd()
    }
}