package com.example.chat.infra.storage

import androidx.room.*
import kotlinx.coroutines.flow.Flow

/**
 * 知识实体 DAO
 */
@Dao
interface KnowledgeEntityDao {
    @Query("SELECT * FROM kg_entities WHERE sessionId = :sessionId ORDER BY importance DESC")
    fun getEntitiesBySession(sessionId: String): Flow<List<KnowledgeEntity>>

    @Query("SELECT * FROM kg_entities WHERE sessionId = :sessionId ORDER BY importance DESC")
    suspend fun getEntitiesBySessionOnce(sessionId: String): List<KnowledgeEntity>

    @Query("SELECT * FROM kg_entities WHERE sessionId = :sessionId ORDER BY importance DESC LIMIT :limit")
    suspend fun getTopEntities(sessionId: String, limit: Int): List<KnowledgeEntity>

    @Query("SELECT * FROM kg_entities WHERE id = :id")
    suspend fun getEntityById(id: String): KnowledgeEntity?

    @Query("SELECT * FROM kg_entities WHERE sessionId = :sessionId AND type = :type ORDER BY importance DESC")
    suspend fun getEntitiesByType(sessionId: String, type: EntityType): List<KnowledgeEntity>

    @Query("SELECT * FROM kg_entities WHERE sessionId = :sessionId AND name LIKE '%' || :query || '%' ORDER BY importance DESC")
    suspend fun searchEntities(sessionId: String, query: String): List<KnowledgeEntity>

    @Query("SELECT * FROM kg_entities WHERE sessionId = :sessionId AND importance >= :threshold ORDER BY importance DESC")
    suspend fun getImportantEntities(sessionId: String, threshold: Float = 0.6f): List<KnowledgeEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertEntity(entity: KnowledgeEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertEntities(entities: List<KnowledgeEntity>)

    @Update
    suspend fun updateEntity(entity: KnowledgeEntity)

    @Query("UPDATE kg_entities SET mentionCount = mentionCount + 1, lastMentionedAt = :timestamp WHERE id = :id")
    suspend fun incrementMentionCount(id: String, timestamp: Long = System.currentTimeMillis())

    @Query("UPDATE kg_entities SET importance = :importance WHERE id = :id")
    suspend fun updateImportance(id: String, importance: Float)

    @Delete
    suspend fun deleteEntity(entity: KnowledgeEntity)

    @Query("DELETE FROM kg_entities WHERE sessionId = :sessionId")
    suspend fun deleteEntitiesBySession(sessionId: String)

    @Query("SELECT COUNT(*) FROM kg_entities WHERE sessionId = :sessionId")
    suspend fun getEntityCount(sessionId: String): Int

    @Query("SELECT COUNT(*) FROM kg_entities")
    suspend fun getTotalEntityCount(): Int

    @Query("SELECT * FROM kg_entities ORDER BY importance DESC")
    suspend fun getAllEntities(): List<KnowledgeEntity>

    @Query("SELECT * FROM kg_entities WHERE sessionId = :sessionId ORDER BY lastMentionedAt DESC LIMIT 1")
    suspend fun getMostRecentEntity(sessionId: String): KnowledgeEntity?

    @Query("SELECT * FROM kg_entities WHERE sessionId = :sessionId AND name = :name LIMIT 1")
    suspend fun findBySessionAndName(sessionId: String, name: String): KnowledgeEntity?

    @Query("DELETE FROM kg_entities WHERE id = :id")
    suspend fun deleteEntityById(id: String)

    @Query("UPDATE kg_entities SET lastAccessAt = :timestamp WHERE id = :id")
    suspend fun updateLastAccess(id: String, timestamp: Long)
}

/**
 * 知识关系 DAO
 */
@Dao
interface KnowledgeRelationDao {
    @Query("SELECT * FROM kg_relations WHERE sessionId = :sessionId ORDER BY confidence DESC")
    fun getRelationsBySession(sessionId: String): Flow<List<KnowledgeRelation>>

    @Query("SELECT * FROM kg_relations WHERE sessionId = :sessionId ORDER BY confidence DESC")
    suspend fun getRelationsBySessionOnce(sessionId: String): List<KnowledgeRelation>

    @Query("SELECT * FROM kg_relations WHERE id = :id")
    suspend fun getRelationById(id: String): KnowledgeRelation?

    @Query("SELECT * FROM kg_relations WHERE sourceEntityId = :entityId ORDER BY confidence DESC")
    suspend fun getOutgoingRelations(entityId: String): List<KnowledgeRelation>

    @Query("SELECT * FROM kg_relations WHERE targetEntityId = :entityId ORDER BY confidence DESC")
    suspend fun getIncomingRelations(entityId: String): List<KnowledgeRelation>

    @Query("SELECT * FROM kg_relations WHERE sourceEntityId = :entityId OR targetEntityId = :entityId ORDER BY confidence DESC")
    suspend fun getAllRelationsForEntity(entityId: String): List<KnowledgeRelation>

