package com.example.chat.core.agent.tool.artifact

import android.util.Log
import com.example.chat.core.agent.tool.ToolExecuteResult
import com.example.chat.infra.cli.core.registry.GeneratedToolRegistryBridge
import javax.inject.Inject
import javax.inject.Singleton

/**
 * MCP App 拦截器：把 MCP ui:// 资源的工具调用产物转为 [ToolArtifact.McpAppArtifact]。
 *
 * 触发条件：[ToolExecuteResult.mcpAppUri] 非空（即 @ToolMethod 注解声明了 UI 资源）。
 * serverId 表示"工具来自哪个 Server"（语义不污染），mcpAppUri 表示"是否触发 UI"。
 * UI URI 由 ToolExecutor 从注解元数据查得并放入 result.mcpAppUri，本拦截器直接消费。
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
        // mcpAppUri 非空 → 该方法声明了 MCP App UI，触发面板渲染
        val uiUri = result.mcpAppUri ?: return 0
        val serverId = result.serverId ?: return 0
        // 使用工具类所属分类名称作为 serverName（如"定时提醒"），而非固定的"本地工具"
        val serverName = GeneratedToolRegistryBridge.displayInfo[toolName]?.category ?: "本地工具"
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
