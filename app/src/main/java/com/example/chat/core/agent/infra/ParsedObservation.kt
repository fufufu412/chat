package com.example.chat.core.agent.infra

/**
 * 解析后的工具 observation。
 *
 * 设计动机:工具结果不再是"raw 字符串"——它是一个可结构化识别的对象。
 * LLM 看到的是渲染后的字符串(目前仍是 <output> 标签),但 Agent 内部
 * 处理时按"是否协议化"走不同路径:
 *  - structured:信任标签,不做头尾切,不做 200 字符占位
 *  - freeform:旧启发式照旧
 *
 * 三方约定(脚本 → 工具层 → ReAct 循环):
 *  1. Python 脚本通过 `emit(summary, payload)` 写产物 + print <output> 标签
 *  2. Kotlin 端 [ObservationParser.parse] 把标签解析成此对象
 *  3. [ObservationEnricher] / [ContextCompressor] / [com.example.chat.core.agent.react.ReactRunner.sanitizeObservation]
 *     按 `isStructured` 走不同处理路径
 */
data class ParsedObservation(
    /** 是否协议化(被 `<output ...>...</output>` 标签包裹) */
    val isStructured: Boolean,
    /** 原始 text(未做加工) */
    val raw: String,
    /** 给 LLM 的最终文本(目前同 raw,保留扩展位) */
    val renderedForLlm: String,
    /** 协议化状态:"ok" | "error" | "warn",freeform 文本恒为 "ok" */
    val status: String,
    /** 是否声明截断(由 <output truncate="true"> 决定) */
    val truncate: Boolean,
    /** 原始 payload 大小(字节);0 表示未声明 */
    val totalBytes: Long,
    /** 标签内 human summary(去除首尾空白) */
    val summary: String,
    /** 产物文件相对路径(例: scripts-output/weather_xxx.json),无产物为 null */
    val artifactPath: String?,
    /** 产物格式:"json" | "text" | "markdown",无产物为 null */
    val artifactFormat: String?,
    /** 解析后的结构化字段(预留位:由 ObservationEnricher 进一步填充,当前总为空) */
    val structured: Map<String, Any?>,
    /** 协议声明的错误信息(由 <output error="..."> 提取),freeform 文本为 null */
    val errorMessage: String? = null,
) {
    companion object {
        /** 协议化成功默认值 */
        const val STATUS_OK = "ok"
        const val STATUS_ERROR = "error"
        const val STATUS_WARN = "warn"

        /** 工厂:自由文本观测(走旧路径) */
        fun freeform(raw: String): ParsedObservation = ParsedObservation(
            isStructured = false,
            raw = raw,
            renderedForLlm = raw,
            status = STATUS_OK,
            truncate = false,
            totalBytes = raw.length.toLong(),
            summary = "",
            artifactPath = null,
            artifactFormat = null,
            structured = emptyMap(),
        )
    }
}
