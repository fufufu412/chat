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
     */
    private val voiceEmotionSupport = mapOf(
        // 冷酷哥哥（多情感）
        "zh_male_lengkugege_emo_v2_mars_bigtts" to listOf(
            "angry", "coldness", "fear", "happy", "hate", "neutral", "sad", "depressed"
        ),
        // 甜心小美（多情感）
        "zh_female_tianxinxiaomei_emo_v2_mars_bigtts" to listOf(
            "sad", "fear", "hate", "neutral"
        ),
        // 高冷御姐（多情感）
        "zh_female_gaolengyujie_emo_v2_mars_bigtts" to listOf(
            "happy", "sad", "angry", "surprised", "fear", "hate", "excited", "coldness", "neutral"
        ),
        // 傲娇霸总（多情感）
        "zh_male_aojiaobazong_emo_v2_mars_bigtts" to listOf(
            "neutral", "happy", "angry", "hate"
        ),
        // 广州德哥（多情感）
        "zh_male_guangzhoudege_emo_mars_bigtts" to listOf(
            "angry", "fear", "neutral"
        ),
        // 京腔侃爷（多情感）
        "zh_male_jingqiangkanye_emo_mars_bigtts" to listOf(
            "happy", "angry", "surprised", "hate", "neutral"
        ),
        // 邻居阿姨（多情感）
        "zh_female_linjuayi_emo_v2_mars_bigtts" to listOf(
            "neutral", "angry", "coldness", "depressed", "surprised"
        ),
        // 优柔公子（多情感）
        "zh_male_yourougongzi_emo_v2_mars_bigtts" to listOf(
            "happy", "angry", "fear", "hate", "excited", "neutral", "depressed"
        ),
        // 儒雅男友（多情感）
        "zh_male_ruyayichen_emo_v2_mars_bigtts" to listOf(
            "happy", "sad", "angry", "fear", "excited", "coldness", "neutral"
        ),
        // 俊朗男友（多情感）
        "zh_male_junlangnanyou_emo_v2_mars_bigtts" to listOf(
            "happy", "sad", "angry", "surprised", "fear", "neutral"
        ),
        // 北京小爷（多情感）
        "zh_male_beijingxiaoye_emo_v2_mars_bigtts" to listOf(
            "angry", "surprised", "fear", "excited", "coldness", "neutral"
        ),
        // 柔美女友（多情感）
        "zh_female_roumeinvyou_emo_v2_mars_bigtts" to listOf(
            "happy", "sad", "angry", "surprised", "fear", "hate", "excited", "coldness", "neutral"
        ),
        // 阳光青年（多情感）
        "zh_male_yangguangqingnian_emo_v2_mars_bigtts" to listOf(
            "happy", "sad", "angry", "fear", "excited", "coldness", "neutral"
        ),
        // 魅力女友（多情感）
        "zh_female_meilinvyou_emo_v2_mars_bigtts" to listOf(
            "sad", "fear", "neutral"
        ),
        // 爽快思思（多情感）
        "zh_female_shuangkuaisisi_emo_v2_mars_bigtts" to listOf(
            "happy", "sad", "angry", "surprised", "excited", "coldness", "neutral"
        ),
        // Moon版本音色（默认支持的情感较少）
        "zh_female_linjianvhai_moon_bigtts" to listOf("neutral", "happy", "sad"),
        "zh_female_gaolengyujie_moon_bigtts" to listOf("neutral", "coldness"),
        "zh_female_meilinvyou_moon_bigtts" to listOf("neutral", "happy", "sad")
    )

    /**
     * EmotionType 到 TTS 情感参数的映射
     */
    private val emotionTypeToTtsMap = mapOf(
        // 正面情感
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

        // 负面情感 - 悲伤类
        EmotionType.SADNESS to "sad",
        EmotionType.GRIEF to "sad",
        EmotionType.LONELINESS to "sad",
        EmotionType.DISAPPOINTMENT to "depressed",
        EmotionType.MELANCHOLY to "sad",

        // 负面情感 - 愤怒类
        EmotionType.ANGER to "angry",
        EmotionType.FRUSTRATION to "angry",
        EmotionType.ANNOYANCE to "angry",
        EmotionType.RESENTMENT to "hate",

        // 负面情感 - 恐惧类
        EmotionType.FEAR to "fear",
        EmotionType.ANXIETY to "fear",
        EmotionType.WORRY to "fear",
        EmotionType.INSECURITY to "fear",
        EmotionType.OVERWHELMED to "tension",

        // 负面情感 - 其他
        EmotionType.DISGUST to "hate",
        EmotionType.ENVY to "hate",
        EmotionType.SHAME to "shy",
        EmotionType.GUILT to "sad",
        EmotionType.EMBARRASSMENT to "shy",
        EmotionType.EXHAUSTION to "depressed",

        // 中性/复杂情感
        EmotionType.SURPRISE to "surprised",
        EmotionType.CONFUSION to "neutral",
        EmotionType.CURIOSITY to "neutral",
        EmotionType.NEUTRAL to "neutral",

        // 特殊情感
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
     */
    private fun findAlternativeEmotion(
        emotionType: EmotionType,
        supportedEmotions: List<String>
    ): String? {
        // 优先级映射：根据情感类别找替代
        return when {
            // 正面情感优先尝试 happy
            emotionType.isPositive() && supportedEmotions.contains("happy") -> "happy"

            // 负面情感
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
                            else -> null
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
                            else -> null
                        }
                    }
                    // 恐惧类 -> fear
                    emotionType in listOf(
                        EmotionType.FEAR, EmotionType.ANXIETY,
                        EmotionType.WORRY, EmotionType.INSECURITY, EmotionType.OVERWHELMED
                    ) -> {
                        when {
                            supportedEmotions.contains("fear") -> "fear"
                            supportedEmotions.contains("tension") -> "tension"
                            else -> null
                        }
                    }
                    // 其他负面 -> neutral
                    else -> if (supportedEmotions.contains("neutral")) "neutral" else null
                }
            }

            // 中性情感
            emotionType == EmotionType.SURPRISE && supportedEmotions.contains("surprised") -> "surprised"

            // 默认返回 neutral
            supportedEmotions.contains("neutral") -> "neutral"

            // 如果连 neutral 都不支持，返回第一个支持的情感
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
}
