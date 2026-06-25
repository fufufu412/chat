package com.example.chat.core.agent.tool

import android.util.Log
import com.example.chat.core.agent.tool.builtin.BuiltinToolNames
import com.example.chat.core.protocol.ToolCall
import kotlinx.coroutines.currentCoroutineContext
import javax.inject.Inject
import javax.inject.Singleton

/**
 * 工具调用统一分发器（Planner-First 架构）。
 *
 * 路由策略：
 * 1. 内建元工具（finish / ask_user / delegate_tasks / load_skill）→ BuiltinIntercepted
 * 2. 裸工具（local + MCP）→ 转发到 [ToolExecutor.execute]
 *
 * skill body 由 [load_skill] 内建工具显式加载，不再走隐式 per-tool 注入。
 */
@Singleton
class ToolDispatcher @Inject constructor(
    private val toolExecutor: ToolExecutor
) {
    companion object {
        private const val TAG = "ToolDispatcher"
    }

    sealed class DispatchResult {
        /**
         * 命中内建元工具，ReactRunner 应自行处理。
         * - finish → 终止循环，返回 finalAnswer
         * - ask_user → 调用 HumanAssistManager
         * - delegate_tasks → 启动 DelegateTasksScheduler
         */
        data class BuiltinIntercepted(val name: String, val argumentsJson: String) : DispatchResult()

        /** 已执行的工具结果 */
        data class ToolResult(
            val toolName: String,
            val result: ToolExecuteResult,
            /** 该工具归属的 skill id（用于 SKILL.md body lazy 注入），无归属则为 null */
            val skillId: String?
        ) : DispatchResult()
    }

    /**
     * 分发单个 tool_call。
     *
     * @param toolCall LLM 返回的工具调用
     * @param sessionId 会话 ID（透传给 ToolExecutor 做熔断/授权隔离）
     */
    suspend fun dispatch(toolCall: ToolCall, sessionId: String): DispatchResult {
        val name = toolCall.function.name

        // 子代理 blockedTools 检查：若当前协程上下文携带禁止工具名单，直接返回错误
        val blockedTools = currentCoroutineContext().blockedTools()
        if (name in blockedTools) {
            Log.w(TAG, "tool blocked by subagent policy: $name")
            return DispatchResult.ToolResult(
                toolName = name,
                result = ToolExecuteResult(
                    text = "错误: 当前子代理禁止调用工具 '$name'",
                    isError = true
                ),
                skillId = null
            )
        }

        // 内建元工具拦截
        if (name in BuiltinToolNames.ALL) {
            Log.d(TAG, "builtin intercepted: $name")
            return DispatchResult.BuiltinIntercepted(name, toolCall.function.arguments)
        }

        // 裸工具：通过 ToolExecutor 执行（复用所有现有能力：超时/熔断/风险评估/emoji 过滤）
        // 注：skill body 现由 load_skill 内建工具显式加载，不再需要隐式 per-tool 注入
        val args = parseArgs(toolCall.function.arguments)
        val result = toolExecutor.execute(name, args, sessionId)
        return DispatchResult.ToolResult(toolName = name, result = result, skillId = null)
    }

    /**
     * 简化的 JSON 参数解析。
     *
     * 阶段 B.1：直接走 Gson；阶段 N 优化时迁移到 AgentJsonCodec 的 TypeToken 缓存。
     */
    private fun parseArgs(json: String): Map<String, Any?> {
        if (json.isBlank()) return emptyMap()
        return try {
            @Suppress("UNCHECKED_CAST")
            com.google.gson.Gson().fromJson(json, Map::class.java) as? Map<String, Any?> ?: emptyMap()
        } catch (e: Exception) {
            Log.w(TAG, "Failed to parse tool args: ${e.message}")
            emptyMap()
        }
    }
}
