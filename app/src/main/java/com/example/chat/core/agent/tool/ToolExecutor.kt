package com.example.chat.core.agent.tool

import android.content.Context
import android.util.Log
import com.example.chat.core.agent.executor.ToolExecuteResult
import com.example.chat.core.protocol.MCPManager
import com.example.chat.infra.localtool.core.LocalToolCenter
import com.example.chat.infra.localtool.core.LocalToolProvider
import com.example.chat.infra.localtool.core.ToolResult
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class ToolExecutor @Inject constructor(
    @ApplicationContext private val context: Context,
    private val mcpManager: MCPManager
) {
    companion object {
        private const val TAG = "ToolExecutor"
        const val DEFAULT_TIMEOUT_MS = 30_000L
        private val LONG_TIMEOUT_TOOLS = setOf("analyzeImage")
        private const val LONG_TIMEOUT_MS = 120_000L
    }

    private val deviceMutex = Mutex()

    private val deviceExclusiveTools = setOf(
        "captureScreen", "analyzeImage", "tap", "longPress",
        "inputText", "swipe", "pressBack", "pressHome"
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
                ToolExecuteResult(text)
            }

            if (toolName in deviceExclusiveTools) {
                deviceMutex.withLock { block() }
            } else {
                block()
            }
        }
    }

    suspend fun executeMcp(toolName: String, args: Map<String, Any?>): ToolExecuteResult {
        return safeExecute(toolName) {
            val serverId = mcpManager.getServerIdByToolName(toolName)
                ?: return@safeExecute ToolExecuteResult("错误: 未找到工具 '$toolName' 对应的MCP服务")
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
                    invokeResult = result
                )
            }
        }
    }

    suspend fun execute(toolName: String, args: Map<String, Any?>): ToolExecuteResult {
        return if (toolName in LocalToolProvider.LOCAL_TOOL_NAMES) {
            executeLocal(toolName, args)
        } else {
            executeMcp(toolName, args)
        }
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
            ToolExecuteResult("错误: 执行失败 - ${e.message}")
        }
    }
}
