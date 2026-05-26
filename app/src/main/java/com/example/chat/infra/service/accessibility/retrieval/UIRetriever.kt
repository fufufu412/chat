package com.example.chat.infra.service.accessibility.retrieval

import com.example.chat.infra.service.accessibility.UIElement

/**
 * UI 元素检索引擎
 *
 * 检索流程：同义词扩展 → bigram 倒排召回 → 属性过滤 → BM25 精排 → Top-K
 * 替代将完整 UI 树塞给 LLM 的方式，token 消耗降低 99%+。
 */
class UIRetriever(private val index: UIIndex) {

    /**
     * 检索结果
     */
    data class SearchResult(
        val element: UIElement,
        val score: Float,
        val matchedText: String
    ) {
        /**
         * 格式化为 LLM 友好的字符串
         */
        fun toFormattedString(): String {
            val sb = StringBuilder()
            sb.append("[${element.index}] ${element.shortClassName}")
            if (element.displayText.isNotEmpty()) {
                sb.append(" \"${element.displayText.take(50)}\"")
            }
            val attrs = mutableListOf<String>()
            if (element.isClickable) attrs.add("clickable")
            if (element.isEditable) attrs.add("editable")
            if (element.isScrollable) attrs.add("scrollable")
            if (attrs.isNotEmpty()) {
                sb.append(" (${attrs.joinToString(", ")})")
            }
            sb.append(" tap(${element.centerX},${element.centerY})")
            sb.append(" score=%.2f".format(score))
            return sb.toString()
        }
    }

    /** 属性过滤器 */
    enum class Filter {
        ALL, CLICKABLE, SCROLLABLE, EDITABLE;

        companion object {
            fun fromString(value: String?): Filter {
                return when (value?.lowercase()) {
                    "clickable" -> CLICKABLE
                    "scrollable" -> SCROLLABLE
                    "editable" -> EDITABLE
                    else -> ALL
                }
            }
        }
    }

    /**
     * 搜索 UI 元素
     *
     * @param query 搜索关键词
     * @param filter 属性过滤器
     * @param topK 返回数量
     * @return 按分数降序的结果列表
     */
    fun search(query: String, filter: Filter = Filter.ALL, topK: Int = 5): List<SearchResult> {
        if (query.isBlank() || index.elements.isEmpty()) return emptyList()

        // 1. 同义词扩展
        val expandedTerms = UISynonyms.expand(query)

        // 2. 对所有扩展词生成 bigrams
        val queryBigrams = mutableSetOf<String>()
        val queryUnigrams = mutableSetOf<Char>()
        for (term in expandedTerms) {
            queryBigrams.addAll(UIIndexBuilder.tokenize(term))
            for (ch in term.lowercase()) {
                if (!ch.isWhitespace()) queryUnigrams.add(ch)
            }
        }

        // 3. 倒排召回：合并所有 bigram 的 posting list
        val candidateIds = mutableSetOf<Int>()
        for (bg in queryBigrams) {
            index.bigramIndex[bg]?.let { candidateIds.addAll(it) }
        }
        // 如果 bigram 无召回，退化到 unigram 召回
        if (candidateIds.isEmpty()) {
            for (ch in queryUnigrams) {
                index.unigramIndex[ch]?.let { candidateIds.addAll(it) }
            }
        }

        if (candidateIds.isEmpty()) return emptyList()

        // 4. 属性过滤
        val filteredIds = when (filter) {
            Filter.ALL -> candidateIds
            Filter.CLICKABLE -> candidateIds.intersect(index.clickableIds)
            Filter.SCROLLABLE -> candidateIds.intersect(index.scrollableIds)
            Filter.EDITABLE -> candidateIds.intersect(index.editableIds)
        }

        if (filteredIds.isEmpty()) return emptyList()

        // 5. BM25 精排
        val scorer = BM25Scorer(index.avgDocLen, index.docCount, index.bigramDF)
        val scored = filteredIds.map { id ->
            val element = index.elements[id]
            val score = scorer.score(
                queryBigrams = queryBigrams,
                docBigrams = index.docBigrams[id],
                docLen = index.docLens[id],
                originalQuery = query,
                docText = index.docTexts[id],
                isClickable = element.isClickable
            )
            SearchResult(
                element = element,
                score = score,
                matchedText = index.docTexts[id]
            )
        }

        // 6. Top-K 按分数降序
        return scored
            .filter { it.score > 0f }
            .sortedByDescending { it.score }
            .take(topK.coerceIn(1, 10))
    }

    /**
     * 获取页面摘要信息
     */
    fun getPageSummary(): String {
        val sb = StringBuilder()
        sb.appendLine("应用: ${index.packageName}")
        if (index.activityName.isNotBlank()) {
            sb.appendLine("页面: ${index.activityName}")
        }

        // 分类统计
        val buttonCount = index.clickableIds.size
        val inputCount = index.editableIds.size
        val scrollCount = index.scrollableIds.size
        val otherInteractive = index.elements.count { it.isInteractive } - buttonCount - inputCount - scrollCount
        sb.appendLine("可交互元素: ${index.elements.count { it.isInteractive }} 个 (按钮$buttonCount, 输入框$inputCount, 可滚动区域$scrollCount, 其他${otherInteractive.coerceAtLeast(0)})")

        // 提取关键文本：优先 clickable 元素的文本
        val keyTexts = mutableListOf<String>()
        // 先收集 clickable 元素文本
        for (id in index.clickableIds) {
            val text = index.elements[id].displayText
            if (text.isNotBlank() && text.length <= 20) {
                keyTexts.add(text)
            }
            if (keyTexts.size >= 8) break
        }
        // 补充非 clickable 但有文本的元素
        if (keyTexts.size < 8) {
            for (elem in index.elements) {
                if (!elem.isClickable && elem.displayText.isNotBlank() && elem.displayText.length <= 20) {
                    keyTexts.add(elem.displayText)
                }
                if (keyTexts.size >= 12) break
            }
        }
        if (keyTexts.isNotEmpty()) {
            sb.appendLine("关键文本: ${keyTexts.distinct().take(10).joinToString(", ") { "\"$it\"" }}")
        }

        // 可滚动区域
        if (scrollCount > 0) {
            sb.appendLine("可滚动区域: ${scrollCount} 个")
        }

        return sb.toString().trimEnd()
    }
}
