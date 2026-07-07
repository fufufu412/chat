package com.example.chat.infra.storage

import android.content.Context
import android.os.Parcelable
import androidx.room.*
import kotlinx.coroutines.flow.Flow
import kotlinx.parcelize.Parcelize

/**
 * Chat database for persisting messages and sessions
 */
@Database(
    entities = [
        MessageEntity::class,
        SessionEntity::class,
        RoleEntity::class,
        CalendarEventEntity::class,
        TaskRuleEntity::class,
        KnowledgeEntity::class,
        KnowledgeRelation::class,
        KnowledgeEvent::class,
        KnowledgeFact::class,
        KgSessionMeta::class,
        EntityEmbedding::class,
        FactEmbedding::class,
        // V2 新增实体
        EntityAlias::class,
        EntityTag::class,
        MemoryCluster::class,
        MemoryPolicy::class,
        SharedMemory::class,
        EntityClusterRef::class,
        FactClusterRef::class,
        MessageLogEntity::class,
        // 行程实体
        com.example.chat.infra.scheduler.data.ItineraryEntity::class,
        // 对话示例实体
        ConversationExampleEntity::class,
        // Token 用量统计
        TokenUsageEntity::class,
        // 朋友圈帖子
        MomentsPostEntity::class
    ],
    version = 27,
    exportSchema = false
)
@TypeConverters(Converters::class)
abstract class ChatDatabase : RoomDatabase() {
    abstract fun messageDao(): MessageDao
    abstract fun sessionDao(): SessionDao
    abstract fun roleDao(): RoleDao
    abstract fun calendarEventDao(): CalendarEventDao
    abstract fun taskRuleDao(): TaskRuleDao
    abstract fun knowledgeEntityDao(): KnowledgeEntityDao
    abstract fun knowledgeRelationDao(): KnowledgeRelationDao
    abstract fun knowledgeEventDao(): KnowledgeEventDao
    abstract fun knowledgeFactDao(): KnowledgeFactDao
    abstract fun kgSessionMetaDao(): KgSessionMetaDao
    abstract fun embeddingDao(): EmbeddingDao
    abstract fun factEmbeddingDao(): FactEmbeddingDao
    // V2 新增 DAO
    abstract fun entityAliasDao(): EntityAliasDao
    abstract fun entityTagDao(): EntityTagDao
    abstract fun memoryClusterDao(): MemoryClusterDao
    abstract fun memoryPolicyDao(): MemoryPolicyDao
    abstract fun sharedMemoryDao(): SharedMemoryDao
    abstract fun messageLogDao(): MessageLogDao
    abstract fun itineraryDao(): com.example.chat.infra.scheduler.data.ItineraryDao
    // 对话示例 DAO
    abstract fun conversationExampleDao(): ConversationExampleDao
    // Token 用量统计 DAO
    abstract fun tokenUsageDao(): TokenUsageDao
    // 朋友圈帖子 DAO
    abstract fun momentsPostDao(): MomentsPostDao
}

/**
 * Message entity
 */
@Entity(
    tableName = "messages",
    foreignKeys = [
        ForeignKey(
            entity = SessionEntity::class,
            parentColumns = ["id"],
            childColumns = ["sessionId"],
            onDelete = ForeignKey.CASCADE
        )
    ],
    indices = [Index("sessionId"), Index("timestamp")]
)
data class MessageEntity(
    @PrimaryKey val id: String,
    @ColumnInfo(name = "sessionId") val sessionId: String,
    @ColumnInfo(name = "sender") val sender: String,
    @ColumnInfo(name = "type") val type: String,
    @ColumnInfo(name = "content") val content: String,
    @ColumnInfo(name = "timestamp") val timestamp: Long,
    @ColumnInfo(name = "metadata") val metadataJson: String? = null
)

/**
 * Session entity
 */
@Entity(tableName = "sessions")
data class SessionEntity(
    @PrimaryKey val id: String,
    @ColumnInfo(name = "title") val title: String?,
    @ColumnInfo(name = "createdAt") val createdAt: Long,
    @ColumnInfo(name = "updatedAt") val updatedAt: Long,
    @ColumnInfo(name = "roleId") val roleId: String? = null,
    @ColumnInfo(name = "isPinned") val isPinned: Boolean = false,
    @ColumnInfo(name = "draftText") val draftText: String? = null  // 草稿内容
)

