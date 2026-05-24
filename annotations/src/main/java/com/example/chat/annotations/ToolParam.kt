package com.example.chat.annotations

/**
 * 工具参数注解（统一注解）
 *
 * 同时服务于：
 * - 运行时反射（ToolInvoker 读取 name、defaultValue）
 * - KSP 编译期（Processor 读取 description、type 生成 JSON Schema）
 *
 * @param name 参数名，解决 Kotlin/Java 反射参数名丢失问题
 * @param defaultValue 默认值，空字符串表示必填参数
 * @param description 参数描述，用于 LLM JSON Schema 生成
 * @param type JSON Schema 类型覆盖，默认从 Kotlin 类型自动推断
 */
@Target(AnnotationTarget.VALUE_PARAMETER)
@Retention(AnnotationRetention.RUNTIME)
annotation class ToolParam(
    val name: String,
    val defaultValue: String = "",
    val description: String = "",
    val type: String = ""
)
