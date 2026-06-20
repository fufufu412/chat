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
            "info_query_agent",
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
- 调用合适的工具获取结果
- 完成后立即调用 finish，answer 中直接写出完整结果（关键数据、摘要、结论等），不要创建额外文件来"保存"结果
- **ask_user 是最后手段**：仅在所有工具都无法获取信息时才允许使用；参数有多个合理选项时自己选择，禁止用 ask_user 解决不确定性
- 禁止用 ask_user 重复询问用户消息中已隐含的偏好
- 禁止使用 emoji"""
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
2. finish: 任务完成，answer 包含关键结果
3. ask_user: **最后手段**（见下方 ask_user 严格规则）
4. 直接调用单个工具：仅当需要等待结果再决定时使用

## ask_user 严格规则
- **这是最后手段**：仅在所有可用工具（含 searchApp/launchApp/captureScreen/analyzeImage/getUITree/getCurrentPageInfo 等感知类工具）都无法获取所需信息时才允许调用 ask_user
- **禁止用 ask_user 解决参数不确定性**：参数有多个合理选项时自己选择最合理的一个继续，禁止把不确定性抛给用户
- **禁止重复询问**：用户消息中已隐含的偏好、从工具结果中能推断出的信息，禁止再 ask_user 确认
- **遇到权限弹窗/系统确认框**：先 captureScreen+analyzeImage 或 getUITree 识别弹窗内容，自行决定合理的默认操作，仅在真的无任何工具能继续时才 ask_user
- 频繁调用 ask_user 会严重破坏用户体验，请严肃评估必要性

## 规则
- 尽量在一轮内通过 execute_tools 完成多个操作
- 任务完成后立即调用 finish，answer 中直接写出完整结果，不要创建额外文件来"保存"结果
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
