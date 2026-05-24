package com.example.chat.annotations

/**
 * 标记一个函数为工具方法
 *
 * KSP 处理器会读取此注解，生成：
 * - LLM 工具 JSON Schema（name + description + parameters）
 * - 灵动岛展示信息（title + category）
 * - 方法名→工具类映射
 *
 * @param name LLM 调用名，默认取函数名
 * @param title 灵动岛显示标题，如 "点击屏幕"
 * @param description LLM 描述文本，说明工具功能和使用场景
 * @param category 分类标签，覆盖类级 @Tool.category（留空则继承）
 */
@Target(AnnotationTarget.FUNCTION)
@Retention(AnnotationRetention.SOURCE)
annotation class ToolMethod(
    val name: String = "",
    val title: String,
    val description: String,
    val category: String = ""
)
