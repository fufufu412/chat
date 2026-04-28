package com.example.chat.core.emotion.sticker

import com.example.chat.core.emotion.model.EmotionType
import com.example.chat.core.emotion.model.EmotionVector

/**
 * 表情包情感映射
 * 将表情包的 name 映射到情感向量
 */
object StickerEmotionMapping {

    /**
     * 表情包情感向量映射表
     * key: 表情包名称（与 emojis.json 中的 name 一致）
     * value: 情感向量
     */
    val stickerEmotionMap: Map<String, EmotionVector> = mapOf(
        "委屈伤心到哭的表情" to EmotionVector(
            emotions = mapOf(
                EmotionType.SADNESS to 0.9f,
                EmotionType.JOY to 0.1f,
                EmotionType.FEAR to 0.2f,
                EmotionType.LONELINESS to 0.3f
            )
        ),
        "欢乐的给你比许多爱心的表情" to EmotionVector(
            emotions = mapOf(
                EmotionType.JOY to 0.9f,
                EmotionType.LOVE to 0.95f,
                EmotionType.AFFECTION to 0.9f,
                EmotionType.SADNESS to 0.0f
            )
        ),
        "无所事事发着呆咬手指头的表情" to EmotionVector(
            emotions = mapOf(
                EmotionType.NEUTRAL to 0.7f,
                EmotionType.FEAR to 0.3f,
                EmotionType.DISGUST to 0.1f,
                EmotionType.CURIOSITY to 0.2f
            )
        ),
        "惊讶的连扣问号和感叹号的表情" to EmotionVector(
            emotions = mapOf(
                EmotionType.SURPRISE to 0.9f,
                EmotionType.FEAR to 0.3f,
                EmotionType.JOY to 0.1f,
                EmotionType.CURIOSITY to 0.4f
            )
        ),
        "生病难受躺在床上脸颊发烧烧到红彤彤的表情" to EmotionVector(
            emotions = mapOf(
                EmotionType.SADNESS to 0.8f,
                EmotionType.FEAR to 0.4f,
                EmotionType.DISGUST to 0.2f,
                EmotionType.EXHAUSTION to 0.5f
            )
        ),
        "生无可恋的坐在电脑前工作的表情" to EmotionVector(
            emotions = mapOf(
                EmotionType.DISGUST to 0.7f,
                EmotionType.SADNESS to 0.5f,
                EmotionType.NEUTRAL to 0.3f,
                EmotionType.EXHAUSTION to 0.6f
            )
        )
    )

    /**
     * 表情包名称到文件名的映射
     * key: 表情包名称（与 emojis.json 中的 name 一致）
     * value: 文件名（与 assets/emoji/ 下的文件名一致）
     */
    val stickerFileNameMap: Map<String, String> = mapOf(
        "委屈伤心到哭的表情" to "sad.gif",
        "欢乐的给你比许多爱心的表情" to "happy.gif",
        "无所事事发着呆咬手指头的表情" to "nothing.gif",
        "惊讶的连扣问号和感叹号的表情" to "sup.gif",
        "生病难受躺在床上脸颊发烧烧到红彤彤的表情" to "sick.gif",
        "生无可恋的坐在电脑前工作的表情" to "work.gif"
    )

    /**
     * 根据表情包名称获取文件名
     */
    fun getFileName(stickerName: String): String? = stickerFileNameMap[stickerName]

    /**
     * 获取所有表情包的名称列表
     */
    fun getAllStickerNames(): List<String> = stickerEmotionMap.keys.toList()
}