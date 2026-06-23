package com.example.chat.core.agent.tool.artifact

import android.util.Log
import com.example.chat.core.agent.tool.ToolExecuteResult
import com.example.chat.core.protocol.MCPManager
import javax.inject.Inject
import javax.inject.Singleton

/**
 * MCP App 拦截器：把 MCP ui:// 资源的工具调用产物转为 [ToolArtifact.McpAppArtifact]。
 *
 * 触发条件：tool 的 metadata 含 ui.resourceUri（MCP Apps 规范）。
 *
 * 与旧 AgentChatCoordinator.onToolResult 内嵌的 MCP App 检测逻辑等价。
 */
@Singleton
class McpAppInterceptor @Inject constructor(
    private val bus: ToolArtifactBus,
    private val mcpManager: MCPManager
) : ToolInterceptor {

    override val name: String = "McpAppInterceptor"

    override suspend fun intercept(
        toolName: String,
        args: Map<String, Any?>,
        result: ToolExecuteResult
    ): Int {
        if (result.serverId == null) return 0
        val tool = runCatching { mcpManager.getToolByName(toolName) }.getOrNull() ?: return 0
        val uiUri = tool.meta?.ui?.resourceUri ?: return 0
        val serverId = result.serverId
        val serverName = mcpManager.getServerNameById(serverId) ?: toolName
        Log.d(name, "MCP App ready: tool=$toolName server=$serverName uri=$uiUri")
        bus.publish(
            ToolArtifact.McpAppArtifact(
                toolName = toolName,
                serverId = serverId,
                serverName = serverName,
                uiUri = uiUri
            )
        )
        return 1
    }
}