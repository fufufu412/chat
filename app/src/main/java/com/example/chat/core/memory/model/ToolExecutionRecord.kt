package com.example.chat.core.memory.model

/**
 * 工具执行记录
 * 用于存储在会话级内存中，供 LLM 参考
 */
data class ToolExecutionRecord(
    val toolName: String,         // 工具名称，如 "get_weather"、"set_reminder"
    val toolType: ToolType,       // MCP 或 LOCAL（用于 Prompt 中区分来源）
    val argumentsSummary: String,  // 参数摘要，格式：key1=value1, key2=value2（截断到 100 字符）
    val resultSummary: String,     // 结果摘要（截断到 200 字符，注入前经 sanitization）
    val sequenceIndex: Int,       // 在本次会话中的执行序号（1, 2, 3...），用于 Prompt 中展示时序
    val timestamp: Long
)

/**
 * 工具类型
 */
enum class ToolType {
    MCP,    // MCP 远程工具
    LOCAL   // 本地设备工具
}
