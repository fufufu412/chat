package com.example.chat.core.agent.infra

import com.example.chat.core.agent.context.ContextBudgetCalculator
import com.example.chat.core.agent.context.ToolCallRecord
import com.example.chat.core.agent.context.ToolRetentionClassifier
import com.example.chat.core.agent.context.ToolRetentionPriority
import com.example.chat.core.agent.context.ToolReversibility
import com.example.chat.core.llm.ContextWindowGuard
import com.example.chat.core.llm.LLMCaller
import javax.inject.Inject
import javax.inject.Singleton

/**
 * 压缩后的上下文（扩展版）。
 *
 * 字段分层：
 * - [summary] / [summaryLine]：结构化摘要或兜底摘要文本（写入一条 system 消息）
 * - [condensedRecords]：被精简的中间记录（保留 thought/observation 截断版，用于 UI 回放）
 * - [recentRecords]：最近完整保留的工具调用记录（用于替换 messages 中 tool 结果）
 * - [compactionNotice]：首次压缩时附加在系统提示后的说明
 * - [didSummarize]：是否实际发生了 LLM 摘要
 * - [removedToolCallIds]：本轮压缩删除/替换的 tool_call_id 集合，供上层清理 dangling 消息
 */
data class CompressedContext(
    /** 结构化摘要（LLM 生成）；为 null 时回退到 [summaryLine] 兜底 */
    val summary: String? = null,
    /** 低成本兜底摘要（按行压缩），仅在 LLM 摘要失败时使用 */
    val summaryLine: String? = null,
    /** 压缩后的中间记录（已 condense） */
    val condensedRecords: List<ToolCallRecord> = emptyList(),
    /** 最近保留的完整记录 */
    val recentRecords: List<ToolCallRecord> = emptyList(),
    /** 首次压缩时附加在系统提示后的说明 */
    val compactionNotice: String? = null,
    /** 是否实际发生了 LLM 摘要 */
    val didSummarize: Boolean = false,
    /** 被压缩替换/删除的 tool_call_id 集合（用于清理 dangling 消息） */
    val removedToolCallIds: Set<String> = emptySet()
) {
    /** 取最终摘要文本：优先 [summary]，否则 [summaryLine] */
    val effectiveSummary: String? get() = summary ?: summaryLine
}

/**
 * 上下文压缩器（Hermes 四阶段压缩 + 结构化摘要 + 智能过期）。
 *
 * 四阶段算法：
 * 1. **清除旧工具结果**：将超出保护尾部的长工具结果（>200 字符）替换为占位文本。
 *    ✅ Phase 3.1: 综合判断豁免规则（对齐 Claude Code 最佳实践）：
 *    - 错误 observation → 永不截断（修复需要完整错误信息）
 *    - 只读工具（READ_ONLY）→ 永不截断（防 read→truncate→read 死循环）
 *    - 不可逆工具（IRREVERSIBLE）→ 永不截断（修复需要完整上下文）
 *    - CRITICAL 优先级 → 永不截断
 *    - URL 链接 / 结构化标签 → 豁免（用户后续操作入口）
 *    - 已过期的可重获结果 → 优先压缩
 * 2. **确定边界**：保留前 [protectFirstN] 条；从末尾向前按 token 预算累计尾部，
 *    不足 [protectLastN] 时强制保留；边界对齐到完整 tool_call/tool_result 组。
 * 3. **结构化摘要**：中间轮次用辅助 LLM 生成结构化摘要（目标/约束/进度/决策/下一步），
 *    包含 previousSummary 时要求"更新而非重写"。
 * 4. **组装与清理**：head + summary + tail，由调用方负责 sanitize tool pairs。
 */
