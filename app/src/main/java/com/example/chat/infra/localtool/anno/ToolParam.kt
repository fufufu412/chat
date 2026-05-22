package com.example.chat.infra.localtool.anno

/**
 * 工具参数注解
 * 用于显式标记参数名，解决 Kotlin/Java 反射参数名丢失问题
 * defaultValue: 参数默认值，用于反射调用时自动填充缺失参数
 *   - 空字符串表示无默认值（必填参数）
 *   - 有值表示可选参数，反射调用时若缺失则自动注入
 */
@Target(AnnotationTarget.VALUE_PARAMETER)
@Retention(AnnotationRetention.RUNTIME)
annotation class ToolParam(val name: String, val defaultValue: String = "")
