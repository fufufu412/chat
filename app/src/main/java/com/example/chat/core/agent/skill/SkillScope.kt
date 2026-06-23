package com.example.chat.core.agent.skill

/**
 * Skill 可见范围（Planner-First 架构）。
 *
 * 用于在 system prompt 渲染和 ToolRegistry 过滤时限定本次会话可见的 skill 子集。
 * 仅支持白名单模式（includedIds），不再有 domain 黑名单（语义重复）。
 */
data class SkillScope(
    val includedIds: Set<String>? = null
) {
    fun accepts(definition: SkillDefinition): Boolean {
        val whitelist = includedIds ?: return true
        return definition.id in whitelist
    }

    companion object {
        val ALL: SkillScope = SkillScope()
        fun only(vararg skillIds: String): SkillScope = SkillScope(includedIds = skillIds.toSet())
    }
}