package com.example.chat.core.personality

import com.example.chat.core.emotion.model.EmotionType

/**
 * 情绪关键词映射工具
 *
 * 完整覆盖所有情绪类型的关键词映射
 * 用于示例匹配和情感识别
 */
object EmotionKeywordMapper {

    /**
     * 情绪到关键词列表的映射
     */
    private val emotionKeywords: Map<EmotionType, List<String>> = mapOf(
        // ========== 负面情绪 ==========
        EmotionType.SADNESS to listOf(
            "难过", "伤心", "不开心", "郁闷", "心情不好", "沮丧", "失落", "忧伤"
        ),
        EmotionType.GRIEF to listOf(
            "心痛", "悲伤", "难受", "失去", "离开", "去世", "分手", "永别"
        ),
        EmotionType.ANGER to listOf(
            "生气", "愤怒", "气死", "烦死", "恼火", "火大", "暴怒", "气炸了"
        ),
        EmotionType.RESENTMENT to listOf(
            "看不惯", "讨厌", "厌恶", "反感", "憎恨", "烦人", "恶心"
        ),
        EmotionType.ANXIETY to listOf(
            "焦虑", "担心", "紧张", "不安", "害怕", "忧虑", "焦躁", "心慌"
        ),
        EmotionType.FEAR to listOf(
            "恐惧", "害怕", "吓人", "可怕", "惊恐", "胆怯", "畏惧"
        ),
        EmotionType.LONELINESS to listOf(
            "孤独", "寂寞", "一个人", "没人", "无聊", "孤单", "落寞"
        ),
        EmotionType.CONFUSION to listOf(
            "困惑", "不明白", "搞不懂", "什么意思", "迷糊", "糊涂", "晕"
        ),
        EmotionType.EXHAUSTION to listOf(
            "累", "疲惫", "没力气", "精疲力尽", "困", "乏", "倦"
        ),
        EmotionType.SHAME to listOf(
            "羞愧", "丢脸", "不好意思", "尴尬", "羞耻", "无地自容"
        ),
        EmotionType.GUILT to listOf(
            "内疚", "对不起", "抱歉", "自责", "愧疚", "亏欠"
        ),
        EmotionType.DISAPPOINTMENT to listOf(
            "失望", "可惜", "遗憾", "没想到", "落空", "白费"
        ),
        EmotionType.FRUSTRATION to listOf(
            "挫败", "失败", "不行", "做不到", "受挫", "碰壁"
        ),
        EmotionType.WORRY to listOf(
            "担心", "忧虑", "操心", "挂念"
        ),

        // ========== 正面情绪 ==========
        EmotionType.JOY to listOf(
            "开心", "高兴", "快乐", "棒", "好", "幸福", "愉快", "美好"
        ),
        EmotionType.EXCITEMENT to listOf(
            "兴奋", "激动", "期待", "终于", "迫不及待", "振奋"
        ),
        EmotionType.AMUSEMENT to listOf(
            "有趣", "好笑", "哈哈", "笑死", "搞笑", "逗", "乐"
        ),
        EmotionType.GRATITUDE to listOf(
            "谢谢", "感谢", "多亏", "帮了大忙", "感激", "谢谢你"
        ),
        EmotionType.AFFECTION to listOf(
            "喜欢", "爱", "可爱", "暖心", "温馨", "甜蜜"
        ),
        EmotionType.PRIDE to listOf(
            "骄傲", "自豪", "厉害", "成就", "光荣", "牛"
        ),
        EmotionType.HOPE to listOf(
            "希望", "期待", "也许", "可能", "愿望", "憧憬"
        ),

        // ========== 中性情绪 ==========
        EmotionType.NEUTRAL to emptyList(),
        EmotionType.CURIOSITY to listOf(
            "好奇", "想知道", "什么", "为什么", "怎么", "如何", "疑问"
        ),
        EmotionType.SURPRISE to listOf(
            "惊讶", "没想到", "居然", "竟然", "意外", "震惊"
        )
    )

    /**
     * 同义词映射
     * 将常见表达映射到标准关键词
     */
    private val synonymMap: Map<String, List<String>> = mapOf(
        // 悲伤相关
        "难过" to listOf("不开心", "郁闷", "心情不好", "沮丧"),
        "伤心" to listOf("心痛", "悲伤", "难受"),

        // 愤怒相关
        "生气" to listOf("恼火", "火大", "愤怒"),
        "讨厌" to listOf("厌恶", "反感", "烦人"),

        // 焦虑相关
        "担心" to listOf("忧虑", "不安", "挂念"),
        "焦虑" to listOf("紧张", "焦躁", "心慌"),

        // 开心相关
        "开心" to listOf("高兴", "快乐", "愉快"),
        "棒" to listOf("好", "厉害", "牛"),

        // 感谢相关
        "谢谢" to listOf("感谢", "多谢"),

        // 累相关
        "累" to listOf("疲惫", "疲倦", "乏")
    )

    /**
     * 获取情绪的关键词列表
     */
    fun getKeywords(emotion: EmotionType): List<String> {
        return emotionKeywords[emotion] ?: emptyList()
    }

    /**
     * 获取情绪的主要关键词（第一个）
     */
    fun getPrimaryKeyword(emotion: EmotionType): String {
        return emotionKeywords[emotion]?.firstOrNull() ?: ""
    }

    /**
     * 检查消息是否包含情绪关键词
     */
    fun containsEmotionKeyword(message: String, emotion: EmotionType): Boolean {
        val keywords = emotionKeywords[emotion] ?: return false
        val lowerMessage = message.lowercase()
        return keywords.any { keyword -> lowerMessage.contains(keyword) }
    }

    /**
     * 检查消息是否包含关键词或其同义词
     */
    fun containsKeywordOrSynonym(message: String, keyword: String): Boolean {
        val lowerMessage = message.lowercase()

        // 直接匹配
        if (lowerMessage.contains(keyword)) return true

        // 同义词匹配
        val synonyms = synonymMap[keyword] ?: return false
        return synonyms.any { synonym -> lowerMessage.contains(synonym) }
    }

    /**
     * 从消息中检测可能的情绪类型
     * 返回匹配度最高的情绪类型列表
     */
    fun detectEmotions(message: String, limit: Int = 3): List<EmotionType> {
        val lowerMessage = message.lowercase()
        val scores = mutableMapOf<EmotionType, Int>()

        emotionKeywords.forEach { (emotion, keywords) ->
            var score = 0
            keywords.forEach { keyword ->
                if (lowerMessage.contains(keyword)) {
                    score++
                }
            }
            if (score > 0) {
                scores[emotion] = score
            }
        }

        return scores.entries
            .sortedByDescending { it.value }
            .take(limit)
            .map { it.key }
    }

    /**
     * 计算消息与情绪的匹配分数 (0-1)
     */
    fun calculateEmotionMatchScore(message: String, emotion: EmotionType): Float {
        val keywords = emotionKeywords[emotion] ?: return 0f
        val lowerMessage = message.lowercase()

        var matchCount = 0
        keywords.forEach { keyword ->
            if (lowerMessage.contains(keyword)) {
                matchCount++
            }
        }

        return if (keywords.isEmpty()) 0f else matchCount.toFloat() / keywords.size
    }

    /**
     * 获取所有情绪类型的关键词映射
     */
    fun getAllMappings(): Map<EmotionType, List<String>> {
        return emotionKeywords.toMap()
    }
}