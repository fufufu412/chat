package com.example.chat.core.agent.orchestrator

import com.example.chat.core.agent.gateway.handler.DotPathResolver
import com.example.chat.core.agent.gateway.handler.NodeOutput
import com.example.chat.core.agent.infra.ObservationUtils
import com.example.chat.core.agent.model.action.AgentAction
import com.example.chat.core.agent.model.action.ReActStep
import com.example.chat.core.agent.model.AgentInput
import com.example.chat.core.agent.model.subagent.PartialOutput
import com.example.chat.infra.file.FileParser
import com.example.chat.core.agent.model.subagent.SubAgentResult
import com.google.gson.Gson
import java.util.concurrent.ConcurrentHashMap

/**
 * 子代理续接管理 + Prompt 增强组件
 *
 * 从 OrchestratorAgent 主循环中提取，负责：
 * - 管理 subAgentStepsCache（失败步骤缓存，用于续接）
 * - enrichPromptWithContext（注入时间等上下文信息）
 * - injectContinuationContext（注入前次失败记录）
 * - 续接步骤压缩（compressStepsForContinuation 等）
 * - 跨步骤结构化数据传递（占位符替换）
 *
 * v3 新增：
 * - [partialOutputsCache] 跨 replan 缓存「部分产出」资产，让 Planner 复用
 * - [buildAssetInventory] 渲染资产清单为 Planner 可见的 Markdown
 *
 * 线程安全：所有缓存使用 ConcurrentHashMap，支持 BSP 分层并行场景下的并发访问。
 */
