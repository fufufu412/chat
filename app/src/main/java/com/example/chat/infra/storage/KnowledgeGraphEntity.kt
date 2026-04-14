package com.example.chat.infra.storage

import androidx.room.*

/**
 * 知识图谱实体类型
 */
enum class EntityType {
    PERSON,        // 人物
    OBJECT,       // 物体/物品
    LOCATION,     // 地点
    EVENT,        // 事件
    CONCEPT,      // 概念
    TOPIC,        // 话题
    EMOTION,      // 情感状态
    PREFERENCE,   // 偏好/习惯
    FACT          // 事实信息
}

/**
 * 知识图谱关系类型
 */
enum class RelationType {
    KNOWS,            // 认识
    LIKES,            // 喜欢
    DISLIKES,         // 不喜欢
    HAS,              // 拥有
    PART_OF,          // 是...的一部分
    RELATED_TO,       // 与...相关
    CAUSED_BY,        // 由...引起
    BEFORE,           // 在...之前
    AFTER,            // 在...之后
    MEANS,            // 意思是
    SAYS,             // 说
    FEELS,            // 感觉
    WANTS,            // 想要
    MENTIONED_IN,     // 在...中提及
    WORKS_AT,         // 在...工作
    LIVED_IN,         // 居住在
    IS_A,             // 是一个
    CALLED,           // 叫做
    AT,               // 在（时间/地点）
}

/**
 * 知识实体节点
 * 代表对话中的重要概念、人物、地点等
 */
@Entity(
    tableName = "kg_entities",
    indices = [
        Index(value = ["sessionId"]),
        Index(value = ["name"]),
        Index(value = ["type"]),
        Index(value = ["importance"])
    ]
)
data class KnowledgeEntity(
    @PrimaryKey val id: String,
    @ColumnInfo(name = "sessionId") val sessionId: String,
    @ColumnInfo(name = "name") val name: String,
    @ColumnInfo(name = "type") val type: EntityType,
    @ColumnInfo(name = "summary") val summary: String,  // LLM生成的实体摘要
    @ColumnInfo(name = "importance") val importance: Float = 0.5f,  // 重要程度 0-1
    @ColumnInfo(name = "mentionCount") val mentionCount: Int = 1,  // 被提及次数
    @ColumnInfo(name = "firstMentionedAt") val firstMentionedAt: Long,  // 首次提及时间
    @ColumnInfo(name = "lastMentionedAt") val lastMentionedAt: Long,  // 最近提及时间
    @ColumnInfo(name = "createdAt") val createdAt: Long = System.currentTimeMillis()
)

/**
 * 实体关系边
 */
@Entity(
    tableName = "kg_relations",
    foreignKeys = [
        ForeignKey(
            entity = KnowledgeEntity::class,
            parentColumns = ["id"],
            childColumns = ["sourceEntityId"],
            onDelete = ForeignKey.CASCADE
        ),
        ForeignKey(
            entity = KnowledgeEntity::class,
            parentColumns = ["id"],
            childColumns = ["targetEntityId"],
            onDelete = ForeignKey.CASCADE
        )
    ],
    indices = [
        Index(value = ["sourceEntityId"]),
        Index(value = ["targetEntityId"]),
        Index(value = ["sessionId"]),
        Index(value = ["relationType"])
    ]
)
data class KnowledgeRelation(
    @PrimaryKey val id: String,
    @ColumnInfo(name = "sessionId") val sessionId: String,
    @ColumnInfo(name = "sourceEntityId") val sourceEntityId: String,  // 源实体
    @ColumnInfo(name = "targetEntityId") val targetEntityId: String,  // 目标实体
    @ColumnInfo(name = "relationType") val relationType: RelationType,  // 关系类型
    @ColumnInfo(name = "description") val description: String,  // 关系描述
    @ColumnInfo(name = "confidence") val confidence: Float = 0.5f,  // 置信度
    @ColumnInfo(name = "evidenceMessageId") val evidenceMessageId: String?,  // 来源消息ID
    @ColumnInfo(name = "createdAt") val createdAt: Long = System.currentTimeMillis()
)

/**
 * 从对话中提取的重要事件
 */
