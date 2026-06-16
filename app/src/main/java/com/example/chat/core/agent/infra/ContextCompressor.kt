package com.example.chat.core.agent.infra

import com.example.chat.core.agent.model.action.AgentAction
import com.example.chat.core.agent.model.action.ReActStep
import com.example.chat.core.llm.ContextWindowGuard
import javax.inject.Inject
import javax.inject.Singleton

/**
 * 压缩后的上下文，分三个层级供 PromptBuilder 渲染
 */
data class CompressedContext(
    /** 最早期步骤的单行摘要（null 表示无需压缩） */
    val summaryLine: String?,
    /** 中间步骤（observation 已精简） */
    val condensedSteps: List<ReActStep>,
    /** 最近步骤（完整保留） */
    val recentSteps: List<ReActStep>
)

/**
 * 上下文压缩器（分层规则压缩，无 LLM 调用）
 *
 * 将执行步骤分为三个层级：
 * - 最近 3 步：完整保留
 * - 中间步骤：精简 observation（错误步骤保留更多）
 * - 最早步骤：仅保留单行动作摘要
 *
 * 解决旧版本的 bug：之前 compress() 返回扁平 List，被 PromptBuilder.takeLast(3) 丢弃摘要。
 * 现在输出结构化的 CompressedContext，PromptBuilder 直接渲染三个层级。
 *
 * v3 (P0-2) 改造：
 * - 保留 [compress] 方法兼容老调用方（基于字符）
 * - 新增 [compressByToken] 基于 token 维度压缩（与 MessageHistoryManager / ContextWindowGuard 统一）
 */
@Singleton
class ContextCompressor @Inject constructor() {

    companion object {
        /** 超过此步数时开始精简中间步骤 */
        const val CONDENSE_THRESHOLD = 5
        /** 超过此步数时将最早步骤压缩为单行摘要 */
        const val SUMMARY_THRESHOLD = 10
        /** 保留最近的完整步骤数 */
        const val KEEP_RECENT = 3
        /** 精简步骤中 observation 的默认截断长度 */
        const val CONDENSED_OBSERVATION_LENGTH = 500
        /** 错误步骤中 observation 的截断长度（保留更多错误信息） */
        const val ERROR_OBSERVATION_LENGTH = 1000
        /** 精简步骤中 thought 的截断长度 */
        const val CONDENSED_THOUGHT_LENGTH = 100
        /** 默认字符总量预算（当调用方未指定时使用） */
        const val DEFAULT_CHAR_BUDGET = 12000
        /** 默认 token 总量预算（DEFAULT_CHAR_BUDGET 对应约 3000 tokens，与 MessageHistoryManager 对齐） */
        const val DEFAULT_TOKEN_BUDGET = 3000
    }

    /**
     * 将执行步骤分层压缩（基于字符预算，旧 API）
     *
     * @param steps 完整的执行步骤列表
     * @param charBudget 字符预算，超过时即使步数未达阈值也强制压缩（来自 AgentConfig.contextCharBudget）
     * @return 分层压缩后的上下文
     */
    fun compress(steps: List<ReActStep>, charBudget: Int = DEFAULT_CHAR_BUDGET): CompressedContext {
        // 字符预算检查：即使步数未达阈值，字符总量超预算也触发压缩
        val totalChars = steps.sumOf { (it.thought.length) + (it.observation?.length ?: 0) }
        val budgetExceeded = totalChars > charBudget && steps.size > KEEP_RECENT

        return compressInternal(steps, budgetExceeded)
    }

    /**
     * P0-2: 将执行步骤分层压缩（基于 token 预算，与 MessageHistoryManager / ContextWindowGuard 统一）
     *
     * 推荐使用此 API。token 估算与 LLM 实际 token 一致，避免：
     * 1) 中文为主的 prompt 字符预算偏高，导致压缩不足
     * 2) 英文为主的 prompt 字符预算偏低，导致过度压缩
     *
     * @param steps 完整的执行步骤列表
     * @param tokenBudget token 预算（与 AgentConfig.contextTokenBudget 对齐）
     * @return 分层压缩后的上下文
     */
    fun compressByToken(steps: List<ReActStep>, tokenBudget: Int = DEFAULT_TOKEN_BUDGET): CompressedContext {
        // P0-2: token 预算检查，使用 ContextWindowGuard.estimateTextTokens 与 LLM 实际 token 对齐
        val totalTokens = steps.sumOf { step ->
            ContextWindowGuard.estimateTextTokens(step.thought) +
                (step.observation?.let { ContextWindowGuard.estimateTextTokens(it) } ?: 0)
        }
        val budgetExceeded = totalTokens > tokenBudget && steps.size > KEEP_RECENT

        return compressInternal(steps, budgetExceeded)
    }

    /**
     * 提取的分层压缩核心逻辑（避免重复）
     */
    private fun compressInternal(steps: List<ReActStep>, budgetExceeded: Boolean): CompressedContext {
        if (steps.size <= CONDENSE_THRESHOLD && !budgetExceeded) {
            return CompressedContext(
                summaryLine = null,
                condensedSteps = emptyList(),
                recentSteps = steps
            )
        }

        val recentSteps = steps.takeLast(KEEP_RECENT)
        val earlierSteps = steps.dropLast(KEEP_RECENT)

        if (steps.size <= SUMMARY_THRESHOLD && !budgetExceeded) {
            // 6~10 步：中间步骤精简，无单行摘要
            return CompressedContext(
                summaryLine = null,
                condensedSteps = earlierSteps.map { condenseStep(it) },
                recentSteps = recentSteps
            )
        }

        // > 10 步：最早步骤生成单行摘要，中间 3 步精简
        val toSummarize = earlierSteps.dropLast(KEEP_RECENT)
        val middleSteps = earlierSteps.takeLast(KEEP_RECENT)

        return CompressedContext(
            summaryLine = buildSummaryLine(toSummarize),
            condensedSteps = middleSteps.map { condenseStep(it) },
            recentSteps = recentSteps
        )
    }

    /**
     * 精简单个步骤：截断 thought 和 observation
     * 错误步骤保留更多 observation 内容
     */
    private fun condenseStep(step: ReActStep): ReActStep {
        val isError = ObservationUtils.isErrorObservation(step.observation)

        val maxObsLength = if (isError) ERROR_OBSERVATION_LENGTH else CONDENSED_OBSERVATION_LENGTH

        return step.copy(
            thought = step.thought.take(CONDENSED_THOUGHT_LENGTH),
            observation = step.observation?.take(maxObsLength)
        )
    }

    /**
     * 生成最早期步骤的单行摘要
     * 格式：S1:tool()[obs前50字]→S2:spawn_agent()→...
     */
    private fun buildSummaryLine(steps: List<ReActStep>): String {
        return steps.joinToString("→") { step ->
            val actionDesc = when (step.action) {
                is AgentAction.ToolCall -> "${step.action.tool}()"
                is AgentAction.SpawnAgent -> "spawn(${step.action.skillId ?: "auto"})"
                is AgentAction.SpawnParallel -> "parallel(${step.action.agents.size})"
                is AgentAction.AskUser -> "ask_user()"
                is AgentAction.Finish -> "finish"
                null -> "think"
            }
            val obsBrief = step.observation?.take(50)?.let { "[${it}]" } ?: ""
            "S${step.index}:$actionDesc$obsBrief"
        }
    }
}
