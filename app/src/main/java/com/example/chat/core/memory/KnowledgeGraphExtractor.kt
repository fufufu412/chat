package com.example.chat.core.memory

import android.util.Log
import com.example.chat.core.protocol.APIMessage
import com.example.chat.infra.llm.ChatCompletionRequest
import com.example.chat.infra.llm.LLMProviderFactory
import com.example.chat.infra.storage.*
import com.example.chat.core.role.ModelConfig
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton

/**
 * 知识图谱抽取结果
 */
data class ExtractionResult(
    val entities: List<ExtractedEntity>,
    val relations: List<ExtractedRelation>,
    val facts: List<ExtractedFact>,
    val events: List<ExtractedEvent>
)

data class ExtractedEntity(
    val name: String,
    val type: EntityType,
    val summary: String
)

data class ExtractedRelation(
    val sourceName: String,
    val targetName: String,
    val relationType: RelationType,
    val description: String
)

data class ExtractedFact(
    val content: String,
    val category: FactCategory,
    val subjectName: String?
)

data class ExtractedEvent(
    val eventType: String,
    val description: String,
    val participantNames: List<String>,
    val happenedAt: Long?
)

/**
 * 知识图谱提取器
 * 使用LLM从对话历史中提取实体、关系、事实和事件
 */
