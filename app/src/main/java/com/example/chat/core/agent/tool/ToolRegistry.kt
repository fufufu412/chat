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
         * Tier-1 always-inject 工具名集合。
         * 每次 LLM 调用都带这些工具——任何场景的基础能力。
         * 不在此列表中的工具为 skill-only：仅当对应 SKILL.md 被 lazy 加载后才注入。
         */
        val ALWAYS_INJECT_TOOLS: Set<String> = setOf(
            // AppTool
            "searchApp", "launchApp",
            // ScreenshotTool
            "captureScreen",
            // VisionTool
            "analyzeImage",
            // FileTool
            "createFile", "readFile",
            // TermuxTool
            "execute", "executeScript", "checkEnvironment",
            // SystemTool
            "getSystemInfo", "getSystemProperty",
            // SkillGeneratorTool
            "createSkill", "updateSkill", "deleteSkill", "listDynamicSkills"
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