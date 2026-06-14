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
}
