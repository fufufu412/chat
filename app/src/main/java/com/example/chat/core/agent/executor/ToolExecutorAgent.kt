package com.example.chat.core.agent.executor

import com.example.chat.core.agent.BaseAgent
import com.example.chat.core.protocol.InvokeResult
import com.example.chat.core.protocol.ToolDefinition

/**
 * 工具执行结果，携带可选的 MCP 元数据（serverId / InvokeResult）
 * 用于让 ReActAgent 将完整信息传递给 UI 回调
 */
data class ToolExecuteResult(
    val text: String,
    val serverId: String? = null,
    val invokeResult: InvokeResult? = null
)

/**
 * 工具执行Agent抽象基类
 *
 * 子Agent只负责执行工具并返回结果，不包含独立推理循环。
 * 主 ReActAgent 通过 delegate 动作将任务派发给子Agent。
 */
abstract class ToolExecutorAgent : BaseAgent() {

    companion object {
        /** 默认工具执行超时：30秒 */
        const val DEFAULT_TIMEOUT_MS = 30_000L
    }

    /**
     * 执行指定工具
     * @param toolName 工具名称
     * @param args 工具参数
     * @return 执行结果，包含结果文本和可选的 MCP 元数据
     */
    abstract suspend fun execute(toolName: String, args: Map<String, Any?>): ToolExecuteResult

    /**
     * 获取该Agent提供的所有工具定义
     * 用于构建 ReAct prompt 中的工具描述段
     */
    abstract fun getToolDefinitions(): List<ToolDefinition>

    /**
     * 获取指定工具的执行超时时间（毫秒）
     * 子类可重写以为特定工具设置不同的超时
     */
    open fun getTimeoutMs(toolName: String): Long = DEFAULT_TIMEOUT_MS

    /**
     * 获取当前 Agent 的动态状态上下文（可选）
     * 子类可重写以提供运行时状态信息，会被注入到系统 Prompt 中
     */
    open fun getStatusContext(): String? = null

    /**
     * 安全执行工具，统一捕获异常并记录日志
     */
    protected suspend fun safeExecute(
        toolName: String,
        block: suspend () -> ToolExecuteResult
    ): ToolExecuteResult {
        return try {
            block()
        } catch (e: Exception) {
            logE("执行工具 $toolName 失败: ${e.message}", e)
            ToolExecuteResult("错误: 执行失败 - ${e.message}")
        }
    }
}
