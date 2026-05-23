package com.example.chat.core.agent.tool

import com.example.chat.core.agent.model.ToolScope
import com.example.chat.core.protocol.MCPManager
import com.example.chat.core.protocol.ToolDefinition
import com.example.chat.infra.localtool.core.LocalToolProvider
import com.example.chat.infra.service.accessibility.UITreeAccessibilityService
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class ToolRegistry @Inject constructor(
    private val mcpManager: MCPManager,
    private val toolExecutor: ToolExecutor
) {
    fun getToolDefinitions(scope: ToolScope): List<ToolDefinition> {
        return when (scope) {
            ToolScope.LOCAL -> LocalToolProvider.getLocalTools()
            ToolScope.MCP -> mcpManager.getEnabledToolDefinitions()
            ToolScope.ALL -> LocalToolProvider.getLocalTools() + mcpManager.getEnabledToolDefinitions()
        }
    }

    fun getLocalStatusContext(): String {
        val a11yEnabled = UITreeAccessibilityService.isServiceEnabled()
        return if (a11yEnabled) {
            "无障碍服务状态: 已启用。请优先使用 getUITree 获取精确的 UI 元素列表和坐标，无需先截图。"
        } else {
            "无障碍服务状态: 未启用。请使用 captureScreen 截图后调用 analyzeScreenshot 进行视觉分析。"
        }
    }

    fun getLocalToolSummary(): String {
        val tools = LocalToolProvider.getLocalTools()
        val toolNames = tools.joinToString("、") { it.function.name }
        return "能力概览：$toolNames\n工具数量：${tools.size}个"
    }

    fun getMcpToolSummary(): String {
        val tools = mcpManager.getEnabledToolDefinitions()
        if (tools.isEmpty()) return "当前无已启用的MCP服务"
        val toolNames = tools.joinToString("、") { it.function.name }
        return "可用工具：$toolNames\n工具数量：${tools.size}个"
    }

    /**
     * 按 MCP 服务器分组的能力摘要（用于编排器渐进式披露）
     *
     * 返回格式：
     * - **Tetris**（已连接，6个工具）：tetris_start、tetris_move_left、...
     * - **Weather**（已连接，3个工具）：query_weather、get_forecast、...
     */
    fun getMcpServerGroupedSummary(): String {
        val connectedServers = mcpManager.servers.value.filter { server ->
            server.enabled && server.lastConnectSuccess && server.tools.isNotEmpty()
        }
        if (connectedServers.isEmpty()) return "当前无已连接的MCP服务"

        return buildString {
            for (server in connectedServers) {
                val toolNames = server.tools.joinToString("、") { it.name }
                appendLine("- **${server.name}**（已连接，${server.tools.size}个工具）：$toolNames")
            }
        }.trimEnd()
    }

    /**
     * 按工具名过滤工具定义（用于 skillId 精确加载场景）
     */
    fun getToolsByNames(scope: ToolScope, toolNames: Set<String>): List<ToolDefinition> {
        if (toolNames.isEmpty()) return getToolDefinitions(scope)
        return getToolDefinitions(scope).filter { it.function.name in toolNames }
    }

    fun getToolExecutor(): ToolExecutor = toolExecutor
}
