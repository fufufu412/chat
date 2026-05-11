package com.example.chat.infra.tts

import com.example.chat.core.emotion.model.EmotionType

/**
 * TTS情感映射器
 * 将大模型识别的情感映射到TTS API支持的情感参数
 *
 * TTS API支持的情感参数（中文音色）：
 * - happy: 开心
 * - sad: 悲伤
 * - angry: 生气
 * - surprised: 惊讶
 * - fear: 恐惧
 * - hate: 厌恶
 * - excited: 激动
 * - coldness: 冷漠
 * - neutral: 中性
 * - depressed: 沮丧
 * - lovey-dovey: 撒娇
 * - shy: 害羞
 * - comfort: 安慰鼓励
 * - tension: 咆哮/焦急
 * - tender: 温柔
 * - storytelling: 讲故事/自然讲述
 * - radio: 情感电台
 * - magnetic: 磁性
 * - advertising: 广告营销
 * - vocal-fry: 气泡音
 * - ASMR: 低语
 * - news: 新闻播报
 * - entertainment: 娱乐八卦
 * - dialect: 方言
 */
object TtsEmotionMapper {

    /**
     * 音色情感支持配置
     * key: voice_type
     * value: 支持的情感列表
     *
     * 数据来源：火山引擎官方文档
     */
    private val voiceEmotionSupport = mapOf(
        // ==================== 多情感音色 ====================
        // 冷酷哥哥（多情感）- 生气、冷漠、恐惧、开心、厌恶、中性、悲伤、沮丧
        "zh_male_lengkugege_emo_v2_mars_bigtts" to listOf(
            "angry", "coldness", "fear", "happy", "hate", "neutral", "sad", "depressed"
        ),
        // 甜心小美（多情感）- 悲伤、恐惧、厌恶、中性
        "zh_female_tianxinxiaomei_emo_v2_mars_bigtts" to listOf(
            "sad", "fear", "hate", "neutral"
        ),
        // 高冷御姐（多情感）- 开心、悲伤、生气、惊讶、恐惧、厌恶、激动、冷漠、中性
        "zh_female_gaolengyujie_emo_v2_mars_bigtts" to listOf(
            "happy", "sad", "angry", "surprised", "fear", "hate", "excited", "coldness", "neutral"
        ),
        // 傲娇霸总（多情感）- 中性、开心、愤怒、厌恶
        "zh_male_aojiaobazong_emo_v2_mars_bigtts" to listOf(
            "neutral", "happy", "angry", "hate"
        ),
        // 广州德哥（多情感）- 生气、恐惧、中性
        "zh_male_guangzhoudege_emo_mars_bigtts" to listOf(
            "angry", "fear", "neutral"
        ),
        // 京腔侃爷（多情感）- 开心、生气、惊讶、厌恶、中性
        "zh_male_jingqiangkanye_emo_mars_bigtts" to listOf(
            "happy", "angry", "surprised", "hate", "neutral"
        ),
        // 邻居阿姨（多情感）- 中性、愤怒、冷漠、沮丧、惊讶
        "zh_female_linjuayi_emo_v2_mars_bigtts" to listOf(
            "neutral", "angry", "coldness", "depressed", "surprised"
        ),
        // 优柔公子（多情感）- 开心、生气、恐惧、厌恶、激动、中性、沮丧
        "zh_male_yourougongzi_emo_v2_mars_bigtts" to listOf(
            "happy", "angry", "fear", "hate", "excited", "neutral", "depressed"
        ),
        // 儒雅男友（多情感）- 开心、悲伤、生气、恐惧、激动、冷漠、中性
        "zh_male_ruyayichen_emo_v2_mars_bigtts" to listOf(
            "happy", "sad", "angry", "fear", "excited", "coldness", "neutral"
        ),
        // 俊朗男友（多情感）- 开心、悲伤、生气、惊讶、恐惧、中性
        "zh_male_junlangnanyou_emo_v2_mars_bigtts" to listOf(
            "happy", "sad", "angry", "surprised", "fear", "neutral"
        ),
        // 北京小爷（多情感）- 生气、惊讶、恐惧、激动、冷漠、中性
        "zh_male_beijingxiaoye_emo_v2_mars_bigtts" to listOf(
            "angry", "surprised", "fear", "excited", "coldness", "neutral"
        ),
        // 柔美女友（多情感）- 开心、悲伤、生气、惊讶、恐惧、厌恶、激动、冷漠、中性
        "zh_female_roumeinvyou_emo_v2_mars_bigtts" to listOf(
            "happy", "sad", "angry", "surprised", "fear", "hate", "excited", "coldness", "neutral"
        ),
        // 阳光青年（多情感）- 开心、悲伤、生气、恐惧、激动、冷漠、中性
        "zh_male_yangguangqingnian_emo_v2_mars_bigtts" to listOf(
            "happy", "sad", "angry", "fear", "excited", "coldness", "neutral"
        ),
        // 魅力女友（多情感）- 悲伤、恐惧、中性
        "zh_female_meilinvyou_emo_v2_mars_bigtts" to listOf(
            "sad", "fear", "neutral"
        ),
        // 爽快思思（多情感）- 开心、悲伤、生气、惊讶、激动、冷漠、中性
        "zh_female_shuangkuaisisi_emo_v2_mars_bigtts" to listOf(
            "happy", "sad", "angry", "surprised", "excited", "coldness", "neutral"
        ),
        // 深夜播客（多情感）- 惊讶、悲伤、中性、厌恶、开心、恐惧、激动、沮丧、冷漠、生气
        "zh_male_shenyeboke_emo_v2_mars_bigtts" to listOf(
            "surprised", "sad", "neutral", "hate", "happy", "fear", "excited", "depressed", "coldness", "angry"
        ),

        // ==================== Moon版本音色（情感支持有限）====================
        "zh_female_linjianvhai_moon_bigtts" to listOf("neutral", "happy", "sad"),
        "zh_female_gaolengyujie_moon_bigtts" to listOf("neutral", "coldness"),
        "zh_female_meilinvyou_moon_bigtts" to listOf("neutral", "happy", "sad"),

        // ==================== 英文音色 ====================
        // Candice - 深情、愤怒、ASMR、对话/闲聊、兴奋、愉悦、中性、温暖
        "en_female_candice_emo_v2_mars_bigtts" to listOf(
            "affectionate", "angry", "ASMR", "chat", "excited", "happy", "neutral", "warm"
        ),
        // Serena - 深情、愤怒、ASMR、对话/闲聊、兴奋、愉悦、中性、悲伤、温暖
        "en_female_skye_emo_v2_mars_bigtts" to listOf(
            "affectionate", "angry", "ASMR", "chat", "excited", "happy", "neutral", "sad", "warm"
        ),
        // Glen - 深情、愤怒、ASMR、对话/闲聊、深情、兴奋、愉悦、中性、悲伤、温暖
        "en_male_glen_emo_v2_mars_bigtts" to listOf(
            "affectionate", "angry", "ASMR", "chat", "excited", "happy", "neutral", "sad", "warm"
        ),
        // Sylus - 深情、愤怒、ASMR、权威、对话/闲聊、兴奋、愉悦、中性、悲伤、温暖
        "en_male_sylus_emo_v2_mars_bigtts" to listOf(
            "affectionate", "angry", "ASMR", "authoritative", "chat", "excited", "happy", "neutral", "sad", "warm"
        ),
        // Corey - 愤怒、ASMR、权威、对话/闲聊、深情、兴奋、愉悦、中性、悲伤、温暖
        "en_male_corey_emo_v2_mars_bigtts" to listOf(
            "angry", "ASMR", "authoritative", "chat", "affectionate", "excited", "happy", "neutral", "sad", "warm"
        ),
        // Nadia - 深情、愤怒、ASMR、对话/闲聊、深情、兴奋、愉悦、中性、悲伤、温暖
        "en_female_nadia_tips_emo_v2_mars_bigtts" to listOf(
            "affectionate", "angry", "ASMR", "chat", "excited", "happy", "neutral", "sad", "warm"
        )
    )

