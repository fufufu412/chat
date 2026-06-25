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
 *
 * ## 调用契约（P0 必读）
 *
 * 注入消息的 role 是 `"user"` + `name="skill_body"`。
 *
 * **禁止**直接在 assistant(tool_calls=...) 与 tool(toolCallId=...) 之间
 * 把注入消息塞进 message history — 这会触发 MiniMax / OpenAI 协议的
 * `HTTP 400: tool call result does not follow tool call (2013)` 错误。
 *
 * 正确做法：由 [com.example.chat.core.agent.react.ReactRunner] 的
 * `enqueueSkillBodyInjection` 把消息加入 `pendingSkillInjections`，
 * 待当前轮所有 tool 调用处理完毕后，由统一入栈流程（ReactRunner line ~412）
 * 把消息追加到 assistant 段之后、下一轮 assistant 之前。
 *
 * 副作用：body 会延后一轮才被 LLM 看到 — 同一轮 LLM 第一次调 skill 内
 * 工具时拿不到 body 全文。但下一轮 assistant 决策时能看到。这是协议正确性
 * 的合理代价，优于触发 400 错误。
 */
class SkillInjector {

    /**
     * 构造该 skill 的 body 注入消息（role=user，name 标记为 skill_body）。
     *
     * 使用 user 角色（而非 system）是为了：
     * 1. 不破坏 system prompt 缓存
     * 2. 让 LLM 把 body 当作"刚拿到的工具文档"理解，而非"修改身份"
     *
     * body 内容做硬截断（[maxSkillBodyChars]），超出部分用 [TRUNCATED_MARKER] 标记，
     * 避免单 skill 把上下文吃光，留出空间给真正的工具 observation。
     *
     * @return 可直接 `messages.add(...)` 的 APIMessage；如果 body 为空则返回 null
     */
    fun buildInjectionMessage(
        skill: SkillDefinition,
        maxSkillBodyChars: Int = 4000
    ): APIMessage? {
        if (skill.body.isBlank()) return null
        val trimmedBody = skill.body.trim()
        val (body, truncated) = if (trimmedBody.length > maxSkillBodyChars) {
            trimmedBody.take(maxSkillBodyChars) to true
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
                appendLine("  <!-- body 已截断（原长 ${trimmedBody.length} 字符，仅保留前 $maxSkillBodyChars 字符）。如需完整文档，请直接调用脚本查看。 -->")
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
         * body 截断时在 observation 顶部插入的标记，让 LLM 知道信息不完整。
         *
         * 默认值仅作兼容保留；运行时由调用方通过 [AgentConfigLoader.reflector.maxSkillBodyChars]
         * 注入截断阈值。
         */
        const val TRUNCATED_MARKER = "<observation truncated />"

        /**
         * 默认单 skill body 字符数上限（仅在调用方未传参时兜底）。
         * 真实阈值走 AgentConfigLoader。
         */
        const val DEFAULT_MAX_BODY_CHARS = 4000
    }
}
