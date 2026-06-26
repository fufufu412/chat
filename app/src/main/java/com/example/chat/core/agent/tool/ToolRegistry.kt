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
         * Tier-1 always-inject 工具名集合（适用于 LOCAL 工具与希望常驻的 MCP 工具）。
         *
         * 设计原则：
         * - 只保留 skill 自身依赖的执行底座（脚本运行 + 文件读写），其他 LocalTool 一律走 [BuiltinToolNames.LOAD_SKILL] 动态注入
         * - 14+ 个旧的 LocalTool 工具不再每轮注入，分散到 assets/skills/ 下各业务 skill 的 metadata.tools 中
         * - **MCP 工具默认不常驻**：MCP 工具数量大，全量注入会让 LLM 注意力分散。
         *   真正"高频随时用"的 MCP 工具通过 [ALWAYS_INJECT_MCP_TOOLS] 显式列入白名单；
         *   其余 MCP 工具由 [com.example.chat.core.agent.tool.artifact.ToolInterceptorChain] /
         *   后续引入的 mcp_<serverName> skill 在 load_skill 后按需进入工具白名单
         *
         * 不在此列表中的 LocalTool 均为 skill-only：仅当对应 SKILL.md 通过 load_skill 激活后才进入工具白名单。
         */
        val ALWAYS_INJECT_TOOLS: Set<String> = setOf(
            "executeScript",
            "createFile",
            "readFile",
            "updateMemory"
        )

        /**
         * MCP 工具的 Tier-1 白名单（按"serverId:toolName"匹配）。
         *
         * 默认空集（向后兼容：当前所有 MCP 工具走全量注入路径，与重构前行为一致）。
         * 后续可按用户配置或 server 元数据填入高频工具，例如：
         *   "my_server:web_search" / "my_server:get_current_time"
         */
        val ALWAYS_INJECT_MCP_TOOLS: Set<String> = emptySet()
    }

    /**
     * 获取全量工具定义（LOCAL + MCP）。
     * 注意：包含 40+ tool definition。Planner 层应使用 [getBaseToolDefinitions] + [getToolDefinitionsByNames] 分层查询。
     */
    fun getAllToolDefinitions(): List<ToolDefinition> {
        return LocalToolProvider.getLocalTools() + mcpManager.getEnabledToolDefinitions()
    }

    /**
     * Tier-1: always-inject 基础工具。
     *
     * 包含两部分：
     * - 本地运行时基座（按 [ALWAYS_INJECT_TOOLS] 名单过滤的 LocalTool）
     * - MCP 工具：
     *   - 若 [ALWAYS_INJECT_MCP_TOOLS] 为空，保持向后兼容，全量注入所有已启用的 MCP 工具
     *   - 若白名单非空，仅注入白名单内的 MCP 工具（按"serverId:toolName"匹配），
     *     其余 MCP 工具走 skill 路径激活
     */
    fun getBaseToolDefinitions(): List<ToolDefinition> {
        val localBase = LocalToolProvider.getLocalTools()
            .filter { it.function.name in ALWAYS_INJECT_TOOLS }
        val allMcp = mcpManager.getEnabledToolDefinitions()
        val mcpTools = if (ALWAYS_INJECT_MCP_TOOLS.isEmpty()) {
            allMcp
        } else {
            allMcp.filter { mcpKey(it) in ALWAYS_INJECT_MCP_TOOLS }
        }
        return localBase + mcpTools
    }

    private fun mcpKey(definition: ToolDefinition): String {
        // ToolDefinition 没有显式 serverId 字段；从 function.name 前缀推断（"serverId__toolName"），
        // 或者从 serverId 字段读。保守做法：直接用 name。
        return definition.function.name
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