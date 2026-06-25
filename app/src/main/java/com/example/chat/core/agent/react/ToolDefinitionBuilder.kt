package com.example.chat.core.agent.react

import com.example.chat.core.agent.skill.SkillDefinition
import com.example.chat.core.agent.tool.ToolRegistry
import com.example.chat.core.agent.tool.builtin.BuiltinToolDefinitions
import com.example.chat.core.agent.tool.dsl.ToolSchema
import com.example.chat.core.protocol.ToolDefinition
import javax.inject.Inject
import javax.inject.Singleton

/**
 * 工具列表构建器（Hermes 风格拆分）。
 *
 * 分层构建工具列表（two-tier injection + 动态 enum 增强）：
 * - Tier 1: always-inject 基础工具
 * - Tier 2: skill-scoped 工具（从已激活 skill 聚合）
 * - Tier 3: 内建元工具（finish / ask_user / delegate_tasks / load_skill）
 *
 * 动态增强：当有 skill 被激活时，替换 executeScript 的 ToolDefinition，
 * 在 skillId/script 参数中注入 enum 约束，防止 LLM 幻觉出不存在脚本名。
 *
 * 从 [ReactRunner] 抽取，供主循环和子代理复用。
 */
@Singleton
class ToolDefinitionBuilder @Inject constructor(
    private val toolRegistry: ToolRegistry
) {
    /**
     * 构建当前轮次 LLM 可见的工具定义列表。
     *
     * @param skills 全量 skill 列表（用于 enum 约束的 allSkillIds）
     * @param state 当前循环状态（含 activeSkillTools / currentSkillId / skillScripts）
     */
    fun build(skills: List<SkillDefinition>, state: ReactLoopState): List<ToolDefinition> {
        val base = toolRegistry.getBaseToolDefinitions()
        // 仅通过 load_skill 显式激活的 skill 才注入其 tools
        val skillTools = toolRegistry.getToolDefinitionsByNames(state.activeSkillTools)
        val combined = (base + skillTools).distinctBy { it.function.name }.toMutableList()

        // 动态替换 executeScript：注入当前可用 skillId 和脚本名的 enum 约束
        if (state.currentSkillId != null) {
            val allSkillIds = skills.map { it.id }
            val currentScripts = state.skillScripts[state.currentSkillId] ?: emptyList()
            val enhancedDef = ToolSchema.tool(
                name = "executeScript",
                description = "执行 skill 捆绑的脚本文件（.py/.sh），通过 Termux RunCommandService 运行。" +
                    "skillId 和 script 必须从 enum 列表中选择，严禁自行编造。"
            ) {
                string("skillId", "skill 目录名", required = true, enumValues = allSkillIds)
                string("script", "脚本文件名", required = true, enumValues = currentScripts.ifEmpty { null })
                string("args", "命令行参数", required = true)
            }
            combined.replaceAll { if (it.function.name == "executeScript") enhancedDef else it }
        }

        return combined + BuiltinToolDefinitions.all
    }
}
