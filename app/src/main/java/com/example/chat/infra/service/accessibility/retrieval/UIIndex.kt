package com.example.chat.infra.service.accessibility.retrieval

import com.example.chat.infra.service.accessibility.UIElement

/**
 * UI 页面索引
 *
 * 持有倒排索引（bigram/unigram → 元素列表）和属性索引，
 * 用于亚毫秒级 UI 元素检索，替代将完整 UI 树塞给 LLM。
 */
class UIIndex(
    val elements: List<UIElement>,
    val packageName: String,
    val activityName: String,

    /** 倒排索引：字符 bigram → 元素在 elements 中的下标列表 */
    val bigramIndex: Map<String, List<Int>>,

    /** 单字符索引：处理单字查询（如 "搜"） */
    val unigramIndex: Map<Char, List<Int>>,

    /** 每个元素的合并文本（displayText + contentDescription），构建时预计算 */
    val docTexts: List<String>,

    /** 每个元素的 bigram 列表（含重复，用于 tf 计算） */
    val docBigrams: List<List<String>>,

    /** 每个元素的文档长度（字符数） */
    val docLens: List<Int>,

    // 属性索引
    val clickableIds: Set<Int>,
    val scrollableIds: Set<Int>,
    val editableIds: Set<Int>,

    // BM25 预计算参数
    val avgDocLen: Float,
    val docCount: Int,
    val bigramDF: Map<String, Int>
)