/**
 * Role entity
 */
@Entity(tableName = "roles")
data class RoleEntity(
    @PrimaryKey val id: String,
    @ColumnInfo(name = "name") val name: String,
    @ColumnInfo(name = "description") val description: String,
    @ColumnInfo(name = "avatar") val avatar: String?,
    @ColumnInfo(name = "personalityJson") val personalityJson: String,
    @ColumnInfo(name = "promptTemplate") val promptTemplate: String,
    @ColumnInfo(name = "modelConfigJson") val modelConfigJson: String,
    @ColumnInfo(name = "personalityConfigJson") val personalityConfigJson: String? = null,  // 结构化人格配置
    @ColumnInfo(name = "referenceImagesJson") val referenceImagesJson: String? = null,  // 参考图配置
    @ColumnInfo(name = "isDefault") val isDefault: Boolean = false,
    @ColumnInfo(name = "isOfficialAccount") val isOfficialAccount: Boolean = false,
    @ColumnInfo(name = "createdAt") val createdAt: Long = System.currentTimeMillis()
)

/**
 * Message DAO
 */
@Dao
interface MessageDao {
    @Query("SELECT * FROM messages WHERE sessionId = :sessionId ORDER BY timestamp ASC")
    fun getMessagesBySession(sessionId: String): Flow<List<MessageEntity>>

    @Query("SELECT * FROM messages WHERE sessionId = :sessionId ORDER BY timestamp DESC LIMIT :limit")
    suspend fun getRecentMessages(sessionId: String, limit: Int): List<MessageEntity>

    @Query("SELECT * FROM messages WHERE id = :messageId")
    suspend fun getMessageById(messageId: String): MessageEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertMessage(message: MessageEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertMessages(messages: List<MessageEntity>)

    @Update
    suspend fun updateMessage(message: MessageEntity)

    @Delete
    suspend fun deleteMessage(message: MessageEntity)

    @Query("DELETE FROM messages WHERE id = :messageId")
    suspend fun deleteMessageById(messageId: String)

    @Query("DELETE FROM messages WHERE sessionId = :sessionId")
    suspend fun deleteMessagesBySession(sessionId: String)

    @Query("SELECT COUNT(*) FROM messages WHERE sessionId = :sessionId")
    suspend fun getMessageCount(sessionId: String): Int
}

/**
 * Session DAO
 */
@Dao
interface SessionDao {
    @Query("SELECT * FROM sessions ORDER BY updatedAt DESC")
    fun getAllSessions(): Flow<List<SessionEntity>>

    @Query("SELECT * FROM sessions WHERE isPinned = 1 ORDER BY updatedAt DESC")
    fun getPinnedSessions(): Flow<List<SessionEntity>>

    @Query("SELECT * FROM sessions WHERE id = :sessionId")
    suspend fun getSession(sessionId: String): SessionEntity?

    @Query("SELECT * FROM sessions WHERE roleId = :roleId ORDER BY updatedAt DESC LIMIT 1")
    suspend fun getSessionByRole(roleId: String): SessionEntity?

    @Query("SELECT * FROM sessions WHERE roleId = :roleId ORDER BY updatedAt DESC")
    fun getSessionsByRole(roleId: String): Flow<List<SessionEntity>>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertSession(session: SessionEntity)

    @Update
    suspend fun updateSession(session: SessionEntity)

    @Delete
    suspend fun deleteSession(session: SessionEntity)

    @Query("DELETE FROM sessions WHERE id = :sessionId")
    suspend fun deleteSessionById(sessionId: String)

    @Query("UPDATE sessions SET updatedAt = :timestamp WHERE id = :sessionId")
    suspend fun updateTimestamp(sessionId: String, timestamp: Long)

    @Query("UPDATE sessions SET draftText = :draftText WHERE id = :sessionId")
    suspend fun updateDraft(sessionId: String, draftText: String?)

    @Query("SELECT draftText FROM sessions WHERE id = :sessionId")
    suspend fun getDraft(sessionId: String): String?
}

/**
 * Role DAO
 */
@Dao
interface RoleDao {
    @Query("SELECT * FROM roles ORDER BY createdAt DESC")
    fun getAllRoles(): Flow<List<RoleEntity>>

