package com.example.chat.core.agent.infra

import java.text.Normalizer

/**
 * 统一的 observation/结果文本错误判断工具
 *
 * 集中管理错误前缀和失败关键词的判断逻辑，
 * 避免各模块分散硬编码 "错误:"/"错误："/"失败" 等字符串匹配。
 *
 * 匹配规则（NFKC 归一化后）：
 * - 错误前缀：`^\s*(错误|error|failed|失败)[:：]?`（大小写不敏感，允许前导空白）
 * - 工具失败标签：`^\[工具 .*失败\]`
 * - 失败关键词：包含 "失败"（中文常用，不加词边界以避免漏判）
 * - STUCK 关键词：`\bSTUCK\b`（加词边界避免命中 UNSTUCKABLE 等）
 */
object ObservationUtils {

    // 错误前缀正则（NFKC 归一化后）
    private val ERROR_PREFIX_REGEX = Regex(
        "^\\s*(错误|error|failed|失敗)[:：]?",
        RegexOption.IGNORE_CASE
    )

    // 工具失败标签正则（整段匹配）
    private val TOOL_FAIL_TAG_REGEX = Regex(
        "^\\[工具 .*失败\\]"
    )

    // STUCK 关键词（词边界，避免 UNSTUCKABLE 误判）
    private val STUCK_REGEX = Regex(
        "\\bSTUCK\\b",
        RegexOption.IGNORE_CASE
    )

    // 内部标签：用于剥离 observation 文本中不应暴露给用户的方括号标签。
    // 这些标签由 ToolCallV2Protocol.encodeResponse() / OrchestratorExecutor 等注入，
    // 例如：[成功 子agent mcp_xxx]、[失败 子agent xxx]、[超时 子agent xxx]、[并行结果] x/y 成功、[注意：子代理步数用尽但仍在推进中]
    // 使用全局匹配 + 跟随空白符号一并剥离；与 LLM 输出的正常方括号不冲突，因为
    // 内部标签的方括号内必含中文状态词 / 并行结果 / 注意 等关键字。
    private val INTERNAL_LABEL_REGEX = Regex(
        "\\[(?:成功|失败|超时|并行结果|注意)[^\\]]*]\\s*"
    )

    // 需要剥离的零宽字符（Unicode 转义，避免源码不可见）
    private val ZERO_WIDTH_CHARS = charArrayOf(
        '​', // ZERO WIDTH SPACE
        '‌', // ZERO WIDTH NON-JOINER
        '‍', // ZERO WIDTH JOINER
        '﻿'  // ZERO WIDTH NO-BREAK SPACE (BOM)
    )

    /**
     * 文本归一化：NFKC + 去除零宽字符 + 去首尾空白
     */
    private fun normalize(text: String): String {
        val nfkc = Normalizer.normalize(text, Normalizer.Form.NFKC)
        val noZeroWidth = nfkc.filter { it !in ZERO_WIDTH_CHARS }
        return noZeroWidth.trim()
    }

    /** 判断 observation 文本是否表示错误（以错误前缀开头） */
    fun isErrorObservation(observation: String?): Boolean {
        if (observation.isNullOrBlank()) return false
        val normalized = normalize(observation)
        return ERROR_PREFIX_REGEX.containsMatchIn(normalized) ||
            TOOL_FAIL_TAG_REGEX.containsMatchIn(normalized)
    }

    /** 判断 observation 文本是否包含失败信号（错误前缀或失败关键词） */
    fun hasFailureSignal(observation: String?): Boolean {
        if (observation.isNullOrBlank()) return false
        if (isErrorObservation(observation)) return true
        val normalized = normalize(observation)
        return normalized.contains("失败") ||
            STUCK_REGEX.containsMatchIn(normalized)
    }

    /**
     * 剥离 observation 文本中由协议层注入的内部标签，例如：
     * - `[成功 子agent mcp_xxx] 实际内容`
     * - `[失败 子agent xxx] ...`
     * - `[超时 子agent xxx] ...`
     * - `[并行结果] 1/2 成功，1 失败`
     * - `[注意：子代理步数用尽但仍在推进中]`
     *
     * 用于在把 observation 用作"用户可见回复"时去除内部调试前缀，避免泄漏到对话气泡。
     * 多次出现（并行多 sub-agent）也会全部剥离。
     */
    fun stripInternalLabels(observation: String?): String {
        if (observation.isNullOrEmpty()) return observation ?: ""
        return INTERNAL_LABEL_REGEX.replace(observation, "").trim()
    }
}
