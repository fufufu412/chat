package com.example.chat.core.agent.protocol

import com.example.chat.core.agent.model.action.AgentAction
import com.example.chat.core.agent.model.action.DecodeResult
import com.example.chat.core.protocol.ToolCall
import com.example.chat.core.protocol.ToolDefinition

/**
 * 可插拔协议接口（策略模式）
 *
 * 每个版本的协议封装三类行为：
 * 1. prompt 增量：协议专属的输出格式说明（由 promptContribution() 提供）
 * 2. LLM 输出解码：将 LLM 原始输出解码为 AgentAction（由 decodeToAction() 提供）
 * 3. 响应编码：将子代理执行结果编码为 scratchpad observation
 *
 * 消费者（Planner、PromptBuilder、Agent）不再需要 if/else 分支判断协议模式，
 * 统一通过 protocol 方法获取所需内容。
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

    /**
     * 协议专属的 prompt 增量内容
     *
     * Markdown 模式：返回完整的 Markdown 输出格式说明（含编排规则）
     * ToolCall 模式：返回 Tool Call 格式说明 + 可用技能列表
     *
     * 调用方统一调用此方法获取格式内容，无需 if/else 分支。
     */
    fun promptContribution(): String

    /**
     * 协议专属的模板 outputFormatSection 内容
     *
     * Markdown 模式：从 skill 文件加载的完整 Markdown 格式说明（含 {{maxSteps}} 替换）
     * ToolCall 模式：返回空字符串（避免 Markdown 格式指令干扰 function calling）
     *
     * @param maxSteps 最大步数，用于替换模板中的占位符
     */
    fun formatOutputSection(maxSteps: Int): String

    /**
     * 统一解码 LLM 输出为完整结果
     *
     * Markdown 模式：解析文本输出
     * ToolCall 模式：解析 tool_calls 后转换为 AgentAction
     *
     * 返回 DecodeResult（包含 action、thought、confidence），
     * 解码失败返回 null，调用方可 fallback 到 Finish。
     */
    fun decodeToResult(toolCalls: List<ToolCall>?, content: String): DecodeResult?
}
