package com.example.chat.core.agent.subagent

/**
 * 子代理角色。
 *
 * - [LEAF]：叶子节点，只能执行工具，不能继续委派；
 * - [ORCHESTRATOR]：可继续调用 delegate_tasks 进行分层编排。
 */
enum class SubAgentRole {
    LEAF,
    ORCHESTRATOR
}
