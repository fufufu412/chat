package com.example.chat.core.agent.sub.model

/**
 * SubAgent 专用动作密封类（独立于编排器的 AgentAction/RequestAction）
 *
 * 三种动作：
 * - ExecuteDAG: 带依赖关系的多工具批量执行
 * - ExecuteSingle: 单工具直接执行
 * - Finish: 任务完成
 */
sealed class SubAgentAction {
    /** 执行工具 DAG（通过 execute_tools 元工具生成） */
    data class ExecuteDAG(val nodes: List<ToolCallNode>) : SubAgentAction()

    /** 执行单个工具（LLM 直接调用真实工具） */
    data class ExecuteSingle(val tool: String, val args: Map<String, Any?>) : SubAgentAction()

    /** 任务完成 */
    data class Finish(val answer: String) : SubAgentAction()

    /** 向用户提问（挂起等待用户回复后继续执行） */
    data class AskUser(
        val question: String,
        val options: List<String> = emptyList(),
        val context: String = ""
    ) : SubAgentAction()
}

/**
 * 工具 DAG 中的节点
 */
data class ToolCallNode(
    val id: String,
    val tool: String,
    val args: Map<String, Any?>,
    val dependsOn: List<String> = emptyList()
)

/**
 * 单个工具节点的执行输出
 */
data class ToolNodeOutput(
    val nodeId: String,
    val result: String,
    val isError: Boolean,
    /** 从 result 中提取的结构化数据 */
    val output: Map<String, Any?> = emptyMap(),
    val durationMs: Long = 0,
    /** 工具执行成功但无实际返回内容 */
    val isEmpty: Boolean = false
)

/**
 * 整个 DAG 的执行结果
 */
data class ToolDAGResult(
    val nodeOutputs: Map<String, ToolNodeOutput>,
    val allSuccess: Boolean,
    /** 分层执行顺序，用于日志 */
    val executionOrder: List<List<String>> = emptyList()
)

/**
 * 一次 DAG 迭代的完整记录（替代 WorkingMemory 中的 PlanStep）
 */
data class DAGIterationRecord(
    val iteration: Int,
    val nodes: List<ToolCallNode>,
    val results: Map<String, ToolNodeOutput>,
    val reviewFeedback: String? = null
)
