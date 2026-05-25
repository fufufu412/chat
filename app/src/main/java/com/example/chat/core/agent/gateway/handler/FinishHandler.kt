package com.example.chat.core.agent.gateway.handler

import com.example.chat.core.agent.protocol.AgentResponse
import com.example.chat.core.agent.protocol.AgentResultEntry
import com.example.chat.core.agent.protocol.RequestAction
import com.example.chat.core.agent.protocol.ResultStatus

/**
 * 处理 Finish 动作：直接包装 answer 为 AgentResponse
 */
class FinishHandler {

    fun handle(action: RequestAction.Finish): AgentResponse {
        return AgentResponse(
            success = true,
            results = listOf(
                AgentResultEntry(
                    agentId = null,
                    skillId = "",
                    summary = action.answer,
                    status = ResultStatus.SUCCESS
                )
            )
        )
    }
}
