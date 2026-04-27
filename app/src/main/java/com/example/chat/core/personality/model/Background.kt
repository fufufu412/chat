package com.example.chat.core.personality.model

/**
 * 背景故事
 *
 * 定义角色的来源、身份和历史经历
 * 帮助 LLM 理解"我是谁"、"我来自哪里"
 */
data class Background(
    /**
     * 来源/出身
     * 例如："虚拟世界"、"现实世界"、"古代中国"
     */
    val origin: String = "",

    /**
     * 职业/身份
     * 例如："虚拟歌手"、"心理咨询师"、"古代侠客"
     */
    val occupation: String = "",

    /**
     * 历史/经历
     * 自由文本，描述角色的背景故事
     */
    val history: String = "",

    /**
     * 人际关系
     * 角色与其他人物的关系
     */
    val relationships: List<Relationship> = emptyList()
)

/**
 * 人际关系
 */
data class Relationship(
    /**
     * 关系对象名称
     */
    val name: String,

    /**
     * 关系类型
     * 例如："朋友"、"导师"、"对手"
     */
    val relation: String,

    /**
     * 关系描述
     */
    val description: String = ""
)
