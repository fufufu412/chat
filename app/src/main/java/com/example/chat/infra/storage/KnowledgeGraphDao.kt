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

    @Query("SELECT * FROM kg_entities WHERE sessionId = :sessionId ORDER BY lastMentionedAt DESC LIMIT 1")
    suspend fun getMostRecentEntity(sessionId: String): KnowledgeEntity?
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

    @Query("SELECT EXISTS(SELECT 1 FROM kg_relations WHERE sourceEntityId = :sourceId AND targetEntityId = :targetId LIMIT 1)")
    suspend fun relationExists(sourceId: String, targetId: String): Boolean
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
