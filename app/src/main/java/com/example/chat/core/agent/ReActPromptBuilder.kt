package com.example.chat.core.agent

import com.example.chat.core.memory.ConversationContext
import com.example.chat.core.memory.Sender
import com.example.chat.core.memory.ToolContextManager
import com.example.chat.core.protocol.ToolDefinition
import com.example.chat.core.role.BotRole
import com.google.gson.Gson
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class ReActPromptBuilder @Inject constructor(
    private val gson: Gson
) {
    fun buildSystemPrompt(
        role: BotRole,
        tools: List<ToolDefinition>,
        maxSteps: Int
    ): String {
        val toolDescriptions = tools.joinToString("\n") { tool ->
            val params = gson.toJson(tool.function.parameters)
            "- ${tool.function.name}: ${tool.function.description}\n  参数: $params"
        }

        return """你是一个智能助手，使用 ReAct（推理-行动-观察）模式来帮助用户。

## 角色
${role.name}: ${role.description}

## 可用工具
$toolDescriptions

## 执行规则
1. 每步输出一个 JSON，包含 thought 和 action
2. action.type 只有两种值：
   - "invoke_tool": 调用一个工具，必须提供 name 和 params
   - "finish": 任务完成，提供 answer（直接面向用户的最终回答）
3. 根据工具返回的 observation 决定下一步
4. 最多执行 $maxSteps 步，尽量少步完成
5. 如果第一步就能直接回答用户，直接 finish，不要多余调用工具
6. finish 时的 answer 必须是自然语言，直接给用户看

## 输出格式（严格 JSON，不要输出其他内容）
```json
{
  "thought": "我的推理过程...",
  "action": {
    "type": "invoke_tool",
    "name": "工具名称",
    "params": { "参数名": "参数值" }
  }
}
```

或者任务完成时：
```json
{
  "thought": "已经收集到足够信息...",
  "action": {
    "type": "finish",
    "answer": "面向用户的最终回答"
  }
}
```"""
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
                if (step.action is AgentAction.InvokeTool) {
                    sb.appendLine("Action: invoke_tool(${step.action.name})")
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
}
