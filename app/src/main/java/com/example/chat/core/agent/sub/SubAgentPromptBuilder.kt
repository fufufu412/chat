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
每步按以下格式输出：

## Thought
（你的分析）

## Action
type: tool_call
tool: 工具名称
args: {"参数名": 值}

任务完成时：

## Thought
（完成总结）

## Action
type: finish
answer: 结果描述""")

        // 动态生成 few-shot 示例：从实际工具列表中取前两个生成具体例子
        sb.appendLine()
        sb.appendLine("## 示例")
        val exampleTools = filteredTools.take(2)
        for ((i, tool) in exampleTools.withIndex()) {
            val exampleArgs = generateExampleArgs(tool)
            sb.appendLine("""
### 示例${i + 1}
## Thought
需要调用 ${tool.function.name} 完成操作

## Action
type: tool_call
tool: ${tool.function.name}
args: $exampleArgs""".trimStart())
        }

        sb.appendLine()
        sb.appendLine("""## 规则
1. 每步只输出 Thought + Action，禁止编造 Observation（由系统返回）
2. args 是 JSON 格式：`{"key": "value"}`
3. 坐标参数用整数：`{"x": 540, "y": 88}`
4. 任务完成后立即 finish，answer 包含关键结果数据
5. 禁止使用 emoji""")

        return sb.toString()
    }

    /**
     * 从工具 schema 生成示例 args
     */
    private fun generateExampleArgs(tool: ToolDefinition): String {
        val params = tool.function.parameters
        val properties = (params["properties"] as? Map<*, *>) ?: return "{}"
        val result = mutableMapOf<String, Any>()
        for ((key, schema) in properties) {
            val keyStr = key as? String ?: continue
            val schemaMap = schema as? Map<*, *> ?: continue
            val type = schemaMap["type"] as? String
            result[keyStr] = when (type) {
                "integer", "number" -> 100
                "boolean" -> true
                else -> "示例值"
            }
        }
        return if (result.isEmpty()) "{}" else gson.toJson(result)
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

    /**
     * Plan-Execute 模式：构建带 WorkingMemory 的 user prompt
     * 聚焦于当前正在执行的 PlanStep，注入工作记忆上下文
     */
    fun buildExecuteUserPrompt(
        compressedContext: CompressedContext,
        stepIndex: Int,
        memory: WorkingMemory,
        currentPlanStep: PlanStep?
    ): String {
        val sb = StringBuilder()

        // 注入工作记忆
        sb.appendLine(memory.formatForPrompt())
        sb.appendLine()

        // 当前聚焦步骤
        if (currentPlanStep != null) {
            sb.appendLine("## 当前执行步骤")
            sb.appendLine("**${currentPlanStep.id}**: ${currentPlanStep.description}")
            if (currentPlanStep.toolsHint.isNotEmpty()) {
                sb.appendLine("建议工具: ${currentPlanStep.toolsHint.joinToString(", ")}")
            }
            sb.appendLine()
        }

        // 复用已有的步骤历史渲染逻辑
        val historyPart = buildStepHistory(compressedContext)
        if (historyPart.isNotBlank()) {
            sb.append(historyPart)
        }

        sb.appendLine("请输出第 $stepIndex 步：")
        return sb.toString()
    }

    /** 提取步骤历史渲染为独立方法，供两种模式复用 */
    private fun buildStepHistory(compressedContext: CompressedContext): String {
        val sb = StringBuilder()
        val hasSteps = compressedContext.summaryLine != null
                || compressedContext.condensedSteps.isNotEmpty()
                || compressedContext.recentSteps.isNotEmpty()

        if (!hasSteps) return ""

        sb.appendLine("## 已执行的步骤")
        compressedContext.summaryLine?.let {
            sb.appendLine("[早期摘要] $it")
            sb.appendLine()
        }
        for (step in compressedContext.condensedSteps) {
            appendStepToPrompt(sb, step, false)
        }
        for (step in compressedContext.recentSteps) {
            appendStepToPrompt(sb, step, true)
        }
        return sb.toString()
    }

    private fun appendStepToPrompt(sb: StringBuilder, step: ReActStep, full: Boolean) {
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
            val obs = if (full) step.observation.take(MAX_OBSERVATION_LENGTH) else step.observation
            sb.appendLine("Observation: $obs")
        }
        sb.appendLine()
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
