package com.example.chat.core.agent.model.action

import com.example.chat.core.agent.protocol.AgentSpec
import com.example.chat.core.agent.protocol.RequestAction

/**
 * AgentAction ↔ RequestAction 双向转换扩展
 *
 * 这两个密封类是同构的（SpawnAgent、SpawnParallel、Finish、AskUser 一一对应），
 * 转换逻辑集中在此文件，消除各处重复的映射代码。
 */

/** AgentAction → RequestAction（Markdown 解析产出 → Gateway 请求） */
fun AgentAction.toRequestAction(): RequestAction? = when (this) {
    is AgentAction.SpawnAgent -> RequestAction.SpawnAgent(
        skillId = skillId ?: "",
        prompt = prompt,
        maxSteps = maxSteps
    )
    is AgentAction.SpawnParallel -> RequestAction.SpawnParallel(
        agents = agents.map { agent ->
            AgentSpec(
                id = agent.agentId,
                skillId = agent.skillId ?: "",
                prompt = agent.prompt,
                maxSteps = agent.maxSteps,
                dependsOn = agent.dependsOn
            )
        }
    )
    is AgentAction.Finish -> RequestAction.Finish(answer = answer, question = question)
    is AgentAction.AskUser -> RequestAction.AskUser(
        question = question,
        options = options,
        context = context
    )
    is AgentAction.ToolCall -> null // 编排器不应该产出 ToolCall
}

/** RequestAction → AgentAction（Gateway 响应 → ReActStep/DynamicIsland 通知） */
fun RequestAction.toAgentAction(): AgentAction = when (this) {
    is RequestAction.SpawnAgent -> AgentAction.SpawnAgent(
        prompt = prompt,
        maxSteps = maxSteps,
        skillId = skillId
    )
    is RequestAction.SpawnParallel -> AgentAction.SpawnParallel(
        agents = agents.map { spec ->
            AgentAction.SpawnAgent(
                prompt = spec.prompt,
                maxSteps = spec.maxSteps,
                skillId = spec.skillId,
                agentId = spec.id,
                dependsOn = spec.dependsOn
            )
        }
    )
    is RequestAction.Finish -> AgentAction.Finish(answer = answer, question = question)
    is RequestAction.AskUser -> AgentAction.AskUser(
        question = question,
        options = options ?: emptyList(),
        context = context ?: ""
    )
}