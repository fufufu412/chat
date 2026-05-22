package com.example.chat.core.agent.react

import android.util.Log
import com.example.chat.core.agent.executor.ToolExecutorAgent
import com.example.chat.core.agent.model.AgentAction
import com.example.chat.core.agent.model.ReActStep
import com.example.chat.core.memory.ConversationContext
import com.example.chat.core.memory.Sender
import com.example.chat.core.memory.ToolContextManager
import com.example.chat.core.prompt.ReActPromptRuntime
import com.example.chat.core.response.LocationInfo
import com.example.chat.core.role.BotRole
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class ReActPromptBuilder @Inject constructor(
    private val reactPromptRuntime: ReActPromptRuntime
) {
    companion object {
        private const val TAG = "ReActPromptBuilder"
    }

    /**
     * 构建系统 Prompt（Agent 派发模式）
     *
     * 使用 ReActPromptRuntime 渲染模板，注入世界知识（时间/位置/记忆/工具记录），
     * 不注入角色行为方式（情绪状态等）
     */
    fun buildSystemPrompt(
        role: BotRole,
        agents: List<ToolExecutorAgent>,
        maxSteps: Int,
        locationInfo: LocationInfo? = null,
        memoryFragments: List<String> = emptyList(),
        toolRecords: List<Map<String, String>> = emptyList()
    ): String {
        return reactPromptRuntime.renderSystemPrompt(
            role = role,
            agents = agents,
            maxSteps = maxSteps,
            locationInfo = locationInfo,
            memoryFragments = memoryFragments,
            toolRecords = toolRecords
        )
    }

    fun buildUserPrompt(
        userMessage: String,
        conversationHistory: ConversationContext,
        scratchpad: List<ReActStep>,
        stepIndex: Int
    ): String {
        val sb = StringBuilder()

        val recentMessages = conversationHistory.messages.takeLast(6)
        if (recentMessages.isNotEmpty()) {
            sb.appendLine("## 对话历史")
            for (msg in recentMessages) {
                val sender = if (msg.sender == Sender.USER) "用户" else "助手"
                sb.appendLine("$sender: ${msg.content}")
            }
            sb.appendLine()
        }

        val recentSteps = scratchpad.takeLast(3)
        if (recentSteps.isNotEmpty()) {
            sb.appendLine("## 已执行的步骤")
            if (scratchpad.size > 3) {
                sb.appendLine("（更早的 ${scratchpad.size - 3} 步已省略）")
            }
            for (step in recentSteps) {
                sb.appendLine("### Step ${step.index}")
                sb.appendLine("Thought: ${step.thought}")
                if (step.action is AgentAction.Delegate) {
                    sb.appendLine("Action: delegate(${step.action.agent}, ${step.action.tool})")
                }
                if (step.observation != null) {
                    sb.appendLine("Observation: ${step.observation.take(ToolContextManager.MAX_RESULT_LENGTH)}")
                }
                sb.appendLine()
            }
        }

        sb.appendLine("## 用户消息")
        sb.appendLine(userMessage)
        sb.appendLine()
        sb.appendLine("请输出第 $stepIndex 步的 JSON：")

        return sb.toString()
    }

    /**
     * 构建归纳润色 Prompt
     *
     * ReAct 完成后，注入角色行为方式和对话风格，对 finalAnswer 进行润色
     */
    fun buildSummarizePrompt(
        role: BotRole,
        reactResult: String,
        conversationContext: String = "",
        locationInfo: LocationInfo? = null,
        memoryFragments: List<String> = emptyList(),
        behaviorParams: Map<String, Any> = emptyMap()
    ): String {
        return reactPromptRuntime.renderSummarizePrompt(
            role = role,
            reactResult = reactResult,
            conversationContext = conversationContext,
            locationInfo = locationInfo,
            memoryFragments = memoryFragments,
            behaviorParams = behaviorParams
        )
    }
}