@Entity(
    tableName = "kg_events",
    indices = [
        Index(value = ["sessionId"]),
        Index(value = ["eventType"]),
        Index(value = ["importance"])
    ]
)
data class KnowledgeEvent(
    @PrimaryKey val id: String,
    @ColumnInfo(name = "sessionId") val sessionId: String,
    @ColumnInfo(name = "eventType") val eventType: String,  // 事件类型
    @ColumnInfo(name = "description") val description: String,  // 事件描述
    @ColumnInfo(name = "participantIds") val participantIds: String,  // 参与实体ID列表 (JSON)
    @ColumnInfo(name = "happenedAt") val happenedAt: Long?,  // 发生时间
    @ColumnInfo(name = "mentionedAt") val mentionedAt: Long,  // 在对话中被提及的时间
    @ColumnInfo(name = "importance") val importance: Float = 0.5f
)

/**
 * 从对话中提取的事实碎片
 */
enum class FactCategory {
    PERSONAL_INFO,    // 个人信息
    PREFERENCE,        // 偏好
    BEHAVIOR,          // 行为模式
    RELATIONSHIP,      // 关系
    FACTUAL,           // 客观事实
    OPINION,           // 观点
    GOAL               // 目标/计划
}

@Entity(
    tableName = "kg_facts",
    indices = [
        Index(value = ["sessionId"]),
        Index(value = ["subjectEntityId"]),
        Index(value = ["category"]),
        Index(value = ["createdAt"]),
        Index(value = ["contentHash"])  // 哈希索引用于精确去重
    ]
)
data class KnowledgeFact(
    @PrimaryKey val id: String,
    @ColumnInfo(name = "sessionId") val sessionId: String,
    @ColumnInfo(name = "content") val content: String,  // 事实内容
    @ColumnInfo(name = "contentHash") val contentHash: String = "",  // 内容哈希用于精确去重
    @ColumnInfo(name = "subjectEntityId") val subjectEntityId: String?,  // 主语实体
    @ColumnInfo(name = "sourceMessageId") val sourceMessageId: String?,  // 来源消息
    @ColumnInfo(name = "category") val category: FactCategory,  // 分类
    @ColumnInfo(name = "verified") val verified: Boolean = false,  // 是否验证
    @ColumnInfo(name = "createdAt") val createdAt: Long = System.currentTimeMillis()
)

/**
 * 对话会话的知识图谱元数据
 * 用于跟踪每个会话的知识图谱构建状态
 */
@Entity(tableName = "kg_session_meta")
data class KgSessionMeta(
    @PrimaryKey val sessionId: String,
    @ColumnInfo(name = "lastExtractedAt") val lastExtractedAt: Long = 0,  // 最后抽取时间
    @ColumnInfo(name = "entityCount") val entityCount: Int = 0,  // 实体数量
    @ColumnInfo(name = "relationCount") val relationCount: Int = 0,  // 关系数量
    @ColumnInfo(name = "lastMessageId") val lastMessageId: String? = null,  // 最后处理的消息ID
    @ColumnInfo(name = "isEnabled") val isEnabled: Boolean = true  // 是否启用知识图谱
)

/**
 * 实体嵌入向量
 * 用于存储知识图谱实体的向量表示，支持语义检索
 */
@Entity(
    tableName = "kg_embeddings",
    indices = [
        Index(value = ["entityId"]),
        Index(value = ["sessionId"])
    ]
)
data class EntityEmbedding(
    @PrimaryKey val entityId: String,
    @ColumnInfo(name = "sessionId") val sessionId: String,
    @ColumnInfo(name = "textHash") val textHash: String,  // 用于检测文本变化
    @ColumnInfo(name = "vectorJson") val vectorJson: String,  // 向量序列化为JSON存储
    @ColumnInfo(name = "dimension") val dimension: Int,  // 向量维度
    @ColumnInfo(name = "modelName") val modelName: String = "doubao-embedding-vision-251215",  // 嵌入模型名称
    @ColumnInfo(name = "createdAt") val createdAt: Long = System.currentTimeMillis()
)

/**
 * 事实向量嵌入
 * 用于语义检索事实内容
 */
@Entity(tableName = "kg_fact_embeddings")
data class FactEmbedding(
    @PrimaryKey val factId: String,
    @ColumnInfo(name = "sessionId") val sessionId: String,
    @ColumnInfo(name = "textHash") val textHash: String,  // 用于检测文本变化
    @ColumnInfo(name = "vectorJson") val vectorJson: String,  // 向量序列化为JSON存储
    @ColumnInfo(name = "dimension") val dimension: Int,  // 向量维度
    @ColumnInfo(name = "modelName") val modelName: String = "doubao-embedding-vision-251215",  // 嵌入模型名称
    @ColumnInfo(name = "createdAt") val createdAt: Long = System.currentTimeMillis()
)
