package com.example.chat.core.agent.model

import com.example.chat.core.memory.ConversationContext
import com.example.chat.core.response.LocationInfo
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
