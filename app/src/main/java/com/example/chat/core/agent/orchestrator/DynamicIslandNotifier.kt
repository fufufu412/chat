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
                    // 不截断：完整任务文本交由灵动岛卡片的跑马灯滚动展示
                    "prompt_preview" to action.prompt
                )))
            }
            is AgentAction.SpawnParallel -> {
                val agents = action.agents.mapIndexed { index, agent ->
                    AgentInfo(
                        agentId = "agent_$index",
                        skillId = agent.skillId,
                        promptPreview = agent.prompt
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
                    // 按子 agent 逐个回传结果，使灵动岛中对应的 Loading 卡片各自结束
                    val agentResults = results.mapIndexed { index, r ->
                        mapOf(
                            "agent_id" to "agent_${r.agentIndex ?: index}",
                            "summary" to r.summary.take(100),
                            "success" to r.success
                        )
                    }
                    callback.onToolResult("spawn_parallel", gson.toJson(mapOf(
                        "session_id" to sessionId,
                        "agent_results" to agentResults
                    )), isError)
                } else {
                    val agentResults = action.agents.mapIndexed { index, _ ->
                        mapOf(
                            "agent_id" to "agent_$index",
                            "summary" to observation.take(100),
                            "success" to false
                        )
                    }
                    callback.onToolResult("spawn_parallel", gson.toJson(mapOf(
                        "session_id" to sessionId,
                        "agent_results" to agentResults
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
