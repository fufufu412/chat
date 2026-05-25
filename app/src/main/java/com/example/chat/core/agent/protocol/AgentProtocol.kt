package com.example.chat.core.agent.protocol

import com.example.chat.core.protocol.ToolCall
import com.example.chat.core.protocol.ToolDefinition

/**
 * 可插拔协议接口
 *
 * 每个版本的协议负责：解码 LLM 输出、生成格式说明、编码响应。
 * Gateway 通过 ProtocolRegistry 自动检测并选择匹配的协议实现。
 */
interface AgentProtocol {
    /** 协议版本标识，如 "markdown-v1" / "toolcall-v2" */
    val version: String

    /** 解码 LLM 文本输出为统一请求体，解析失败返回 null */
    fun decode(llmOutput: String): AgentRequest?

    /** 解码 LLM tool_calls 结构化数据为统一请求体，不支持返回 null */
    fun decodeToolCalls(toolCalls: List<ToolCall>, thought: String?): AgentRequest?

    /** 返回注入 system prompt 的输出格式说明 */
    fun formatInstructions(): String

    /** ToolCall 模式返回工具定义，Markdown 模式返回 null */
    fun toolDefinitions(): List<ToolDefinition>?

    /** 编码响应为注入 scratchpad 的 observation 文本 */
    fun encodeResponse(response: AgentResponse): String
}
