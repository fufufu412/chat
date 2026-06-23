package com.example.chat.core.agent.skill

import com.example.chat.infra.service.accessibility.UITreeAccessibilityService
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Skill 统一对外门面（Planner-First 架构）
 *
 * 职责：
 * - 把"静态 assets skill + 动态注册 skill"统一适配为 [SkillDefinition]
 * - 应用 `disabledIds`、a11y 设备控制互斥、[SkillScope] 三层过滤
 * - 为 Planner / SystemPromptAssembler / ToolDispatcher 提供唯一查询入口
 *
 * 与 [AgentSkillLoader] 的关系：
 * - SkillRegistry 不持有缓存，所有底层加载仍走 AgentSkillLoader（已有并发安全缓存）
 * - SkillRegistry 是无状态适配层，每次调用按需查 AgentSkillLoader 再做过滤
 *
 * 设计原则（参考 Hermes）：
 * - 单一查询入口（[listActive]）：避免调用方各自维护一套过滤逻辑
 * - scope 是参数而非状态：同一 SkillRegistry 可被不同 scope 同时查询
 */
@Singleton
class SkillRegistry @Inject constructor(
    private val skillLoader: AgentSkillLoader
) {
    /**
     * 列出当前可用的 skill（已应用 disabledIds + a11y 互斥 + scope 过滤）。
     *
     * 排序规则：domain 内按 priority 降序；同 priority 按 id 字典序。
     *
     * @param scope 会话级可见范围，默认 [SkillScope.ALL] 即不限制
     */
    fun listActive(scope: SkillScope = SkillScope.ALL): List<SkillDefinition> {
        val a11yEnabled = UITreeAccessibilityService.isServiceEnabled()
        val dynamicIds = skillLoader.getDynamicIds()

        return skillLoader.loadAvailableSkillEntries()
            .asSequence()
            // 设备控制 skill 二选一（依赖运行时无障碍服务状态）
            .filter { entry ->
                when (entry.skillDir) {
                    "device_control_a11y" -> a11yEnabled
                    "device_control_vision" -> !a11yEnabled
                    else -> true
                }
            }
            .map { entry ->
                SkillDefinition.fromSkillEntry(
                    entry = entry,
                    isDynamic = entry.skillDir in dynamicIds
                )
            }
            .filter(scope::accepts)
            .sortedWith(
                compareByDescending<SkillDefinition> { it.priority }
                    .thenBy { it.id }
            )
            .toList()
    }

    /**
     * 根据 id 查找单个 skill 定义，未找到或被禁用时返回 null。
     */
    fun findById(skillId: String): SkillDefinition? {
        if (skillLoader.isDisabled(skillId)) return null
        val entry = skillLoader.loadSkillEntry(skillId) ?: return null
        val isDynamic = skillId in skillLoader.getDynamicIds()
        return SkillDefinition.fromSkillEntry(entry, isDynamic)
    }

    /**
     * 给定一组工具名，反查这些工具属于哪些 skill。
     *
     * 用于 ToolDispatcher 在工具调用时确定"该工具属于哪个 skill"，
     * 从而触发 [SkillInjector] 的 lazy body 注入。
     *
     * @return 工具名 → 所属 skill id 的映射；无归属的工具不会出现在结果中
     */
    fun mapToolsToSkills(toolNames: Collection<String>): Map<String, String> {
        if (toolNames.isEmpty()) return emptyMap()
        val all = listActive()
        val result = HashMap<String, String>(toolNames.size)
        for (tool in toolNames) {
            // 一个工具可能被多个 skill 声明，按 priority 取第一个
            val owner = all.firstOrNull { def -> tool in def.allowedTools }
            if (owner != null) result[tool] = owner.id
        }
        return result
    }
}
