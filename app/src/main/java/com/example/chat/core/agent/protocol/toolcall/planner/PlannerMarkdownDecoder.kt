package com.example.chat.core.agent.protocol.toolcall.planner

import android.util.Log
import com.example.chat.core.agent.model.action.AgentAction
import com.example.chat.core.agent.model.action.ExecutionPlan
import com.example.chat.core.agent.model.action.PlannedStep
import com.example.chat.core.agent.parser.FrontmatterParser

/**
 * Planner Markdown 格式解码器
 *
 * 将 LLM 输出的 Markdown 格式执行计划解码为 ExecutionPlan。
 * 与旧版 JSON 解码器的核心区别：不再因缺失字段 throw 导致整步跳过，
 * 而是用默认值填充，确保每一步都能被保留和执行。
 *
 * Markdown 格式示例：
 * ```
 * thought: 用户需要同时查天气和新闻
 * confidence: 0.9
 *
 * ## Step 1
 * action_type: spawn_agent
 * skill_id: weather
 * prompt: 查询杭州今日天气
 * expected_outcome: 获取杭州天气数据
 *
 * ## Step 2
 * action_type: finish
 * answer: 汇总天气和新闻信息
 * depends_on: [1]
 * ```
 */
object PlannerMarkdownDecoder {

    private const val TAG = "PlannerMarkdownDecoder"

    /** 步骤段落的分割正则：匹配 "## Step N" 开头 */
    private val STEP_HEADER_PATTERN = Regex("""(?:^|\n)##\s+Step\s+(\d+)""", RegexOption.IGNORE_CASE)

    /** 已知的步骤字段 key（用于 key:value 解析） */
    private val STEP_KNOWN_KEYS = setOf(
        "action_type", "description", "skill_id", "prompt",
        "answer", "depends_on", "expected_outcome",
        "question", "options", "context"
    )

    /** 顶层已知 key（thought, confidence） */
    private val TOP_LEVEL_KEYS = setOf("thought", "confidence")

    /** key:value 行匹配正则 */
    private val KEY_VALUE_PATTERN = Regex("""^(\w+):\s*(.*)""")

    /**
     * 解码 Markdown 文本为 ExecutionPlan
     *
     * @param markdown LLM 输出的 Markdown 计划文本
     * @param confidence 从 arguments JSON 中提取的置信度（可能为 null）
     * @return ExecutionPlan，至少包含 1 个步骤
     * @throws IllegalArgumentException 如果 markdown 为空或所有步骤都无法解析
     */
    fun decode(markdown: String, confidence: Float? = null): ExecutionPlan {
        if (markdown.isBlank()) {
            throw IllegalArgumentException("plan_markdown 为空")
        }

        Log.d(TAG, "decode markdown length=${markdown.length}")

        // 1. 提取顶层 key:value（thought, confidence）
        val topLevel = extractTopLevelFields(markdown)
        val thought = topLevel["thought"] ?: ""
        val parsedConfidence = topLevel["confidence"]?.toFloatOrNull() ?: confidence ?: 0.8f

        // 2. 按 ## Step N 分割段落
        val stepSections = splitStepSections(markdown)

        // 3. 解析每个步骤
        val steps = mutableListOf<PlannedStep>()
        val skippedSteps = mutableListOf<String>()

        for ((index, section) in stepSections.withIndex()) {
            try {
                val step = parseStepSection(section, index)
                steps.add(step)
            } catch (e: Exception) {
                Log.w(TAG, "Failed to parse step section ${index + 1}: ${e.message}")
                skippedSteps.add("step ${index + 1} (${e.message})")
            }
        }

        if (steps.isEmpty() && skippedSteps.isNotEmpty()) {
            Log.e(TAG, "所有步骤都无法解析: $skippedSteps")
            throw IllegalArgumentException("所有步骤都无法解析: ${skippedSteps.joinToString("; ")}")
        }

        if (skippedSteps.isNotEmpty()) {
            Log.w(TAG, "解析 ${steps.size} 个步骤成功，跳过 ${skippedSteps.size} 个: $skippedSteps")
        }

        Log.d(TAG, "decoded plan: ${steps.size} steps, confidence=$parsedConfidence")
        return ExecutionPlan(steps, thought, parsedConfidence)
    }

    /**
     * 提取 ## Step N 之前的顶层 key:value 字段
     *
     * 扫描文本直到第一个 ## Step 标记，提取 thought 和 confidence。
     */
    private fun extractTopLevelFields(markdown: String): Map<String, String> {
        val result = mutableMapOf<String, String>()
        // 找到第一个 ## Step 的位置，只解析它之前的内容
        val firstStepIndex = STEP_HEADER_PATTERN.find(markdown)?.range?.first ?: markdown.length
        val headerSection = markdown.substring(0, firstStepIndex)

        for (line in headerSection.lines()) {
            val trimmed = line.trim()
            if (trimmed.isEmpty()) continue
            val match = KEY_VALUE_PATTERN.matchEntire(trimmed)
            if (match != null) {
                val key = match.groupValues[1].lowercase()
                if (key in TOP_LEVEL_KEYS) {
                    result[key] = match.groupValues[2].trim()
                }
            }
        }
        return result
    }

