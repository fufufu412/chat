package com.example.chat.annotations

/**
 * 标记一个函数为工具方法
 *
 * KSP 处理器会读取此注解，生成：
 * - LLM 工具 JSON Schema（name + description + parameters）
 * - 灵动岛展示信息（title + category）
 * - 方法名→工具类映射
 * - MCP App UI 声明（mcpAppUri → 触发交互面板渲染）
 *
 * @param name LLM 调用名，默认取函数名
 * @param title 灵动岛显示标题，如 "点击屏幕"
 * @param description LLM 描述文本，说明工具功能和适用场景
 * @param category 分类标签，覆盖类级 @Tool.category（留空则继承）
 * @param mcpAppUri MCP App UI 资源 URI，声明后该方法执行完成会渲染交互面板。
 *                  例如 "ui://local/schedule-app" 触发定时提醒面板。
 *                  默认空字符串 = 不触发 MCP App。Tool 层无需关心此字段，
 *                  UI 触发由 ToolExecutor + McpAppInterceptor 根据注解元数据自动处理。
 */
@Target(AnnotationTarget.FUNCTION)
@Retention(AnnotationRetention.SOURCE)
annotation class ToolMethod(
    val name: String = "",
    val title: String,
    val description: String,
    val category: String = "",
    val mcpAppUri: String = ""
)
