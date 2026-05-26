package com.example.chat.core.agent.tool

import com.example.chat.core.protocol.MCPManager
import com.example.chat.core.protocol.ToolDefinition
import com.example.chat.infra.cli.core.LocalToolProvider
import com.example.chat.infra.service.accessibility.UITreeAccessibilityService
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class ToolRegistry @Inject constructor(
    private val mcpManager: MCPManager,
    private val toolExecutor: ToolExecutor
) {
    /**
     * 获取全量工具定义（LOCAL + MCP），用于 skillId 场景下按 toolNames 精确过滤
     */
    fun getAllToolDefinitions(): List<ToolDefinition> {
        return LocalToolProvider.getLocalTools() + mcpManager.getEnabledToolDefinitions()
    }

    fun getLocalStatusContext(): String {
        val a11yEnabled = UITreeAccessibilityService.isServiceEnabled()
        return if (a11yEnabled) {
            "无障碍服务状态: 已启用。请优先使用 getUITree 获取精确的 UI 元素列表和坐标，无需先截图。"
        } else {
            "无障碍服务状态: 未启用。请使用 captureScreen 截图后调用 analyzeScreenshot 进行视觉分析。"
        }
    }
}
