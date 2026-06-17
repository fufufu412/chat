package com.example.chat.core.agent.model

import com.example.chat.core.agent.model.action.AgentAction
import com.example.chat.core.agent.model.subagent.SubAgentResult
import com.example.chat.core.agent.model.subagent.SubAgentTask

interface AgentCallback {
    fun onThought(stepIndex: Int, thought: String)
    fun onActionStart(stepIndex: Int, action: AgentAction)
    fun onObservation(stepIndex: Int, observation: String)
    fun onFinish(output: AgentOutput)

    /** Planner 阶段结束回调：tokensUsed 为本次 Planner 增量，累计为 plannerTokens + tokensUsed */
    fun onPlannerFinish(tokensUsed: Int, cumulativePlannerTokens: Int) {}
    /**
     * Executor 单步结束回调：stepIndex 为当前步号，tokensUsed 为本步增量，cumulativeExecutorTokens 为 Executor 累计。
     * 用于 UI 实时刷新 token 占用比例。
     */
    fun onExecutorStepFinish(stepIndex: Int, tokensUsed: Int, cumulativeExecutorTokens: Int) {}

    fun onSubAgentStart(stepIndex: Int, task: SubAgentTask) {}
    fun onSubAgentProgress(stepIndex: Int, subStep: Int, thought: String) {}
    fun onSubAgentToolCall(stepIndex: Int, toolName: String, args: String) {}
    fun onSubAgentResult(stepIndex: Int, result: SubAgentResult) {}

    fun onParallelStart(stepIndex: Int, tasks: List<SubAgentTask>) {}
    fun onParallelProgress(stepIndex: Int, agentIndex: Int, subStep: Int, thought: String) {}
    fun onParallelResult(stepIndex: Int, results: List<SubAgentResult>) {}
}

