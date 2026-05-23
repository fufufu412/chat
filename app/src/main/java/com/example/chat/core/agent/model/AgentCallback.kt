package com.example.chat.core.agent.model

interface AgentCallback {
    fun onThought(stepIndex: Int, thought: String)
    fun onActionStart(stepIndex: Int, action: AgentAction)
    fun onObservation(stepIndex: Int, observation: String)
    fun onFinish(output: AgentOutput)

    fun onSubAgentStart(stepIndex: Int, task: SubAgentTask) {}
    fun onSubAgentProgress(stepIndex: Int, subStep: Int, thought: String) {}
    fun onSubAgentToolCall(stepIndex: Int, toolName: String, args: String) {}
    fun onSubAgentResult(stepIndex: Int, result: SubAgentResult) {}

    fun onParallelStart(stepIndex: Int, tasks: List<SubAgentTask>) {}
    fun onParallelProgress(stepIndex: Int, agentIndex: Int, subStep: Int, thought: String) {}
    fun onParallelResult(stepIndex: Int, results: List<SubAgentResult>) {}
}