    /**
     * 按 ## Step N 分割 Markdown 文本为步骤段落
     *
     * @return 每个段落包含 step_index 和段落文本内容
     */
    private fun splitStepSections(markdown: String): List<StepSection> {
        val sections = mutableListOf<StepSection>()

        // 用正则找到所有 ## Step N 标记
        val matches = STEP_HEADER_PATTERN.findAll(markdown).toList()
        if (matches.isEmpty()) {
            // 没有 ## Step 标记：整个文本当作单步处理
            Log.d(TAG, "未找到 ## Step 标记，将整个文本当作单步")
            // 尝试从文本中解析 key:value
            val kv = parseKeyValues(markdown)
            if (kv.containsKey("action_type")) {
                sections.add(StepSection(stepIndex = 1, content = markdown))
            } else {
                Log.w(TAG, "文本中没有 action_type 字段，无法当作单步")
            }
            return sections
        }

        // 按标记分割段落
        for ((i, match) in matches.withIndex()) {
            val stepIndex = match.groupValues[1].toIntOrNull() ?: (i + 1)
            val start = match.range.last + 1
            val end = if (i + 1 < matches.size) matches[i + 1].range.first else markdown.length
            val content = markdown.substring(start, end).trim()
            sections.add(StepSection(stepIndex = stepIndex, content = content))
        }

        return sections
    }

    /**
     * 解析单个步骤段落为 PlannedStep
     *
     * 核心改进：缺失字段用默认值填充，不再 throw 导致整步跳过。
     * 只有 action_type 缺失时才跳过该步（因为没有 action_type 无法确定步骤类型）。
     */
    private fun parseStepSection(section: StepSection, fallbackIndex: Int): PlannedStep {
        val kv = parseKeyValues(section.content)

        val actionType = kv["action_type"]
            ?.lines()?.firstOrNull()?.trim()?.lowercase()
            ?: throw IllegalArgumentException("action_type 缺失")

        val stepIndex = section.stepIndex
        val description = kv["description"] ?: "执行 $actionType"
        val expectedOutcome = kv["expected_outcome"]

        val dependsOn = parseDependsOn(kv["depends_on"])

        val action = when (actionType) {
            "spawn_agent" -> AgentAction.SpawnAgent(
                prompt = kv["prompt"] ?: run {
                    Log.w(TAG, "步骤 $stepIndex: spawn_agent 缺失 prompt，使用 skill_id 作为兜底")
                    kv["skill_id"] ?: ""
                },
                skillId = kv["skill_id"]
            )
            "finish" -> AgentAction.Finish(
                answer = kv["answer"] ?: ""
            )
            "ask_user" -> AgentAction.AskUser(
                question = kv["question"] ?: "",
                options = parseOptions(kv["options"]),
                context = kv["context"] ?: ""
            )
            else -> throw IllegalArgumentException("未知的 action_type: $actionType")
        }

        return PlannedStep(
            stepIndex = stepIndex,
            action = action,
            description = description,
            expectedOutcome = expectedOutcome,
            dependsOn = dependsOn
        )
    }

    /**
     * 解析 key:value 对
     *
     * 支持多行值：prompt/answer/question 的值可以跨多行，
     * 直到遇到下一个已知 key 或段落结束。
     */
    private fun parseKeyValues(content: String): Map<String, String> {
        val result = mutableMapOf<String, String>()
        var currentKey: String? = null
        var currentValue = StringBuilder()

        for (line in content.lines()) {
            val trimmed = line.trim()
            if (trimmed.isEmpty()) continue

            // 遇到子段头部停止
            if (trimmed.startsWith("### ")) break

            val match = KEY_VALUE_PATTERN.matchEntire(trimmed)
            if (match != null && match.groupValues[1].lowercase() in STEP_KNOWN_KEYS) {
                // 保存之前的 key:value
                if (currentKey != null) {
                    result[currentKey] = currentValue.toString().trim()
                }
                currentKey = match.groupValues[1].lowercase()
                currentValue = StringBuilder(match.groupValues[2])
            } else if (currentKey != null) {
                // 多行值追加
                currentValue.append("\n").append(trimmed)
            }
        }

        // 保存最后一个 key:value
        if (currentKey != null) {
            result[currentKey] = currentValue.toString().trim()
        }

        return result
    }

    /**
     * 解析 depends_on 字段
     *
     * 支持格式：
     * - "[1, 2]" → [1, 2]
     * - "1, 2" → [1, 2]
     * - "1" → [1]
     * - "" → emptyList()
     * - null → emptyList()
     */
    private fun parseDependsOn(value: String?): List<Int> {
        if (value == null || value.isBlank()) return emptyList()

        val cleaned = value.trim()

        // [1, 2] 格式
        if (cleaned.startsWith("[") && cleaned.endsWith("]")) {
            return FrontmatterParser.parseList(cleaned)
                .mapNotNull { it.toIntOrNull() }
        }

        // 1, 2 格式（逗号分隔）
        if (cleaned.contains(",")) {
            return cleaned.split(",")
                .mapNotNull { it.trim().toIntOrNull() }
        }

        // 单数字格式
        return cleaned.toIntOrNull()?.let { listOf(it) } ?: emptyList()
    }

    /**
     * 解析 options 字段
     *
     * 支持格式同 depends_on，但元素是字符串而非整数。
     */
    private fun parseOptions(value: String?): List<String> {
        if (value == null || value.isBlank()) return emptyList()

        val cleaned = value.trim()

        // [选项1, 选项2] 格式
        if (cleaned.startsWith("[") && cleaned.endsWith("]")) {
            return FrontmatterParser.parseList(cleaned)
        }

        // 选项1, 选项2 格式
        if (cleaned.contains(",")) {
            return cleaned.split(",")
                .map { it.trim().removeSurrounding("\"", "\"").removeSurrounding("'", "'") }
                .filter { it.isNotEmpty() }
        }

        // 单个选项
        return listOf(cleaned.removeSurrounding("\"", "\"").removeSurrounding("'", "'"))
    }

    /** 步骤段落中间结构 */
    private data class StepSection(
        val stepIndex: Int,
        val content: String
    )
}
