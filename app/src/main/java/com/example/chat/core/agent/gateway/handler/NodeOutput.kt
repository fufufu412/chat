package com.example.chat.core.agent.gateway.handler

/**
 * DAG 节点输出数据类
 *
 * DAGExecutor 内部使用，存储每个已执行节点的完整输出信息。
 * 借鉴 Dify VariablePool 模式：每个节点的输出自动注册到中心存储，
 * 下游节点通过 {{nodeId.output.field}} 点路径引用。
 *
 * @param summary 自然语言摘要（向后兼容 {{nodeId.result}}）
 * @param output 结构化数据（从 summary 中自动提取的 JSON）
 * @param metadata 执行元信息（success、tokensUsed、stepCount 等）
 */
data class NodeOutput(
    val summary: String,
    val output: Map<String, Any?> = emptyMap(),
    val metadata: Map<String, Any?> = emptyMap()
)
