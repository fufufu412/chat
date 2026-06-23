package com.example.chat.core.agent.skill

/**
 * Skill 可见范围（Planner-First 架构）
 *
 * 用于在 system prompt 渲染和 ToolRegistry 工具列表过滤时，限定本次会话可见的 skill 子集。
 *
 * 设计动机：参考 Hermes 实战中通过 `disabled_toolsets` 把 prompt 中工具 schema 从 23K
 * tokens 降到 15K，5 倍延迟提升的关键之一。把"全开"作为默认，避免破坏现有行为；当用户
 * 显式声明只用某几个 skill 时（例如「本次只查天气」），由 UI 构造一个限定 scope 传入。
 *
 * @property includedIds 允许的 skill id 集合；为 null 表示不限制（默认全开）
 * @property excludedDomains 要排除的 domain 集合（如运行时不需要 `system` skill）
 * @property includeDynamic 是否包含动态 skill（MCP 自动生成 + SkillGenerator）
 */
data class SkillScope(
    val includedIds: Set<String>? = null,
    val excludedDomains: Set<String> = emptySet(),
    val includeDynamic: Boolean = true
) {
    /** 判定单个 skill 是否在当前 scope 内 */
    fun accepts(definition: SkillDefinition): Boolean {
        if (definition.isDynamic && !includeDynamic) return false
        if (definition.domain in excludedDomains) return false
        val whitelist = includedIds ?: return true
        return definition.id in whitelist
    }

    companion object {
        /** 默认 scope：全部可见。等价于不做任何过滤。 */
        val ALL: SkillScope = SkillScope()

        /**
         * 仅本地 skill（排除 MCP 与 system）。
         * 用于安全模式或离线场景。
         */
        val LOCAL_ONLY: SkillScope = SkillScope(
            excludedDomains = setOf("mcp", "system"),
            includeDynamic = false
        )

        /** 构造仅包含指定 id 的 scope */
        fun only(vararg skillIds: String): SkillScope =
            SkillScope(includedIds = skillIds.toSet())
    }
}
