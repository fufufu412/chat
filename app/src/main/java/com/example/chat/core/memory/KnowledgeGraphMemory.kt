package com.example.chat.core.memory

import android.util.Log
import com.example.chat.infra.storage.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import com.google.gson.Gson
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
    private val eventDao: KnowledgeEventDao,
    private val embeddingDao: EmbeddingDao,
    private val factEmbeddingDao: FactEmbeddingDao,
    private val embeddingService: EmbeddingService,
    private val secureStorage: SecureStorage,
    private val gson: Gson
) {
    companion object {
        private const val TAG = "KnowledgeGraphMemory"
        private const val MAX_RETRIEVAL_RESULTS = 10
        private const val MEMORY_FRAGMENT_MAX_LENGTH = 200
        private const val VECTOR_DIMENSION = 1024  // doubao-embedding-vision-251215 向量维度
        private const val WINDOW_NEARLY_FULL_THRESHOLD = 45  // 窗口即将溢出阈值
        private const val MEMORY_LONGTERM_BATCH_SIZE = 5  // 每次长期化提取的消息数
    }

    /**
     * 添加消息到记忆系统
     * 1. 添加到短期记忆（滑动窗口）
     * 2. 当窗口即将溢出时，提取最老的5条消息进行长期记忆化
     * 3. 触发知识图谱抽取
     * 4. 为新抽取的实体生成向量嵌入
     */
    suspend fun remember(
        sessionId: String,
        message: Message,
        recentMessages: List<Message> = emptyList(),
        userName: String = "用户",
        botName: String = "助手"
    ) {
        withContext(Dispatchers.IO) {
            // 1. 添加到滑动窗口
            slidingWindowMemory.remember(message)

            // 2. 检查窗口是否即将溢出，如果是则提取最老的5条进行长期记忆化
            if (slidingWindowMemory.isWindowNearlyFull(sessionId, WINDOW_NEARLY_FULL_THRESHOLD)) {
                Log.d(TAG, "Window nearly full, extracting oldest $MEMORY_LONGTERM_BATCH_SIZE messages for long-term memory")
                val oldestMessages = slidingWindowMemory.getOldestMessages(sessionId, MEMORY_LONGTERM_BATCH_SIZE)
                if (oldestMessages.isNotEmpty()) {
                    extractor.extractFromMessages(sessionId, oldestMessages, userName, botName)
                    // 为新抽取的实体和事实生成向量
                    generateEmbeddingsForSession(sessionId)
                    generateFactEmbeddingsForSession(sessionId)
                    Log.d(TAG, "Long-term memory extraction completed for ${oldestMessages.size} messages")
                }
            }

            // 3. 触发知识图谱抽取（extractFromMessages 内部会判断是否有新消息需要处理）
            val messagesToExtract = if (recentMessages.isNotEmpty()) recentMessages else slidingWindowMemory.getRecentMessages(sessionId, 20)
            extractor.extractFromMessages(sessionId, messagesToExtract, userName, botName)

            // 4. 为会话中没有向量的实体和事实生成向量嵌入
            generateEmbeddingsForSession(sessionId)
            generateFactEmbeddingsForSession(sessionId)
        }
    }

    /**
     * 为会话中的所有实体生成向量嵌入
     * 只为还没有嵌入的实体生成
     */
    private suspend fun generateEmbeddingsForSession(sessionId: String) {
        // 检查 API Key 是否配置
        if (secureStorage.arkApiKey.isNullOrEmpty()) {
            Log.d(TAG, "generateEmbeddingsForSession skipped: ARK API Key not configured")
            return
        }

        try {
            // 获取该会话的所有实体
            val entities = entityDao.getEntitiesBySessionOnce(sessionId)
            Log.d(TAG, "Found ${entities.size} entities for session $sessionId")
            if (entities.isEmpty()) {
                Log.d(TAG, "No entities found for session $sessionId")
                return
            }

            // 获取已存在的嵌入
            val existingEmbeddings = embeddingDao.getEmbeddingsBySession(sessionId)
            Log.d(TAG, "Found ${existingEmbeddings.size} existing embeddings")
            val existingEntityIds = existingEmbeddings.map { it.entityId }.toSet()

            // 找出需要生成嵌入的实体
            val entitiesNeedingEmbedding = entities.filter { it.id !in existingEntityIds }
            Log.d(TAG, "Need to generate embeddings for ${entitiesNeedingEmbedding.size} entities")
            if (entitiesNeedingEmbedding.isEmpty()) {
                Log.d(TAG, "All entities already have embeddings")
                return
            }

            Log.d(TAG, "Generating embeddings for ${entitiesNeedingEmbedding.size} entities")

            // 为每个实体生成嵌入
            for (entity in entitiesNeedingEmbedding) {
                try {
                    // 构建要向量化的文本（实体名称 + 类型 + 摘要）
                    val textToEmbed = "${entity.name} (${entity.type.name}): ${entity.summary}"
                    Log.d(TAG, "Generating embedding for: $textToEmbed")
                    val vector = embeddingService.getEmbedding(textToEmbed)
                    Log.d(TAG, "Got embedding with ${vector.size} dimensions for ${entity.name}")

                    // 将向量转换为 JSON 字符串存储
                    val vectorJson = gson.toJson(vector)

                    // 计算文本哈希用于检测变化
                    val textHash = textToEmbed.hashCode().toString()

                    // 保存嵌入
                    val embedding = EntityEmbedding(
                        entityId = entity.id,
                        sessionId = sessionId,
                        textHash = textHash,
                        vectorJson = vectorJson,
                        dimension = vector.size,
                        modelName = "doubao-embedding-vision-251215"
                    )
                    embeddingDao.insertEmbedding(embedding)
                    Log.d(TAG, "Saved embedding for entity ${entity.name}")
                } catch (e: Exception) {
                    Log.e(TAG, "Failed to generate embedding for entity ${entity.name}: ${e.message}", e)
                }
            }
        } catch (e: Exception) {
            Log.e(TAG, "generateEmbeddingsForSession failed: ${e.message}", e)
        }
    }

    /**
     * 为会话中的所有事实生成向量嵌入
     * 只为还没有嵌入的事实生成
     */
    private suspend fun generateFactEmbeddingsForSession(sessionId: String) {
        // 检查 API Key 是否配置
        if (secureStorage.arkApiKey.isNullOrEmpty()) {
            Log.d(TAG, "generateFactEmbeddingsForSession skipped: ARK API Key not configured")
            return
        }

        try {
            // 获取该会话的所有事实
            val facts = factDao.getFactsBySessionOnce(sessionId)
            Log.d(TAG, "Found ${facts.size} facts for session $sessionId")
            if (facts.isEmpty()) {
                return
            }

            // 获取已存在的嵌入
            val existingEmbeddings = factEmbeddingDao.getEmbeddingsBySession(sessionId)
            Log.d(TAG, "Found ${existingEmbeddings.size} existing fact embeddings")
            val existingFactIds = existingEmbeddings.map { it.factId }.toSet()

            // 找出需要生成嵌入的事实
            val factsNeedingEmbedding = facts.filter { it.id !in existingFactIds }
            Log.d(TAG, "Need to generate embeddings for ${factsNeedingEmbedding.size} facts")
            if (factsNeedingEmbedding.isEmpty()) {
                return
            }

            // 为每个事实生成嵌入
            for (fact in factsNeedingEmbedding) {
                try {
                    // 构建要向量化的文本（事实内容）
                    val textToEmbed = fact.content
                    val vector = embeddingService.getEmbedding(textToEmbed)
                    val vectorJson = gson.toJson(vector)
                    val textHash = textToEmbed.hashCode().toString()

                    // 保存嵌入
                    val embedding = FactEmbedding(
                        factId = fact.id,
                        sessionId = sessionId,
                        textHash = textHash,
                        vectorJson = vectorJson,
                        dimension = vector.size,
                        modelName = "doubao-embedding-vision-251215"
                    )
                    factEmbeddingDao.insertEmbedding(embedding)
                    Log.d(TAG, "Saved embedding for fact: ${fact.content.take(30)}...")
                } catch (e: Exception) {
                    Log.e(TAG, "Failed to generate embedding for fact: ${e.message}", e)
                }
            }
        } catch (e: Exception) {
            Log.e(TAG, "generateFactEmbeddingsForSession failed: ${e.message}", e)
        }
    }

    /**
     * 检索相关记忆
     * 1. 从滑动窗口检索（关键词），排除当前消息
     * 2. 从知识图谱检索（向量语义检索 + 关键词检索）
     * 3. 检索相关事实
     * 4. 排序并返回
     * @param excludeMessageId 要排除的消息ID（通常是当前正在处理的消息）
     * @param userName 用户昵称，用于向量检索时注入上下文
     */
    suspend fun retrieve(
        sessionId: String,
        query: String,
        limit: Int = MAX_RETRIEVAL_RESULTS,
        excludeMessageId: String? = null,
        userName: String = "用户",
        botName: String = "助手"
    ): List<MemoryFragment> {
        return withContext(Dispatchers.IO) {
            val fragments = mutableListOf<MemoryFragment>()

            // 1. 滑动窗口检索（基于关键词），排除当前消息
            val swResults = slidingWindowMemory.recall(query, limit)
                .filter { it.id != excludeMessageId }  // 排除当前消息
            fragments.addAll(swResults.map { msg ->
                MemoryFragment(
                    content = msg.content.take(MEMORY_FRAGMENT_MAX_LENGTH),
                    sourceType = SourceType.SLIDING_WINDOW,
                    relevanceScore = if (msg.content.contains(query, ignoreCase = true)) 0.9f else 0.5f,
                    metadata = mapOf("timestamp" to msg.timestamp, "sender" to msg.sender.name, "messageId" to msg.id)
                )
            })

            // 2. 知识图谱向量语义检索（优先）
            val vectorResults = tryVectorRetrieval(sessionId, query, limit, userName, botName)
            fragments.addAll(vectorResults)

            // 3. 如果向量检索没有结果或结果不足，使用关键词检索作为补充
            val keywordEntities = entityDao.searchEntities(sessionId, query)
            val existingEntityIds = vectorResults.filter { it.sourceType == SourceType.KG_ENTITY }.map {
                it.metadata["entityId"] as? String
            }.filterNotNull().toSet()

            val newEntities = keywordEntities.filter { it.id !in existingEntityIds }
            fragments.addAll(newEntities.take(limit).map { entity ->
                MemoryFragment(
                    content = "[${entity.type.name}] ${entity.name}: ${entity.summary}",
                    sourceType = SourceType.KG_ENTITY,
                    relevanceScore = entity.importance * 0.8f, // 关键词匹配降权
                    metadata = mapOf("entityId" to entity.id, "type" to entity.type.name)
                )
            })

            // 4. 知识图谱事实检索（注入所有提及的实体详情）
            val facts = factDao.searchFacts(sessionId, query)
            // 预加载所有实体用于注入
            val allEntitiesForFacts = entityDao.getEntitiesBySessionOnce(sessionId)
            fragments.addAll(facts.take(limit).map { fact ->
                // 找出事实内容中提及的所有实体
                val mentionedEntities = allEntitiesForFacts.filter { entity ->
                    fact.content.contains(entity.name)
                }.distinctBy { it.id }

                val entityInfos = mentionedEntities.map { entity ->
                    "[${entity.type.name}] ${entity.name}: ${entity.summary}"
                }

                val enrichedContent = if (entityInfos.isNotEmpty()) {
                    "相关实体:\n${entityInfos.joinToString("\n")}\n\n事实: ${fact.content}"
                } else {
                    "事实: ${fact.content}"
                }

                MemoryFragment(
                    content = enrichedContent,
                    sourceType = SourceType.KG_FACT,
                    relevanceScore = 0.7f,
                    metadata = mapOf("factId" to fact.id, "category" to fact.category.name, "subjectEntityId" to (fact.subjectEntityId ?: ""))
                )
            })

            // 5. 获取相关实体的关系
            val allEntities = (vectorResults.filter { it.sourceType == SourceType.KG_ENTITY }.mapNotNull {
                it.metadata["entityId"] as? String
            }.mapNotNull { entityDao.getEntityById(it) }) + newEntities

            allEntities.firstOrNull()?.let { topEntity ->
                val relations = relationDao.getAllRelationsForEntity(topEntity.id)
                val relatedEntities = allEntities.filter { it.id != topEntity.id }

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

            // 6. 按相关性排序并返回
            fragments
                .distinctBy { "${it.sourceType}:${it.content}" }
                .sortedByDescending { it.relevanceScore }
                .take(limit)
        }
    }

    /**
     * 向量语义检索
     * 使用 Doubao Embedding API 获取查询向量，然后与知识图谱中存储的事实向量进行余弦相似度计算
     * 注意：现在对事实（Facts）进行语义匹配，而不是实体（Entities）
     * @param userName 用户昵称，用于在查询前注入上下文（如"小明的记忆"）
     */
    private suspend fun tryVectorRetrieval(
        sessionId: String,
        query: String,
        limit: Int,
        userName: String = "用户",
        botName: String = "助手"
    ): List<MemoryFragment> {
        // 检查 API Key 是否配置
        if (secureStorage.arkApiKey.isNullOrEmpty()) {
            Log.d(TAG, "Vector retrieval skipped: ARK API Key not configured")
            return emptyList()
        }

        return try {
            // 注入用户昵称和替换代词到查询上下文，使语义匹配更准确
            val substitutedQuery = substituteBotPronouns(query, botName)
            val enhancedQuery = "$userName：$substitutedQuery"
            Log.d(TAG, "=== Vector retrieval (facts) for query: $enhancedQuery ===")

            // 1. 获取查询向量（使用增强后的查询）
            val queryVector = embeddingService.getEmbedding(enhancedQuery)
            Log.d(TAG, "Got query embedding with ${queryVector.size} dimensions")

            // 2. 获取该会话的所有事实嵌入
            val factEmbeddings = factEmbeddingDao.getEmbeddingsBySession(sessionId)
            Log.d(TAG, "Found ${factEmbeddings.size} fact embeddings for session")
            if (factEmbeddings.isEmpty()) {
                Log.d(TAG, "No fact embeddings found for session $sessionId")
                return emptyList()
            }

            // 3. 获取所有事实
            val factIds = factEmbeddings.map { it.factId }
            val facts = factDao.getFactsBySessionOnce(sessionId)
                .filter { it.id in factIds }
                .associateBy { it.id }
            Log.d(TAG, "Found ${facts.size} facts for embeddings")

            // 3.5 预加载该会话所有实体，用于提取事实中提及的实体详情
            val allEntities = entityDao.getEntitiesBySessionOnce(sessionId)
            Log.d(TAG, "Preloaded ${allEntities.size} entities for entity injection")

            // 4. 计算余弦相似度并排序
            val scoredFacts = factEmbeddings.mapNotNull { embedding ->
                val fact = facts[embedding.factId] ?: return@mapNotNull null
                val factVector = stringToFloatList(embedding.vectorJson)
                if (factVector.isEmpty()) return@mapNotNull null

                val similarity = cosineSimilarity(queryVector, factVector)
                Log.d(TAG, "Fact '${fact.content.take(30)}...': similarity = $similarity")
                fact to similarity
            }.sortedByDescending { it.second }

            Log.d(TAG, "Vector retrieval found ${scoredFacts.size} facts, top score: ${scoredFacts.firstOrNull()?.second}")

            // 5. 构建记忆碎片（注入所有提及的实体详情使记忆更完整）
            scoredFacts.take(limit).map { (fact, score) ->
                // 找出事实内容中提及的所有实体
                val mentionedEntities = allEntities.filter { entity ->
                    fact.content.contains(entity.name)
                }.distinctBy { it.id }

                // 构建实体详情列表
                val entityInfos = mentionedEntities.map { entity ->
                    "[${entity.type.name}] ${entity.name}: ${entity.summary}"
                }

                // 组合更丰富的内容
                val enrichedContent = if (entityInfos.isNotEmpty()) {
                    "相关实体:\n${entityInfos.joinToString("\n")}\n\n事实: ${fact.content}"
                } else {
                    "事实: ${fact.content}"
                }

                MemoryFragment(
                    content = enrichedContent,
                    sourceType = SourceType.KG_FACT,
                    relevanceScore = score.coerceIn(0f, 1f),
                    metadata = mapOf(
                        "factId" to fact.id,
                        "category" to fact.category.name,
                        "vectorScore" to score,
                        "subjectEntityId" to (fact.subjectEntityId ?: ""),
                        "mentionedEntityIds" to mentionedEntities.map { it.id }
                    )
                )
            }
        } catch (e: Exception) {
            Log.e(TAG, "Vector retrieval failed: ${e.message}", e)
            emptyList()
        }
    }

    /**
     * 计算余弦相似度
     */
    private fun cosineSimilarity(a: List<Float>, b: List<Float>): Float {
        if (a.size != b.size) return 0f
        var dot = 0f
        var normA = 0f
        var normB = 0f
        for (i in a.indices) {
            dot += a[i] * b[i]
            normA += a[i] * a[i]
            normB += b[i] * b[i]
        }
        val denominator = kotlin.math.sqrt(normA) * kotlin.math.sqrt(normB)
        return if (denominator > 0f) dot / denominator else 0f
    }

    /**
     * 将 JSON 字符串转换为 Float 列表
     */
    private fun stringToFloatList(json: String): List<Float> {
        return try {
            gson.fromJson(json, Array<Float>::class.java).toList()
        } catch (e: Exception) {
            Log.e(TAG, "Failed to parse vector JSON: ${e.message}")
            emptyList()
        }
    }

    /**
     * 替换查询中指代AI的代词为实际昵称
     * 例如："你喜欢吃什么" + "小豆" → "小豆喜欢吃什么"
     */
    private fun substituteBotPronouns(query: String, botName: String): String {
        // 需要替换的代词列表（按长度降序排列，避免短词干扰长词匹配）
        val botPronouns = listOf("宝宝", "您", "你")
        var result = query
        for (pronoun in botPronouns) {
            result = result.replace(pronoun, botName)
        }
        return result
    }

    /**
     * 获取增强上下文
     * 将知识图谱中的相关信息注入到prompt中
     * 注意：不会把当前用户消息当作记忆返回
     * @param userName 用户昵称，用于向量检索时注入上下文
     */
    suspend fun getEnhancedContext(
        sessionId: String,
        baseMessages: List<Message>,
        userName: String = "用户",
        botName: String = "助手"
    ): EnhancedContext {
        return withContext(Dispatchers.IO) {
            // 获取对话摘要
            val summary = generateSummary(baseMessages)

            // 提取关键实体
            val topEntities = entityDao.getTopEntities(sessionId, 5)
            val entityDescriptions = topEntities.joinToString("; ") { "${it.name}(${it.type.name})" }

            // 获取最近的记忆碎片（排除当前用户消息）
            val lastMessage = baseMessages.lastOrNull()
            val memoryFragments = if (lastMessage != null) {
                // 传入当前消息ID以排除，防止用户当前问题被当作记忆返回
                retrieve(sessionId, lastMessage.content, 5, excludeMessageId = lastMessage.id, userName = userName, botName = botName)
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
