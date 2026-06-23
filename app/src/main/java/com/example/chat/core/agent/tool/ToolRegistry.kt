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
    companion object {
        /**
         * Tier-1 always-inject 工具名集合（仅保留"运行时基础设施"）。
         *
         * 设计原则：
         * - 只保留 skill 自身依赖的执行底座（脚本运行 + 文件读写），其他业务能力一律走 [BuiltinToolNames.LOAD_SKILL] 动态注入
         * - 14+ 个旧的 LocalTool 工具不再每轮注入，分散到 assets/skills/ 下各业务 skill 的 metadata.tools 中
         *
         * 不在此列表中的工具均为 skill-only：仅当对应 SKILL.md 通过 load_skill 激活后才进入工具白名单。
         */
        val ALWAYS_INJECT_TOOLS: Set<String> = setOf(
            "executeScript",
            "createFile",
            "readFile"
        )
    }

    /**
     * 获取全量工具定义（LOCAL + MCP）。
     * 注意：包含 40+ tool definition。Planner 层应使用 [getBaseToolDefinitions] + [getToolDefinitionsByNames] 分层查询。
     */
    fun getAllToolDefinitions(): List<ToolDefinition> {
        return LocalToolProvider.getLocalTools() + mcpManager.getEnabledToolDefinitions()
    }

    /** Tier-1: always-inject 基础工具 */
    fun getBaseToolDefinitions(): List<ToolDefinition> {
        return getAllToolDefinitions().filter { it.function.name in ALWAYS_INJECT_TOOLS }
    }

    /** Tier-2: skill-only 工具，按名查询 */
    fun getToolDefinitionsByNames(names: Set<String>): List<ToolDefinition> {
        if (names.isEmpty()) return emptyList()
        val nameSet = names.toSet()
        return getAllToolDefinitions().filter { it.function.name in nameSet }
    }

    fun getLocalStatusContext(): String {
        val a11yEnabled = UITreeAccessibilityService.isServiceEnabled()
        return if (a11yEnabled) {
            "无障碍服务状态: 已启用。请优先使用 getUITree 获取精确的 UI 元素列表和坐标，无需先截图。"
        } else {
            "无障碍服务状态: 未启用。请使用 captureScreen 截图后调用 analyzeImage 进行视觉分析。"
        }
    }
}