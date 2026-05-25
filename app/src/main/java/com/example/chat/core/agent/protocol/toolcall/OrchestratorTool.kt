package com.example.chat.core.agent.protocol.toolcall

import com.example.chat.core.agent.protocol.RequestAction
import com.example.chat.core.protocol.ToolDefinition

/**
 * 编排器工具接口
 *
 * 每个工具负责：
 * - 提供 OpenAI function calling 格式的 ToolDefinition
 * - 将 LLM 返回的 JSON 参数解码为 RequestAction
 *
 * 参照 infra/cli/tools 的组织方式，每个工具独立一个类
 */
interface OrchestratorTool {

    /** 工具名称（对应 function.name） */
    val name: String

    /** 构建 OpenAI 格式的工具定义 */
    fun definition(): ToolDefinition

    /** 将 LLM 返回的 arguments JSON 解码为 RequestAction */
    fun decode(argsJson: String): RequestAction
}
