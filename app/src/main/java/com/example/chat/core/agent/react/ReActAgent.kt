package com.example.chat.core.agent.react

import android.content.Context
import com.example.chat.core.agent.BaseAgent
import com.example.chat.core.agent.executor.AgentRegistry
import com.example.chat.core.agent.executor.ToolExecutorAgent
import com.example.chat.core.agent.model.AgentAction
import com.example.chat.core.agent.model.AgentCallback
import com.example.chat.core.agent.model.AgentConfig
import com.example.chat.core.agent.model.AgentInput
import com.example.chat.core.agent.model.AgentOutput
import com.example.chat.core.agent.model.ReActStep
import com.example.chat.core.agent.model.ReviewDecision
import com.example.chat.core.response.ResponseGenerator
import com.example.chat.core.response.ResponseToolCall
import com.google.gson.Gson
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton

/**
 * ReAct 推理Agent（瘦编排器）
 *
 * 持有 Planner/Reviewer/Summarizer，驱动 T-A-O 循环，管理工具派发和回调。
 * 不包含推理、审查、润色的具体逻辑。
 */
@Singleton
class ReActAgent @Inject constructor(
    @ApplicationContext private val context: Context,
    private val agentRegistry: AgentRegistry,
    private val planner: ReActPlanner,
    private val reviewer: ReActReviewer,
    private val summarizer: ReActSummarizer,
    private val gson: Gson
) : BaseAgent() {

    override val id: String = "react_agent"
    override val name: String = "ReAct推理Agent"
    override val description: String = "具有独立推理循环的Agent，通过Thought-Action-Observation模式完成复杂任务"

    suspend fun run(
        input: AgentInput,
        config: AgentConfig,
        toolExecutionCallback: ResponseGenerator.ToolExecutionCallback? = null,
        agentCallback: AgentCallback? = null
    ): AgentOutput = withContext(Dispatchers.IO) {
        reviewer.reset()
        val steps = mutableListOf<ReActStep>()
        val allToolCalls = mutableListOf<ResponseToolCall>()
        var totalTokens = 0
        val scratchpad = mutableListOf<ReActStep>()

        val agents = agentRegistry.getAllAgents()
        val maxSteps = config.globalMaxSteps

        for (stepIndex in 1..maxSteps) {
            val stepStart = System.currentTimeMillis()

            // 1. Plan
            val planResult = planner.plan(input, agents, config, scratchpad, stepIndex)
            totalTokens += planResult.tokensUsed
            agentCallback?.onThought(stepIndex, planResult.thought)

            val action = planResult.action

            // 2. Finish 或无法解析
            if (action == null || action is AgentAction.Finish) {
                val answer = (action as? AgentAction.Finish)?.answer ?: planResult.thought
                val step = ReActStep(stepIndex, planResult.thought, action, null,
                    System.currentTimeMillis() - stepStart)
                steps.add(step)

                val completionContext = buildCompletionContext(scratchpad, answer)
                val finalAnswer = summarizer.summarize(completionContext, input.role, input.locationInfo)
                val output = AgentOutput(finalAnswer, allToolCalls, steps, totalTokens)
                agentCallback?.onFinish(output)
                return@withContext output
            }

            // 3. Execute
            agentCallback?.onActionStart(stepIndex, action)
            val delegate = action as AgentAction.Delegate
            val timeoutMs = agentRegistry.getAgent(delegate.agent)
                ?.getTimeoutMs(delegate.tool) ?: ToolExecutorAgent.DEFAULT_TIMEOUT_MS
            val observation = withTimeoutOrNull(timeoutMs) {
                executeDelegate(delegate, allToolCalls, toolExecutionCallback)
            } ?: "错误: 工具执行超时"

            // 4. Review
            val decision = reviewer.review(planResult.thought, delegate, observation, scratchpad)

            when (decision) {
                is ReviewDecision.Continue -> {
                    logD("Observation: ${observation.take(200)}")
                    agentCallback?.onObservation(stepIndex, observation)
                    val step = ReActStep(stepIndex, planResult.thought, action, observation,
                        System.currentTimeMillis() - stepStart)
                    steps.add(step)
                    scratchpad.add(step)
                }
                is ReviewDecision.Retry -> {
                    logD("Retry: ${decision.reason}")
                    val retryObservation = withTimeoutOrNull(timeoutMs) {
                        executeDelegate(delegate, allToolCalls, toolExecutionCallback)
                    } ?: "错误: 工具执行超时"
                    agentCallback?.onObservation(stepIndex, retryObservation)
                    val step = ReActStep(stepIndex, planResult.thought, action, retryObservation,
                        System.currentTimeMillis() - stepStart)
                    steps.add(step)
                    scratchpad.add(step)
                }
                is ReviewDecision.Replan -> {
                    logD("Replan: ${decision.feedback}")
                    agentCallback?.onObservation(stepIndex, observation)
                    val step = ReActStep(stepIndex, planResult.thought, action,
                        "${observation}\n[审查反馈] ${decision.feedback}",
                        System.currentTimeMillis() - stepStart)
                    steps.add(step)
                    scratchpad.add(step)
                }
            }
        }

        logW("超过最大步数 $maxSteps")
        val lastThought = steps.lastOrNull()?.thought ?: "抱歉，处理时间过长"
        val completionContext = buildCompletionContext(scratchpad, lastThought)
        val finalAnswer = summarizer.summarize(completionContext, input.role, input.locationInfo)
        AgentOutput(finalAnswer, allToolCalls, steps, totalTokens)
    }

    /**
     * 构建完成上下文：将 scratchpad 中的操作步骤和结果汇总，
     * 让 Summarizer 能准确了解实际完成了什么操作
     */
    private fun buildCompletionContext(scratchpad: List<ReActStep>, finishAnswer: String): String {
        if (scratchpad.isEmpty()) return finishAnswer

        val sb = StringBuilder()
        sb.appendLine("## 已完成的操作步骤")
        for (step in scratchpad) {
            sb.appendLine("步骤${step.index}: ${step.thought}")
            if (step.observation != null) {
                sb.appendLine("执行结果: ${step.observation.take(3000)}")
            }
        }
        sb.appendLine()
        sb.appendLine("## 最终结论")
        sb.appendLine(finishAnswer)
        return sb.toString()
    }

    /**
     * 执行 delegate 动作：通过 AgentRegistry 派发给子Agent
     */
    private suspend fun executeDelegate(
        action: AgentAction.Delegate,
        allToolCalls: MutableList<ResponseToolCall>,
        toolExecutionCallback: ResponseGenerator.ToolExecutionCallback?
    ): String {
        val agent = agentRegistry.getAgent(action.agent)
        if (agent == null) {
            val availableAgents = agentRegistry.getAllAgents().map { "${it.id}(${it.name})" }
            return "错误: 未找到Agent '${action.agent}'，可用Agent: $availableAgents"
        }

        toolExecutionCallback?.onToolStart(action.tool, gson.toJson(action.args))

        return try {
            val executeResult = agent.execute(action.tool, action.args)
            val result = executeResult.text

            val toolCall = ResponseToolCall(
                id = UUID.randomUUID().toString(),
                name = action.tool,
                arguments = gson.toJson(action.args),
                result = result,
                isSuccess = !result.startsWith("错误:")
            )
            allToolCalls.add(toolCall)

            val isError = result.startsWith("错误:")
            toolExecutionCallback?.onToolResult(
                action.tool, result, isError,
                executeResult.serverId, executeResult.invokeResult
            )

            result
        } catch (e: Exception) {
            val errorText = "错误: 执行失败 - ${e.message}"
            val toolCall = ResponseToolCall(
                id = UUID.randomUUID().toString(),
                name = action.tool,
                arguments = gson.toJson(action.args),
                result = errorText,
                isSuccess = false
            )
            allToolCalls.add(toolCall)
            toolExecutionCallback?.onToolResult(action.tool, errorText, true)
            errorText
        }
    }
}
