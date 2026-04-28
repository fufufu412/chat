package com.example.chat.core.emotion.sticker

import android.util.Log
import com.example.chat.core.emotion.model.BotEmotionState
import com.example.chat.core.emotion.model.BotMood
import javax.inject.Inject
import javax.inject.Singleton

/**
 * 表情包选择器
 * 根据Bot回复内容和情绪状态选择最合适的表情包
 *
 * 实现方式参考：
 * 1. QQSafeChat - 使用语义向量匹配选择表情包
 * 2. 关键词 + 情绪混合匹配策略
 * 3. 情感阈值机制 - 只有情绪强度超过阈值才发送表情包
 */
@Singleton
class StickerSelector @Inject constructor() {

    companion object {
        private const val TAG = "StickerSelector"

        // 最小匹配分数阈值
        private const val MIN_MATCH_SCORE = 0.35f

        // 关键词权重
        private const val KEYWORD_WEIGHT = 0.4f

        // 情绪权重
        private const val EMOTION_WEIGHT = 0.6f

        // ==================== 情感阈值配置 ====================

        /**
         * 情绪强度阈值
         * 只有当主导情绪强度超过此阈值时，才考虑发送表情包
         * 这避免了在情绪平淡时频繁发送表情包
         */
        private const val EMOTION_INTENSITY_THRESHOLD = 0.4f

        /**
         * 关键词匹配强度阈值
         * 关键词匹配分数超过此阈值时，可以绕过情绪阈值检查
         * 这确保了当回复中有强烈情感关键词时仍能发送表情包
         */
        private const val KEYWORD_OVERRIDE_THRESHOLD = 0.15f

        /**
         * 最小发送间隔（毫秒）
         * 两次表情包发送之间的最小时间间隔，避免刷屏
         */
        private const val MIN_SEND_INTERVAL_MS = 30_000L  // 30秒

        /**
         * 情绪类型对应的情绪值字段
         */
        private val moodEmotionFields = mapOf(
            BotMood.HAPPY to "joyLevel",
            BotMood.SAD to "sadnessLevel",
            BotMood.ANGRY to "angerLevel",
            BotMood.ANXIOUS to "anxietyLevel",
            BotMood.LONELY to "lonelinessLevel",
            BotMood.CONFUSED to "confusionLevel"
        )
    }

    /**
     * 上次发送表情包的时间戳
     */
    private var lastSendTimestamp: Long = 0L

    /**
     * 表情包关键词映射
     * key: 表情包名称
     * value: 触发关键词列表
     */
    private val stickerKeywords: Map<String, List<String>> = mapOf(
        "委屈伤心到哭的表情" to listOf(
            "难过", "伤心", "委屈", "哭", "眼泪", "对不起", "抱歉",
            "遗憾", "心痛", "悲伤", "不开心", "呜呜", "T_T", "QAQ",
            "怎么会这样", "好难过", "好伤心", "心疼", "泪目"
        ),
        "欢乐的给你比许多爱心的表情" to listOf(
            "开心", "高兴", "喜欢", "爱", "爱你", "么么哒", "亲亲",
            "哈哈", "嘻嘻", "嘿嘿", "太好了", "好棒", "好开心",
            "爱你哦", "最喜欢", "超级喜欢", "么么", "爱你呀",
            "好喜欢你", "想你", "想你啦", "抱抱", "贴贴"
        ),
        "无所事事发着呆咬手指头的表情" to listOf(
            "无聊", "发呆", "没事", "随便", "都行", "不知道",
            "嗯...", "呃...", "那个...", "让我想想", "思考中",
            "不知道说什么", "沉默", "无语", "..."
        ),
        "惊讶的连扣问号和感叹号的表情" to listOf(
            "什么", "怎么", "为什么", "啊", "哇", "天哪", "不会吧",
            "真的吗", "假的吧", "震惊", "不可思议", "没想到",
            "?! ", "!?", "???", "!!!", "太离谱", "太夸张"
        ),
        "生病难受躺在床上脸颊发烧烧到红彤彤的表情" to listOf(
            "生病", "难受", "不舒服", "发烧", "感冒", "头疼",
            "身体不舒服", "好累", "好困", "没力气", "虚弱",
            "需要休息", "不太舒服", "状态不好"
        ),
        "生无可恋的坐在电脑前工作的表情" to listOf(
            "工作", "加班", "累", "困", "不想动", "好烦",
            "压力", "忙", "没空", "没时间", "烦死了",
            "不想上班", "想休息", "好辛苦", "太累了",
            "生无可恋", "躺平", "摆烂"
        )
    )

    /**
     * 表情包与Bot情绪的匹配度
     * key: BotMood
     * value: Map<表情包名称, 匹配分数>
     */
    private val emotionStickerScores: Map<BotMood, Map<String, Float>> = mapOf(
        BotMood.HAPPY to mapOf(
            "欢乐的给你比许多爱心的表情" to 0.9f,
            "惊讶的连扣问号和感叹号的表情" to 0.3f,
            "无所事事发着呆咬手指头的表情" to 0.2f
        ),
        BotMood.SAD to mapOf(
            "委屈伤心到哭的表情" to 0.9f,
            "生病难受躺在床上脸颊发烧烧到红彤彤的表情" to 0.6f,
            "生无可恋的坐在电脑前工作的表情" to 0.4f
        ),
        BotMood.ANGRY to mapOf(
            "生无可恋的坐在电脑前工作的表情" to 0.5f,
            "委屈伤心到哭的表情" to 0.3f
        ),
        BotMood.ANXIOUS to mapOf(
            "惊讶的连扣问号和感叹号的表情" to 0.5f,
            "生病难受躺在床上脸颊发烧烧到红彤彤的表情" to 0.4f
        ),
        BotMood.LONELY to mapOf(
            "委屈伤心到哭的表情" to 0.6f,
            "无所事事发着呆咬手指头的表情" to 0.5f
        ),
        BotMood.CONFUSED to mapOf(
            "惊讶的连扣问号和感叹号的表情" to 0.7f,
            "无所事事发着呆咬手指头的表情" to 0.5f
        ),
        BotMood.NEUTRAL to mapOf(
            "无所事事发着呆咬手指头的表情" to 0.5f,
            "欢乐的给你比许多爱心的表情" to 0.3f
        )
    )

