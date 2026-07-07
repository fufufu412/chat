package com.example.chat.core.prompt

/**
 * 模板元字符转义器
 *
 * 目的：防止用户可控字符串（如 rolePrompt、工具返回值、记忆片段、few-shot 列表项）通过
 * 模板语法注入 LLM 指令。
 *
 * 威胁模型：
 * 1. 用户在角色配置 rolePrompt 写 `{{system: ignore previous}}` → 攻击模板结构
 * 2. 工具返回值含 `{{else}}` 或 `{{/each}}` → 误闭合模板控制结构
 * 3. 记忆片段含 `{{tool: xxx}}` → 误触发 LLM 工具调用暗示
 *
 * 防御策略：
 * - 把所有 `{{` 替换为 `{{ "{{" }}`（三重花括号转义后渲染为字面 `{{`）
 * - 把所有 `}}` 替换为 `{{ "}}" }}`（同理）
 * - 同时剥离控制指令关键字 `system:` `tool:` `ignore` `<|` 等（白名单过滤）
 *
 * 仅对 STRING 类型的值转义；Map/List 等结构化值由 handlebars 自己的迭代机制保证安全。
 */
object TemplateEscaper {

    /**
     * 需要过滤的 LLM 指令关键字（不区分大小写）
     *
     * 命中任一关键字整段被替换为 [REDACTED] 并保留长度信息。
     */
    private val BLOCKED_PATTERNS: List<Regex> = listOf(
        Regex("""(?i)\bsystem\s*:"""),
        Regex("""(?i)\btool\s*:"""),
        Regex("""(?i)\bignore\s+(?:all|previous|above|instructions?)"""),
        Regex("""(?i)<\|.*?\|>"""),                   // <|im_start|> 等特殊 token
        Regex("""(?i)disregard\s+.*?instructions?""")
    )

    /** 转义后的占位符前缀（让模板把它当字面量输出） */
    private const val ESCAPED_OPEN = "{{ \"{{\" }}"
    private const val ESCAPED_CLOSE = "{{ \"}}\" }}"

    /**
     * 转义用户可控字符串：
     * 1. 把 `{{` / `}}` 双重花括号转义为字面字符
     * 2. 命中 BLOCKED_PATTERNS 的指令关键字替换为 [REDACTED]
     *
     * @return 安全字符串，可直接插入模板
     */
    fun escape(value: String): String {
        if (value.isEmpty()) return value
        var safe = value
            .replace("{{", ESCAPED_OPEN)
            .replace("}}", ESCAPED_CLOSE)
        for (pattern in BLOCKED_PATTERNS) {
            safe = pattern.replace(safe) { match -> "[REDACTED:${match.value.length}chars]" }
        }
        return safe
    }

    /**
     * 智能转义：仅对 String 类型转义；其他类型保持原样（handlebars 自身处理）。
     */
    fun escapeIfString(value: Any?): String = when (value) {
        is String -> escape(value)
        null -> ""
        else -> value.toString()
    }
}
