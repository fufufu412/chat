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
     * LLM 可见的结构化业务字段（如 location 工具的 city/lat/lng）。
     * 由实现 [ToolStructuredResult] 的工具填充，sub-agent 透传到 ToolNodeOutput.output，
     * 经 SubAgentExecutionUtils.aggregateStructuredOutput 字段提升后供
     * {{stepN.output.<field>}} 占位符直接命中。
     */
    val structured: Map<String, Any?> = emptyMap(),
    /**
     * 系统内部元数据（LLM 不可见）。
     * 由实现 [ToolStructuredResult] 的工具返回，ToolExecutor 自动拆分。
     */
    val extra: Map<String, Any?> = emptyMap()
)