    /**
     * EmotionType 到 TTS 情感参数的映射
     */
    private val emotionTypeToTtsMap = mapOf(
        // ========== 正面情感 ==========
        EmotionType.JOY to "happy",
        EmotionType.EXCITEMENT to "excited",
        EmotionType.CONTENTMENT to "neutral",
        EmotionType.AFFECTION to "tender",
        EmotionType.GRATITUDE to "tender",
        EmotionType.HOPE to "neutral",
        EmotionType.PRIDE to "neutral",
        EmotionType.SERENITY to "neutral",
        EmotionType.AMUSEMENT to "happy",
        EmotionType.LOVE to "tender",

        // ========== 负面情感 - 悲伤类 ==========
        EmotionType.SADNESS to "sad",
        EmotionType.GRIEF to "sad",
        EmotionType.LONELINESS to "sad",
        EmotionType.DISAPPOINTMENT to "depressed",
        EmotionType.MELANCHOLY to "sad",

        // ========== 负面情感 - 愤怒类 ==========
        EmotionType.ANGER to "angry",
        EmotionType.FRUSTRATION to "angry",
        EmotionType.ANNOYANCE to "angry",
        EmotionType.RESENTMENT to "hate",

        // ========== 负面情感 - 恐惧类 ==========
        EmotionType.FEAR to "fear",
        EmotionType.ANXIETY to "fear",
        EmotionType.WORRY to "fear",
        EmotionType.INSECURITY to "fear",
        EmotionType.OVERWHELMED to "tension",

        // ========== 负面情感 - 其他 ==========
        EmotionType.DISGUST to "hate",
        EmotionType.ENVY to "hate",
        EmotionType.SHAME to "shy",
        EmotionType.GUILT to "sad",
        EmotionType.EMBARRASSMENT to "shy",
        EmotionType.EXHAUSTION to "depressed",

        // ========== 中性/复杂情感 ==========
        EmotionType.SURPRISE to "surprised",
        EmotionType.CONFUSION to "neutral",
        EmotionType.CURIOSITY to "neutral",
        EmotionType.NEUTRAL to "neutral",

        // ========== 特殊情感 ==========
        EmotionType.IRONY to "neutral",
        EmotionType.SARCASM to "neutral"
    )