@Singleton
class ContextCompressor @Inject constructor(
    private val llmCaller: LLMCaller,
    private val retentionClassifier: ToolRetentionClassifier
) {

    companion object {
        /** 旧工具结果替换阈值（chars）；超过此长度的中间 observation 会被占位文本替换 */
        private const val OLD_OBSERVATION_TRUNCATE_CHARS = 200
        /** 占位文本 */
        private const val PLACEHOLDER_OBSERVATION = "[旧工具输出已清除以节省上下文空间]"

        /** 摘要输入阶段 observation 截断长度（chars）；含 URL 时建议更大 */
        private const val SUMMARY_OBSERVATION_TRUNCATE_CHARS = 800

        /** 触发 LLM 摘要的最小中间记录数（小于此数用低成本兜底） */
        private const val MIN_RECORDS_FOR_LLM_SUMMARY = 4

        /** 压缩后附在系统提示后的说明（首次压缩时插入） */
        const val COMPACTION_NOTICE = "提示：之前的历史工具调用已被压缩为摘要，详见后续 system 消息。"

        /**
         * URL/可点击链接检测正则：覆盖裸 http(s) 与 markdown `[text](url)` 形式。
         * 用于判断 observation 是否包含"用户后续操作入口"——这类内容压缩时优先保护，
         * 不被占位文本替换、不被截断到看不见链接。
         */
        private val URL_PATTERN = Regex(
            """(?:https?://[^\s)\]"'<>]+|\[[^\]]+\]\(https?://[^)]+\))""",
            RegexOption.IGNORE_CASE
        )

        /**
         * 判断 observation 是否包含 URL/可点击链接。
         * 命中时压缩阶段应优先保护，避免链接被占位文本替换或截断丢失。
         */
        fun containsLink(text: String): Boolean = URL_PATTERN.containsMatchIn(text)

        /**
         * 结构化摘要提示词（中文）。
         * 输入：middleRecords（中间轮次的工具调用记录）。
         * 输出：按标题分组的结构化摘要。
         */
        private const val SUMMARY_PROMPT_TEMPLATE = """你是一名上下文压缩助手。请根据下面的历史工具调用记录生成一份结构化摘要。
这份摘要将替代原始记录放入后续对话，因此必须保留关键信息、约束和进度。

要求：
1. 不要编造未出现的内容。
2. 保留具体文件路径、命令、错误信息、关键决策。
3. **保留所有 URL/可点击链接**（http/https 开头的完整路径，以及 `[text](url)` 形式）——链接是用户后续操作入口（播放、打开网页等），不能省略、缩写或改写。
4. 如果提供了「previous_summary」，请基于它进行更新，而不是重新从头总结。

输出格式（严格按以下标题）：
## 目标
## 约束与偏好
## 进度
### 已完成
### 进行中
### 阻塞项
## 关键决策
## 相关文件
## 下一步
## 关键上下文

%s

历史记录：
%s"""
    }

    /**
     * 按 token 预算压缩工具调用记录（Hermes 风格四阶段算法）。
     *
     * @param records 完整工具调用历史（按时间顺序，最旧在前）
     * @param contextWindow 当前模型最大上下文窗口 token 数
     * @param thresholdTokens 触发压缩的 prompt token 上限
     * @param tailBudgetTokens 压缩后尾部应保留的 token 预算
     * @param protectLastN 最小保留最近消息数（尾部）
     * @param protectFirstN 始终保留前 N 条
     * @param previousSummary 上一次摘要（迭代更新用，null 表示首次压缩）
     * @return 压缩后的上下文（含摘要 + 尾部完整记录）
     */
    suspend fun compressByBudget(
        records: List<ToolCallRecord>,
        contextWindow: Int,
        thresholdTokens: Int,
        tailBudgetTokens: Int,
        protectLastN: Int,
        protectFirstN: Int = 3,
        previousSummary: String? = null
    ): CompressedContext {
        if (records.size <= protectFirstN) {
            return CompressedContext(recentRecords = records)
        }

        // 阶段 1：清除旧工具结果（中间 record 的长 observation 替换为占位）
        //
        // ✅ Phase 3.1: 综合判断豁免规则（对齐 Claude Code 最佳实践）
        // 豁免优先级（任一命中即豁免）：
        // 1. 错误 observation → 永不截断（修复需要完整错误信息）
        // 2. 只读工具（READ_ONLY）→ 永不截断（防 read→truncate→read 死循环）
        // 3. 不可逆工具（IRREVERSIBLE）→ 永不截断（修复需要完整上下文）
        // 4. CRITICAL 优先级 → 永不压缩
        // 5. URL 链接 → 豁免（用户后续操作入口）
        // 6. 结构化 <output> 标签 → 豁免（协议化标签是工具结果契约）
        // 7. 已过期且可重获 → 优先压缩
        val nowMs = System.currentTimeMillis()
        val clearedRecords = records.mapIndexed { idx, record ->
            val isProtected = idx >= records.size - protectLastN || idx < protectFirstN
            val shouldPlaceholder = !isProtected &&
                record.observation.length > OLD_OBSERVATION_TRUNCATE_CHARS &&
                !retentionClassifier.isExempt(record.toolName, isError = !record.success) &&
                record.priority != ToolRetentionPriority.CRITICAL &&
                !containsLink(record.observation) &&
                !ObservationUtils.isStructuredObservation(record.observation)
            if (shouldPlaceholder) {
                // 已过期且可重获的，标记 placeholder 并附加过期提示
                if (record.isExpired(nowMs) && record.recomputable) {
                    record.copy(observation = "[${record.toolName} 输出已过期（TTL=${(record.expiresAtMs - record.startedAt) / 1000}s），可重新调用获取最新结果]")
                } else {
                    record.copy(observation = PLACEHOLDER_OBSERVATION)
                }
            } else record
        }

        // 阶段 2：确定边界（保留前 N + 按 token 预算保留尾部）
        val tailRecords = takeTailByTokens(clearedRecords, tailBudgetTokens, protectLastN)
        val tailCount = tailRecords.size
        val headRecords = clearedRecords.take(protectFirstN)
        val middleRecords = clearedRecords.drop(protectFirstN).dropLast(tailCount)

        if (middleRecords.isEmpty()) {
            return CompressedContext(
                summary = null,
                summaryLine = null,
                condensedRecords = emptyList(),
                recentRecords = tailRecords,
                compactionNotice = if (previousSummary == null) COMPACTION_NOTICE else null,
                didSummarize = false,
                removedToolCallIds = records.filter { it !in tailRecords }.map { it.toolCallId }.toSet()
            )
        }

        // 阶段 3：结构化摘要（中间轮次较少时用低成本兜底，避免 LLM 调用开销）
        val contentTokens = middleRecords.sumOf {
            ContextWindowGuard.estimateTextTokens(it.thought) +
                ContextWindowGuard.estimateTextTokens(it.observation)
        }
        val summary: String?
        val didSummarize: Boolean
        if (middleRecords.size >= MIN_RECORDS_FOR_LLM_SUMMARY) {
            summary = generateStructuredSummary(middleRecords, contextWindow, contentTokens, previousSummary)
            didSummarize = summary != null
        } else {
            summary = null
            didSummarize = false
        }

        // 阶段 4：组装
        // 移除/摘要的记录 = 原始 records 中不在尾部保留列表里的部分（head 仍保留）
        val keptInTail = tailRecords.map { it.toolCallId }.toSet()
        val removedToolCallIds = records
            .filter { it.toolCallId !in keptInTail }
            .map { it.toolCallId }
            .toSet()

        return CompressedContext(
            summary = summary,
            summaryLine = if (summary == null) buildCompactSummary(middleRecords) else null,
            condensedRecords = emptyList(),
            recentRecords = tailRecords,
            compactionNotice = if (previousSummary == null) COMPACTION_NOTICE else null,
            didSummarize = didSummarize,
            removedToolCallIds = removedToolCallIds
        )
    }

    /**
     * 从后往前按 token 预算累计尾部记录。
     * 至少保留 [protectLastN] 条；对齐到 toolCall 边界（按 message id 顺序，
     * 不拆散单次 assistant 的多 tool_call）。
     */
    private fun takeTailByTokens(
        records: List<ToolCallRecord>,
        budgetTokens: Int,
        protectLastN: Int
    ): List<ToolCallRecord> {
        if (records.isEmpty()) return emptyList()
        val safeBudget = maxOf(budgetTokens, 1)
        val safeProtectLastN = protectLastN.coerceAtLeast(1)

        var used = 0
        val picked = mutableListOf<ToolCallRecord>()
        for (i in records.indices.reversed()) {
            val r = records[i]
            val tokens = ContextWindowGuard.estimateTextTokens(r.thought) +
                ContextWindowGuard.estimateTextTokens(r.observation)
            if (used + tokens > safeBudget && picked.size >= safeProtectLastN) break
            picked.add(0, r)
            used += tokens
        }
        return picked
    }

    /**
     * 调用 LLM 生成结构化摘要（失败时返回 null，由调用方兜底）。
     */
    private suspend fun generateStructuredSummary(
        middleRecords: List<ToolCallRecord>,
        contextWindow: Int,
        contentTokens: Int,
        previousSummary: String?
    ): String? {
        val maxTokens = ContextBudgetCalculator.summaryBudgetTokens(contextWindow, contentTokens)
        val recordsText = buildString(capacity = 1024) {
            middleRecords.forEach { r ->
                appendLine("[${r.sequence}] ${r.toolName} toolCallId=${r.toolCallId}")
                if (r.thought.isNotBlank()) appendLine("  thought: ${r.thought.take(200)}")
                // 含链接的 observation 给更大窗口，避免 URL 列表被截掉
                val obsBudget = if (containsLink(r.observation)) {
                    SUMMARY_OBSERVATION_TRUNCATE_CHARS
                } else 400
                appendLine("  observation: ${r.observation.take(obsBudget)}")
            }
        }
        val previousSection = if (previousSummary != null) {
            "Previous Summary（若有）：\n$previousSummary\n"
        } else ""

        val prompt = SUMMARY_PROMPT_TEMPLATE.format(previousSection, recordsText)
        return try {
            val result = llmCaller.call(
                systemPrompt = "你是上下文压缩助手，请按指定标题输出结构化摘要。",
                userPrompt = prompt,
                maxTokens = maxTokens,
                callerTag = "compress_summary"
            )
            result?.content?.takeIf { it.isNotBlank() }
        } catch (e: Exception) {
            // LLM 调用失败 → 返回 null，由外层兜底为 buildCompactSummary
            null
        }
    }

    /**
     * 低成本兜底摘要（按行压缩，无 LLM 调用）。
     */
    private fun buildCompactSummary(middleRecords: List<ToolCallRecord>): String =
        middleRecords.joinToString("\n") { r ->
            val obsBrief = r.observation.take(80).let { if (it.isNotBlank()) "[$it]" else "" }
            "S${r.sequence}:${r.toolName}()$obsBrief"
        }
}
