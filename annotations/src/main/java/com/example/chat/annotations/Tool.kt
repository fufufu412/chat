package com.example.chat.annotations

/**
 * 标记一个类为工具类
 *
 * KSP 处理器会扫描此注解，自动生成工具注册表、方法映射和 JSON Schema。
 *
 * @param name 工具注册名，如 "AccessibilityTool"
 * @param category 默认分类，如 "无障碍操控"，方法级可覆盖
 */
@Target(AnnotationTarget.CLASS)
@Retention(AnnotationRetention.SOURCE)
annotation class Tool(
    val name: String,
    val category: String
)
