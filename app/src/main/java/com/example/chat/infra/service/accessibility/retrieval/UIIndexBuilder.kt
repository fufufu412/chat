package com.example.chat.infra.service.accessibility.retrieval

import com.example.chat.infra.service.accessibility.UITree

/**
 * UI 索引构建器
 *
 * 从 UITree 一次扫描构建 UIIndex。
 * 时间复杂度 O(N×L)，N=元素数(≤300)，L=平均文本长度(≤50)。
 */
object UIIndexBuilder {

    /**
     * 从 UITree 构建索引
     */
    fun build(uiTree: UITree): UIIndex {
        val elements = uiTree.elements
        val n = elements.size

        val bigramIndex = mutableMapOf<String, MutableList<Int>>()
        val unigramIndex = mutableMapOf<Char, MutableList<Int>>()
        val bigramDFMap = mutableMapOf<String, Int>()

        val docTexts = ArrayList<String>(n)
        val docBigrams = ArrayList<List<String>>(n)
        val docLens = ArrayList<Int>(n)

        val clickableIds = mutableSetOf<Int>()
        val scrollableIds = mutableSetOf<Int>()
        val editableIds = mutableSetOf<Int>()

        var totalLen = 0

        for (i in elements.indices) {
            val elem = elements[i]

            // 合并文本：displayText + contentDescription（去重）
            val text = buildDocText(elem.displayText, elem.contentDescription)
            docTexts.add(text)
            docLens.add(text.length)
            totalLen += text.length

            // 分词：中文字符 bigram + 英文整词
            val bigrams = tokenize(text)
            docBigrams.add(bigrams)

            // 写入倒排索引
            val seenBigrams = mutableSetOf<String>()
            for (bg in bigrams) {
                bigramIndex.getOrPut(bg) { mutableListOf() }.add(i)
                seenBigrams.add(bg)
            }
            // 更新 DF（每个 bigram 在多少文档中出现）
            for (bg in seenBigrams) {
                bigramDFMap[bg] = (bigramDFMap[bg] ?: 0) + 1
            }

            // 写入单字符索引
            for (ch in text) {
                if (!ch.isWhitespace()) {
                    unigramIndex.getOrPut(ch.lowercaseChar()) { mutableListOf() }.add(i)
                }
            }

            // 属性索引
            if (elem.isClickable) clickableIds.add(i)
            if (elem.isScrollable) scrollableIds.add(i)
            if (elem.isEditable) editableIds.add(i)
        }

        val avgDocLen = if (n > 0) totalLen.toFloat() / n else 0f

        return UIIndex(
            elements = elements,
            packageName = uiTree.packageName,
            activityName = uiTree.activityName,
            bigramIndex = bigramIndex,
            unigramIndex = unigramIndex,
            docTexts = docTexts,
            docBigrams = docBigrams,
            docLens = docLens,
            clickableIds = clickableIds,
            scrollableIds = scrollableIds,
            editableIds = editableIds,
            avgDocLen = avgDocLen,
            docCount = n,
            bigramDF = bigramDFMap
        )
    }

    /**
     * 合并文本，去重
     */
    private fun buildDocText(displayText: String, contentDescription: String?): String {
        val desc = contentDescription?.takeIf { it.isNotBlank() } ?: ""
        return if (desc.isNotBlank() && desc != displayText) {
            "$displayText $desc"
        } else {
            displayText
        }
    }

    /**
     * 分词：中文字符 bigram + 英文整词
     *
     * "立即支付" → ["立即", "即支", "支付"]
     * "Search按钮" → ["search", "按钮"]
     * "OK确认" → ["ok", "确认"]
     */
    fun tokenize(text: String): List<String> {
        val tokens = mutableListOf<String>()
        val lower = text.lowercase()
        var i = 0

        while (i < lower.length) {
            val ch = lower[i]
            when {
                // 英文/数字：收集连续 ASCII 字母数字作为整词
                ch.isLetterOrDigit() && ch.code < 128 -> {
                    val start = i
                    while (i < lower.length && lower[i].isLetterOrDigit() && lower[i].code < 128) {
                        i++
                    }
                    val word = lower.substring(start, i)
                    if (word.length >= 2) {
                        tokens.add(word)
                    }
                }
                // 中文/其他非 ASCII：字符 bigram
                !ch.isWhitespace() && ch.code >= 128 -> {
                    if (i + 1 < lower.length && !lower[i + 1].isWhitespace() && lower[i + 1].code >= 128) {
                        tokens.add(lower.substring(i, i + 2))
                    }
                    i++
                }
                // 空格等跳过
                else -> i++
            }
        }
        return tokens
    }
}
