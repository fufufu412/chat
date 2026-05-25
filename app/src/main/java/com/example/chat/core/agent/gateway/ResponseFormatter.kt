package com.example.chat.core.agent.gateway

import com.example.chat.core.agent.protocol.AgentProtocol
import com.example.chat.core.agent.protocol.AgentResponse

/**
 * 响应格式化器：将 AgentResponse 格式化为注入 scratchpad 的 observation 文本
 */
class ResponseFormatter {

    fun format(response: AgentResponse, protocol: AgentProtocol): String {
        return protocol.encodeResponse(response)
    }
}
