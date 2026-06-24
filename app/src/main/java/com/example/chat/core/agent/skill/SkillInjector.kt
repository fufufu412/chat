package com.example.chat.core.agent.skill

import com.example.chat.core.protocol.APIMessage

/**
 * SKILL.md body 的 lazy 注入器（Hermes 风格 progressive disclosure）。
 *
 * 设计动机：
 * - system prompt 中只放 skill 摘要（name + description），避免每次 LLM 调用都背着 8000+ token 的 SKILL.md
 * - 当 LLM 第一次调用某 skill 内的工具时，由 [com.example.chat.core.agent.react.ReactRunner]
 *   把该 skill 的完整 body 作为 user message 追加到 message history
 * - 同一 skill 在本次会话内只注入一次（由 [com.example.chat.core.agent.react.ReactLoopState.shouldLoadSkillBody] 控制）
 *
 * 该类本身无状态，只负责生成注入消息。"已加载集合"由 ReactLoopState 维护。
 */
class SkillInjector {

    /**
     * 构造该 skill 的 body 注入消息（role=user，name 标记为 skill_body）。
     *
     * 使用 user 角色（而非 system）是为了：
     * 1. 不破坏 system prompt 缓存
     * 2. 让 LLM 把 body 当作"刚拿到的工具文档"理解，而非"修改身份"
     *
     * body 内容做硬截断（[MAX_BODY_CHARS]），超出部分用 [TRUNCATED_MARKER] 标记，
     * 避免单 skill 把上下文吃光，留出空间给真正的工具 observation。
     *
     * @return 可直接 `messages.add(...)` 的 APIMessage；如果 body 为空则返回 null
     */
    fun buildInjectionMessage(skill: SkillDefinition): APIMessage? {
        if (skill.body.isBlank()) return null
        val trimmedBody = skill.body.trim()
        val (body, truncated) = if (trimmedBody.length > MAX_BODY_CHARS) {
            trimmedBody.take(MAX_BODY_CHARS) to true
        } else {
            trimmedBody to false
        }
        val content = buildString(capacity = body.length + 512) {
            // 强结构化标签：让 LLM 把这块和 system prompt 主体区分开
            append("<skill id=\"${skill.id}\" name=\"${skill.name}\"")
            if (truncated) append(" truncated=\"true\"")
            appendLine(">")
            if (skill.tools.isNotEmpty()) {
                appendLine("  <tools>${skill.tools.joinToString(", ")}</tools>")
            }
            if (skill.scripts.isNotEmpty()) {
                appendLine("  <scripts>${skill.scripts.joinToString(", ")}</scripts>")
            }
            appendLine("  <instruction>")
            appendLine(body)
            appendLine("  </instruction>")
            if (truncated) {
                appendLine()
                appendLine("  <!-- body 已截断（原长 ${trimmedBody.length} 字符，仅保留前 $MAX_BODY_CHARS 字符）。如需完整文档，请直接调用脚本查看。 -->")
            }
            append("</skill>")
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

        /**
         * 单个 SKILL.md body 在上下文中的最大字符数。
         *
         * 设计依据：Hermes 实际做法是单 skill body ≤ 2KB，
         * 配合每次对话 1-2 个 skill 活跃，上限控制在 4KB 之内，
         * 给工具 observation 留出充足空间。
         */
        const val MAX_BODY_CHARS = 4000

        /** body 截断时在 observation 顶部插入的标记，让 LLM 知道信息不完整 */
        const val TRUNCATED_MARKER = "<observation truncated />"
    }
}
