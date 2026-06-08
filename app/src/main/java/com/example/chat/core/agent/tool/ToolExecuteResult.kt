package com.example.chat.core.agent.tool

import com.example.chat.core.protocol.InvokeResult

/**
 * 工具执行结果
 */
data class ToolExecuteResult(
    val text: String,
    val serverId: String? = null,
    val invokeResult: InvokeResult? = null,
    val isError: Boolean = false,
    /** 工具执行成功但无实际返回内容（如 MCP 服务器返回空 body） */
    val isEmpty: Boolean = false
)
