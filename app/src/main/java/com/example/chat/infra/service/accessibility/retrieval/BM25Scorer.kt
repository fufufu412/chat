package com.example.chat.infra.service.accessibility.retrieval

import kotlin.math.ln

/**
 * BM25 评分器
 *
 * 对候选元素计算 BM25 相关性分数，用于检索结果精排。
 * 采用字符 bigram 作为 term 粒度，天然支持中文短文本。
 */
class BM25Scorer(
    private val avgDocLen: Float,
    private val docCount: Int,
    private val bigramDF: Map<String, Int>
) {
    companion object {
        private const val K1 = 1.2f
        private const val B = 0.75f
        private const val EXACT_MATCH_BONUS = 0.3f
        private const val CLICKABLE_BONUS = 0.1f
        private const val PREFIX_BONUS = 0.1f
    }

    /**
     * 计算单个元素的 BM25 分数
     *
     * @param queryBigrams 查询的 bigram 集合
     * @param docBigrams 元素文本的 bigram 列表（含重复，用于计算 tf）
     * @param docLen 元素文本字符数
     * @param originalQuery 原始查询文本
     * @param docText 元素原始文本
     * @param isClickable 元素是否可点击
     */
    fun score(
        queryBigrams: Set<String>,
        docBigrams: List<String>,
        docLen: Int,
        originalQuery: String,
        docText: String,
        isClickable: Boolean
    ): Float {
        if (docBigrams.isEmpty() || queryBigrams.isEmpty()) return 0f

        val tfMap = mutableMapOf<String, Int>()
        for (bg in docBigrams) {
            tfMap[bg] = (tfMap[bg] ?: 0) + 1
        }

        var bm25Score = 0f
        for (bigram in queryBigrams) {
            val tf = tfMap[bigram] ?: continue
            val df = bigramDF[bigram] ?: 0
            val idf = ln((docCount - df + 0.5f) / (df + 0.5f) + 1f)
            val tfNorm = (tf * (K1 + 1f)) / (tf + K1 * (1f - B + B * docLen / avgDocLen))
            bm25Score += idf * tfNorm
        }

        // 加分项
        val lowerDoc = docText.lowercase()
        val lowerQuery = originalQuery.lowercase()
        if (lowerDoc.contains(lowerQuery)) {
            bm25Score += EXACT_MATCH_BONUS
        }
        if (isClickable) {
            bm25Score += CLICKABLE_BONUS
        }
        if (lowerDoc.startsWith(lowerQuery)) {
            bm25Score += PREFIX_BONUS
        }

        return bm25Score
    }
}
