package com.example.chat.core.agent.model

import com.example.chat.core.response.ResponseToolCall

/**
 * Agent 最终输出（Planner-First 架构）
 *
 * 字段比旧版精简：去掉 `steps`（历史记录由 ToolCallRecord 在 session 维度管理），
 * 保留 `toolCalls` 供 UI 渲染工具执行结果卡片。
 */
data class AgentOutput(
    val finalAnswer: String,
    val toolCalls: List<ResponseToolCall> = emptyList(),
    val totalTokensUsed: Int = 0,
    val plannerTokensUsed: Int = 0,
    val executorTokensUsed: Int = 0,
    val contextPromptTokens: Int = 0,
    val isFastPath: Boolean = false,
    val question: String? = null,
    val startedAt: Long = 0L
)
