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
        Index(value = ["importance"]),
        Index(value = ["lastAccessAt"])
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
    @ColumnInfo(name = "lastAccessAt") val lastAccessAt: Long = System.currentTimeMillis(),  // V2: 最后访问时间，用于冷热分析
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
    @ColumnInfo(name = "isEnabled") val isEnabled: Boolean = true,  // 是否启用知识图谱
    @ColumnInfo(name = "sharedEntityCount") val sharedEntityCount: Int = 0  // V2: 共享实体数量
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

// ========== V2 新增数据模型 ==========

/**
 * V2: 实体别名表
 * 用于存储实体的同义词/别名，支持跨语言检索
 */
@Entity(
    tableName = "kg_entity_aliases",
    indices = [
        Index(value = ["entityId"]),
        Index(value = ["alias"]),
        Index(value = ["language"])
    ]
)
data class EntityAlias(
    @PrimaryKey val id: String,
    @ColumnInfo(name = "entityId") val entityId: String,  // 关联的实体ID
    @ColumnInfo(name = "alias") val alias: String,  // 别名
    @ColumnInfo(name = "language") val language: String = "zh-CN",  // 语言
    @ColumnInfo(name = "createdAt") val createdAt: Long = System.currentTimeMillis()
)

/**
 * V2: 实体标签表
 * 用于对实体进行分类和标记
 */
@Entity(
    tableName = "kg_entity_tags",
    indices = [
        Index(value = ["entityId"]),
        Index(value = ["tag"]),
        Index(value = ["tagCategory"])
    ]
)
data class EntityTag(
    @PrimaryKey val id: String,
    @ColumnInfo(name = "entityId") val entityId: String,  // 关联的实体ID
    @ColumnInfo(name = "tag") val tag: String,  // 标签
    @ColumnInfo(name = "tagCategory") val tagCategory: TagCategory = TagCategory.AUTO,  // 标签分类
    @ColumnInfo(name = "createdAt") val createdAt: Long = System.currentTimeMillis()
)

/**
 * V2: 标签分类
 */
enum class TagCategory {
    SYSTEM,  // 系统标签（如实体类型）
    USER,    // 用户手动添加
    AUTO     // 自动生成（基于内容分析）
}

/**
 * V2: 记忆聚类类型
 */
enum class ClusterType {
    TOPIC,     // 主题聚类
    PERSON,    // 人物聚类
    TIME,      // 时间聚类
    EVENT      // 事件聚类
}

/**
 * V2: 记忆聚类表
 * 用于层级化组织记忆，将相关的实体和事实归类到同一聚类
 */
@Entity(
    tableName = "kg_memory_clusters",
    indices = [
        Index(value = ["sessionId"]),
        Index(value = ["clusterType"]),
        Index(value = ["importance"])
    ]
)
data class MemoryCluster(
    @PrimaryKey val id: String,
    @ColumnInfo(name = "sessionId") val sessionId: String,  // 会话ID
    @ColumnInfo(name = "name") val name: String,  // 聚类名称
    @ColumnInfo(name = "description") val description: String = "",  // 聚类描述
    @ColumnInfo(name = "clusterType") val clusterType: ClusterType,  // 聚类类型
    @ColumnInfo(name = "keywords") val keywords: String = "",  // 关键词列表（JSON格式）
    @ColumnInfo(name = "importance") val importance: Float = 0.5f,  // 聚类重要性
    @ColumnInfo(name = "entityCount") val entityCount: Int = 0,  // 包含的实体数量
    @ColumnInfo(name = "factCount") val factCount: Int = 0,  // 包含的事实数量
    @ColumnInfo(name = "lastAccessedAt") val lastAccessedAt: Long = System.currentTimeMillis(),  // 最后访问时间
    @ColumnInfo(name = "createdAt") val createdAt: Long = System.currentTimeMillis()
)