    /**
     * 将EmotionType映射到TTS情感参数
     * @param emotionType 大模型识别的情感类型
     * @param voiceType 当前使用的音色
     * @return TTS API支持的情感参数，如果音色不支持该情感则返回null
     */
    fun mapEmotion(emotionType: EmotionType?, voiceType: String?): String? {
        if (emotionType == null || voiceType == null) return null

        // 获取目标情感
        val targetEmotion = emotionTypeToTtsMap[emotionType] ?: return null

        // 检查音色是否支持该情感
        val supportedEmotions = voiceEmotionSupport[voiceType] ?: return null

        // 如果音色支持该情感，直接返回
        if (supportedEmotions.contains(targetEmotion)) {
            return targetEmotion
        }

        // 如果不支持，尝试找替代情感
        return findAlternativeEmotion(emotionType, supportedEmotions)
    }

    /**
     * 当音色不支持目标情感时，寻找替代情感
     *
     * 替代策略：
     * 1. 正面情感：优先尝试 happy/excited，其次 neutral
     * 2. 负面情感：根据情感类别找同类替代
     * 3. 中性情感：默认 neutral
     */
    private fun findAlternativeEmotion(
        emotionType: EmotionType,
        supportedEmotions: List<String>
    ): String? {
        return when {
            // ========== 正面情感替代策略 ==========
            emotionType.isPositive() -> {
                // 优先级：happy > excited > tender > neutral
                when {
                    supportedEmotions.contains("happy") -> "happy"
                    supportedEmotions.contains("excited") -> "excited"
                    supportedEmotions.contains("tender") -> "tender"
                    supportedEmotions.contains("warm") -> "warm"  // 英文音色
                    supportedEmotions.contains("neutral") -> "neutral"
                    else -> supportedEmotions.firstOrNull()
                }
            }

            // ========== 负面情感替代策略 ==========
            emotionType.isNegative() -> {
                when {
                    // 愤怒类 -> angry 或 hate
                    emotionType in listOf(
                        EmotionType.ANGER, EmotionType.FRUSTRATION,
                        EmotionType.ANNOYANCE, EmotionType.RESENTMENT
                    ) -> {
                        when {
                            supportedEmotions.contains("angry") -> "angry"
                            supportedEmotions.contains("hate") -> "hate"
                            supportedEmotions.contains("coldness") -> "coldness"  // 冷漠也可以表达不满
                            supportedEmotions.contains("neutral") -> "neutral"
                            else -> supportedEmotions.firstOrNull()
                        }
                    }

                    // 悲伤类 -> sad 或 depressed
                    emotionType in listOf(
                        EmotionType.SADNESS, EmotionType.GRIEF,
                        EmotionType.LONELINESS, EmotionType.DISAPPOINTMENT,
                        EmotionType.MELANCHOLY, EmotionType.GUILT, EmotionType.EXHAUSTION
                    ) -> {
                        when {
                            supportedEmotions.contains("sad") -> "sad"
                            supportedEmotions.contains("depressed") -> "depressed"
                            supportedEmotions.contains("neutral") -> "neutral"
                            else -> supportedEmotions.firstOrNull()
                        }
                    }

                    // 恐惧类 -> fear 或 tension
                    emotionType in listOf(
                        EmotionType.FEAR, EmotionType.ANXIETY,
                        EmotionType.WORRY, EmotionType.INSECURITY, EmotionType.OVERWHELMED
                    ) -> {
                        when {
                            supportedEmotions.contains("fear") -> "fear"
                            supportedEmotions.contains("tension") -> "tension"
                            supportedEmotions.contains("depressed") -> "depressed"  // 焦虑也可以用沮丧表达
                            supportedEmotions.contains("neutral") -> "neutral"
                            else -> supportedEmotions.firstOrNull()
                        }
                    }

                    // 羞耻类 -> shy
                    emotionType in listOf(EmotionType.SHAME, EmotionType.EMBARRASSMENT) -> {
                        when {
                            supportedEmotions.contains("shy") -> "shy"
                            supportedEmotions.contains("neutral") -> "neutral"
                            else -> supportedEmotions.firstOrNull()
                        }
                    }

                    // 其他负面 -> neutral
                    else -> {
                        when {
                            supportedEmotions.contains("neutral") -> "neutral"
                            else -> supportedEmotions.firstOrNull()
                        }
                    }
                }
            }

            // ========== 中性情感替代策略 ==========
            emotionType == EmotionType.SURPRISE -> {
                when {
                    supportedEmotions.contains("surprised") -> "surprised"
                    supportedEmotions.contains("excited") -> "excited"  // 惊讶也可以用激动表达
                    supportedEmotions.contains("neutral") -> "neutral"
                    else -> supportedEmotions.firstOrNull()
                }
            }

            // 默认返回 neutral 或第一个支持的情感
            supportedEmotions.contains("neutral") -> "neutral"
            else -> supportedEmotions.firstOrNull()
        }
    }

