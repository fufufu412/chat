package com.example.chat.core.agent.sub.statemachine

import android.util.Log
import com.example.chat.core.agent.model.action.AgentAction
import com.example.chat.core.agent.model.action.ReActStep

/**
 * SubAgent 级别的续接管理器
 *
 * 负责：
 * - 缓存失败/未完成的 SubAgent 执行记录（按 taskId）
 * - 检测失败模式（连续错误、重复操作）
 * - 构建续接 prompt（注入前次执行记录）
 * - 缓存过期和容量控制
 *
 * 与 orchestrator/ContinuationManager 的区别：
 * - 以 taskId 为 key（而非 skillId），更精确
 * - 有过期机制和容量限制，防止内存泄漏
 * - 专注于 SubAgent 内部续接，不涉及编排层
 */
class SubAgentContinuationManager(
    /** 最大缓存条目数 */
    private val maxCacheSize: Int = 50,
    /** 缓存过期时间（毫秒），默认 30 分钟 */
    private val cacheExpiryMs: Long = 30 * 60 * 1000L
) {
    companion object {
        private const val TAG = "SubAgentContinuation"
    }

    /**
     * 缓存条目
     */
    private data class CacheEntry(
        val steps: List<ReActStep>,
        val createdAt: Long = System.currentTimeMillis()
    )

    /** 步骤缓存：taskId -> CacheEntry */
    private val stepsCache = LinkedHashMap<String, CacheEntry>()

    /**
     * 缓存失败/未完成的执行步骤
     *
     * @param taskId 任务 ID
     * @param steps 执行步骤
     */
    fun cacheSteps(taskId: String, steps: List<ReActStep>) {
        if (steps.isEmpty()) return

        cleanExpired()
        trimIfNeeded()

        stepsCache[taskId] = CacheEntry(steps = steps.toList())
        Log.d(TAG, "缓存步骤: taskId=$taskId, steps=${steps.size}")
    }

    /**
     * 移除缓存（任务成功完成时调用）
     */
    fun removeCachedSteps(taskId: String) {
        stepsCache.remove(taskId)
    }

    /**
     * 构建续接增强的 prompt
     *
     * 如果存在同一 taskId 的前次执行记录，注入续接上下文。
     *
     * @param prompt 原始 prompt
     * @param taskId 任务 ID
     * @return 增强后的 prompt
     */
    fun buildContinuationPrompt(prompt: String, taskId: String): String {
        val entry = stepsCache[taskId] ?: return prompt

        // 检查是否过期
        if (System.currentTimeMillis() - entry.createdAt > cacheExpiryMs) {
            stepsCache.remove(taskId)
            return prompt
        }

        val steps = entry.steps
        if (steps.isEmpty()) return prompt

        // 检测失败模式
        val failurePattern = detectFailurePattern(steps)
        if (failurePattern != null) {
            return buildString {
                append(prompt)
                appendLine("\n\n## 前次执行失败摘要")
                appendLine("上一次执行因重复失败未完成：$failurePattern")
                appendLine("**重要**：之前的方法已失败，你必须换用不同的策略。")
                appendLine("先用感知工具确认当前状态，再尝试新的操作路径。")
            }
        }

        // 正常续接：压缩步骤并注入
        val compressed = compressSteps(steps)
        return buildString {
            append(prompt)
            appendLine("\n\n## 前次执行记录（续接）")
            appendLine("**注意**：以下是前次执行记录。如果与当前任务无关，请忽略并从头开始。")
            appendLine("上一次执行已完成以下操作但未结束（步数用尽），请基于当前状态继续：")
            appendLine()
            appendLine(compressed)
            appendLine()
            appendLine("**重要**：请先确认当前状态，再决定下一步操作。不要重复已完成的操作。")
        }
    }

    /**
     * 检测失败模式
     *
     * @return 失败模式描述，null 表示无明显模式
     */
    private fun detectFailurePattern(steps: List<ReActStep>): String? {
        if (steps.size < 2) return null
        val recent = steps.takeLast(3)

        // 模式1：连续错误
        val errorSteps = recent.filter { step ->
            val obs = step.observation ?: ""
            obs.startsWith("错误:") || obs.startsWith("错误：") ||
                obs.contains("Error") || obs.contains("error:")
        }
        if (errorSteps.size >= 2) {
            val toolNames = errorSteps.mapNotNull { (it.action as? AgentAction.ToolCall)?.tool }
            if (toolNames.isNotEmpty() && toolNames.distinct().size == 1) {
                return "工具 ${toolNames.first()} 连续失败 ${errorSteps.size} 次"
            }
        }

        // 模式2：重复操作
        if (recent.size >= 3) {
            val actionDescs = recent.map { describeAction(it) }
            if (actionDescs.distinct().size == 1) {
                return "连续 ${recent.size} 步执行相同操作: ${actionDescs.first()}"
            }
        }

        return null
    }

    /**
     * 压缩步骤为续接文本
     */
    private fun compressSteps(steps: List<ReActStep>): String {
        val sb = StringBuilder()

        if (steps.size <= 3) {
            for (step in steps) appendStepFull(sb, step)
            return sb.toString().trimEnd()
        }

        val keepRecent = 2
        val recentSteps = steps.takeLast(keepRecent)
        val earlierSteps = steps.dropLast(keepRecent)

        if (steps.size <= 6) {
            sb.appendLine("### 早期操作")
            for (step in earlierSteps) appendStepCondensed(sb, step)
        } else {
            val toSummarize = earlierSteps.dropLast(2)
            val middleSteps = earlierSteps.takeLast(2)

            sb.appendLine("### 动作链")
            sb.appendLine(toSummarize.joinToString("→") { describeAction(it) })
            sb.appendLine()
            sb.appendLine("### 中间操作")
            for (step in middleSteps) appendStepCondensed(sb, step)
        }

        sb.appendLine()
        sb.appendLine("### 最近操作")
        for (step in recentSteps) appendStepFull(sb, step)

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
                sb.appendLine("- ${action.tool}(${formatArgs(action.args, 60)})")
                step.observation?.let { obs ->
                    val isError = obs.startsWith("错误:") || obs.startsWith("错误：")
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

    /**
     * 清理过期缓存
     */
    private fun cleanExpired() {
        val now = System.currentTimeMillis()
        val expired = stepsCache.entries.filter { now - it.value.createdAt > cacheExpiryMs }.map { it.key }
        for (key in expired) {
            stepsCache.remove(key)
        }
        if (expired.isNotEmpty()) {
            Log.d(TAG, "清理 ${expired.size} 个过期缓存")
        }
    }

    /**
     * 容量控制：移除最旧的条目
     */
    private fun trimIfNeeded() {
        while (stepsCache.size >= maxCacheSize) {
            val oldest = stepsCache.keys.firstOrNull() ?: break
            stepsCache.remove(oldest)
            Log.d(TAG, "容量控制: 移除最旧缓存 $oldest")
        }
    }

    /**
     * 清空所有缓存
     */
    fun clear() {
        stepsCache.clear()
    }
}
