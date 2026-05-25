package com.example.chat.core.agent.sub

import com.example.chat.core.agent.model.action.AgentAction
import com.example.chat.core.agent.model.action.ReActStep
import com.example.chat.core.agent.model.subagent.SubAgentTask
import com.example.chat.core.agent.infra.CompressedContext
import com.example.chat.core.agent.skill.AgentSkillLoader
import com.example.chat.core.agent.skill.SkillEntry
import com.example.chat.core.agent.skill.SkillMetadata
import android.util.Log
import com.example.chat.core.protocol.ToolDefinition
import com.google.gson.Gson

class SubAgentPromptBuilder(
    private val gson: Gson,
    private val agentSkillLoader: AgentSkillLoader
) {
    companion object {
        private const val TAG = "SubAgentPromptBuilder"
        private const val MAX_OBSERVATION_LENGTH = 8000
        private val DEVICE_CONTROL_TOOLS = setOf(
            "captureScreen", "getUITree", "analyzeScreenshot",
            "tap", "longPress", "swipe",
            "a11yTap", "a11yLongPress", "a11ySwipe", "a11yInputText"
        )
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

        // 按需加载 skill：优先按 skillId 精确加载，回退到 toolScope 过滤
        val loadedSkills = loadSkillsForTask(task)

        // 注入状态上下文（仅当加载的 skill 需要设备操控工具时才注入无障碍状态）
        if (statusContext != null && loadedSkills.any { hasDeviceControlTools(it) }) {
            sb.appendLine("## 当前状态")
            sb.appendLine(statusContext)
            sb.appendLine()
        }

        // 注入 skill 内容
        for (skill in loadedSkills) {
            sb.appendLine("## ${skill.metadata.name}")
            sb.appendLine(skill.content)
            sb.appendLine()
        }

        // 根据加载的 skill 声明的 toolNames 过滤工具列表
        val requiredToolNames = loadedSkills
            .flatMap { it.metadata.toolNames }
            .toSet()

        // 如果 skill 声明了 toolNames，则只注入这些工具；否则注入全部
        val filteredTools = if (requiredToolNames.isNotEmpty()) {
            val filtered = tools.filter { it.function.name in requiredToolNames }
            // 校验：检查 skill 声明的工具是否都存在于工具池中
            val availableNames = tools.map { it.function.name }.toSet()
            val missing = requiredToolNames - availableNames
            if (missing.isNotEmpty()) {
                Log.w(TAG, "Skill 声明的工具不存在于工具池: $missing（skillId=${task.skillId}）")
            }
            if (filtered.isEmpty() && requiredToolNames.isNotEmpty()) {
                Log.e(TAG, "工具过滤后为空！skill 声明了 ${requiredToolNames.size} 个工具但全部不匹配，回退到全量工具")
                tools
            } else {
                filtered
            }
        } else {
            tools
        }

        sb.appendLine("## 可用工具")
        if (filteredTools.isEmpty()) {
            sb.appendLine("暂无可用工具")
        } else {
            for (tool in filteredTools) {
                val params = gson.toJson(tool.function.parameters)
                sb.appendLine("- ${tool.function.name}: ${tool.function.description}")
                sb.appendLine("  参数: $params")
            }
        }

        sb.appendLine()
        sb.appendLine("""## 输出格式
每步严格按以下 Markdown 格式输出（不要用 JSON）：

### 调用工具时
## Thought
分析当前状态，决定下一步操作

## Action
type: tool_call
tool: 工具名称
args: {"参数": "值"}

### 任务完成时
## Thought
任务已完成

## Action
type: finish
answer: 完成情况的简洁总结

## 严格禁止（违反将导致执行失败）
1. **禁止编造 Observation**：每步只输出 Thought + Action，Observation 由系统自动返回。绝对不要自己编写或预测工具执行结果！
2. **args 必须是合法 JSON**：使用冒号分隔键值 `{"x": 540, "y": 88}`，禁止用等号 `{x=540, y=88}`
3. **坐标参数必须是整数**：写 `{"x": 540, "y": 88}`，禁止写浮点数 `{"x": 540.0, "y": 88.0}`
4. **禁止使用 emoji**：回复和 answer 中只能使用纯文字和标准标点符号，禁止使用任何 emoji、表情符号、图标（如😉😊🎮❤️等）

## 要求
1. 每步操作后观察结果，决定下一步
2. 遇到错误时尝试替代方案
3. 任务完成后立即 finish，不要执行多余操作
4. finish 的 answer 要包含关键结果数据，因为调用方依赖你的返回值""")

        return sb.toString()
    }

    /**
     * 按需加载 skill：优先按 skillId 精确匹配，回退到关键词匹配
     */
    private fun loadSkillsForTask(task: SubAgentTask): List<SkillEntry> {
        // 优先：编排器指定了 skillId，精确加载该 skill
        if (!task.skillId.isNullOrEmpty()) {
            val entry = agentSkillLoader.loadSkillEntry(task.skillId)
            if (entry != null) return listOf(entry)
        }

        // 回退：从所有 skill 中按关键词匹配，只取优先级最高的 1 个（避免多命中导致工具集合并）
        val allSkills = agentSkillLoader.loadAllSkillEntries()
        val matched = allSkills
            .filter { it.metadata.appendable && matchesTask(task.prompt, it.metadata) }
            .sortedByDescending { it.metadata.priority }

        return if (matched.isNotEmpty()) listOf(matched.first()) else emptyList()
    }

    /**
     * 判断 skill 是否包含设备操控工具（需要无障碍状态上下文）
     */
    private fun hasDeviceControlTools(skill: SkillEntry): Boolean {
        return skill.metadata.toolNames.any { it in DEVICE_CONTROL_TOOLS }
    }

    /**
     * 根据 skill 元数据中的 triggerKeywords 匹配任务描述
     */
    private fun matchesTask(prompt: String, metadata: SkillMetadata): Boolean {
        if (metadata.triggerKeywords.isEmpty()) return false
        return metadata.triggerKeywords.any { prompt.contains(it, ignoreCase = true) }
    }

    fun buildUserPrompt(
        compressedContext: CompressedContext,
        stepIndex: Int
    ): String {
        val sb = StringBuilder()

        val hasSteps = compressedContext.summaryLine != null
                || compressedContext.condensedSteps.isNotEmpty()
                || compressedContext.recentSteps.isNotEmpty()

        if (hasSteps) {
            sb.appendLine("## 已执行的步骤")

            // 最早期摘要行
            compressedContext.summaryLine?.let {
                sb.appendLine("[早期摘要] $it")
                sb.appendLine()
            }

            // 中间精简步骤（observation 已被 ContextCompressor 截断）
            for (step in compressedContext.condensedSteps) {
                sb.appendLine("### Step ${step.index}")
                sb.appendLine("## Thought")
                sb.appendLine(step.thought)
                if (step.action is AgentAction.ToolCall) {
                    sb.appendLine("## Action")
                    sb.appendLine("type: tool_call")
                    sb.appendLine("tool: ${step.action.tool}")
                    sb.appendLine("args: ${step.action.args}")
                } else if (step.action is AgentAction.Finish) {
                    sb.appendLine("## Action")
                    sb.appendLine("type: finish")
                    sb.appendLine("answer: ${step.action.answer}")
                }
                if (step.observation != null) {
                    sb.appendLine("Observation: ${step.observation}")
                }
                sb.appendLine()
            }

            // 最近完整步骤
            for (step in compressedContext.recentSteps) {
                sb.appendLine("### Step ${step.index}")
                sb.appendLine("## Thought")
                sb.appendLine(step.thought)
                if (step.action is AgentAction.ToolCall) {
                    sb.appendLine("## Action")
                    sb.appendLine("type: tool_call")
                    sb.appendLine("tool: ${step.action.tool}")
                    sb.appendLine("args: ${step.action.args}")
                } else if (step.action is AgentAction.Finish) {
                    sb.appendLine("## Action")
                    sb.appendLine("type: finish")
                    sb.appendLine("answer: ${step.action.answer}")
                }
                if (step.observation != null) {
                    sb.appendLine("Observation: ${step.observation.take(MAX_OBSERVATION_LENGTH)}")
                }
                sb.appendLine()
            }
        }

        sb.appendLine("请输出第 $stepIndex 步：")
        return sb.toString()
    }
}
