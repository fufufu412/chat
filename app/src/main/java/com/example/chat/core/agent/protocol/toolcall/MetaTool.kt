package com.example.chat.core.agent.protocol.toolcall

import com.example.chat.core.protocol.ToolDefinition

/**
 * 协议级元工具的统一接口
 *
 * 编排器和子代理的元工具共享此接口，仅 decode 的返回类型不同。
 * KSP LOCAL 工具不实现此接口，它们走注解→生成→反射调用链路。
 *
 * @param A 解码后的动作类型（RequestAction 或 SubAgentAction）
 */
interface MetaTool<A> {

    /** 工具名称（对应 function.name，协议级工具使用 snake_case） */
    val name: String

    /** 构建 OpenAI function calling 格式的工具定义 */
    fun definition(): ToolDefinition

    /** 将 LLM 返回的 arguments JSON 解码为目标动作 */
    fun decode(argsJson: String): A
}
