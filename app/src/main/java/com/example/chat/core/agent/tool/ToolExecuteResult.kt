package com.example.chat.core.agent.tool

import com.example.chat.core.agent.tool.artifact.ToolArtifact
import com.example.chat.core.protocol.InvokeResult

/**
 * 工具执行结果
 *
 * - [text]  LLM 可见的 Observation，会进入 LLM 上下文并影响 finalAnswer
 * - [extra] 系统内部使用的元数据（如文件路径），不会进入 LLM 视野
 *           通过 [com.example.chat.core.response.ResponseGenerator.ToolExecutionCallback.onToolExtra]
 *           透传给关心它的回调
 * - [isStructured]  P1 协议化重构:text 是否为 `<output ...>...</output>` 协议标签
 *                   协议化标签在 [com.example.chat.core.agent.infra.ObservationUtils] 中
 *                   走信任路径,不参与错误前缀误判 / 不被 200 字符占位
 * - [outputArtifact] P1 协议化重构:协议化产物的 artifact(产物文件)
 *                    通常由 [com.example.chat.core.agent.infra.ObservationEnricher] 填充
 *                    下游 [com.example.chat.core.agent.tool.artifact.ToolInterceptorChain] 监听
 */
data class ToolExecuteResult(
    val text: String,
    val serverId: String? = null,
    /**
     * MCP App UI 资源 URI（如 "ui://local/schedule-app"）。
     * 由 ToolExecutor 从 @ToolMethod 注解元数据查得，McpAppInterceptor 直接消费，
     * 避免拦截器二次查询注册表。未来扩展为 UiMeta（ttl/replacePolicy/...）时同理。
     */
    val mcpAppUri: String? = null,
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
    val extra: Map<String, Any?> = emptyMap(),
    /** P1 协议化重构:text 是否为 `<output ...>...</output>` 协议标签(由 ObservationEnricher / 工具侧声明) */
    val isStructured: Boolean = false,
    /** P1 协议化重构:协议化产物的 artifact(供 UI 渲染产物卡片) */
    val outputArtifact: ToolArtifact? = null
)
