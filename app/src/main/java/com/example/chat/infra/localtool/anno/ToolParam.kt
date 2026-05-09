package com.example.chat.infra.localtool.anno

/**
 * 工具参数注解
 * 用于显式标记参数名，解决 Kotlin/Java 反射参数名丢失问题
 */
@Target(AnnotationTarget.VALUE_PARAMETER)
@Retention(AnnotationRetention.RUNTIME)
annotation class ToolParam(val name: String)
