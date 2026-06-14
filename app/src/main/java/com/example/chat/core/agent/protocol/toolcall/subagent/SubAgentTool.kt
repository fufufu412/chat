package com.example.chat.core.agent.protocol.toolcall.subagent

import com.example.chat.core.agent.protocol.toolcall.MetaTool
import com.example.chat.core.agent.sub.model.SubAgentAction

/**
 * SubAgent 工具接口（与 OrchestratorTool 同构）
 *
 * 每个工具负责：
 * - 提供 OpenAI function calling 格式的 ToolDefinition
 * - 将 LLM 返回的 JSON 参数解码为 SubAgentAction
 */
interface SubAgentTool : MetaTool<SubAgentAction>