    @Query("SELECT * FROM roles WHERE id = :roleId")
    suspend fun getRole(roleId: String): RoleEntity?

    @Query("SELECT * FROM roles WHERE isDefault = 1 LIMIT 1")
    suspend fun getDefaultRole(): RoleEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertRole(role: RoleEntity)

    @Update
    suspend fun updateRole(role: RoleEntity)

    @Delete
    suspend fun deleteRole(role: RoleEntity)

    @Query("DELETE FROM roles WHERE id = :roleId AND isDefault = 0")
    suspend fun deleteRoleById(roleId: String): Int
}

/**
 * Calendar Event entity - stores reminders with minute-level precision
 */
@Entity(
    tableName = "calendar_events",
    indices = [Index(value = ["eventTime"])]
)
data class CalendarEventEntity(
    @PrimaryKey val id: String,
    @ColumnInfo(name = "title") val title: String,
    @ColumnInfo(name = "content") val content: String,
    @ColumnInfo(name = "eventTime") val eventTime: Long,  // Timestamp in milliseconds
    @ColumnInfo(name = "createdAt") val createdAt: Long = System.currentTimeMillis(),
    @ColumnInfo(name = "isCompleted") val isCompleted: Boolean = false
)

/**
 * Calendar Event DAO
 */
@Dao
interface CalendarEventDao {
    @Query("SELECT * FROM calendar_events ORDER BY eventTime ASC")
    fun getAllEvents(): Flow<List<CalendarEventEntity>>

    @Query("SELECT * FROM calendar_events WHERE eventTime >= :startOfDay AND eventTime < :endOfDay ORDER BY eventTime ASC")
    fun getEventsForDay(startOfDay: Long, endOfDay: Long): Flow<List<CalendarEventEntity>>

    @Query("SELECT * FROM calendar_events WHERE id = :eventId")
    suspend fun getEventById(eventId: String): CalendarEventEntity?

    @Query("SELECT * FROM calendar_events WHERE eventTime >= :fromTime AND isCompleted = 0 ORDER BY eventTime ASC")
    suspend fun getUpcomingEvents(fromTime: Long): List<CalendarEventEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertEvent(event: CalendarEventEntity)

    @Update
    suspend fun updateEvent(event: CalendarEventEntity)

    @Delete
    suspend fun deleteEvent(event: CalendarEventEntity)

    @Query("DELETE FROM calendar_events WHERE id = :eventId")
    suspend fun deleteEventById(eventId: String)

    @Query("UPDATE calendar_events SET isCompleted = :completed WHERE id = :eventId")
    suspend fun setEventCompleted(eventId: String, completed: Boolean)
}

/**
 * Task rule entity for scheduled tasks
 */
@Entity(
    tableName = "task_rules",
    indices = [Index(value = ["roleId"]), Index(value = ["isEnabled"])]
)
data class TaskRuleEntity(
    @PrimaryKey val id: String,
    @ColumnInfo(name = "roleId") val roleId: String,
    @ColumnInfo(name = "name") val name: String,
    @ColumnInfo(name = "description") val description: String,
    @ColumnInfo(name = "triggerType") val triggerType: String,  // INTERVAL, CRON, SPECIFIC_TIME
    @ColumnInfo(name = "triggerConfig") val triggerConfig: String,  // JSON config
    @ColumnInfo(name = "actionType") val actionType: String,  // LLM_QUERY, MCP_TOOL_CALL
    @ColumnInfo(name = "actionConfig") val actionConfig: String,  // JSON config
    @ColumnInfo(name = "isEnabled") val isEnabled: Boolean = true,
    @ColumnInfo(name = "isRecurring") val isRecurring: Boolean = true,  // 是否重复执行
    @ColumnInfo(name = "createdAt") val createdAt: Long = System.currentTimeMillis(),
    @ColumnInfo(name = "lastTriggeredAt") val lastTriggeredAt: Long? = null,
    @ColumnInfo(name = "nextTriggerAt") val nextTriggerAt: Long? = null,
    @ColumnInfo(name = "failureCount") val failureCount: Int = 0,
    @ColumnInfo(name = "lastError") val lastError: String? = null
)

/**
 * Task Rule DAO
 */
@Dao
interface TaskRuleDao {
    @Query("SELECT * FROM task_rules ORDER BY createdAt DESC")
    fun getAllRules(): Flow<List<TaskRuleEntity>>

