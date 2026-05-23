package com.example.chat.core.agent.sub

import com.example.chat.core.agent.model.AgentAction
import com.example.chat.core.agent.model.ReActStep
import com.example.chat.core.agent.model.SubAgentTask
import com.example.chat.core.agent.model.ToolScope
import com.example.chat.core.agent.skill.AgentSkillLoader
import com.example.chat.core.protocol.ToolDefinition
import com.google.gson.Gson

class SubAgentPromptBuilder(
    private val gson: Gson,
    private val agentSkillLoader: AgentSkillLoader
) {
    companion object {
        private const val MAX_OBSERVATION_LENGTH = 8000
    }

    fun buildSystemPrompt(
        task: SubAgentTask,
        tools: List<ToolDefinition>,
        statusContext: String? = null
    ): String {
        val sb = StringBuilder()

        sb.appendLine("你是一个任务执行 agent。通过调用工具完成分配的任务。")
        sb.appendLine()
        sb.appendLine("## 你的任务")
        sb.appendLine(task.prompt)
        sb.appendLine()

        if (statusContext != null) {
            sb.appendLine("## 当前状态")
            sb.appendLine(statusContext)
            sb.appendLine()
        }

        val skillId = when (task.toolScope) {
            ToolScope.LOCAL -> "local_agent"
            ToolScope.MCP -> "mcp_agent"
            ToolScope.ALL -> "local_agent"
        }
        val skill = agentSkillLoader.loadSkill(skillId)
        if (skill != null) {
            sb.appendLine("## 工作指南")
            sb.appendLine(skill)
            sb.appendLine()
        }

        // 涉及设备操控时，追加设备操控专用指南
        if (task.toolScope != ToolScope.MCP && isDeviceControlTask(task.prompt)) {
            val deviceSkill = agentSkillLoader.loadSkill("device_control_agent")
            if (deviceSkill != null) {
                sb.appendLine("## 设备操控指南")
                sb.appendLine(deviceSkill)
                sb.appendLine()
            }
        }

        sb.appendLine("## 可用工具")
        if (tools.isEmpty()) {
            sb.appendLine("暂无可用工具")
        } else {
            for (tool in tools) {
                val params = gson.toJson(tool.function.parameters)
                sb.appendLine("- ${tool.function.name}: ${tool.function.description}")
                sb.appendLine("  参数: $params")
            }
        }

        sb.appendLine()
        sb.appendLine("""## 执行规则
每步输出一个 JSON：

### 调用工具
```json
{"thought": "分析当前状态，决定下一步操作", "action": {"type": "tool_call", "tool": "工具名称", "args": {"参数": "值"}}}
```

### 任务完成
```json
{"thought": "任务已完成", "action": {"type": "finish", "answer": "完成情况的简洁总结"}}
```

## 要求
1. 每步操作后观察结果，决定下一步
2. 遇到错误时尝试替代方案
3. 任务完成后立即 finish，不要执行多余操作
4. finish 的 answer 要包含关键结果数据，因为调用方依赖你的返回值""")

        return sb.toString()
    }

    /**
     * 判断任务是否涉及设备操控（屏幕交互、应用内操作等）
     */
    private fun isDeviceControlTask(prompt: String): Boolean {
        val keywords = listOf(
            "屏幕", "搜索框", "点击", "tap", "swipe", "滑动", "输入",
            "打开", "启动", "搜索", "播放", "导航", "填写", "表单",
            "按钮", "分析当前", "UI", "界面", "操作", "launchApp"
        )
        return keywords.any { prompt.contains(it, ignoreCase = true) }
    }

    fun buildUserPrompt(
        scratchpad: List<ReActStep>,
        stepIndex: Int
    ): String {
        val sb = StringBuilder()

        val recentSteps = scratchpad.takeLast(3)
        if (recentSteps.isNotEmpty()) {
            sb.appendLine("## 已执行的步骤")
            if (scratchpad.size > 3) {
                sb.appendLine("（更早的 ${scratchpad.size - 3} 步已省略）")
            }
            for (step in recentSteps) {
                sb.appendLine("### Step ${step.index}")
                sb.appendLine("Thought: ${step.thought}")
                if (step.action is AgentAction.ToolCall) {
                    sb.appendLine("Action: tool_call(${step.action.tool})")
                }
                if (step.observation != null) {
                    sb.appendLine("Observation: ${step.observation.take(MAX_OBSERVATION_LENGTH)}")
                }
                sb.appendLine()
            }
        }

        sb.appendLine("请输出第 $stepIndex 步的 JSON：")
        return sb.toString()
    }
}