    @Query("SELECT * FROM kg_relations WHERE sessionId = :sessionId AND relationType = :type ORDER BY confidence DESC")
    suspend fun getRelationsByType(sessionId: String, type: RelationType): List<KnowledgeRelation>

    @Query("""
        SELECT * FROM kg_relations
        WHERE sessionId = :sessionId
        AND (sourceEntityId IN (:entityIds) OR targetEntityId IN (:entityIds))
        ORDER BY confidence DESC
    """)
    suspend fun getRelationsInvolvingEntities(sessionId: String, entityIds: List<String>): List<KnowledgeRelation>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertRelation(relation: KnowledgeRelation)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertRelations(relations: List<KnowledgeRelation>)

    @Delete
    suspend fun deleteRelation(relation: KnowledgeRelation)

    @Query("DELETE FROM kg_relations WHERE sessionId = :sessionId")
    suspend fun deleteRelationsBySession(sessionId: String)

    @Query("DELETE FROM kg_relations WHERE id = :id")
    suspend fun deleteRelationById(id: String)

    @Query("SELECT COUNT(*) FROM kg_relations WHERE sessionId = :sessionId")
    suspend fun getRelationCount(sessionId: String): Int

    @Query("SELECT COUNT(*) FROM kg_relations")
    suspend fun getTotalRelationCount(): Int

    @Query("SELECT * FROM kg_relations ORDER BY confidence DESC")
    suspend fun getAllRelations(): List<KnowledgeRelation>

    @Query("SELECT EXISTS(SELECT 1 FROM kg_relations WHERE sourceEntityId = :sourceId AND targetEntityId = :targetId LIMIT 1)")
    suspend fun relationExists(sourceId: String, targetId: String): Boolean

    @Query("SELECT EXISTS(SELECT 1 FROM kg_relations WHERE sourceEntityId = :sourceId AND targetEntityId = :targetId AND relationType = :relationType LIMIT 1)")
    suspend fun relationExistsWithType(sourceId: String, targetId: String, relationType: RelationType): Boolean
}

/**
 * 知识事件 DAO
 */
@Dao
interface KnowledgeEventDao {
    @Query("SELECT * FROM kg_events WHERE sessionId = :sessionId ORDER BY importance DESC")
    fun getEventsBySession(sessionId: String): Flow<List<KnowledgeEvent>>

    @Query("SELECT * FROM kg_events WHERE sessionId = :sessionId ORDER BY importance DESC")
    suspend fun getEventsBySessionOnce(sessionId: String): List<KnowledgeEvent>

    @Query("SELECT * FROM kg_events WHERE sessionId = :sessionId ORDER BY mentionedAt DESC LIMIT :limit")
    suspend fun getRecentEvents(sessionId: String, limit: Int = 10): List<KnowledgeEvent>

    @Query("SELECT * FROM kg_events WHERE id = :id")
    suspend fun getEventById(id: String): KnowledgeEvent?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertEvent(event: KnowledgeEvent)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertEvents(events: List<KnowledgeEvent>)

    @Delete
    suspend fun deleteEvent(event: KnowledgeEvent)

    @Query("DELETE FROM kg_events WHERE sessionId = :sessionId")
    suspend fun deleteEventsBySession(sessionId: String)

    @Query("SELECT COUNT(*) FROM kg_events WHERE sessionId = :sessionId")
    suspend fun getEventCount(sessionId: String): Int

    @Query("SELECT COUNT(*) FROM kg_events")
    suspend fun getTotalEventCount(): Int

    @Query("SELECT * FROM kg_events ORDER BY importance DESC")
    suspend fun getAllEvents(): List<KnowledgeEvent>
}

/**
 * 知识事实 DAO
 */
@Dao
interface KnowledgeFactDao {
    @Query("SELECT * FROM kg_facts WHERE sessionId = :sessionId ORDER BY createdAt DESC")
    fun getFactsBySession(sessionId: String): Flow<List<KnowledgeFact>>

    @Query("SELECT * FROM kg_facts WHERE sessionId = :sessionId ORDER BY createdAt DESC")
    suspend fun getFactsBySessionOnce(sessionId: String): List<KnowledgeFact>

    @Query("SELECT * FROM kg_facts WHERE sessionId = :sessionId AND category = :category ORDER BY createdAt DESC")
    suspend fun getFactsByCategory(sessionId: String, category: FactCategory): List<KnowledgeFact>

    @Query("SELECT * FROM kg_facts WHERE sessionId = :sessionId AND content LIKE '%' || :query || '%' ORDER BY createdAt DESC")
    suspend fun searchFacts(sessionId: String, query: String): List<KnowledgeFact>

    @Query("SELECT * FROM kg_facts WHERE subjectEntityId = :entityId ORDER BY createdAt DESC")
    suspend fun getFactsBySubject(entityId: String): List<KnowledgeFact>

    @Query("SELECT * FROM kg_facts WHERE id = :id")
    suspend fun getFactById(id: String): KnowledgeFact?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertFact(fact: KnowledgeFact)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertFacts(facts: List<KnowledgeFact>)

    @Update
    suspend fun updateFact(fact: KnowledgeFact)

