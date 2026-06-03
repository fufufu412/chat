package com.example.chat.core.agent.model

import com.example.chat.core.memory.ConversationContext
import com.example.chat.core.response.LocationInfo
import com.example.chat.core.role.BotRole

data class AgentInput(
    val userMessage: String,
    val conversationContext: ConversationContext,
    val role: BotRole,
    val sessionId: String,
    val imageFilePaths: List<String> = emptyList(),
    val attachedFilePaths: List<AttachedFileInfo> = emptyList(),
    val quotedImageBase64: String? = null,
    val locationInfo: LocationInfo? = null,
    // 预处理结果：情感/行为/KG 上下文
    val emotionContext: String? = null,
    val behaviorDescription: String? = null,
    val kgEnhancedContext: String? = null
)

data class AttachedFileInfo(
    val filePath: String,
    val fileName: String,
    val fileType: String,
    val fileSize: Long
)
