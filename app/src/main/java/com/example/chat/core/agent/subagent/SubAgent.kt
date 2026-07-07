package com.example.chat.core.agent.subagent

import android.util.Log
import com.example.chat.core.agent.model.AgentInput
import com.example.chat.core.agent.model.AgentOutput
import com.example.chat.core.agent.model.config.AgentConfig
import com.example.chat.core.agent.react.ContextSnapshot
import com.example.chat.core.agent.skill.SkillScope
import com.example.chat.core.agent.tool.BlockedToolsContext
import com.example.chat.core.response.ResponseGenerator
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.coroutines.coroutineContext

/**
 * 子代理包装类（对应 hermes-agent 的 child agent）。
 *
 * 职责：
 * 1. 封装子代理运行上下文（深度、角色、禁止工具、超时）；
 * 2. 通过协程上下文传播 [BlockedToolsContext]，让 [com.example.chat.core.agent.tool.ToolDispatcher]
 *    拦截被禁止的工具调用；
 * 3. 对子代理整体执行施加超时；
 * 4. 深度超限直接返回错误结果，不进入运行。
 *
 * @param depth 当前子代理深度（根代理为 0，子代理逐层 +1）
 * @param maxDepth 允许的最大委派深度（用于在 run 时返回错误而非递归爆炸）
 * @param role 子代理角色
 * @param parentTraceId 父代理 traceId（可选，用于日志/埋点）
 * @param blockedTools 子代理中禁止调用的工具名集合
 * @param timeoutMs 子代理整体执行超时
 * @param runDelegate 实际执行代理循环的函数（最后一个参数为当前子代理深度 + toolExecutionCallback）
 */
class SubAgent(
    val depth: Int,
    val maxDepth: Int,
    val role: SubAgentRole,
    val parentTraceId: String?,
    val blockedTools: Set<String>,
    val timeoutMs: Long,
    private val runDelegate: suspend (AgentInput, AgentConfig, String?, SkillScope, ContextSnapshot, Int, ResponseGenerator.ToolExecutionCallback?) -> AgentOutput
) {
    companion object {
        private const val TAG = "SubAgent"
    }

    /**
     * 执行子代理。
     *
     * @param toolExecutionCallback UI 进度回调（用于 MCP App 的 notifyToolInput/notifyToolResult 等通知）
     * @return 子代理输出；深度超限时返回带错误信号的 [AgentOutput]。
     */
    suspend fun run(
        input: AgentInput,
        config: AgentConfig,
        messageId: String?,
        skillScope: SkillScope,
        snapshot: ContextSnapshot,
        toolExecutionCallback: ResponseGenerator.ToolExecutionCallback? = null
    ): AgentOutput {
        Log.i(TAG, "subagent.run depth=$depth maxDepth=$maxDepth role=$role timeoutMs=$timeoutMs blocked=${blockedTools.joinToString(",")}")

        if (depth > maxDepth) {
            Log.w(TAG, "subagent depth exceeded: depth=$depth > maxDepth=$maxDepth")
            return AgentOutput(
                finalAnswer = "错误: 子代理深度超限（当前 $depth，最大 $maxDepth）",
                toolCalls = emptyList(),
                totalTokensUsed = 0,
                plannerTokensUsed = 0,
                executorTokensUsed = 0,
                contextPromptTokens = 0,
                isFastPath = false,
                question = input.userMessage
            )
        }

        // 通过协程上下文传播禁止工具名单
        val blockedContext = if (blockedTools.isNotEmpty()) {
            BlockedToolsContext(blockedTools)
        } else null

        val block: suspend () -> AgentOutput = {
            if (blockedContext != null) {
                kotlinx.coroutines.withContext(coroutineContext + blockedContext) {
                    runDelegate(input, config, messageId, skillScope, snapshot, depth, toolExecutionCallback)
                }
            } else {
                runDelegate(input, config, messageId, skillScope, snapshot, depth, toolExecutionCallback)
            }
        }

        return if (timeoutMs > 0L) {
            withTimeoutOrNull(timeoutMs) { block() } ?: AgentOutput(
                finalAnswer = "错误: 子代理执行超时（${timeoutMs / 1000} 秒）",
                toolCalls = emptyList(),
                totalTokensUsed = 0,
                plannerTokensUsed = 0,
                executorTokensUsed = 0,
                contextPromptTokens = 0,
                isFastPath = false,
                question = input.userMessage
            )
        } else {
            block()
        }
    }
}