    @Query("SELECT * FROM task_rules WHERE isEnabled = 1 ORDER BY nextTriggerAt ASC")
    fun getEnabledRules(): Flow<List<TaskRuleEntity>>

    @Query("SELECT * FROM task_rules WHERE isEnabled = 1")
    suspend fun getEnabledRulesOnce(): List<TaskRuleEntity>

    @Query("SELECT * FROM task_rules WHERE id = :id")
    suspend fun getRuleById(id: String): TaskRuleEntity?

    @Query("SELECT * FROM task_rules WHERE roleId = :roleId")
    fun getRulesByRole(roleId: String): Flow<List<TaskRuleEntity>>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertRule(rule: TaskRuleEntity)

    @Update
    suspend fun updateRule(rule: TaskRuleEntity)

    @Delete
    suspend fun deleteRule(rule: TaskRuleEntity)

    @Query("DELETE FROM task_rules WHERE id = :id")
    suspend fun deleteRuleById(id: String)

    @Query("UPDATE task_rules SET isEnabled = :enabled WHERE id = :id")
    suspend fun setEnabled(id: String, enabled: Boolean)

    @Query("UPDATE task_rules SET lastTriggeredAt = :time, nextTriggerAt = :nextTime WHERE id = :id")
    suspend fun updateTriggerTimes(id: String, time: Long, nextTime: Long?)

    @Query("UPDATE task_rules SET failureCount = failureCount + 1, lastError = :error WHERE id = :id")
    suspend fun recordFailure(id: String, error: String)

    @Query("UPDATE task_rules SET failureCount = 0, lastError = NULL WHERE id = :id")
    suspend fun clearFailure(id: String)

    @Query("UPDATE task_rules SET nextTriggerAt = :nextTime WHERE id = :id")
    suspend fun updateNextTriggerTime(id: String, nextTime: Long)
}

// ========== V2 长期记忆 DAO ==========

/**
 * V2: 实体别名 DAO
 */
@Dao
interface EntityAliasDao {
    @Query("SELECT * FROM kg_entity_aliases WHERE entityId = :entityId")
    suspend fun getAliasesByEntity(entityId: String): List<EntityAlias>

    @Query("SELECT * FROM kg_entity_aliases WHERE alias = :alias LIMIT 1")
    suspend fun getByAlias(alias: String): EntityAlias?

    @Query("SELECT * FROM kg_entity_aliases WHERE entityId IN (SELECT entityId FROM kg_entity_aliases WHERE alias LIKE '%' || :keyword || '%')")
    suspend fun searchByAlias(keyword: String): List<EntityAlias>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insert(alias: EntityAlias)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertAll(aliases: List<EntityAlias>)

    @Delete
    suspend fun delete(alias: EntityAlias)

    @Query("DELETE FROM kg_entity_aliases WHERE entityId = :entityId")
    suspend fun deleteByEntity(entityId: String)
}

/**
 * V2: 实体标签 DAO
 */
@Dao
interface EntityTagDao {
    @Query("SELECT * FROM kg_entity_tags WHERE entityId = :entityId")
    suspend fun getTagsByEntity(entityId: String): List<EntityTag>

    @Query("SELECT * FROM kg_entity_tags WHERE tag = :tag")
    suspend fun getEntitiesByTag(tag: String): List<EntityTag>

    @Query("SELECT * FROM kg_entity_tags WHERE tagCategory = :category")
    suspend fun getTagsByCategory(category: TagCategory): List<EntityTag>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insert(tag: EntityTag)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertAll(tags: List<EntityTag>)

    @Delete
    suspend fun delete(tag: EntityTag)

    @Query("DELETE FROM kg_entity_tags WHERE entityId = :entityId")
    suspend fun deleteByEntity(entityId: String)

    @Query("DELETE FROM kg_entity_tags WHERE entityId = :entityId AND tag = :tag")
    suspend fun deleteTag(entityId: String, tag: String)
}

/**
 * V2: 记忆聚类 DAO
 */
@Dao
interface MemoryClusterDao {
    @Query("SELECT * FROM kg_memory_clusters WHERE sessionId = :sessionId ORDER BY importance DESC")
    suspend fun getClustersBySession(sessionId: String): List<MemoryCluster>

