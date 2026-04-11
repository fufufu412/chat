package com.example.chat.core.memory

import android.util.Log
import com.example.chat.infra.storage.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import javax.inject.Inject
import javax.inject.Singleton

/**
 * 记忆碎片 - 检索结果
 */
data class MemoryFragment(
    val content: String,           // 格式化后的记忆内容
    val sourceType: SourceType,   // 记忆来源类型
    val relevanceScore: Float,    // 相关性得分
    val metadata: Map<String, Any> = emptyMap()
)

enum class SourceType {
    SLIDING_WINDOW,  // 短期记忆（滑动窗口）
    KG_ENTITY,       // 知识图谱实体
    KG_RELATION,     // 知识图谱关系
    KG_FACT,         // 知识图谱事实
    KG_EVENT,        // 知识图谱事件
    SUMMARY          // 对话摘要
}

/**
 * 增强上下文
 */
data class EnhancedContext(
    val baseMessages: List<Message>,           // 原始消息
    val memoryFragments: List<MemoryFragment>, // 检索到的记忆碎片
    val summary: String,                       // 对话摘要
    val entityCount: Int,                      // 知识图谱实体数
    val relationCount: Int                     // 知识图谱关系数
) {
    fun getFormattedMemory(): String {
        if (memoryFragments.isEmpty()) return ""
        return buildString {
            appendLine("[相关记忆]")
            memoryFragments.forEach { fragment ->
                appendLine("- ${fragment.content}")
            }
            appendLine()
        }
    }
}

/**
 * 知识图谱记忆管理器
 * 整合短期滑动窗口记忆和长期知识图谱
 */
