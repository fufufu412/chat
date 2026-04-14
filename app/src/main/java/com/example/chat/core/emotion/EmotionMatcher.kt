package com.example.chat.core.emotion

/**
 * 情感向量匹配器
 * 根据情感分析结果找到最匹配的表情包
 */
object EmotionMatcher {

    private val emotionMap = StickerEmotionMapping.stickerEmotionMap

    /**
     * 根据情感分析结果找到最匹配的表情包名称
     * @param emotionResult 情感分析结果
     * @return 最匹配的表情包名称，如果没有匹配则返回 null
     */
    fun findBestMatch(emotionResult: EmotionResult): String? {
        val queryVector = emotionResult.emotionVector

        // 计算与所有表情包的相似度
        var bestMatch: Pair<String, Float>? = null

        for ((stickerName, stickerVector) in emotionMap) {
            val similarity = cosineSimilarity(queryVector, stickerVector)
            android.util.Log.d("EmotionMatcher", "Sticker: $stickerName, similarity: $similarity")

            if (bestMatch == null || similarity > bestMatch.second) {
                bestMatch = Pair(stickerName, similarity)
            }
        }

        // 如果最高相似度低于阈值，返回 null
        val similarityThreshold = 0.3f
        return if (bestMatch != null && bestMatch.second >= similarityThreshold) {
            android.util.Log.d("EmotionMatcher", "Best match: ${bestMatch.first}, similarity: ${bestMatch.second}")
            bestMatch.first
        } else {
            android.util.Log.d("EmotionMatcher", "No match above threshold")
            null
        }
    }

    /**
     * 计算两个情感向量的余弦相似度
     */
    private fun cosineSimilarity(vec1: EmotionVector, vec2: EmotionVector): Float {
        // 获取所有情感维度
        val allDimensions = EmotionType.entries

        // 构建两个稀疏向量的点积和模长
        var dotProduct = 0f
        var magnitude1 = 0f
        var magnitude2 = 0f

        for (dimension in allDimensions) {
            val val1 = vec1.emotions[dimension] ?: 0f
            val val2 = vec2.emotions[dimension] ?: 0f

            dotProduct += val1 * val2
            magnitude1 += val1 * val1
            magnitude2 += val2 * val2
        }

        magnitude1 = kotlin.math.sqrt(magnitude1)
        magnitude2 = kotlin.math.sqrt(magnitude2)

        return if (magnitude1 > 0 && magnitude2 > 0) {
            dotProduct / (magnitude1 * magnitude2)
        } else {
            0f
        }
    }

    /**
     * 检查情感结果是否应该触发表情包发送
     * @param emotionResult 情感分析结果
     * @param threshold 触发阈值，默认 0.7
     */
    fun shouldTrigger(emotionResult: EmotionResult, threshold: Float = 0.7f): Boolean {
        return emotionResult.shouldTrigger(threshold)
    }
}
