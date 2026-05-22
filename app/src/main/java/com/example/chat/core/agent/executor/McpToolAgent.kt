package com.example.chat.core.agent.executor

import com.example.chat.core.protocol.MCPManager
import com.example.chat.core.protocol.ToolDefinition
import javax.inject.Inject
import javax.inject.Singleton

/**
 * MCP工具子Agent
 *
 * 负责执行外部MCP服务操作。
 * 底层通过 MCPManager 执行工具调用。
 */
@Singleton
class McpToolAgent @Inject constructor(
    private val mcpManager: MCPManager
) : ToolExecutorAgent() {

    override val id: String = "mcp_agent"
    override val name: String = "MCP工具Agent"
    override val description: String = "负责执行外部MCP服务操作，可用工具取决于已启用的MCP服务"

    override fun getToolDefinitions(): List<ToolDefinition> {
        return mcpManager.getEnabledToolDefinitions()
    }

    override suspend fun execute(toolName: String, args: Map<String, Any?>): ToolExecuteResult {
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
}
