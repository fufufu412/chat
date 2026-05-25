package com.example.chat.core.agent.model

import com.example.chat.core.memory.ConversationContext
import com.example.chat.core.response.LocationInfo
import com.example.chat.core.response.ResponseToolCall
import com.example.chat.core.role.BotRole

data class AgentInput(
    val userMessage: String,
    val conversationContext: ConversationContext,
    val role: BotRole,
    val sessionId: String,
    val imageBase64List: List<String> = emptyList(),
    val quotedImageBase64: String? = null,
    val locationInfo: LocationInfo? = null
)

data class AgentOutput(
    val finalAnswer: String,
    val toolCalls: List<ResponseToolCall> = emptyList(),
    val steps: List<ReActStep> = emptyList(),
    val totalTokensUsed: Int = 0
)

data class ReActStep(
    val index: Int,
    val thought: String,
    val action: AgentAction?,
    val observation: String?,
    val durationMs: Long
)

sealed class AgentAction {
    data class SpawnAgent(
        val prompt: String,
        val maxSteps: Int = 10,
        /** 指定使用的 skill ID，子代理将只加载该 skill 及其声明的工具 */
        val skillId: String? = null
    ) : AgentAction()

    data class SpawnParallel(
        val agents: List<SpawnAgent>
    ) : AgentAction()

    data class ToolCall(
        val tool: String,
        val args: Map<String, Any?>
    ) : AgentAction()

    data class Finish(
        val answer: String
    ) : AgentAction()

    data class AskUser(
        val question: String,
        val options: List<String> = emptyList(),
        val context: String = ""
    ) : AgentAction()
}

/**
 * Planner 的输出
 */
data class PlanResult(
    val thought: String,
    val action: AgentAction?,
    val tokensUsed: Int,
    val confidence: Float? = null
)

/**
 * AgentReviewer 的输出
 */
sealed class ReviewDecision {
    object Continue : ReviewDecision()
    data class Retry(val reason: String) : ReviewDecision()
    data class Replan(val feedback: String) : ReviewDecision()
}
