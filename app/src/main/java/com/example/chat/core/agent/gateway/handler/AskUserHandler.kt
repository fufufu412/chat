package com.example.chat.core.agent.gateway.handler

import android.util.Log
import com.example.chat.core.agent.humanassist.AskUserReason
import com.example.chat.core.agent.humanassist.HumanAssistManager
import com.example.chat.core.agent.protocol.AgentResponse
import com.example.chat.core.agent.protocol.AgentResultEntry
import com.example.chat.core.agent.protocol.RequestAction
import com.example.chat.core.agent.protocol.ResultStatus

/**
 * 处理 AskUser 动作：转发到 HumanAssistManager
 */
class AskUserHandler {

    companion object {
        private const val TAG = "AskUserHandler"
    }

    suspend fun handle(
        action: RequestAction.AskUser,
        sessionId: String
    ): AgentResponse {
        return try {
            val response = HumanAssistManager.askUser(
                sessionId = sessionId,
                reason = AskUserReason.AGENT_ASK,
                question = action.question,
                options = action.options ?: emptyList(),
                context = action.context ?: ""
            )

            AgentResponse(
                success = true,
                results = listOf(
                    AgentResultEntry(
                        agentId = null,
                        skillId = "",
                        summary = if (response != null) "用户回复: $response" else "用户未回复（超时或跳过）",
                        status = if (response != null) ResultStatus.SUCCESS else ResultStatus.TIMEOUT
                    )
                )
            )
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.e(TAG, "用户协助请求失败", e)
            AgentResponse(
                success = false,
                results = emptyList(),
                error = "用户协助请求失败: ${e.message}"
            )
        }
    }
}