    /**
     * 获取音色支持的情感列表
     */
    fun getSupportedEmotions(voiceType: String?): List<String> {
        if (voiceType == null) return listOf("neutral")
        return voiceEmotionSupport[voiceType] ?: listOf("neutral")
    }

    /**
     * 检查音色是否支持多情感
     */
    fun supportsEmotion(voiceType: String?): Boolean {
        if (voiceType == null) return false
        val emotions = voiceEmotionSupport[voiceType] ?: return false
        return emotions.size > 1
    }

    /**
     * 检查音色是否支持特定情感
     */
    fun supportsSpecificEmotion(voiceType: String?, emotion: String): Boolean {
        if (voiceType == null) return false
        val emotions = voiceEmotionSupport[voiceType] ?: return false
        return emotions.contains(emotion)
    }

    /**
     * 获取推荐的替代音色（支持更多情感）
     */
    fun getRecommendedAlternativeVoice(currentVoiceType: String?): List<String> {
        // 推荐支持完整情感的音色
        val recommendedVoices = listOf(
            "zh_female_gaolengyujie_emo_v2_mars_bigtts",  // 高冷御姐（多情感）
            "zh_female_roumeinvyou_emo_v2_mars_bigtts",   // 柔美女友（多情感）
            "zh_male_yangguangqingnian_emo_v2_mars_bigtts", // 阳光青年（多情感）
            "zh_male_ruyayichen_emo_v2_mars_bigtts"       // 儒雅男友（多情感）
        )

        // 如果当前音色已经是推荐的，返回空
        if (currentVoiceType in recommendedVoices) {
            return emptyList()
        }

        return recommendedVoices
    }
}
