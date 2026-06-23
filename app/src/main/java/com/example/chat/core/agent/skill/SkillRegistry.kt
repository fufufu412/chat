package com.example.chat.core.agent.skill

import com.example.chat.infra.service.accessibility.UITreeAccessibilityService
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Skill 统一对外门面（Planner-First / Hermes 规范）。
 *
 * 遵从 Hermes 行为：
 * - Skill 不是 Agent，是「如何使用工具」的知识指南
 * - 所有工具全局可用，不做白名单过滤
 * - `mapToolsToSkills` 通过 SKILL.md body 文本中的工具名引用来建立映射，
 *   为 [com.example.chat.core.agent.tool.ToolDispatcher] 提供 lazy body 注入的触发信号
 */
@Singleton
class SkillRegistry @Inject constructor(
    private val skillLoader: AgentSkillLoader
) {
    /**
     * 列出当前可用的 skill（已应用 disabledIds + a11y 互斥 + scope 过滤）。
     *
     * @param scope 会话级可见范围
     * @param knownToolNames 全量已知工具名，用于从 body 文本扫描工具归属
     */
    fun listActive(
        scope: SkillScope = SkillScope.ALL,
        knownToolNames: Set<String> = emptySet()
    ): List<SkillDefinition> {
        val a11yEnabled = UITreeAccessibilityService.isServiceEnabled()
        val dynamicIds = skillLoader.getDynamicIds()

        return skillLoader.loadAvailableSkillEntries()
            .asSequence()
            .filter { entry ->
                when (entry.skillDir) {
                    "device_control_a11y" -> a11yEnabled
                    "device_control_vision" -> !a11yEnabled
                    else -> true
                }
            }
            .map { entry ->
                SkillDefinition.fromSkillEntry(entry, knownToolNames, isDynamic = entry.skillDir in dynamicIds)
            }
            .filter(scope::accepts)
            .sortedWith(compareByDescending<SkillDefinition> { it.priority }.thenBy { it.id })
            .toList()
    }

    /**
     * 根据 id 查找单个 skill 定义。
     */
    fun findById(skillId: String, knownToolNames: Set<String> = emptySet()): SkillDefinition? {
        if (skillLoader.isDisabled(skillId)) return null
        val entry = skillLoader.loadSkillEntry(skillId) ?: return null
        val isDynamic = skillId in skillLoader.getDynamicIds()
        return SkillDefinition.fromSkillEntry(entry, knownToolNames, isDynamic)
    }

    /**
     * 给定一组工具名，反查这些工具属于哪些 skill。
     *
     * 实现：遍历所有可见 skill 的 `tools` 字段（由 [SkillDefinition.scanToolsFromBody]
     * 从 SKILL.md body 文本自动扫描得到）。
     *
     * @return 工具名 → 所属 skill id 的映射；无归属的工具不会出现在结果中
     */
    fun mapToolsToSkills(toolNames: Collection<String>): Map<String, String> {
        if (toolNames.isEmpty()) return emptyMap()
        val all = listActive() // 此处 knownToolNames 已在 PlannerRunner 调用 listActive 时传入
        val result = HashMap<String, String>(toolNames.size)
        for (tool in toolNames) {
            val owner = all.firstOrNull { def -> tool in def.tools }
            if (owner != null) result[tool] = owner.id
        }
        return result
    }
}
