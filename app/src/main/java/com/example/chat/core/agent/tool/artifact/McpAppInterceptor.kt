package com.example.chat.core.agent.tool.artifact

import android.util.Log
import com.example.chat.core.agent.tool.ToolExecuteResult
import com.example.chat.infra.cli.core.registry.GeneratedToolRegistryBridge
import javax.inject.Inject
import javax.inject.Singleton

/**
 * MCP App 拦截器：把 MCP ui:// 资源的工具调用产物转为 [ToolArtifact.McpAppArtifact]。
 *
 * 触发条件：tool 的 @ToolMethod 注解声明了 mcpAppUri（MCP Apps UI 资源）。
 * UI 声明来源于注解元数据（KSP 编译期生成），而非 Tool 返回值。
 */
@Singleton
class McpAppInterceptor @Inject constructor(
    private val bus: ToolArtifactBus
) : ToolInterceptor {

    override val name: String = "McpAppInterceptor"

    override suspend fun intercept(
        toolName: String,
        args: Map<String, Any?>,
        result: ToolExecuteResult
    ): Int {
        if (result.serverId == null) return 0
        // 从注解元数据查询 uiUri，而非从 MCPManager 或 Tool 返回值
        val uiUri = GeneratedToolRegistryBridge.mcpAppUri[toolName] ?: return 0
        val serverId = result.serverId
        val serverName = "本地工具" // 本地工具固定名称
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