    @Query("UPDATE kg_facts SET verified = :verified WHERE id = :id")
    suspend fun setVerified(id: String, verified: Boolean)

    @Delete
    suspend fun deleteFact(fact: KnowledgeFact)

    @Query("DELETE FROM kg_facts WHERE sessionId = :sessionId")
    suspend fun deleteFactsBySession(sessionId: String)

    @Query("SELECT COUNT(*) FROM kg_facts WHERE sessionId = :sessionId")
    suspend fun getFactCount(sessionId: String): Int

    @Query("SELECT COUNT(*) FROM kg_facts")
    suspend fun getTotalFactCount(): Int

    @Query("SELECT * FROM kg_facts ORDER BY createdAt DESC")
    suspend fun getAllFacts(): List<KnowledgeFact>

    @Query("SELECT COUNT(*) FROM kg_facts WHERE sessionId = :sessionId AND verified = 1")
    suspend fun getVerifiedFactCount(sessionId: String): Int
}

/**
 * 知识图谱会话元数据 DAO
 */
@Dao
interface KgSessionMetaDao {
    @Query("SELECT * FROM kg_session_meta WHERE sessionId = :sessionId")
    suspend fun getMeta(sessionId: String): KgSessionMeta?

    @Query("SELECT * FROM kg_session_meta WHERE sessionId = :sessionId")
    fun getMetaFlow(sessionId: String): Flow<KgSessionMeta?>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertMeta(meta: KgSessionMeta)

    @Update
    suspend fun updateMeta(meta: KgSessionMeta)

    @Query("UPDATE kg_session_meta SET lastExtractedAt = :timestamp, lastMessageId = :messageId WHERE sessionId = :sessionId")
    suspend fun updateExtractionProgress(sessionId: String, timestamp: Long, messageId: String)

    @Query("UPDATE kg_session_meta SET entityCount = :count, relationCount = :relationCount WHERE sessionId = :sessionId")
    suspend fun updateCounts(sessionId: String, count: Int, relationCount: Int)

    @Query("UPDATE kg_session_meta SET isEnabled = :enabled WHERE sessionId = :sessionId")
    suspend fun setEnabled(sessionId: String, enabled: Boolean)

    @Delete
    suspend fun deleteMeta(meta: KgSessionMeta)

    @Query("DELETE FROM kg_session_meta WHERE sessionId = :sessionId")
    suspend fun deleteMetaBySession(sessionId: String)
}

/**
 * 嵌入向量 DAO
 */
@Dao
interface EmbeddingDao {
    @Query("SELECT * FROM kg_embeddings WHERE sessionId = :sessionId")
    suspend fun getEmbeddingsBySession(sessionId: String): List<EntityEmbedding>

    @Query("SELECT * FROM kg_embeddings WHERE entityId = :entityId")
    suspend fun getEmbedding(entityId: String): EntityEmbedding?

    @Query("SELECT * FROM kg_embeddings WHERE entityId IN (:entityIds)")
    suspend fun getEmbeddingsByEntityIds(entityIds: List<String>): List<EntityEmbedding>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertEmbedding(embedding: EntityEmbedding)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertEmbeddings(embeddings: List<EntityEmbedding>)

    @Query("DELETE FROM kg_embeddings WHERE entityId = :entityId")
    suspend fun deleteEmbedding(entityId: String)

    @Query("DELETE FROM kg_embeddings WHERE sessionId = :sessionId")
    suspend fun deleteEmbeddingsBySession(sessionId: String)

    @Query("DELETE FROM kg_embeddings WHERE entityId IN (:entityIds)")
    suspend fun deleteEmbeddingsByEntityIds(entityIds: List<String>)

    @Query("SELECT COUNT(*) FROM kg_embeddings WHERE sessionId = :sessionId")
    suspend fun getEmbeddingCount(sessionId: String): Int
}

/**
 * 事实向量嵌入 DAO
 */
@Dao
interface FactEmbeddingDao {
    @Query("SELECT * FROM kg_fact_embeddings WHERE sessionId = :sessionId")
    suspend fun getEmbeddingsBySession(sessionId: String): List<FactEmbedding>

    @Query("SELECT * FROM kg_fact_embeddings WHERE factId = :factId")
    suspend fun getEmbedding(factId: String): FactEmbedding?

    @Query("SELECT * FROM kg_fact_embeddings WHERE factId IN (:factIds)")
    suspend fun getEmbeddingsByFactIds(factIds: List<String>): List<FactEmbedding>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertEmbedding(embedding: FactEmbedding)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertEmbeddings(embeddings: List<FactEmbedding>)

    @Query("DELETE FROM kg_fact_embeddings WHERE factId = :factId")
    suspend fun deleteEmbedding(factId: String)

    @Query("DELETE FROM kg_fact_embeddings WHERE sessionId = :sessionId")
    suspend fun deleteEmbeddingsBySession(sessionId: String)

    @Query("SELECT COUNT(*) FROM kg_fact_embeddings WHERE sessionId = :sessionId")
    suspend fun getEmbeddingCount(sessionId: String): Int
}
