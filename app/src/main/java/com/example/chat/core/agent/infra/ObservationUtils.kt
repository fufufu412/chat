package com.example.chat.core.agent.infra

import android.annotation.SuppressLint
import com.example.chat.core.agent.protocol.toolcall.ToolCallV2Protocol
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
 *
 * 内部标签（[成功 子agent xxx] 等）的定义由 ToolCallV2Protocol 维护，
 * 本工具通过 ToolCallV2Protocol.internalLabelsOf() 复用同一份定义，
 * 保证"生产方"和"消费方"对内部标签的认知一致。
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

    // LLM 误输出的 <tool_call> 空标签正则（子 agent 常把空标签框架写进 finish.answer）
    private val EMPTY_TOOL_CALL_REGEX = Regex(
        "^\\s*<tool_call>\\s*</tool_call>\\s*$",
        RegexOption.DOT_MATCHES_ALL
    )

    // 剥离 <tool_call> 包裹标签，提取内容（保留里面的文本）
    private val TOOL_CALL_WRAPPER_REGEX = Regex(
        "^\\s*<tool_call>\\s*(.*?)\\s*</tool_call>\\s*$",
        RegexOption.DOT_MATCHES_ALL
    )

    // 需要剥离的零宽字符（Unicode 转义，避免源码不可见）
    @SuppressLint("ByteOrderMark")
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
     * - `<tool_call>...</tool_call>`（LLM 误输出的空标签框架）
     *
     * 用于在把 observation 用作"用户可见回复"时去除内部调试前缀，避免泄漏到对话气泡。
     * 多次出现（并行多 sub-agent）也会全部剥离。
     *
     * 标签定义从 ToolCallV2Protocol.internalLabelsOf() 读取，
     * 保证 strip 规则与 encodeResponse 注入规则一致。
     */
    fun stripInternalLabels(observation: String?): String {
        if (observation.isNullOrEmpty()) return observation ?: ""
        val stripped = ToolCallV2Protocol.internalLabelsOf().replace(observation, "").trim()
        // 额外剥离 LLM 误输出的 <tool_call> 包装：如果是纯包裹则剥离标签保留内容，
        // 如果是空标签则整段清除
        val cleaned = stripToolCallWrapper(stripped)
        return cleaned
    }

    /**
     * 剥离 <tool_call>...</tool_call> 包裹标签。
     *
     * - 空标签（标签内无有效内容）→ 整段清除
     * - 非空标签 → 剥离标签本身，保留标签内的实际内容
     *
     * 注意：如果是正常的工具调用（场景：observation 来自 execute_tools 结果），
     * 内容不会被此正则匹配，因为正常的多行工具结果不会恰好被 `<tool_call>` 标签包裹。
     */
    private fun stripToolCallWrapper(text: String): String {
        // 先检查是否为空标签，若是则全部清除
        if (EMPTY_TOOL_CALL_REGEX.matches(text)) return ""
        // 非空标签：剥掉 <tool_call> 外壳，保留内部内容
        return TOOL_CALL_WRAPPER_REGEX.replace(text) { match ->
            match.groupValues[1].trim()
        }.trim()
    }
}
