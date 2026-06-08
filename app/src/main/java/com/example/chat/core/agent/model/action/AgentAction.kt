package com.example.chat.core.agent.model.action

/**
 * Agent 动作的密封类
 *
 * 表示编排器或子代理在每一步可执行的动作类型。
 */
sealed class AgentAction {
    data class SpawnAgent(
        val prompt: String,
        val maxSteps: Int = 10,
        /** 指定使用的 skill ID，子代理将只加载该 skill 及其声明的工具 */
        val skillId: String? = null,
        /** DAG 节点 ID，用于 spawn_parallel 中声明依赖关系 */
        val agentId: String? = null,
        /** 依赖的前置 agent ID 列表，前置 agent 完成后其结果会注入到本 agent 的 prompt 中 */
        val dependsOn: List<String> = emptyList()
    ) : AgentAction()

    data class SpawnParallel(
        val agents: List<SpawnAgent>
    ) : AgentAction()

    data class ToolCall(
        val tool: String,
        val args: Map<String, Any?>
    ) : AgentAction()

    data class Finish(
        val answer: String,
        val question: String? = null  // 用户的原始问题，用于润色器上下文
    ) : AgentAction()

    data class AskUser(
        val question: String,
        val options: List<String> = emptyList(),
        val context: String = ""
    ) : AgentAction()
}