@Singleton
class KnowledgeGraphMemory @Inject constructor(
    private val slidingWindowMemory: SlidingWindowMemory,
    private val extractor: KnowledgeGraphExtractor,
    private val entityDao: KnowledgeEntityDao,
    private val relationDao: KnowledgeRelationDao,
    private val factDao: KnowledgeFactDao,
    private val eventDao: KnowledgeEventDao
) {
    companion object {
        private const val TAG = "KnowledgeGraphMemory"
        private const val MAX_RETRIEVAL_RESULTS = 10
        private const val MEMORY_FRAGMENT_MAX_LENGTH = 200
    }

    /**
     * 添加消息到记忆系统
     * 1. 添加到短期记忆（滑动窗口）
     * 2. 触发知识图谱抽取（定期）
     */
    suspend fun remember(sessionId: String, message: Message) {
        withContext(Dispatchers.IO) {
            // 1. 添加到滑动窗口
            slidingWindowMemory.remember(message)

            // 2. 检查是否需要触发知识图谱抽取
            val stats = extractor.getSessionStats(sessionId)
            val totalItems = stats.entityCount + stats.relationCount + stats.factCount + stats.eventCount

            // 每隔一段时间或积累一定消息后触发抽取
            if (totalItems < 5) {
                // 初始阶段，更频繁地抽取
                extractor.extractFromMessages(sessionId, slidingWindowMemory.getRecentMessages(sessionId, 20))
            }
        }
    }

    /**
     * 检索相关记忆
     * 1. 从滑动窗口检索
     * 2. 从知识图谱检索相关实体和关系
     * 3. 检索相关事实
     * 4. 排序并返回
     */
    suspend fun retrieve(sessionId: String, query: String, limit: Int = MAX_RETRIEVAL_RESULTS): List<MemoryFragment> {
        return withContext(Dispatchers.IO) {
            val fragments = mutableListOf<MemoryFragment>()

            // 1. 滑动窗口检索（基于关键词）
            val swResults = slidingWindowMemory.recall(query, limit)
            fragments.addAll(swResults.map { msg ->
                MemoryFragment(
                    content = msg.content.take(MEMORY_FRAGMENT_MAX_LENGTH),
                    sourceType = SourceType.SLIDING_WINDOW,
                    relevanceScore = if (msg.content.contains(query, ignoreCase = true)) 0.9f else 0.5f,
                    metadata = mapOf("timestamp" to msg.timestamp, "sender" to msg.sender.name)
                )
            })

            // 2. 知识图谱实体检索
            val entities = entityDao.searchEntities(sessionId, query)
            fragments.addAll(entities.take(limit).map { entity ->
                MemoryFragment(
                    content = "[${entity.type.name}] ${entity.name}: ${entity.summary}",
                    sourceType = SourceType.KG_ENTITY,
                    relevanceScore = entity.importance,
                    metadata = mapOf("entityId" to entity.id, "type" to entity.type.name)
                )
            })

            // 3. 知识图谱事实检索
            val facts = factDao.searchFacts(sessionId, query)
            fragments.addAll(facts.take(limit).map { fact ->
                MemoryFragment(
                    content = "事实: ${fact.content}",
                    sourceType = SourceType.KG_FACT,
                    relevanceScore = 0.7f,
                    metadata = mapOf("factId" to fact.id, "category" to fact.category.name)
                )
            })

            // 4. 获取相关实体的关系
            entities.firstOrNull()?.let { topEntity ->
                val relations = relationDao.getAllRelationsForEntity(topEntity.id)
                val relatedEntities = entities.filter { it.id != topEntity.id }

                // 构建关系描述
                relations.take(limit).forEach { relation ->
                    val otherEntity = relatedEntities.find {
                        it.id == relation.sourceEntityId || it.id == relation.targetEntityId
                    }
                    if (otherEntity != null) {
                        fragments.add(MemoryFragment(
                            content = "${topEntity.name} ${relation.relationType.name.lowercase()} ${otherEntity.name}",
                            sourceType = SourceType.KG_RELATION,
                            relevanceScore = relation.confidence,
                            metadata = mapOf("relationId" to relation.id)
                        ))
                    }
                }
            }

            // 5. 按相关性排序并返回
            fragments
                .sortedByDescending { it.relevanceScore }
                .take(limit)
        }
    }

    /**
     * 获取增强上下文
     * 将知识图谱中的相关信息注入到prompt中
     */
    suspend fun getEnhancedContext(sessionId: String, baseMessages: List<Message>): EnhancedContext {
        return withContext(Dispatchers.IO) {
            // 获取对话摘要
            val summary = generateSummary(baseMessages)

            // 提取关键实体
            val topEntities = entityDao.getTopEntities(sessionId, 5)
            val entityDescriptions = topEntities.joinToString("; ") { "${it.name}(${it.type.name})" }

            // 获取最近的记忆碎片
            val lastMessage = baseMessages.lastOrNull()
            val memoryFragments = if (lastMessage != null) {
                retrieve(sessionId, lastMessage.content, 5)
            } else {
                emptyList()
            }

            // 获取统计信息
            val stats = extractor.getSessionStats(sessionId)

            // 构建增强上下文
            EnhancedContext(
                baseMessages = baseMessages,
                memoryFragments = memoryFragments,
                summary = summary,
                entityCount = stats.entityCount,
                relationCount = stats.relationCount
            )
        }
    }

    /**
     * 生成对话摘要
     */
    private fun generateSummary(messages: List<Message>, topEntities: List<KnowledgeEntity> = emptyList()): String {
        if (messages.isEmpty()) return ""

        val userMessages = messages.filter { it.sender == Sender.USER }

        return buildString {
            appendLine("=== 对话摘要 ===")
            appendLine("总消息数: ${messages.size}")
            appendLine("用户消息数: ${userMessages.size}")
            if (userMessages.isNotEmpty()) {
                appendLine("最近用户消息: ${userMessages.last().content.take(50)}...")
            }
            if (topEntities.isNotEmpty()) {
                appendLine("关键实体: ${topEntities.joinToString(", ") { it.name }}")
            }
        }
    }

    /**
     * 获取相关实体列表
     */
    suspend fun getRelatedEntities(sessionId: String, entityId: String, limit: Int = 5): List<KnowledgeEntity> {
        return withContext(Dispatchers.IO) {
            val relations = relationDao.getAllRelationsForEntity(entityId)
            val relatedIds = relations.flatMap { listOf(it.sourceEntityId, it.targetEntityId) }
                .filter { it != entityId }
                .distinct()
                .take(limit)

            relatedIds.mapNotNull { entityDao.getEntityById(it) }
        }
    }

    /**
     * 获取实体的完整上下文
     */
    suspend fun getEntityContext(sessionId: String, entityId: String): EntityContext {
        return withContext(Dispatchers.IO) {
            val entity = entityDao.getEntityById(entityId)
            if (entity == null) {
                return@withContext EntityContext(null, emptyList(), emptyList(), emptyList())
            }

            val outgoing = relationDao.getOutgoingRelations(entityId)
            val incoming = relationDao.getIncomingRelations(entityId)
            val facts = factDao.getFactsBySubject(entityId)

            EntityContext(
                entity = entity,
                outgoingRelations = outgoing,
                incomingRelations = incoming,
                relatedFacts = facts
            )
        }
    }

    /**
     * 更新实体重要性
     */
    suspend fun updateEntityImportance(entityId: String, importance: Float) {
        withContext(Dispatchers.IO) {
            entityDao.updateImportance(entityId, importance.coerceIn(0f, 1f))
        }
    }

    /**
     * 增加实体提及次数
     */
    suspend fun incrementEntityMention(entityId: String) {
        withContext(Dispatchers.IO) {
            entityDao.incrementMentionCount(entityId)
        }
    }

    /**
     * 清除会话记忆
     */
    suspend fun forget(sessionId: String) {
        withContext(Dispatchers.IO) {
            slidingWindowMemory.forget(sessionId)
            extractor.clearSession(sessionId)
        }
    }

    /**
     * 实体上下文数据类
     */
    data class EntityContext(
        val entity: KnowledgeEntity?,
        val outgoingRelations: List<KnowledgeRelation>,
        val incomingRelations: List<KnowledgeRelation>,
        val relatedFacts: List<KnowledgeFact>
    )
}
