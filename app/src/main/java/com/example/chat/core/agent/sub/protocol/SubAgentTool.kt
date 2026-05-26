package com.example.chat.core.agent.sub.protocol

import com.example.chat.core.agent.sub.model.SubAgentAction
import com.example.chat.core.protocol.ToolDefinition

/**
 * SubAgent 工具接口（与 OrchestratorTool 同构）
 *
 * 每个工具负责：
 * - 提供 OpenAI function calling 格式的 ToolDefinition
 * - 将 LLM 返回的 JSON 参数解码为 SubAgentAction
 */
interface SubAgentTool {

    /** 工具名称（对应 function.name） */
    val name: String

    /** 构建 OpenAI 格式的工具定义 */
    fun definition(): ToolDefinition

    /** 将 LLM 返回的 arguments JSON 解码为 SubAgentAction */
    fun decode(argsJson: String): SubAgentAction
}
