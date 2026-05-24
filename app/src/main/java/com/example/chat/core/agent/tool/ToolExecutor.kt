package com.example.chat.core.agent.tool

import android.content.Context
import android.util.Log
import com.example.chat.core.protocol.MCPManager
import com.example.chat.infra.cli.core.LocalToolCenter
import com.example.chat.infra.cli.core.LocalToolProvider
import com.example.chat.infra.cli.core.ToolResult
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class ToolExecutor @Inject constructor(
    @ApplicationContext private val context: Context,
    private val mcpManager: MCPManager,
    val circuitBreaker: ToolCircuitBreaker
) {
    companion object {
        private const val TAG = "ToolExecutor"
        const val DEFAULT_TIMEOUT_MS = 30_000L
        private val LONG_TIMEOUT_TOOLS = setOf("analyzeScreenshot")
        private const val LONG_TIMEOUT_MS = 120_000L
    }

    private val deviceMutex = Mutex()

    // 会修改设备状态的工具（需要排他锁）
    private val deviceWriteTools = setOf(
        "tap", "longPress", "inputText", "swipe",
        "pressBack", "pressHome"
    )

    // 只读设备工具（无需互斥，可以并发读取）
    private val deviceReadTools = setOf(
        "captureScreen", "getUITree", "analyzeScreenshot"
    )

    suspend fun executeLocal(toolName: String, args: Map<String, Any?>): ToolExecuteResult {
        return safeExecute(toolName) {
            val block: suspend () -> ToolExecuteResult = {
                val toolCenter = LocalToolCenter.getInstance(context)
                val text = when (val result = toolCenter.callByMethodNameSuspend(toolName, args)) {
                    is ToolResult.Success -> result.value?.toString() ?: "执行成功"
                    is ToolResult.Error -> "错误: ${result.message}"
                    is ToolResult.PendingAuthorization -> "需要授权: ${result.operation.name}"
                }
                val hasError = text.startsWith("错误:") || text.startsWith("需要授权:")
                ToolExecuteResult(text, isError = hasError)
            }

            // 写操作互斥（tap/swipe/输入等会修改设备状态）
            // 读操作（截屏/UI树/分析）不加锁，允许并发
            if (toolName in deviceWriteTools) {
                deviceMutex.withLock { block() }
            } else {
                block()
            }
        }
    }

    suspend fun executeMcp(toolName: String, args: Map<String, Any?>): ToolExecuteResult {
        return safeExecute(toolName) {
            val serverId = mcpManager.getServerIdByToolName(toolName)
                ?: return@safeExecute ToolExecuteResult("错误: 未找到工具 '$toolName' 对应的MCP服务", isError = true)
            val result = mcpManager.invokeTool(serverId, toolName, args)
            if (result.success) {
                ToolExecuteResult(
                    text = result.result?.toString() ?: "执行成功",
                    serverId = serverId,
                    invokeResult = result
                )
            } else {
                ToolExecuteResult(
                    text = "错误: ${result.error}",
                    serverId = serverId,
                    invokeResult = result,
                    isError = true
                )
            }
        }
    }

    suspend fun execute(toolName: String, args: Map<String, Any?>, sessionId: String = "default"): ToolExecuteResult {
        // 熔断检查：工具已熔断时直接返回错误，避免浪费调用
        if (!circuitBreaker.canCall(sessionId, toolName)) {
            Log.w(TAG, "工具 $toolName 已熔断（session=$sessionId），跳过调用")
            return ToolExecuteResult("错误: 工具 $toolName 暂时不可用（连续失败已熔断），请换用其他方式", isError = true)
        }

        val result = if (toolName in LocalToolProvider.LOCAL_TOOL_NAMES) {
            executeLocal(toolName, args)
        } else {
            executeMcp(toolName, args)
        }

        // 记录成功/失败到熔断器
        if (result.text.startsWith("错误:") || result.text.startsWith("错误：")) {
            circuitBreaker.recordFailure(sessionId, toolName)
        } else {
            circuitBreaker.recordSuccess(sessionId, toolName)
        }

        return result
    }

    fun getTimeoutMs(toolName: String): Long {
        return if (toolName in LONG_TIMEOUT_TOOLS) LONG_TIMEOUT_MS else DEFAULT_TIMEOUT_MS
    }

    private suspend fun safeExecute(
        toolName: String,
        block: suspend () -> ToolExecuteResult
    ): ToolExecuteResult {
        return try {
            block()
        } catch (e: Exception) {
            Log.e(TAG, "执行工具 $toolName 失败: ${e.message}", e)
            ToolExecuteResult("错误: 执行失败 - ${e.message}", isError = true)
        }
    }
}
