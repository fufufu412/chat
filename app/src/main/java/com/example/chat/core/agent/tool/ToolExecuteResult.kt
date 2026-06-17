package com.example.chat.core.agent.tool

import com.example.chat.core.protocol.InvokeResult

/**
 * 工具执行结果
 *
 * - [text]  LLM 可见的 Observation，会进入 LLM 上下文并影响 finalAnswer
 * - [extra] 系统内部使用的元数据（如文件路径），不会进入 LLM 视野
 *           通过 [com.example.chat.core.response.ResponseGenerator.ToolExecutionCallback.onToolExtra]
 *           透传给关心它的回调
 */
data class ToolExecuteResult(
    val text: String,
    val serverId: String? = null,
    val invokeResult: InvokeResult? = null,
    val isError: Boolean = false,
    /** 工具执行成功但无实际返回内容（如 MCP 服务器返回空 body） */
    val isEmpty: Boolean = false,
    /**
     * 系统内部元数据（LLM 不可见）。
     * 由实现 [ToolStructuredResult] 的工具返回，ToolExecutor 自动拆分。
     */
    val extra: Map<String, Any?> = emptyMap()
)
