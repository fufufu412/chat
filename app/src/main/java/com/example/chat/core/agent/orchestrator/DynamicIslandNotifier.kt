package com.example.chat.core.agent.orchestrator

import com.example.chat.core.agent.gateway.GatewayResult
import com.example.chat.core.agent.model.action.AgentAction
import com.example.chat.core.response.ResponseGenerator
import com.google.gson.Gson

/**
 * 灵动岛 UI 通知组件
 *
 * 从 OrchestratorAgent 主循环中提取，负责：
 * - 动作开始时通知灵动岛（显示执行中状态）
 * - 动作完成时通知灵动岛（显示结果）
 */
class DynamicIslandNotifier(private val gson: Gson) {

    /**
     * 子 Agent 信息，用于灵动岛显示
     */
    data class AgentInfo(
        val agentId: String,        // 唯一标识
        val skillId: String?,       // skill 类型
        val promptPreview: String   // 任务摘要
    )

    /**
     * 动作开始通知
     */
    fun onActionStart(
        action: AgentAction,
        sessionId: String,
        callback: ResponseGenerator.ToolExecutionCallback?
    ) {
        if (callback == null) return
        when (action) {
            is AgentAction.SpawnAgent -> {
                callback.onToolStart("spawn_agent", gson.toJson(mapOf(
                    "session_id" to sessionId,
                    "agent_id" to "agent_0",
                    "skill_id" to (action.skillId ?: ""),
                    "prompt_preview" to action.prompt.take(20)
                )))
            }
            is AgentAction.SpawnParallel -> {
                val agents = action.agents.mapIndexed { index, agent ->
                    AgentInfo(
                        agentId = "agent_$index",
                        skillId = agent.skillId,
                        promptPreview = agent.prompt.take(20)
                    )
                }
                val hasDAG = action.agents.any { it.dependsOn.isNotEmpty() }
                callback.onToolStart("spawn_parallel", gson.toJson(mapOf(
                    "session_id" to sessionId,
                    "agents" to agents,
                    "has_dag" to hasDAG
                )))
            }
            is AgentAction.AskUser -> {
                callback.onToolStart("ask_user", gson.toJson(mapOf(
                    "session_id" to sessionId,
                    "question" to action.question.take(80)
                )))
            }
            else -> {}
        }
    }

    /**
     * 动作完成通知
     */
    fun onActionResult(
        action: AgentAction,
        sessionId: String,
        observation: String,
        gatewayResult: GatewayResult,
        callback: ResponseGenerator.ToolExecutionCallback?
    ) {
        if (callback == null) return
        val isError = gatewayResult !is GatewayResult.Success || !gatewayResult.response.success
        when (action) {
            is AgentAction.SpawnAgent -> {
                callback.onToolResult("spawn_agent", gson.toJson(mapOf(
                    "session_id" to sessionId,
                    "agent_id" to "agent_0",
                    "summary" to observation.take(100),
                    "success" to !isError
                )), isError)
            }
            is AgentAction.SpawnParallel -> {
                if (gatewayResult is GatewayResult.Success) {
                    val results = gatewayResult.rawSubAgentResults
                    val summary = "${results.count { it.success }}/${results.size} 完成"
                    callback.onToolResult("spawn_parallel", gson.toJson(mapOf(
                        "session_id" to sessionId,
                        "summary" to summary,
                        "success" to !isError
                    )), isError)
                } else {
                    callback.onToolResult("spawn_parallel", gson.toJson(mapOf(
                        "session_id" to sessionId,
                        "summary" to observation.take(100),
                        "success" to false
                    )), true)
                }
            }
            is AgentAction.AskUser -> {
                callback.onToolResult("ask_user", gson.toJson(mapOf(
                    "session_id" to sessionId,
                    "summary" to observation.take(100),
                    "success" to !isError
                )), isError)
            }
            else -> {}
        }
    }
}