    @Query("SELECT * FROM kg_memory_clusters WHERE sessionId = :sessionId AND clusterType = :type ORDER BY importance DESC")
    suspend fun getClustersByType(sessionId: String, type: ClusterType): List<MemoryCluster>

    @Query("SELECT * FROM kg_memory_clusters WHERE id = :clusterId")
    suspend fun getClusterById(clusterId: String): MemoryCluster?

    @Query("SELECT * FROM kg_memory_clusters WHERE sessionId = :sessionId ORDER BY lastAccessedAt DESC LIMIT :limit")
    suspend fun getRecentlyAccessedClusters(sessionId: String, limit: Int): List<MemoryCluster>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insert(cluster: MemoryCluster)

    @Update
    suspend fun update(cluster: MemoryCluster)

    @Delete
    suspend fun delete(cluster: MemoryCluster)

    @Query("DELETE FROM kg_memory_clusters WHERE sessionId = :sessionId")
    suspend fun deleteBySession(sessionId: String)

    @Query("UPDATE kg_memory_clusters SET lastAccessedAt = :timestamp WHERE id = :clusterId")
    suspend fun updateLastAccessed(clusterId: String, timestamp: Long)

    @Query("UPDATE kg_memory_clusters SET entityCount = :count WHERE id = :clusterId")
    suspend fun updateEntityCount(clusterId: String, count: Int)

    @Query("UPDATE kg_memory_clusters SET factCount = :count WHERE id = :clusterId")
    suspend fun updateFactCount(clusterId: String, count: Int)
}

/**
 * V2: 记忆策略 DAO
 */
@Dao
interface MemoryPolicyDao {
    @Query("SELECT * FROM kg_memory_policy WHERE sessionId = :sessionId")
    suspend fun getPolicy(sessionId: String): MemoryPolicy?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insert(policy: MemoryPolicy)

    @Update
    suspend fun update(policy: MemoryPolicy)

    @Query("DELETE FROM kg_memory_policy WHERE sessionId = :sessionId")
    suspend fun delete(sessionId: String)

    @Query("UPDATE kg_memory_policy SET lastForgetRunAt = :timestamp WHERE sessionId = :sessionId")
    suspend fun updateLastForgetRun(sessionId: String, timestamp: Long)

    @Query("UPDATE kg_memory_policy SET forgottenEntityCount = forgottenEntityCount + :count WHERE sessionId = :sessionId")
    suspend fun incrementForgottenEntities(sessionId: String, count: Int)

    @Query("UPDATE kg_memory_policy SET forgottenFactCount = forgottenFactCount + :count WHERE sessionId = :sessionId")
    suspend fun incrementForgottenFacts(sessionId: String, count: Int)
}

/**
 * V2: 共享记忆 DAO
 */
@Dao
interface SharedMemoryDao {
    @Query("SELECT * FROM kg_shared_memories WHERE originalSessionId = :sessionId")
    suspend fun getSharedBySession(sessionId: String): List<SharedMemory>

    @Query("SELECT * FROM kg_shared_memories WHERE entityId = :entityId")
    suspend fun getSharedByEntity(entityId: String): List<SharedMemory>

    @Query("SELECT * FROM kg_shared_memories WHERE entityId = :entityId AND originalSessionId = :originalSessionId")
    suspend fun getShared(entityId: String, originalSessionId: String): SharedMemory?

    @Query("SELECT * FROM kg_shared_memories WHERE id = :id")
    suspend fun getSharedById(id: String): SharedMemory?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insert(shared: SharedMemory)

    @Update
    suspend fun update(shared: SharedMemory)

    @Delete
    suspend fun delete(shared: SharedMemory)

    @Query("DELETE FROM kg_shared_memories WHERE entityId = :entityId")
    suspend fun deleteByEntity(entityId: String)