@Singleton
class KnowledgeGraphExtractor @Inject constructor(
    private val entityDao: KnowledgeEntityDao,
    private val relationDao: KnowledgeRelationDao,
    private val factDao: KnowledgeFactDao,
    private val eventDao: KnowledgeEventDao,
    private val metaDao: KgSessionMetaDao,
    private val preferencesStorage: PreferencesStorage,
    private val secureStorage: SecureStorage
) {
    companion object {
        private const val TAG = "KnowledgeGraphExtractor"
        private const val EXTRACTION_MODEL = "doubao-seed-2-0-pro-260215"
    }

    /**
     * LLM connector - created on demand
     */
    private fun createLLMConnector(): com.example.chat.infra.llm.LLMConnector {
        val currentProvider = preferencesStorage.currentProvider
        val currentBaseUrl = preferencesStorage.currentBaseUrl
            ?: getDefaultBaseUrl(currentProvider)
        val apiKey = secureStorage.getModelApiKey(currentProvider) ?: ""
        val modelId = if (!preferencesStorage.currentModelId.isNullOrEmpty()) preferencesStorage.currentModelId!! else EXTRACTION_MODEL

        val modelConfig = ModelConfig(
            provider = currentProvider,
            baseUrl = currentBaseUrl,
            apiKey = apiKey,
            modelId = modelId
        )
        return LLMProviderFactory.create(currentProvider, modelConfig)
    }

    /**
     * 从对话历史中提取知识图谱
     */
    suspend fun extractFromMessages(sessionId: String, messages: List<Message>): ExtractionResult {
        if (messages.isEmpty()) return ExtractionResult(emptyList(), emptyList(), emptyList(), emptyList())

        // 检查是否需要抽取
        val meta = metaDao.getMeta(sessionId)
        val lastExtractedIndex = messages.indexOfFirst { it.id == meta?.lastMessageId }
        val messagesToProcess = if (lastExtractedIndex >= 0) {
            messages.drop(lastExtractedIndex + 1)
        } else {
            messages
        }

        if (messagesToProcess.size < 3) {
            return ExtractionResult(emptyList(), emptyList(), emptyList(), emptyList())
        }

        // 构建提示
        val prompt = buildExtractionPrompt(messagesToProcess)

        // 调用LLM提取
        return try {
            val result = callLLMForExtraction(prompt)
            // 保存到数据库
            if (result.entities.isNotEmpty() || result.relations.isNotEmpty()) {
                saveExtractedData(sessionId, messagesToProcess.last().id, result)
            }
            result
        } catch (e: Exception) {
            Log.e(TAG, "Extraction failed: ${e.message}")
            ExtractionResult(emptyList(), emptyList(), emptyList(), emptyList())
        }
    }

    /**
     * 构建抽取提示
     */
    private fun buildExtractionPrompt(messages: List<Message>): String {
        val conversation = messages.joinToString("\n") { msg ->
            val role = if (msg.sender == Sender.USER) "用户" else "助手"
            "$role: ${msg.content}"
        }

        return """
请从以下对话中提取知识图谱信息，包括实体、关系、事件和事实。

对话内容：
$conversation

请以JSON格式返回分析结果：
{
  "entities": [
    {"name": "实体名称", "type": "PERSON|OBJECT|LOCATION|EVENT|CONCEPT|TOPIC|EMOTION|PREFERENCE|FACT", "summary": "实体的简要描述"}
  ],
  "relations": [
    {"source": "源实体", "target": "目标实体", "type": "KNOWS|LIKES|DISLIKES|HAS|PART_OF|RELATED_TO|CAUSED_BY|FEELS|WANTS|WORKS_AT|LIVED_IN|IS_A|CALLED|AT", "description": "关系描述"}
  ],
  "facts": [
    {"content": "事实内容", "category": "PERSONAL_INFO|PREFERENCE|BEHAVIOR|RELATIONSHIP|FACTUAL|OPINION|GOAL", "subject": "相关实体(如果有)"}
  ],
  "events": [
    {"type": "事件类型", "description": "事件描述", "participants": ["参与者1", "参与者2"], "when": "发生时间(如果有)"}
  ]
}

注意：
1. 只提取在对话中明确提到的信息，不要推测
2. 类型必须使用大写
3. 如果没有特定类型的信息，该数组可以为空
4. 关系中的source和target必须是entities中定义的实体名称
        """.trimIndent()
    }

    /**
     * 调用LLM进行抽取
     */
    private suspend fun callLLMForExtraction(prompt: String): ExtractionResult {
        return try {
            val connector = createLLMConnector()
            val currentProvider = preferencesStorage.currentProvider
            val currentBaseUrl = preferencesStorage.currentBaseUrl
                ?: getDefaultBaseUrl(currentProvider)
            val apiKey = secureStorage.getModelApiKey(currentProvider) ?: ""
            val modelId = if (!preferencesStorage.currentModelId.isNullOrEmpty()) preferencesStorage.currentModelId!! else EXTRACTION_MODEL

            if (apiKey.isEmpty()) {
                Log.w(TAG, "No API key available for extraction")
                return ExtractionResult(emptyList(), emptyList(), emptyList(), emptyList())
            }

            val request = ChatCompletionRequest(
                model = modelId,
                messages = listOf(APIMessage(role = "user", content = prompt)),
                stream = false,
                temperature = 0.3f,
                maxTokens = 4000,
                apiKey = apiKey,
                url = currentBaseUrl
            )

            val result = connector.complete(request)

            result.fold(
                onSuccess = { response ->
                    val textContent = response.choices.firstOrNull()?.message?.content
                    if (!textContent.isNullOrEmpty()) {
                        Log.d(TAG, "Extraction LLM response: ${textContent.take(500)}...")
                        parseExtractionResult(textContent)
                    } else {
                        Log.w(TAG, "Empty response from LLM")
                        ExtractionResult(emptyList(), emptyList(), emptyList(), emptyList())
                    }
                },
                onFailure = { error ->
                    Log.e(TAG, "LLM call failed: ${error.message}")
                    ExtractionResult(emptyList(), emptyList(), emptyList(), emptyList())
                }
            )
        } catch (e: Exception) {
            Log.e(TAG, "Extraction failed: ${e.message}")
            ExtractionResult(emptyList(), emptyList(), emptyList(), emptyList())
        }
    }

    /**
     * 解析LLM返回的JSON结果
     */
    fun parseExtractionResult(json: String): ExtractionResult {
        return try {
            val gson = com.google.gson.Gson()
            val parsed = gson.fromJson(json, LLMExtractionResponse::class.java)

            ExtractionResult(
                entities = parsed.entities?.map {
                    ExtractedEntity(it.name ?: "", parseEntityType(it.type), it.summary ?: "")
                } ?: emptyList(),
                relations = parsed.relations?.map {
                    ExtractedRelation(
                        it.source ?: "",
                        it.target ?: "",
                        parseRelationType(it.type),
                        it.description ?: ""
                    )
                } ?: emptyList(),
                facts = parsed.facts?.map {
                    ExtractedFact(
                        it.content ?: "",
                        parseFactCategory(it.category),
                        it.subject
                    )
                } ?: emptyList(),
                events = parsed.events?.map {
                    ExtractedEvent(
                        it.type ?: "",
                        it.description ?: "",
                        it.participants ?: emptyList(),
                        parseTimestamp(it.when_)
                    )
                } ?: emptyList()
            )
        } catch (e: Exception) {
            Log.e(TAG, "Failed to parse extraction result: ${e.message}")
            ExtractionResult(emptyList(), emptyList(), emptyList(), emptyList())
        }
    }

    private fun parseEntityType(type: String?): EntityType {
        return when (type?.uppercase()) {
            "PERSON" -> EntityType.PERSON
            "OBJECT" -> EntityType.OBJECT
            "LOCATION" -> EntityType.LOCATION
            "EVENT" -> EntityType.EVENT
            "CONCEPT" -> EntityType.CONCEPT
            "TOPIC" -> EntityType.TOPIC
            "EMOTION" -> EntityType.EMOTION
            "PREFERENCE" -> EntityType.PREFERENCE
            "FACT" -> EntityType.FACT
            else -> EntityType.CONCEPT
        }
    }

    private fun parseRelationType(type: String?): RelationType {
        return when (type?.uppercase()) {
            "KNOWS" -> RelationType.KNOWS
            "LIKES" -> RelationType.LIKES
            "DISLIKES" -> RelationType.DISLIKES
            "HAS" -> RelationType.HAS
            "PART_OF" -> RelationType.PART_OF
            "RELATED_TO" -> RelationType.RELATED_TO
            "CAUSED_BY" -> RelationType.CAUSED_BY
            "FEELS" -> RelationType.FEELS
            "WANTS" -> RelationType.WANTS
            "WORKS_AT" -> RelationType.WORKS_AT
            "LIVED_IN" -> RelationType.LIVED_IN
            "IS_A" -> RelationType.IS_A
            "CALLED" -> RelationType.CALLED
            "AT" -> RelationType.AT
            else -> RelationType.RELATED_TO
        }
    }

    private fun parseFactCategory(category: String?): FactCategory {
        return when (category?.uppercase()) {
            "PERSONAL_INFO" -> FactCategory.PERSONAL_INFO
            "PREFERENCE" -> FactCategory.PREFERENCE
            "BEHAVIOR" -> FactCategory.BEHAVIOR
            "RELATIONSHIP" -> FactCategory.RELATIONSHIP
            "FACTUAL" -> FactCategory.FACTUAL
            "OPINION" -> FactCategory.OPINION
            "GOAL" -> FactCategory.GOAL
            else -> FactCategory.FACTUAL
        }
    }

    private fun parseTimestamp(timeStr: String?): Long? {
        return null
    }

    /**
     * 保存抽取的数据到数据库
     */
    private suspend fun saveExtractedData(
        sessionId: String,
        lastMessageId: String,
        result: ExtractionResult
    ) {
        val timestamp = System.currentTimeMillis()

        // 保存实体
        val entityIdMap = mutableMapOf<String, String>()
        val entities = result.entities.distinctBy { it.name }.map { extracted ->
            val id = UUID.randomUUID().toString()
            entityIdMap[extracted.name] = id
            KnowledgeEntity(
                id = id,
                sessionId = sessionId,
                name = extracted.name,
                type = extracted.type,
                summary = extracted.summary,
                importance = calculateInitialImportance(extracted.type),
                mentionCount = 1,
                firstMentionedAt = timestamp,
                lastMentionedAt = timestamp
            )
        }
        if (entities.isNotEmpty()) {
            entityDao.insertEntities(entities)
        }

        // 保存关系
        val relations = result.relations.mapNotNull { extracted ->
            val sourceId = entityIdMap[extracted.sourceName]
            val targetId = entityIdMap[extracted.targetName]
            if (sourceId != null && targetId != null) {
                KnowledgeRelation(
                    id = UUID.randomUUID().toString(),
                    sessionId = sessionId,
                    sourceEntityId = sourceId,
                    targetEntityId = targetId,
                    relationType = extracted.relationType,
                    description = extracted.description,
                    confidence = 0.7f,
                    evidenceMessageId = null,
                    createdAt = timestamp
                )
            } else null
        }
        if (relations.isNotEmpty()) {
            relationDao.insertRelations(relations)
        }

        // 保存事实
        val facts = result.facts.map { extracted ->
            KnowledgeFact(
                id = UUID.randomUUID().toString(),
                sessionId = sessionId,
                content = extracted.content,
                subjectEntityId = extracted.subjectName?.let { entityIdMap[it] },
                sourceMessageId = null,
                category = extracted.category,
                verified = false,
                createdAt = timestamp
            )
        }
        if (facts.isNotEmpty()) {
            factDao.insertFacts(facts)
        }

        // 保存事件
        val events = result.events.map { extracted ->
            KnowledgeEvent(
                id = UUID.randomUUID().toString(),
                sessionId = sessionId,
                eventType = extracted.eventType,
                description = extracted.description,
                participantIds = extracted.participantNames.mapNotNull { entityIdMap[it] }.joinToString(","),
                happenedAt = extracted.happenedAt,
                mentionedAt = timestamp,
                importance = 0.5f
            )
        }
        if (events.isNotEmpty()) {
            eventDao.insertEvents(events)
        }

        // 更新元数据
        val currentMeta = metaDao.getMeta(sessionId)
        val newMeta = KgSessionMeta(
            sessionId = sessionId,
            lastExtractedAt = timestamp,
            entityCount = (currentMeta?.entityCount ?: 0) + entities.size,
            relationCount = (currentMeta?.relationCount ?: 0) + relations.size,
            lastMessageId = lastMessageId,
            isEnabled = currentMeta?.isEnabled ?: true
        )
        metaDao.insertMeta(newMeta)
    }

    private fun calculateInitialImportance(type: EntityType): Float {
        return when (type) {
            EntityType.PERSON -> 0.8f
            EntityType.EMOTION -> 0.7f
            EntityType.PREFERENCE -> 0.7f
            EntityType.EVENT -> 0.6f
            else -> 0.5f
        }
    }

    /**
     * 启用会话的知识图谱功能
     */
    suspend fun enableForSession(sessionId: String) {
        val meta = metaDao.getMeta(sessionId)
        if (meta == null) {
            metaDao.insertMeta(KgSessionMeta(sessionId = sessionId))
        } else {
            metaDao.setEnabled(sessionId, true)
        }
    }

    /**
     * 禁用会话的知识图谱功能
     */
    suspend fun disableForSession(sessionId: String) {
        metaDao.setEnabled(sessionId, false)
    }

    /**
     * 清除会话的知识图谱数据
     */
    suspend fun clearSession(sessionId: String) {
        entityDao.deleteEntitiesBySession(sessionId)
        relationDao.deleteRelationsBySession(sessionId)
        factDao.deleteFactsBySession(sessionId)
        eventDao.deleteEventsBySession(sessionId)
        metaDao.deleteMetaBySession(sessionId)
    }

    /**
     * 获取会话知识图谱统计
     */
    suspend fun getSessionStats(sessionId: String): KgStats {
        return KgStats(
            entityCount = entityDao.getEntityCount(sessionId),
            relationCount = relationDao.getRelationCount(sessionId),
            factCount = factDao.getFactCount(sessionId),
            eventCount = eventDao.getEventCount(sessionId)
        )
    }

    data class KgStats(
        val entityCount: Int,
        val relationCount: Int,
        val factCount: Int,
        val eventCount: Int
    )

    private fun getDefaultBaseUrl(provider: String): String {
        return when (provider.lowercase()) {
            "doubao", "volcano", "ark" -> "https://ark.cn-beijing.volces.com/api/v3"
            "openai" -> "https://api.openai.com/v1"
            "qwen", "aliyun" -> "https://dashscope.aliyuncs.com/compatible-mode/v1"
            "deepseek" -> "https://api.deepseek.com/v1"
            "anthropic" -> "https://api.anthropic.com/v1"
            else -> "https://ark.cn-beijing.volces.com/api/v3"
        }
    }
}

/**
 * LLM抽取响应数据结构
 */
private data class LLMExtractionResponse(
    val entities: List<LLMEntity>?,
    val relations: List<LLMRelation>?,
    val facts: List<LLMFact>?,
    val events: List<LLMEvent>?
)

private data class LLMEntity(
    val name: String?,
    val type: String?,
    val summary: String?
)

private data class LLMRelation(
    val source: String?,
    val target: String?,
    val type: String?,
    val description: String?
)

private data class LLMFact(
    val content: String?,
    val category: String?,
    val subject: String?
)

private data class LLMEvent(
    val type: String?,
    val description: String?,
    val participants: List<String>?,
    val when_: String?
)
