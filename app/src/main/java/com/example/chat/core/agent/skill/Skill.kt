package com.example.chat.core.agent.skill

import com.example.chat.core.agent.model.AgentCallback
import com.example.chat.core.memory.ConversationContext
import com.example.chat.core.response.ResponseToolCall
import com.example.chat.core.response.ToolExecutionHandler
import com.example.chat.core.role.BotRole

interface Skill {
    val id: String
    val name: String
    val description: String
    val maxSteps: Int

    suspend fun execute(
        input: SkillInput,
        toolExecutor: ToolExecutionHandler,
        callback: AgentCallback?
    ): SkillOutput
}

data class SkillInput(
    val userMessage: String,
    val context: ConversationContext,
    val role: BotRole,
    val params: Map<String, Any?> = emptyMap()
)

data class SkillOutput(
    val result: String,
    val toolCalls: List<ResponseToolCall> = emptyList(),
    val success: Boolean,
    val metadata: Map<String, Any> = emptyMap()
)
