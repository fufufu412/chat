package com.example.chat.core.personality.model

/**
 * 兴趣爱好
 *
 * 定义角色的兴趣领域和热情程度
 * 让角色在相关话题上有更多见解
 */
data class Interest(
    /**
     * 兴趣类别
     * 例如："音乐"、"游戏"、"阅读"、"运动"
     */
    val category: String,

    /**
     * 具体项目
     * 例如：["唱歌", "作曲", "吉他"]
     */
    val items: List<String>,

    /**
     * 热情程度 (0-1)
     * 0 = 一般喜欢，1 = 非常热爱
     */
    val enthusiasm: Float = 0.5f
)