/**
 * V2: 记忆策略表
 * 控制智能遗忘机制的各项参数
 */
@Entity(tableName = "kg_memory_policy")
data class MemoryPolicy(
    @PrimaryKey val sessionId: String,
    @ColumnInfo(name = "decayFactor") val decayFactor: Float = 0.95f,  // 重要性衰减因子
    @ColumnInfo(name = "minImportance") val minImportance: Float = 0.3f,  // 最低重要性阈值
    @ColumnInfo(name = "retentionDays") val retentionDays: Int = 90,  // 保留天数
    @ColumnInfo(name = "autoForgetEnabled") val autoForgetEnabled: Boolean = true,  // 是否启用自动遗忘
    @ColumnInfo(name = "lastForgetRunAt") val lastForgetRunAt: Long = 0,  // 上次遗忘运行时间
    @ColumnInfo(name = "forgottenEntityCount") val forgottenEntityCount: Int = 0,  // 已遗忘实体数
    @ColumnInfo(name = "forgottenFactCount") val forgottenFactCount: Int = 0,  // 已遗忘事实数
    @ColumnInfo(name = "createdAt") val createdAt: Long = System.currentTimeMillis(),
    @ColumnInfo(name = "updatedAt") val updatedAt: Long = System.currentTimeMillis()
)

/**
 * V2: 共享类型
 */
enum class ShareType {
    FULL,       // 完全共享（复制所有数据）
    LINKED,     // 链接共享（只引用ID）
    REFERENCED  // 参考共享（只共享摘要）
}

/**
 * V2: 跨会话共享记忆表
 * 支持将重要记忆共享给其他会话
 */
@Entity(
    tableName = "kg_shared_memories",
    indices = [
        Index(value = ["entityId"]),
        Index(value = ["originalSessionId"]),
        Index(value = ["shareType"])
    ]
)
data class SharedMemory(
    @PrimaryKey val id: String,
    @ColumnInfo(name = "entityId") val entityId: String,  // 共享的实体ID
    @ColumnInfo(name = "originalSessionId") val originalSessionId: String,  // 来源会话
    @ColumnInfo(name = "sharedWithSessions") val sharedWithSessions: String = "",  // 共享到的会话列表（JSON）
    @ColumnInfo(name = "shareType") val shareType: ShareType = ShareType.LINKED,  // 共享类型
    @ColumnInfo(name = "importance") val importance: Float = 0.8f,  // 共享时的重要性
    @ColumnInfo(name = "createdAt") val createdAt: Long = System.currentTimeMillis()
)

/**
 * V2: 实体-聚类关联表
 * 建立实体与聚类的多对多关系
 */
@Entity(
    tableName = "kg_entity_cluster_refs",
    indices = [
        Index(value = ["entityId"]),
        Index(value = ["clusterId"])
    ],
    primaryKeys = ["entityId", "clusterId"]
)
data class EntityClusterRef(
    @ColumnInfo(name = "entityId") val entityId: String,
    @ColumnInfo(name = "clusterId") val clusterId: String,
    @ColumnInfo(name = "relevanceScore") val relevanceScore: Float = 0.5f,  // 关联相关性
    @ColumnInfo(name = "createdAt") val createdAt: Long = System.currentTimeMillis()
)

/**
 * V2: 事实-聚类关联表
 * 建立事实与聚类的多对多关系
 */
@Entity(
    tableName = "kg_fact_cluster_refs",
    indices = [
        Index(value = ["factId"]),
        Index(value = ["clusterId"])
    ],
    primaryKeys = ["factId", "clusterId"]
)
data class FactClusterRef(
    @ColumnInfo(name = "factId") val factId: String,
    @ColumnInfo(name = "clusterId") val clusterId: String,
    @ColumnInfo(name = "relevanceScore") val relevanceScore: Float = 0.5f,
    @ColumnInfo(name = "createdAt") val createdAt: Long = System.currentTimeMillis()
)
