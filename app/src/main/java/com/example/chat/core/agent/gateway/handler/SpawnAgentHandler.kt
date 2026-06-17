package com.example.chat.core.agent.gateway.handler

import android.util.Log
import com.example.chat.core.agent.model.AgentCallback
import com.example.chat.core.agent.model.config.AgentConfig
import com.example.chat.core.agent.model.subagent.SubAgentResult
import com.example.chat.core.agent.model.subagent.SubAgentTask
import com.example.chat.core.agent.protocol.AgentResponse
import com.example.chat.core.agent.protocol.AgentResultEntry
import com.example.chat.core.agent.protocol.RequestAction
import com.example.chat.core.agent.protocol.ResultStatus
import com.example.chat.core.agent.sub.SubAgentSpawner
import com.example.chat.core.response.ResponseGenerator
import com.example.chat.infra.storage.PreferencesStorage

/**
 * 处理 SpawnAgent 动作：创建单个子代理
 *
 * Token 预算管理：
 * - 上下文预算由 AgentConfig.subAgentContextWindowBudget 作为上限
 * - 实际值取 contextBudget 和模型上下文窗口的较小值（resolveContextBudget()）
 * - MessageHistoryManager 负责上下文压缩
 */
class SpawnAgentHandler(
    private val spawner: SubAgentSpawner,
    private val config: AgentConfig = AgentConfig(),
    private val preferencesStorage: PreferencesStorage? = null  // 可选，DI场景由注入提供
) {
    companion object {
        private const val TAG = "SpawnAgentHandler"

        /** 禁止被委派的 system 域 skill（防止编排器自委派） */
        private val BLOCKED_SKILL_IDS = setOf(
            "orchestrator_agent",
            "orchestrator_markdown_output",
            "orchestrator_toolcall_format",
            "subagent_plan_format"
        )

        /** 设备操控类 skill，需要更多迭代步数 */
        private val DEVICE_CONTROL_SKILL_IDS = setOf(
            "device_control_a11y",
            "device_control_vision"
        )

        /** 设备操控类 skill 的最低步数保障 */
        private const val DEVICE_CONTROL_MIN_STEPS = 20

        /** 根据 skillId 确定合适的 maxSteps（设备操控需要更多步数） */
        fun resolveMaxSteps(skillId: String?, defaultMax: Int): Int {
            return when (skillId) {
                in DEVICE_CONTROL_SKILL_IDS -> defaultMax.coerceAtLeast(DEVICE_CONTROL_MIN_STEPS)
                else -> defaultMax
            }
        }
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
        maxSteps: Int = AgentConfig.DEFAULT_SUB_AGENT_MAX_STEPS,
        timeoutMs: Long = 180_000,
        parentStepIndex: Int = 0,
        callback: AgentCallback? = null,
        toolExecutionCallback: ResponseGenerator.ToolExecutionCallback? = null,
        enrichPrompt: (suspend (String) -> String)? = null,
        messageId: String? = null
    ): HandlerResult {
        // 拦截自委派：禁止编排器委派给 system 域 skill
        if (action.skillId in BLOCKED_SKILL_IDS) {
            Log.w(TAG, "拦截自委派: skill_id=${action.skillId}，返回错误提示")
            return HandlerResult(
                AgentResponse(
                    success = false,
                    results = listOf(
                        AgentResultEntry(
                            agentId = null,
                            skillId = action.skillId,
                            summary = "错误: ${action.skillId} 是系统内部 skill，不可作为委派目标。请从可用能力域中选择正确的 skill_id（如 news_query、app_manage 等）",
                            status = ResultStatus.FAILED
                        )
                    ),
                    error = "skill_id 无效: ${action.skillId} 不可委派"
                )
            )
        }

        return try {
            val prompt = if (enrichPrompt != null) {
                enrichPrompt(action.prompt)
            } else {
                action.prompt
            }

            val task = SubAgentTask(
                prompt = prompt,
                maxSteps = resolveMaxSteps(action.skillId, maxSteps),
                timeoutMs = timeoutMs,
                skillId = action.skillId,
                sessionId = sessionId,
                // 使用统一配置的上下文预算和输出限制
                contextBudget = config.subAgentContextWindowBudget,
                maxOutputTokens = config.subAgentMaxOutputTokens,
                messageId = messageId,
                // 传入当前模型信息，用于动态解析上下文预算
                modelId = preferencesStorage?.currentModelId,
                provider = preferencesStorage?.currentProvider
            )

            val result = spawner.spawn(task, parentStepIndex, callback, toolExecutionCallback)

            val response = AgentResponse(
                success = result.success,
                results = listOf(
                    AgentResultEntry(
                        agentId = null,
                        skillId = action.skillId,
                        summary = result.summary,
                        // P1-数据-5: 透传结构化 output，避免单代理结果丢失
                        output = result.output,
                        status = if (result.success) ResultStatus.SUCCESS else ResultStatus.FAILED
                    )
                ),
                error = if (!result.success) "子代理执行失败" else null
            )
            HandlerResult(response, listOf(result))
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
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
