package com.example.chat.core.agent.orchestrator

import com.example.chat.core.agent.gateway.GatewayResult
import com.example.chat.core.agent.model.action.AgentAction
import com.example.chat.core.agent.model.action.PlannedStep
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
     * 规划阶段开始通知
     *
     * 在 Planner 生成计划期间，显示"正在规划"的灵动岛卡片，
     * 让用户在规划阶段也能看到进度反馈。
     *
     * 不传用户问题作为 prompt_preview，避免与聊天界面语义重复。
     * 卡片标题直接显示"正在规划任务"，用户一看就知道当前在做什么。
     */
    fun onPlanningStart(
        sessionId: String,
        callback: ResponseGenerator.ToolExecutionCallback?
    ) {
        if (callback == null) return
        callback.onToolStart("planning", gson.toJson(mapOf(
            "session_id" to sessionId,
            "agent_id" to "planner"
        )))
    }

    /**
     * 规划阶段完成通知
     *
     * 将规划卡片更新为完成状态，附带规划结果摘要。
     * summary 中包含具体步骤描述，让用户知道 Planner 决定调用什么工具。
     */
    fun onPlanningEnd(
        sessionId: String,
        planSteps: List<PlannedStep>,
        callback: ResponseGenerator.ToolExecutionCallback?
    ) {
        if (callback == null) return
        val summary = buildPlanSummary(planSteps)
        callback.onToolResult("planning", gson.toJson(mapOf(
            "session_id" to sessionId,
            "agent_id" to "planner",
            "summary" to summary,
            "success" to true
        )), isError = false)
    }

    /**
     * 构建规划结果摘要
     *
     * 格式：步骤概要，让用户知道 Planner 决定做什么。
     * 例如："①天气查询 ②路线规划" 或 "直接回答"
     */
    private fun buildPlanSummary(steps: List<PlannedStep>): String {
        if (steps.isEmpty()) return "直接回答"
        val nonTerminal = steps.filter { !it.isTerminal() }
        if (nonTerminal.isEmpty()) return "直接回答"
        val labels = nonTerminal.mapIndexed { i, step ->
            val label = when (val action = step.action) {
                is AgentAction.SpawnAgent -> {
                    val skill = action.skillId ?: "通用"
                    "${skill}→${step.description.take(8)}"
                }
                is AgentAction.SpawnParallel -> {
                    val count = action.agents.size
                    "并行${count}任务"
                }
                else -> step.description.take(10)
            }
            "${i + 1}.$label"
        }
        return labels.joinToString(" ")
    }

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
