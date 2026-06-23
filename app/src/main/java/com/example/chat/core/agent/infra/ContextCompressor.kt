package com.example.chat.core.agent.infra

import com.example.chat.core.agent.context.ToolCallRecord
import com.example.chat.core.llm.ContextWindowGuard
import javax.inject.Inject
import javax.inject.Singleton

/**
 * 压缩后的上下文，分三个层级供 PromptBuilder 渲染
 */
data class CompressedContext(
    val summaryLine: String?,
    val condensedRecords: List<ToolCallRecord>,
    val recentRecords: List<ToolCallRecord>
)

/**
 * 上下文压缩器（分层规则压缩，无 LLM 调用）
 *
 * 将工具调用记录分为三个层级：
 * - 最近 3 条：完整保留
 * - 中间记录：精简 observation（错误记录保留更多）
 * - 最早记录：仅保留单行动作摘要
 */
@Singleton
class ContextCompressor @Inject constructor() {

    companion object {
        const val CONDENSE_THRESHOLD = 5
        const val SUMMARY_THRESHOLD = 10
        const val KEEP_RECENT = 3
        const val CONDENSED_OBSERVATION_LENGTH = 500
        const val ERROR_OBSERVATION_LENGTH = 1000
        const val CONDENSED_THOUGHT_LENGTH = 100
        const val DEFAULT_CHAR_BUDGET = 12000
        const val DEFAULT_TOKEN_BUDGET = 3000
    }

    fun compress(records: List<ToolCallRecord>, charBudget: Int = DEFAULT_CHAR_BUDGET): CompressedContext {
        val totalChars = records.sumOf { it.thought.length + it.observation.length }
        val budgetExceeded = totalChars > charBudget && records.size > KEEP_RECENT
        return compressInternal(records, budgetExceeded)
    }

    fun compressByToken(records: List<ToolCallRecord>, tokenBudget: Int = DEFAULT_TOKEN_BUDGET): CompressedContext {
        val totalTokens = records.sumOf { r ->
            ContextWindowGuard.estimateTextTokens(r.thought) +
                ContextWindowGuard.estimateTextTokens(r.observation)
        }
        val budgetExceeded = totalTokens > tokenBudget && records.size > KEEP_RECENT
        return compressInternal(records, budgetExceeded)
    }

    private fun compressInternal(records: List<ToolCallRecord>, budgetExceeded: Boolean): CompressedContext {
        if (records.size <= CONDENSE_THRESHOLD && !budgetExceeded) {
            return CompressedContext(null, emptyList(), records)
        }
        val recent = records.takeLast(KEEP_RECENT)
        val earlier = records.dropLast(KEEP_RECENT)

        if (records.size <= SUMMARY_THRESHOLD && !budgetExceeded) {
            return CompressedContext(null, earlier.map { condense(it) }, recent)
        }
        val toSummarize = earlier.dropLast(KEEP_RECENT)
        val middle = earlier.takeLast(KEEP_RECENT)

        return CompressedContext(
            summaryLine = buildSummaryLine(toSummarize),
            condensedRecords = middle.map { condense(it) },
            recentRecords = recent
        )
    }

    private fun condense(record: ToolCallRecord): ToolCallRecord {
        val isError = ObservationUtils.isErrorObservation(record.observation)
        val maxObs = if (isError) ERROR_OBSERVATION_LENGTH else CONDENSED_OBSERVATION_LENGTH
        return record.copy(
            thought = record.thought.take(CONDENSED_THOUGHT_LENGTH),
            observation = record.observation.take(maxObs)
        )
    }

    private fun buildSummaryLine(records: List<ToolCallRecord>): String =
        records.joinToString("→") { r ->
            val obsBrief = r.observation.take(50).let { if (it.isNotBlank()) "[$it]" else "" }
            "S${r.sequence}:${r.toolName}()$obsBrief"
        }
}
