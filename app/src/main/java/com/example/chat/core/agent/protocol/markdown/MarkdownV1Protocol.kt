package com.example.chat.core.agent.protocol.markdown

import com.example.chat.core.agent.model.action.AgentAction
import com.example.chat.core.agent.model.action.DecodeResult
import com.example.chat.core.agent.model.action.toRequestAction
import com.example.chat.core.agent.orchestrator.OrchestratorOutputParser
import com.example.chat.core.agent.protocol.AgentProtocol
import com.example.chat.core.agent.protocol.AgentRequest
import com.example.chat.core.agent.protocol.AgentResponse
import com.example.chat.core.agent.protocol.RequestAction
import com.example.chat.core.agent.protocol.ResultStatus
import com.example.chat.core.protocol.ToolCall
import com.example.chat.core.protocol.ToolDefinition

/**
 * V1 Markdown 协议实现
 *
 * 封装现有 OrchestratorOutputParser，将其输出映射为统一的 AgentAction。
 * 这是适配器模式：保持现有解析逻辑不变，仅转换输出格式。
 *
 * 注意：当前架构下编排器走 PlannerToolCallProtocol，markdown 协议仅作为兜底解码器使用，
 * 不再自动注入 prompt 内容。markdownFormatContent 参数保留以兼容历史调用方。
 */
class MarkdownV1Protocol(
    private val parser: OrchestratorOutputParser,
    private val markdownFormatContent: String = ""
) : AgentProtocol {

    override val version: String = "markdown-v1"

    override fun decode(llmOutput: String): AgentRequest? {
        val parsed = parser.parse(llmOutput)
        val action = parsed.action ?: return null
        val requestAction = action.toRequestAction() ?: return null

        return AgentRequest(
            protocolVersion = version,
            thought = parsed.thought,
            confidence = parsed.confidence,
            action = requestAction
        )
    }

    override fun formatInstructions(): String = ""

    override fun decodeToolCalls(toolCalls: List<ToolCall>, thought: String?): AgentRequest? = null

    override fun toolDefinitions(): List<ToolDefinition>? = null

    override fun promptContribution(): String = markdownFormatContent

    override fun formatOutputSection(maxSteps: Int): String {
        return markdownFormatContent.replace("{{maxSteps}}", maxSteps.toString())
    }

    override fun decodeToResult(toolCalls: List<ToolCall>?, content: String): DecodeResult? {
        val parsed = parser.parse(content)
        val action = parsed.action ?: return null
        return DecodeResult(
            action = action,
            thought = parsed.thought,
            confidence = parsed.confidence
        )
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