    /**
     * 选择最合适的表情包
     *
     * @param botResponse Bot回复文本
     * @param botEmotionState Bot当前情绪状态
     * @return 表情包文件名，如果没有合适的则返回null
     */
    fun selectSticker(botResponse: String, botEmotionState: BotEmotionState): String? {
        // 1. 检查发送间隔
        val now = System.currentTimeMillis()
        if (now - lastSendTimestamp < MIN_SEND_INTERVAL_MS) {
            Log.d(TAG, "Skip sticker: too frequent (interval: ${(now - lastSendTimestamp) / 1000}s)")
            return null
        }

        // 2. 检查情绪强度阈值
        val emotionIntensity = getEmotionIntensity(botEmotionState)
        if (emotionIntensity < EMOTION_INTENSITY_THRESHOLD) {
            Log.d(TAG, "Skip sticker: emotion intensity too low ($emotionIntensity < $EMOTION_INTENSITY_THRESHOLD)")
            return null
        }

        // 3. 计算关键词匹配分数
        val keywordScores = calculateKeywordScores(botResponse)

        // 4. 计算情绪匹配分数
        val emotionScores = calculateEmotionScores(botEmotionState.mood)

        // 5. 综合评分
        val scores = mutableMapOf<String, Float>()
        for (stickerName in stickerKeywords.keys) {
            val keywordScore = keywordScores[stickerName] ?: 0f
            val emotionScore = emotionScores[stickerName] ?: 0f

            // 综合分数 = 关键词权重 * 关键词分数 + 情绪权重 * 情绪分数
            val totalScore = KEYWORD_WEIGHT * keywordScore + EMOTION_WEIGHT * emotionScore

            if (totalScore >= MIN_MATCH_SCORE) {
                scores[stickerName] = totalScore
            }
        }

        // 6. 选择最高分的表情包
        val selectedSticker = scores.maxByOrNull { it.value }

        if (selectedSticker != null) {
            // 更新发送时间戳
            lastSendTimestamp = now
            Log.d(TAG, "Selected sticker: ${selectedSticker.key} (score: ${selectedSticker.value}, emotionIntensity: $emotionIntensity)")
            return StickerEmotionMapping.getFileName(selectedSticker.key)
        }

        Log.d(TAG, "No suitable sticker found (scores: ${scores.size} candidates)")
        return null
    }

    /**
     * 获取当前情绪强度
     * 返回主导情绪的强度值
     */
    private fun getEmotionIntensity(state: BotEmotionState): Float {
        return when (state.mood) {
            BotMood.HAPPY -> state.joyLevel
            BotMood.SAD -> state.sadnessLevel
            BotMood.ANGRY -> state.angerLevel
            BotMood.ANXIOUS -> state.anxietyLevel
            BotMood.LONELY -> state.lonelinessLevel
            BotMood.CONFUSED -> state.confusionLevel
            BotMood.NEUTRAL -> {
                // 中性情绪时，检查是否有任何情绪值较高
                maxOf(
                    state.joyLevel,
                    state.sadnessLevel,
                    state.angerLevel,
                    state.anxietyLevel,
                    state.lonelinessLevel,
                    state.confusionLevel
                )
            }
        }
    }

    /**
     * 计算关键词匹配分数
     */
    private fun calculateKeywordScores(text: String): Map<String, Float> {
        val scores = mutableMapOf<String, Float>()
        val lowerText = text.lowercase()

        for ((stickerName, keywords) in stickerKeywords) {
            var matchCount = 0
            val matchedKeywords = mutableListOf<String>()

            for (keyword in keywords) {
                if (lowerText.contains(keyword.lowercase())) {
                    matchCount++
                    matchedKeywords.add(keyword)
                }
            }

            if (matchCount > 0) {
                // 分数 = 匹配关键词数量 / 总关键词数量，但最多为1.0
                val score = (matchCount.toFloat() / keywords.size.toFloat()).coerceAtMost(1.0f)
                scores[stickerName] = score
                Log.v(TAG, "Sticker '$stickerName' matched keywords: $matchedKeywords (score: $score)")
            }
        }

        return scores
    }

    /**
     * 计算情绪匹配分数
     */
    private fun calculateEmotionScores(mood: BotMood): Map<String, Float> {
        return emotionStickerScores[mood] ?: emptyMap()
    }

    /**
     * 根据表情包文件名获取表情包名称
     */
    fun getStickerNameByFileName(fileName: String): String? {
        return StickerEmotionMapping.stickerFileNameMap.entries
            .find { it.value == fileName }
            ?.key
    }

    /**
     * 获取所有可用的表情包文件名列表
     */
    fun getAllStickerFileNames(): List<String> {
        return StickerEmotionMapping.stickerFileNameMap.values.toList()
    }

    /**
     * 重置发送间隔（用于测试）
     */
    fun resetSendInterval() {
        lastSendTimestamp = 0L
    }
}