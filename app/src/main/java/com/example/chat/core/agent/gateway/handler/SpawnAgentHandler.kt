package com.example.chat.core.agent.gateway.handler

import android.util.Log
import com.example.chat.core.agent.model.AgentCallback
import com.example.chat.core.agent.model.subagent.SubAgentResult
import com.example.chat.core.agent.model.subagent.SubAgentTask
import com.example.chat.core.agent.protocol.AgentResponse
import com.example.chat.core.agent.protocol.AgentResultEntry
import com.example.chat.core.agent.protocol.RequestAction
import com.example.chat.core.agent.protocol.ResultStatus
import com.example.chat.core.agent.sub.SubAgentSpawner
import com.example.chat.core.response.ResponseGenerator

/**
 * 处理 SpawnAgent 动作：创建单个子代理
 */
class SpawnAgentHandler(
    private val spawner: SubAgentSpawner
) {
    companion object {
        private const val TAG = "SpawnAgentHandler"
    }

    /**
     * @param action SpawnAgent 动作
     * @param sessionId 会话 ID
     * @param maxSteps 最大步数上限
     * @param timeoutMs 超时时间
     * @param parentStepIndex 父步骤索引
     * @param callback 回调接口
     * @param toolExecutionCallback 工具执行回调
     * @param enrichPrompt 可选的 prompt 增强函数
     * @return 路由结果，包含 AgentResponse 和原始 SubAgentResult
     */
    suspend fun handle(
        action: RequestAction.SpawnAgent,
        sessionId: String,
        maxSteps: Int = 10,
        timeoutMs: Long = 180_000,
        parentStepIndex: Int = 0,
        callback: AgentCallback? = null,
        toolExecutionCallback: ResponseGenerator.ToolExecutionCallback? = null,
        enrichPrompt: (suspend (String) -> String)? = null
    ): HandlerResult {
        return try {
            val prompt = if (enrichPrompt != null) {
                enrichPrompt(action.prompt)
            } else {
                action.prompt
            }

            val task = SubAgentTask(
                prompt = prompt,
                maxSteps = action.maxSteps.coerceAtMost(maxSteps),
                timeoutMs = timeoutMs,
                skillId = action.skillId,
                sessionId = sessionId
            )

            val result = spawner.spawn(task, parentStepIndex, callback, toolExecutionCallback)

            val response = AgentResponse(
                success = result.success,
                results = listOf(
                    AgentResultEntry(
                        agentId = null,
                        skillId = action.skillId,
                        summary = result.summary,
                        status = if (result.success) ResultStatus.SUCCESS else ResultStatus.FAILED
                    )
                ),
                error = if (!result.success) "子代理执行失败" else null
            )
            HandlerResult(response, listOf(result))
        } catch (e: Exception) {
            Log.e(TAG, "SpawnAgent 执行异常", e)
            HandlerResult(
                AgentResponse(
                    success = false,
                    results = emptyList(),
                    error = "子代理执行异常: ${e.message}"
                )
            )
        }
    }
}
