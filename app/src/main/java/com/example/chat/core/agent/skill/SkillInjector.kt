package com.example.chat.core.agent.skill

import com.example.chat.core.protocol.APIMessage

/**
 * SKILL.md body 的 lazy 注入器（Hermes 风格 progressive disclosure）。
 *
 * 设计动机：
 * - system prompt 中只放 skill 摘要（name + description），避免每次 LLM 调用都背着 8000+ token 的 SKILL.md
 * - 当 LLM 第一次调用某 skill 内的工具时，由 [com.example.chat.core.agent.planner.PlannerRunner]
 *   把该 skill 的完整 body 作为 user message 追加到 message history
 * - 同一 skill 在本次会话内只注入一次（由 [com.example.chat.core.agent.planner.PlannerLoopState.shouldLoadSkillBody] 控制）
 *
 * 该类本身无状态，只负责生成注入消息。"已加载集合"由 PlannerLoopState 维护。
 */
class SkillInjector {

    /**
     * 构造该 skill 的 body 注入消息（role=user，name 标记为 skill_body）。
     *
     * 使用 user 角色（而非 system）是为了：
     * 1. 不破坏 system prompt 缓存
     * 2. 让 LLM 把 body 当作"刚拿到的工具文档"理解，而非"修改身份"
     *
     * @return 可直接 `messages.add(...)` 的 APIMessage；如果 body 为空则返回 null
     */
    fun buildInjectionMessage(skill: SkillDefinition): APIMessage? {
        if (skill.body.isBlank()) return null
        val content = buildString(capacity = skill.body.length + 256) {
            appendLine("## Skill 加载：${skill.name} (id: ${skill.id})")
            if (skill.allowedTools.isNotEmpty()) {
                appendLine("可用工具：${skill.allowedTools.joinToString(", ")}")
            }
            if (skill.scripts.isNotEmpty()) {
                appendLine("脚本资源：${skill.scripts.joinToString(", ")}")
            }
            appendLine()
            append(skill.body.trim())
        }
        return APIMessage(
            role = "user",
            content = content,
            name = INJECTION_MESSAGE_NAME
        )
    }

    companion object {
        /** 注入消息的 name 标记，便于在 message history 中识别和清理 */
        const val INJECTION_MESSAGE_NAME = "skill_body"
    }
}