class ContinuationManager(
    private val gson: Gson = Gson()
) {

    /**
     * P1-数据-1: 执行纪元（单调递增），跨 replan 时递增，
     * 防止 stepResultCache/stepPartialOutputsCache 中相同 stepId 覆盖前轮结果
     */
    private var executionEpoch: Int = 0

    private val stepsCache = ConcurrentHashMap<String, List<ReActStep>>()
    private val resultCache = ConcurrentHashMap<String, SubAgentResult>()
    private val stepResultCache = ConcurrentHashMap<String, SubAgentResult>()
    /**
     * 部分产出缓存：跨 replan 复用子代理失败前的成功产出
     *
     * key = skillId 或 stepId
     * value = 该次执行累积的 partialOutputs（reusable=true 的才会被缓存）
     */
    private val partialOutputsCache = ConcurrentHashMap<String, List<PartialOutput>>()
    /**
     * 单次 spawn 内的部分产出（按 stepId 维度），用于步骤间占位符引用
     */
    private val stepPartialOutputsCache = ConcurrentHashMap<String, List<PartialOutput>>()

    /**
     * Prompt 增强入口：注入上下文信息 + 前序步骤结果 + 续接信息
     *
     * @param prompt 原始 prompt
     * @param stepId 当前步骤 ID（如 "step1", "step2"），用于跨步骤占位符替换
     * @param action 当前动作（用于提取 skillId 和 taskPrompt）
     * @param input 编排器输入（用于提取上下文信息）
     */
    fun enrichPrompt(prompt: String, stepId: String?, action: AgentAction, input: AgentInput): String {
        var enriched = enrichPromptWithContext(prompt, input)

        // 1. 跨步骤占位符替换（如 {{step1.output.city}}）
        enriched = resolveStepPlaceholders(enriched)

        // 2. 注入前序步骤的成功结果（兜底机制，如果没有占位符）
        enriched = injectPriorStepResults(enriched)

        // 3. 同 skill 续接（失败重试场景）
        if (action is AgentAction.SpawnAgent && !action.skillId.isNullOrEmpty()) {
            return injectContinuationContext(enriched, action.skillId)
        }
        return enriched
    }

    /**
     * 执行后更新缓存：
     * - 失败时保留 steps 供续接
     * - 成功时缓存完整 SubAgentResult（含结构化 output），供后续步骤精确引用
     *
     * 缓存以 skillId 为 key，同一 skill 只保留最新一次记录。
     * 这样编排器重试时即使 prompt 不同，也能命中续接缓存。
     *
     * @param stepId 当前步骤 ID（如 "step1"），用于跨步骤精确引用
     * @param action 当前动作
     * @param results 子代理执行结果列表
     */
    fun updateCache(stepId: String?, action: AgentAction, results: List<SubAgentResult>) {
        // P1-数据-1: step 维度缓存使用 epoch 前缀，跨 replan 不覆盖前轮结果
        val epochKey = stepId?.let { epochPrefixedKey(it) }
        // 按步骤 ID 缓存（用于跨步骤占位符引用）
        if (epochKey != null && results.isNotEmpty()) {
            val result = results.first()
            if (result.success) {
                stepResultCache[epochKey] = result
            }
            // 缓存部分产出（失败时仍可能复用）
            val reusableOutputs = result.partialOutputs.filter { it.reusable }
            if (reusableOutputs.isNotEmpty()) {
                stepPartialOutputsCache[epochKey] = reusableOutputs
            }
        }

        // 按 skillId 缓存（用于同 skill 续接）
        when (action) {
            is AgentAction.SpawnAgent -> {
                if (!action.skillId.isNullOrEmpty()) {
                    val key = action.skillId
                    val result = results.firstOrNull()
                    if (result != null && !result.success && result.steps.isNotEmpty()) {
                        stepsCache[key] = result.steps
                        resultCache.remove(key)
                        // 关键：失败时缓存 reusable partialOutputs，让下次 replan 的 Planner 看到
                        val reusableOutputs = result.partialOutputs.filter { it.reusable }
                        if (reusableOutputs.isNotEmpty()) {
                            mergePartialOutputsIntoCache(key, reusableOutputs)
                        }
                    } else {
                        stepsCache.remove(key)
                        partialOutputsCache.remove(key)
                        if (result != null && result.success) {
                            resultCache[key] = result
                            // 成功时也缓存（reusable=true 的部分产出可被后续步骤引用）
                            val reusableOutputs = result.partialOutputs.filter { it.reusable }
                            if (reusableOutputs.isNotEmpty()) {
                                mergePartialOutputsIntoCache(key, reusableOutputs)
                            }
                        }
                    }
                }
            }
            is AgentAction.SpawnParallel -> {
                for ((index, result) in results.withIndex()) {
                    val agent = action.agents.getOrNull(index) ?: continue
                    val skillId = agent.skillId
                    if (!skillId.isNullOrEmpty()) {
                        val key = skillId
                        if (!result.success && result.steps.isNotEmpty()) {
                            stepsCache[key] = result.steps
                            resultCache.remove(key)
                            val reusableOutputs = result.partialOutputs.filter { it.reusable }
                            if (reusableOutputs.isNotEmpty()) {
                                mergePartialOutputsIntoCache(key, reusableOutputs)
                            }
                        } else {
                            stepsCache.remove(key)
                            partialOutputsCache.remove(key)
                            if (result.success) {
                                resultCache[key] = result
                                val reusableOutputs = result.partialOutputs.filter { it.reusable }
                                if (reusableOutputs.isNotEmpty()) {
                                    mergePartialOutputsIntoCache(key, reusableOutputs)
                                }
                            }
                        }
                    }
                }
            }
            else -> {}
        }
    }

    /**
     * 查询已缓存的成功子代理结果
     */
    fun getCachedResult(skillId: String, prompt: String): SubAgentResult? {
        return resultCache[skillId]
    }

    // ===== v3: PartialOutput 资产清单 API =====

    /**
     * 渲染资产清单为 Planner 可见的 Markdown
     *
     * 调用时机：buildReplanPrompt 注入到「已完成的产出」段落
     *
     * @param skillId 同 skill 续接场景下，传入当前 skillId 拉取该 skill 的资产
     * @param stepId  跨步骤引用场景下，传入 stepId 拉取该步骤的资产
     * @param maxAssets 最多渲染的资产数（避免 prompt 过长）
     * @param maxValueChars 单条产出的最大字符数
     * @return 渲染好的 Markdown 字符串，无资产时返回空串
     */
    fun buildAssetInventory(
        skillId: String? = null,
        stepId: String? = null,
        maxAssets: Int = 8,
        maxValueChars: Int = 1500
    ): String {
        val candidates = mutableListOf<PartialOutput>()
        // 优先级：step 维度 > skill 维度
        // P1-数据-1: step 维度查找需按 stepId 后缀匹配（epoch_key 格式）
        if (stepId != null) {
            findStepPartialOutputs(stepId)?.let { candidates.addAll(it) }
        }
        if (skillId != null) {
            partialOutputsCache[skillId]?.let { candidates.addAll(it) }
        }
        if (candidates.isEmpty()) return ""

        // 去重（key 相同取 confidence 更高），并按 confidence 倒序
        val deduped = candidates
            .filter { it.reusable }
            .groupBy { it.key }
            .map { (_, list) -> list.maxBy { it.confidence } }
            .sortedByDescending { it.confidence }
            .take(maxAssets)

        return buildString {
            for (po in deduped) {
                appendLine(po.renderForPrompt(maxValueChars))
            }
        }.trimEnd()
    }

    /**
     * P1-数据-1: replan 时递增执行纪元，使后续 stepId 键带新纪元前缀，
     * 避免跨 replan 覆盖前轮 stepResultCache / stepPartialOutputsCache
     */
    fun replanReset() {
        executionEpoch++
    }

    /**
     * 清空所有缓存（session 结束时调用，避免内存泄漏）
     */
    fun clearAll() {
        executionEpoch = 0
        stepsCache.clear()
        resultCache.clear()
        stepResultCache.clear()
        partialOutputsCache.clear()
        stepPartialOutputsCache.clear()
    }

    /**
     * 合并 partialOutputs 到指定 key 的缓存（按 key 去重，confidence 高的覆盖低的）
     * P1-数据-2: 使用 ConcurrentHashMap.compute 替代 read-modify-write，保证原子性
     */
    private fun mergePartialOutputsIntoCache(key: String, newOutputs: List<PartialOutput>) {
        if (newOutputs.isEmpty()) return
        partialOutputsCache.compute(key) { _, existing ->
            val old = existing ?: emptyList()
            (old + newOutputs)
                .groupBy { it.key }
                .map { (_, list) -> list.maxBy { it.confidence } }
        }
    }

    // ---- P1-数据-1: epoch 前缀辅助方法 ----

    /** 生成带 epoch 前缀的 key，格式 "epochN_stepId" */
    private fun epochPrefixedKey(stepId: String): String = "epoch${executionEpoch}_$stepId"

    /** 从 epoch 前缀 key 中提取原始 stepId */
    private fun stripEpochPrefix(epochKey: String): String {
        val underscore = epochKey.indexOf('_')
        return if (underscore >= 0) epochKey.substring(underscore + 1) else epochKey
    }

    /** 按 stepId 后缀查找 stepPartialOutputsCache 中最新 epoch 的条目 */
    private fun findStepPartialOutputs(stepId: String): List<PartialOutput>? {
        // 取所有匹配 stepId 的 key，按 epoch 倒序取最新的
        return stepPartialOutputsCache.entries
            .filter { stripEpochPrefix(it.key) == stepId }
            .maxByOrNull { it.key }
            ?.value
    }

    // ---- 内部方法 ----

    /**
     * 解析跨步骤占位符（如 {{step1.output.city}}）
     *
     * 支持的占位符格式：
     * - {{stepN}} / {{stepN.result}} → summary 全文
     * - {{stepN.output}} → 完整 output JSON
     * - {{stepN.output.field}} → 点路径访问具体字段
     * - {{stepN.metadata.field}} → 访问执行元信息
     */
    private fun resolveStepPlaceholders(prompt: String): String {
        if (stepResultCache.isEmpty()) return prompt

        var resolved = prompt
        // P1-数据-1: 遍历所有 epoch 前缀的 key，用 stepId 部分匹配占位符
        for ((epochKey, result) in stepResultCache) {
            val stepId = stripEpochPrefix(epochKey)
            val pattern = Regex("\\{\\{${Regex.escape(stepId)}(?:\\.([^}]+))?\\}\\}")
            if (pattern.containsMatchIn(resolved)) {
                resolved = pattern.replace(resolved) { match ->
                    val path = match.groupValues[1]
                    resolveStepPath(path, result)
                }
            }
        }
        return resolved
    }

    /**
     * 根据路径从 SubAgentResult 中取值
     * P1-数据-4: 统一使用 DotPathResolver.resolveNodeOutputPath
     */
    private fun resolveStepPath(path: String, result: SubAgentResult): String {
        val nodeOutput = NodeOutput(
            summary = result.summary,
            output = result.output,
            metadata = mapOf(
                "success" to result.success,
                "tokensUsed" to result.tokensUsed,
                "stepCount" to result.steps.size
            )
        )
        return DotPathResolver.resolveNodeOutputPath(path, nodeOutput, gson)
    }

    /**
     * 注入前序步骤的成功结果摘要，让当前子代理了解之前步骤已完成的工作
     *
     * 改进：如果 prompt 中已有占位符被替换，则不再重复注入（避免冗余）
     */
    private fun injectPriorStepResults(prompt: String): String {
        if (stepResultCache.isEmpty()) return prompt

        // 检查是否已经通过占位符引用了前序结果
        // P1-数据-1: 从 epoch 前缀 key 中提取 stepId 来匹配占位符
        val hasPlaceholders = stepResultCache.keys.any { epochKey ->
            val stepId = stripEpochPrefix(epochKey)
            Regex("\\{\\{${Regex.escape(stepId)}").containsMatchIn(prompt)
        }

        // 如果已有占位符，说明 planner 已经明确指定了如何使用前序结果，不再自动注入
        if (hasPlaceholders) return prompt

        // 兜底机制：自动注入前序结果（结构化优先，fallback 到 summary）
        val sb = StringBuilder(prompt)
        sb.appendLine("\n\n## 前序步骤结果")
        sb.appendLine("以下是之前步骤已完成的结果，请直接使用这些信息，不要重复获取：")

        for ((epochKey, result) in stepResultCache) {
            val stepId = stripEpochPrefix(epochKey)
            if (result.output.isNotEmpty()) {
                // 优先展示结构化输出
                sb.appendLine("\n[$stepId] 结构化输出：")
                for ((key, value) in result.output) {
                    val valueStr = when (value) {
                        is String -> value.take(200)
                        else -> value.toString().take(200)
                    }
                    sb.appendLine("  - $key: $valueStr")
                }
            } else {
                // fallback 到 summary
                sb.appendLine("- [$stepId] ${result.summary.take(500)}")
            }
        }
        return sb.toString()
    }

    private fun enrichPromptWithContext(prompt: String, input: AgentInput): String {
        val contextParts = mutableListOf<String>()

        val now = java.time.LocalDateTime.now()
        val formatter = java.time.format.DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm")
        val dayOfWeek = now.dayOfWeek.getDisplayName(java.time.format.TextStyle.FULL, java.util.Locale.CHINESE)
        contextParts.add("当前时间：${now.format(formatter)} $dayOfWeek")

        var enriched = "$prompt\n\n## 上下文信息\n${contextParts.joinToString("\n")}"

        if (input.imageFilePaths.isNotEmpty()) {
            val sb = StringBuilder("\n\n## 用户附带的图片\n")
            sb.appendLine("用户发送了 ${input.imageFilePaths.size} 张图片，文件路径如下：")
            input.imageFilePaths.forEachIndexed { index, path ->
                sb.appendLine("${index + 1}. $path")
            }
            sb.appendLine("请使用 analyzeImage 工具并传入上述路径来分析图片内容。")
            enriched += sb.toString()
        }

        if (input.attachedFilePaths.isNotEmpty()) {
            val sb = StringBuilder("\n\n## 用户附带的文件\n")
            sb.appendLine("用户发送了 ${input.attachedFilePaths.size} 个文件，文件信息如下：")
            input.attachedFilePaths.forEachIndexed { index, file ->
                val sizeStr = FileParser.formatFileSize(file.fileSize)
                sb.appendLine("${index + 1}. ${file.fileName} (${file.fileType.uppercase()}, $sizeStr) - 路径: ${file.filePath}")
            }
            sb.appendLine("请使用 readFile 工具读取这些文件内容后再回答用户问题。")
            enriched += sb.toString()
        }

        return enriched
    }

    private fun injectContinuationContext(
        prompt: String,
        skillId: String
    ): String {
        val previousSteps = stepsCache[skillId] ?: return prompt
        if (previousSteps.isEmpty()) return prompt

        val failurePattern = detectFailurePattern(previousSteps)
        if (failurePattern != null) {
            return buildString {
                append(prompt)
                appendLine("\n\n## 前次执行失败摘要")
                appendLine("上一次子代理因重复失败未完成任务：$failurePattern")
                appendLine("**重要**：之前的方法已失败，你必须换用不同的策略。")
                appendLine("先用感知工具确认当前状态，再尝试新的操作路径。")
            }
        }

        val compressed = compressStepsForContinuation(previousSteps)

        return buildString {
            append(prompt)
            appendLine()
            appendLine()
            appendLine("## 前次执行记录（同类型子代理的续接）")
            appendLine("**注意**：以下是前次同类型子代理的执行记录。如果与你当前任务无关，请忽略并从头开始。")
            appendLine("上一次子代理已执行了以下操作但未完成（步数用尽），你需要基于当前屏幕状态继续，不要重复已完成的操作：")
            appendLine()
            appendLine(compressed)
            appendLine()
            appendLine("**重要**：请先调用感知工具（如 getPageSummary）确认当前屏幕状态，再决定下一步操作。不要假设需要从头开始。")
        }
    }

    private fun compressStepsForContinuation(steps: List<ReActStep>): String {
        val sb = StringBuilder()

        if (steps.size <= 3) {
            for (step in steps) { appendStepFull(sb, step) }
            return sb.toString().trimEnd()
        }

        val keepRecent = 2
        val recentSteps = steps.takeLast(keepRecent)
        val earlierSteps = steps.dropLast(keepRecent)

        if (steps.size <= 6) {
            sb.appendLine("### 早期操作")
            for (step in earlierSteps) { appendStepCondensed(sb, step) }
        } else {
            val toSummarize = earlierSteps.dropLast(2)
            val middleSteps = earlierSteps.takeLast(2)

            sb.appendLine("### 动作链")
            sb.appendLine(toSummarize.joinToString("→") { describeAction(it) })
            sb.appendLine()
            sb.appendLine("### 中间操作")
            for (step in middleSteps) { appendStepCondensed(sb, step) }
        }

        sb.appendLine()
        sb.appendLine("### 最近操作")
        for (step in recentSteps) { appendStepFull(sb, step) }

        return sb.toString().trimEnd()
    }

    private fun appendStepFull(sb: StringBuilder, step: ReActStep) {
        when (val action = step.action) {
            is AgentAction.ToolCall -> {
                sb.appendLine("- ${action.tool}(${formatArgs(action.args)})")
                step.observation?.let { obs -> sb.appendLine("  → ${obs.take(1000)}") }
            }
            is AgentAction.Finish -> sb.appendLine("- finish: ${action.answer}")
            else -> {
                sb.appendLine("- ${describeAction(step)}")
                step.observation?.let { obs -> sb.appendLine("  → ${obs.take(1000)}") }
            }
        }
    }

    private fun appendStepCondensed(sb: StringBuilder, step: ReActStep) {
        when (val action = step.action) {
            is AgentAction.ToolCall -> {
                sb.appendLine("- ${action.tool}(${formatArgs(action.args, maxLength = 60)})")
                step.observation?.let { obs ->
                    val isError = ObservationUtils.isErrorObservation(obs)
                    val limit = if (isError) 400 else 200
                    sb.appendLine("  → ${obs.take(limit)}")
                }
            }
            is AgentAction.Finish -> sb.appendLine("- finish: ${action.answer.take(200)}")
            else -> sb.appendLine("- ${describeAction(step)}")
        }
    }

    private fun formatArgs(args: Map<String, Any?>, maxLength: Int = 200): String {
        val str = args.entries.joinToString(", ") { (k, v) ->
            val value = when (v) {
                is String -> "\"${v.take(50)}\""
                else -> v.toString()
            }
            "$k=$value"
        }
        return if (str.length > maxLength) str.take(maxLength) + "..." else str
    }

    private fun describeAction(step: ReActStep): String {
        return when (val action = step.action) {
            is AgentAction.ToolCall -> "${action.tool}()"
            is AgentAction.SpawnAgent -> "spawn(${action.skillId ?: "auto"})"
            is AgentAction.SpawnParallel -> "parallel(${action.agents.size})"
            is AgentAction.AskUser -> "ask_user()"
            is AgentAction.Finish -> "finish"
            null -> "think"
        }
    }

    private fun detectFailurePattern(steps: List<ReActStep>): String? {
        if (steps.size < 2) return null
        val recent = steps.takeLast(3)

        val errorSteps = recent.filter { step ->
            val obs = step.observation ?: ""
            ObservationUtils.isErrorObservation(obs) ||
                obs.contains("Error") || obs.contains("error:")
        }
        if (errorSteps.size >= 2) {
            val toolNames = errorSteps.mapNotNull { (it.action as? AgentAction.ToolCall)?.tool }
            if (toolNames.isNotEmpty() && toolNames.distinct().size == 1) {
                return "工具 ${toolNames.first()} 连续失败 ${errorSteps.size} 次"
            }
        }

        if (recent.size >= 3) {
            val actionDescs = recent.map { describeAction(it) }
            if (actionDescs.distinct().size == 1) {
                return "连续 ${recent.size} 步执行相同操作: ${actionDescs.first()}"
            }
        }

        return null
    }
}
