package com.example.chat.core.agent.tool

import com.example.chat.core.protocol.InvokeResult

/**
 * 工具执行结果
 */
data class ToolExecuteResult(
    val text: String,
    val serverId: String? = null,
    val invokeResult: InvokeResult? = null,
    val isError: Boolean = false
)
