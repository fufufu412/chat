package com.example.chat.core.protocol.local

/**
 * 本地 MCP App UI 资源 URI 常量集中管理。
 *
 * 所有本地 MCP App 的 URI 在此声明，工具注解引用常量而非手写字符串，
 * 避免 typo 导致运行时 404（编译期即可发现引用错误）。
 *
 * URI 格式：`ui://local/<resource-id>`
 * - resource-id 对应 `assets/mcp-apps/<resource-id>.html`
 * - 命名规则：小写字母 + 连字符
 */
object LocalUIResources {
    /** URI 协议前缀 */
    const val PREFIX = "ui://local/"

    /** 定时提醒面板。被 ScheduleTool 的 @ToolMethod(mcpAppUri=…) 注解引用。 */
    const val SCHEDULE = "${PREFIX}schedule-app"
}