    @Query("DELETE FROM kg_shared_memories WHERE originalSessionId = :sessionId")
    suspend fun deleteBySession(sessionId: String)
}

/**
 * Message Log Entity - stores HTTP request/response logs for debugging
 */
@Entity(
    tableName = "message_logs",
    indices = [Index("messageId"), Index("spanId")]
)
@Parcelize
data class MessageLogEntity(
    @PrimaryKey val id: String,
    @ColumnInfo(name = "messageId") val messageId: String,
    @ColumnInfo(name = "timestamp") val timestamp: Long,

    // Round info (for MCP multi-round tracking)
    // 0 = initial LLM call, 1+ = subsequent tool-result rounds
    @ColumnInfo(name = "roundIndex") val roundIndex: Int = 0,

    // Round type - identifies the operation type for this round
    @ColumnInfo(name = "roundType") val roundType: String = "INITIAL_CALL",

    // Request info (minimal - URL and method only)
    @ColumnInfo(name = "requestUrl") val requestUrl: String,
    @ColumnInfo(name = "requestMethod") val requestMethod: String,

    // Tool call summary (human-readable: "get_weather, send_email")
    @ColumnInfo(name = "toolCallSummary") val toolCallSummary: String? = null,

    // Response info
    @ColumnInfo(name = "responseStatusCode") val responseStatusCode: Int,
    // Response summary: first 200 chars of assistant message (truncated)
    @ColumnInfo(name = "responseSummary") val responseSummary: String? = null,

    // Processing info
    @ColumnInfo(name = "intentType") val intentType: String,
    @ColumnInfo(name = "modelUsed") val modelUsed: String,
    @ColumnInfo(name = "processingTimeMs") val processingTimeMs: Long,
    @ColumnInfo(name = "tokensUsed") val tokensUsed: Int,

    // Tool calls detail (serialized as JSON array, contains args and results)
    @ColumnInfo(name = "toolCallsJson") val toolCallsJson: String? = null,

    // Full content (optional, only stored when explicitly needed, e.g., errors)
    @ColumnInfo(name = "requestBody") val requestBody: String? = null,
    @ColumnInfo(name = "responseBody") val responseBody: String? = null,

    // Content hash for integrity check (SHA-256, first 16 chars)
    @ColumnInfo(name = "requestBodyHash") val requestBodyHash: String? = null,
    @ColumnInfo(name = "responseBodyHash") val responseBodyHash: String? = null,

    // 调用方标签，区分并行步骤来源（如 "orchestrator:planner:batch", "subagent:news_query"）
    @ColumnInfo(name = "callerTag", defaultValue = "") val callerTag: String = "",

    // Span 追踪字段（基于 Span 的可观测性系统）
    // spanId: 本 span 的唯一标识，用于构建执行树和日志排序
    @ColumnInfo(name = "spanId", defaultValue = "") val spanId: String = "",
    // parentSpanId: 父 span 的 ID，null 表示根 span，用于构建层级关系
    @ColumnInfo(name = "parentSpanId") val parentSpanId: String? = null,
    // spanKind: span 类型 (INTERNAL, LLM_CALL, TOOL_CALL)，用于 UI 过滤和图标显示
    @ColumnInfo(name = "spanKind", defaultValue = "INTERNAL") val spanKind: String = "INTERNAL",
    // depth: 嵌套深度，用于 UI 缩进展示。0=根, 1=子, 2=孙
    @ColumnInfo(name = "depth", defaultValue = "0") val depth: Int = 0
) : Parcelable

/**
 * Message Log DAO
 */
@Dao
interface MessageLogDao {
    @Query("SELECT * FROM message_logs WHERE messageId = :messageId ORDER BY timestamp ASC")
    suspend fun getLogsByMessage(messageId: String): List<MessageLogEntity>

    @Query("SELECT * FROM message_logs WHERE messageId = :messageId ORDER BY timestamp ASC")
    fun getLogsByMessageFlow(messageId: String): Flow<List<MessageLogEntity>>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertLog(log: MessageLogEntity)

    @Query("SELECT COUNT(*) FROM message_logs")
    suspend fun getLogCount(): Int

    @Query("SELECT * FROM message_logs ORDER BY timestamp DESC LIMIT 10")
    suspend fun getRecentLogs(): List<MessageLogEntity>

    @Delete
    suspend fun deleteLog(log: MessageLogEntity)

    @Query("DELETE FROM message_logs WHERE messageId = :messageId")
    suspend fun deleteLogsByMessage(messageId: String)

    @Query("DELETE FROM message_logs WHERE timestamp < :olderThan")
    suspend fun deleteOldLogs(olderThan: Long)

    @Query("DELETE FROM message_logs")
    suspend fun deleteAllLogs()
}
