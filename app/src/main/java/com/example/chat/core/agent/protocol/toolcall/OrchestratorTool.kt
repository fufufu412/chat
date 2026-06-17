package com.example.chat.core.agent.protocol.toolcall

import com.example.chat.core.agent.protocol.RequestAction

/**
 * 编排器工具接口
 *
 * 每个工具负责：
 * - 提供 OpenAI function calling 格式的 ToolDefinition
 * - 将 LLM 返回的 JSON 参数解码为 RequestAction
 *
 * 参照 infra/cli/tools 的组织方式，每个工具独立一个类
 */
interface OrchestratorTool : MetaTool<RequestAction>
