package com.example.chat.core.agent.protocol.markdown

import com.example.chat.core.agent.model.action.AgentAction
import com.example.chat.core.agent.orchestrator.OrchestratorOutputParser
import com.example.chat.core.agent.protocol.AgentProtocol
import com.example.chat.core.agent.protocol.AgentRequest
import com.example.chat.core.agent.protocol.AgentResponse
import com.example.chat.core.agent.protocol.AgentResultEntry
import com.example.chat.core.agent.protocol.AgentSpec
import com.example.chat.core.agent.protocol.RequestAction
import com.example.chat.core.agent.protocol.ResultStatus
import com.example.chat.core.protocol.ToolCall
import com.example.chat.core.protocol.ToolDefinition

/**
 * V1 Markdown 协议实现
 *
 * 封装现有 OrchestratorOutputParser，将其输出映射为统一的 AgentRequest。
 * 这是适配器模式：保持现有解析逻辑不变，仅转换输出格式。
 */
class MarkdownV1Protocol(
    private val parser: OrchestratorOutputParser
) : AgentProtocol {

    override val version: String = "markdown-v1"

    override fun decode(llmOutput: String): AgentRequest? {
        val parsed = parser.parse(llmOutput)
        val action = parsed.action ?: return null

        val requestAction = mapAction(action) ?: return null

        return AgentRequest(
            protocolVersion = version,
            thought = parsed.thought,
            confidence = parsed.confidence,
            action = requestAction
        )
    }

    override fun formatInstructions(): String {
        // Phase 1：格式说明仍由 orchestrator_system_template.json 模板提供
        // Phase 2 时将格式说明迁移到这里
        return ""
    }

    override fun decodeToolCalls(toolCalls: List<ToolCall>, thought: String?): AgentRequest? = null

    override fun toolDefinitions(): List<ToolDefinition>? = null

    override fun encodeResponse(response: AgentResponse): String {
        if (!response.success && response.error != null) {
            return "执行失败: ${response.error}"
        }

        return buildString {
            val successCount = response.results.count { it.status == ResultStatus.SUCCESS }
            val failCount = response.results.size - successCount

            if (response.results.size > 1) {
                if (failCount > 0) {
                    appendLine("[并行结果] $successCount/${response.results.size} 成功，$failCount 失败")
                }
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

    /**
     * 将现有 AgentAction 映射为新的 RequestAction
     */
    private fun mapAction(action: AgentAction): RequestAction? {
        return when (action) {
            is AgentAction.SpawnAgent -> RequestAction.SpawnAgent(
                skillId = action.skillId ?: "",
                prompt = action.prompt,
                maxSteps = action.maxSteps
            )
            is AgentAction.SpawnParallel -> RequestAction.SpawnParallel(
                agents = action.agents.map { agent ->
                    AgentSpec(
                        id = agent.agentId,
                        skillId = agent.skillId ?: "",
                        prompt = agent.prompt,
                        maxSteps = agent.maxSteps,
                        dependsOn = agent.dependsOn
                    )
                }
            )
            is AgentAction.Finish -> RequestAction.Finish(
                answer = action.answer
            )
            is AgentAction.AskUser -> RequestAction.AskUser(
                question = action.question,
                options = action.options,
                context = action.context
            )
            is AgentAction.ToolCall -> {
                // 编排器不应该产出 ToolCall，忽略
                null
            }
        }
    }
}
