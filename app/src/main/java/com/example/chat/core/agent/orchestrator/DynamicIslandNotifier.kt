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
     * 动作开始通知
     */
    fun onActionStart(
        action: AgentAction,
        callback: ResponseGenerator.ToolExecutionCallback?
    ) {
        if (callback == null) return
        when (action) {
            is AgentAction.SpawnAgent -> {
                callback.onToolStart("spawn_agent", gson.toJson(mapOf(
                    "prompt" to action.prompt.take(80),
                    "skill_id" to (action.skillId ?: "")
                )))
            }
            is AgentAction.SpawnParallel -> {
                val parallelPrompts = action.agents.map { it.prompt.take(40) }
                val hasDAG = action.agents.any { it.dependsOn.isNotEmpty() }
                callback.onToolStart("spawn_parallel", gson.toJson(mapOf(
                    "count" to action.agents.size,
                    "prompts" to parallelPrompts,
                    "has_dag" to hasDAG
                )))
            }
            is AgentAction.AskUser -> {
                callback.onToolStart("ask_user", gson.toJson(mapOf(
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
        observation: String,
        gatewayResult: GatewayResult,
        callback: ResponseGenerator.ToolExecutionCallback?
    ) {
        if (callback == null) return
        val isError = gatewayResult !is GatewayResult.Success || !gatewayResult.response.success
        when (action) {
            is AgentAction.SpawnAgent -> {
                callback.onToolResult("spawn_agent", observation.take(100), isError)
            }
            is AgentAction.SpawnParallel -> {
                if (gatewayResult is GatewayResult.Success) {
                    val results = gatewayResult.rawSubAgentResults
                    val summary = "${results.count { it.success }}/${results.size} 完成"
                    callback.onToolResult("spawn_parallel", summary, isError)
                } else {
                    callback.onToolResult("spawn_parallel", observation.take(100), true)
                }
            }
            is AgentAction.AskUser -> {
                callback.onToolResult("ask_user", observation.take(100), isError)
            }
            else -> {}
        }
    }
}
