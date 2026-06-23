package com.example.chat.core.agent.model

/**
 * Agent 执行全过程回调（Planner-First 架构精简版）
 *
 * 旧架构的 SubAgent/Parallel/SpawnAgent 等回调已废弃，简化为：
 * - onLoopStep: 单轮 LLM 调用完成（一次 thought + 可选 tool_calls）
 * - onFinish: 最终输出
 * - onTokenTick: token 增量
 */
interface AgentCallback {
    fun onThought(roundIndex: Int, thought: String) {}
    fun onToolCall(roundIndex: Int, toolName: String, toolArgs: String) {}
    fun onToolObservation(roundIndex: Int, toolName: String, observation: String) {}
    fun onTokenTick(roundIndex: Int, cumulatedTokens: Int) {}
    fun onFinish(output: AgentOutput)
}
