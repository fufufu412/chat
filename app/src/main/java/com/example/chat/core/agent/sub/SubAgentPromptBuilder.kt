package com.example.chat.core.agent.sub

import com.example.chat.core.agent.model.subagent.SubAgentTask
import com.example.chat.core.agent.skill.AgentSkillLoader
import com.example.chat.core.agent.skill.SkillEntry
import com.example.chat.core.agent.skill.SkillMetadata
import com.example.chat.core.agent.sub.model.DAGIterationRecord
import com.example.chat.core.prompt.PromptRuntime
import android.util.Log
import com.example.chat.core.protocol.ToolDefinition
import com.google.gson.Gson
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class SubAgentPromptBuilder(
    private val gson: Gson,
    private val agentSkillLoader: AgentSkillLoader,
    private val promptRuntime: PromptRuntime
) {
    companion object {
        private const val TAG = "SubAgentPromptBuilder"
        private val DEVICE_CONTROL_TOOLS = setOf(
            "captureScreen", "getUITree", "analyzeImage",
            "tap", "longPress", "swipe",
            "a11yTap", "a11yLongPress", "a11ySwipe", "a11yInputText"
        )
        /** 简单 skill：使用精简 prompt，跳过 DAG/batch 策略 */
        private val SIMPLE_SKILL_IDS = setOf(
            "reminder",
            "app_manage",
            "image_generate",
            "location"
        )
    }

    /**
     * 构建系统提示词
     *
     * 根据 skill 类型选择不同策略：
     * - 简单 skill：精简 prompt，无 DAG/batch 策略，节省 token
     * - 复杂 skill：完整 prompt，包含 DAG/batch 策略
     */
    fun buildSystemPrompt(
        task: SubAgentTask,
        tools: List<ToolDefinition>,
        statusContext: String? = null
    ): String {
        val isSimple = task.skillId in SIMPLE_SKILL_IDS
        val loadedSkills = loadSkillsForTask(task)

        // 注入当前时间上下文
        val timeContext = "当前时间：${getCurrentTimeString()}\n\n"

        // 预渲染状态上下文（仅设备操控类 skill 需要）
        val statusSection = if (statusContext != null && loadedSkills.any { hasDeviceControlTools(it) }) {
            "## 当前状态\n$statusContext\n\n"
        } else ""

        // 预渲染 skill 内容
        val skillSections = loadedSkills.joinToString("\n") { skill ->
            "## ${skill.metadata.name}\n${skill.content}\n"
        }
        val skillSectionsWithTrailing = if (skillSections.isNotEmpty()) "$skillSections\n" else ""

        // 根据 skill 声明的 toolNames 过滤工具列表
        val filteredTools = filterToolsBySkills(tools, loadedSkills, task)

        // 简单 skill 使用精简的工具描述（仅名称+描述，不含参数 schema）
        val toolDescriptions = if (filteredTools.isEmpty()) {
            "暂无可用工具"
        } else if (isSimple) {
            filteredTools.joinToString("\n") { tool ->
                "- ${tool.function.name}: ${tool.function.description}"
            }
        } else {
            // tool_call 模式下 API 的 tools 参数已传完整 schema，
            // system prompt 只需列出工具名称和描述，避免双重描述浪费 token
            filteredTools.joinToString("\n") { tool ->
                "- ${tool.function.name}: ${tool.function.description}"
            }
        }

        // 简单 skill 使用精简模板，跳过 DAG/batch 策略
        if (isSimple) {
            return buildSimpleSystemPrompt(task, timeContext, skillSectionsWithTrailing, toolDescriptions)
        }

        val context = mapOf<String, Any>(
            "taskPrompt" to task.prompt,
            "timeContext" to timeContext,
            "statusSection" to statusSection,
            "skillSections" to skillSectionsWithTrailing,
            "toolDescriptions" to toolDescriptions
        )
        val renderResult = promptRuntime.render(PromptRuntime.SUBAGENT_SYSTEM, context)
        if (renderResult.success) {
            Log.i(TAG,"${renderResult}")
            return renderResult.result
        }

        Log.w(TAG, "模板渲染失败: ${renderResult.errors}, 使用 fallback")
        return buildFallbackSystemPrompt(task, timeContext, statusSection, skillSectionsWithTrailing, toolDescriptions)
    }

    /**
     * 简单 skill 的精简 system prompt
     * 不含 DAG/batch 策略、execute_tools 说明，大幅减少 token
     */
    private fun buildSimpleSystemPrompt(
        task: SubAgentTask,
        timeContext: String,
        skillSections: String,
        toolDescriptions: String
    ): String {
        return """你是一个任务执行 agent。调用工具完成任务，完成后调用 finish。

## 任务
${task.prompt}

$timeContext$skillSections## 可用工具
$toolDescriptions

## 规则
- **每个工具同一参数最多调用 1 次**：拿到结果后立刻调用 finish，禁止再次调用相同工具验证或刷新。
- **finish.answer 写简短结论（1–3 句）**：只写关键结论或核心数值，不要把工具返回的原始数据再用自然语言重述一遍。完整结果系统会自动从工具返回中保留并透传给上层，无需在 answer 中重复。
- **ask_user 何时该问、何时不该问**：
  - 该问：关键参数（影响结果方向、不可逆、涉及金额/账户/收件人/具体目标对象/文件等）有多个合理选项且无法从用户消息或工具结果推断。
  - 不该问：装饰性 / 可替代参数（如歌曲、搜索词、配色、排序方式）——自己选最合理的一个继续。
  - 不该问：用户消息中已隐含的偏好；ask_user 不是用来汇报成功结果的，不要滥用。
- 禁止使用 emoji。"""
    }

    private fun buildFallbackSystemPrompt(
        task: SubAgentTask,
        timeContext: String,
        statusSection: String,
        skillSections: String,
        toolDescriptions: String
    ): String {
        return """你是一个任务执行 agent。通过调用工具完成分配的任务。

## 你的任务
${task.prompt}

$timeContext$statusSection$skillSections## 可用工具
$toolDescriptions

## 工具调用策略（重要）
**优先使用 execute_tools 批量调用多个工具**，这能大幅提高效率：

1. 适合批量调用的场景：
   - 无依赖的工具
   - 有依赖但可用 dependsOn
2. **避免逐个调用**：每轮只调用一个工具效率极低，浪费 token
3. 只有需要根据前一步结果决定下一步时，才单独调用

## 可用操作
1. execute_tools: 批量调用多个工具
2. finish: 任务完成，answer 只写 1–3 句简短结论
3. ask_user: 关键参数无法推断时使用（见下方决策规则）
4. 直接调用单个工具：仅当需要等待结果再决定时使用

## ask_user 决策规则
- **该问**：关键参数（影响结果方向、不可逆、涉及金额/账户/收件人/具体目标对象/文件等）有多个合理选项，且**无法**从用户消息或工具结果推断时，应当询问用户做决定。
- **不该问**：装饰性或可替代的参数（如歌曲、搜索关键词、配色、排序方式、同质化候选）——自己选最合理的一个继续执行。
- **不该问**：用户消息中已隐含的偏好（如「帮我点外卖」「搜索一下」），从工具结果可推断的信息，不要再 ask_user 确认。
- **不该问**：ask_user 不是用来汇报成功结果的，任务完成走 finish。
- 频繁 ask_user 会打断对话节奏，每问一次都要确认必要性。

## 规则
- 尽量在一轮内通过 execute_tools 完成多个操作
- 尽量高效的完成任务，根据输入以及工具找到，最快能够完成任务的方式，而不是自由发挥
- **禁止重复调用确认**：同一工具+同一参数只调用 1 次，拿到结果后立刻继续下一步或 finish，绝不要再次调用相同工具验证或刷新结果。工具返回的数据是可靠的，不需要二次确认。
- 任务完成后立即调用 finish，answer 只写简短结论（1–3 句），不要用自然语言重述工具返回的原始数据——完整数据系统会自动保留并透传
- 禁止使用 emoji"""
    }

    /**
     * 构建带 DAG 迭代历史的 user prompt（tool_call DAG 模式）
     */
    fun buildUserPromptWithHistory(
        history: List<DAGIterationRecord>,
        iteration: Int
    ): String {
        if (history.isEmpty()) {
            return "请开始执行任务。根据任务目标，调用合适的工具。"
        }

        val sb = StringBuilder()
        sb.appendLine("## 执行历史")

        for (record in history) {
            sb.appendLine("### 迭代 ${record.iteration}")
            for (node in record.nodes) {
                val output = record.results[node.id]
                val status = when {
                    output == null -> "未执行"
                    output.isError -> "失败"
                    else -> "成功"
                }
                val resultPreview = output?.result?.take(200) ?: ""
                sb.appendLine("- [${node.id}] ${node.tool}(${gson.toJson(node.args).take(100)}) → $status: $resultPreview")
            }
            if (!record.reviewFeedback.isNullOrEmpty()) {
                sb.appendLine("审阅反馈: ${record.reviewFeedback}")
            }
            sb.appendLine()
        }

        sb.appendLine("当前是第 $iteration 轮迭代。请根据以上执行结果，继续执行或调用 finish 完成任务。")
        return sb.toString()
    }

    /**
     * 获取经 skill 过滤后的工具列表（供 SubAgent 构建 toolDefs 使用）
     */
    fun getFilteredTools(
        task: SubAgentTask,
        allTools: List<ToolDefinition>
    ): List<ToolDefinition> {
        val loadedSkills = loadSkillsForTask(task)
        return filterToolsBySkills(allTools, loadedSkills, task)
    }

    private fun filterToolsBySkills(
        tools: List<ToolDefinition>,
        loadedSkills: List<SkillEntry>,
        task: SubAgentTask
    ): List<ToolDefinition> {
        val requiredToolNames = loadedSkills.flatMap { it.effectiveAllowedTools }.toSet()
        if (requiredToolNames.isEmpty()) return tools

        val filtered = tools.filter { it.function.name in requiredToolNames }
        val availableNames = tools.map { it.function.name }.toSet()
        val missing = requiredToolNames - availableNames
        if (missing.isNotEmpty()) {
            Log.w(TAG, "Skill 声明的工具不存在于工具池: $missing（skillId=${task.skillId}）")
        }
        if (filtered.isEmpty() && requiredToolNames.isNotEmpty()) {
            Log.e(TAG, "工具过滤后为空！回退到全量工具")
            return tools
        }
        return filtered
    }

    private fun loadSkillsForTask(task: SubAgentTask): List<SkillEntry> {
        if (!task.skillId.isNullOrEmpty()) {
            val entry = agentSkillLoader.loadSkillEntry(task.skillId)
            if (entry != null) return listOf(entry)
        }
        val allSkills = agentSkillLoader.loadAvailableSkillEntries()
        val matched = allSkills
            .filter { it.metadata.appendable && matchesTask(task.prompt, it.metadata) }
            .sortedByDescending { it.metadata.priority }
        return if (matched.isNotEmpty()) listOf(matched.first()) else emptyList()
    }

    private fun hasDeviceControlTools(skill: SkillEntry): Boolean {
        return skill.metadata.allowedTools.any { it in DEVICE_CONTROL_TOOLS }
    }

    private fun matchesTask(prompt: String, metadata: SkillMetadata): Boolean {
        if (metadata.triggerKeywords.isEmpty()) return false
        return metadata.triggerKeywords.any { prompt.contains(it, ignoreCase = true) }
    }

    private fun getCurrentTimeString(): String {
        val weekDays = arrayOf("日", "一", "二", "三", "四", "五", "六")
        val now = Date()
        val dateFmt = SimpleDateFormat("yyyy年MM月dd日 HH:mm", Locale.CHINA)
        val cal = java.util.Calendar.getInstance().apply { time = now }
        val dayOfWeek = weekDays[cal.get(java.util.Calendar.DAY_OF_WEEK) - 1]
        return "${dateFmt.format(now)} 星期$dayOfWeek"
    }
}
