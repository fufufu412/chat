package com.example.chat.infra.storage

import android.content.Context
import androidx.room.*
import kotlinx.coroutines.flow.Flow

/**
 * Chat database for persisting messages and sessions
 */
@Database(
    entities = [
        MessageEntity::class,
        SessionEntity::class,
        RoleEntity::class,
        MessageLogEntity::class,
        CalendarEventEntity::class,
        TaskRuleEntity::class,
        KnowledgeEntity::class,
        KnowledgeRelation::class,
        KnowledgeEvent::class,
        KnowledgeFact::class,
        KgSessionMeta::class,
        EntityEmbedding::class,
        FactEmbedding::class
    ],
    version = 10,
    exportSchema = false
)
@TypeConverters(Converters::class)
abstract class ChatDatabase : RoomDatabase() {
    abstract fun messageDao(): MessageDao
    abstract fun sessionDao(): SessionDao
    abstract fun roleDao(): RoleDao
    abstract fun messageLogDao(): MessageLogDao
    abstract fun calendarEventDao(): CalendarEventDao
    abstract fun taskRuleDao(): TaskRuleDao
    abstract fun knowledgeEntityDao(): KnowledgeEntityDao
    abstract fun knowledgeRelationDao(): KnowledgeRelationDao
    abstract fun knowledgeEventDao(): KnowledgeEventDao
    abstract fun knowledgeFactDao(): KnowledgeFactDao
    abstract fun kgSessionMetaDao(): KgSessionMetaDao
    abstract fun embeddingDao(): EmbeddingDao
    abstract fun factEmbeddingDao(): FactEmbeddingDao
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
    @ColumnInfo(name = "isPinned") val isPinned: Boolean = false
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

    @Query("SELECT * FROM messages WHERE sessionId = :sessionId ORDER BY timestamp ASC LIMIT :limit")
    suspend fun getRecentMessages(sessionId: String, limit: Int): List<MessageEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertMessage(message: MessageEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertMessages(messages: List<MessageEntity>)

    @Delete
    suspend fun deleteMessage(message: MessageEntity)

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
 * Message log entity - stores HTTP request/response logs for each bot message
 */
@Entity(
    tableName = "message_logs",
    indices = [Index("messageId")]
)
data class MessageLogEntity(
    @PrimaryKey val id: String,
    @ColumnInfo(name = "messageId") val messageId: String,
    @ColumnInfo(name = "timestamp") val timestamp: Long,

    // Request info
    @ColumnInfo(name = "requestUrl") val requestUrl: String,
    @ColumnInfo(name = "requestMethod") val requestMethod: String,
    @ColumnInfo(name = "requestHeaders") val requestHeadersJson: String,
    @ColumnInfo(name = "requestBody") val requestBody: String,

    // Response info
    @ColumnInfo(name = "responseStatusCode") val responseStatusCode: Int,
    @ColumnInfo(name = "responseHeadersJson") val responseHeadersJson: String,
    @ColumnInfo(name = "responseBody") val responseBody: String,

    // Processing info
    @ColumnInfo(name = "intentType") val intentType: String,
    @ColumnInfo(name = "modelUsed") val modelUsed: String,
    @ColumnInfo(name = "processingTimeMs") val processingTimeMs: Long,
    @ColumnInfo(name = "tokensUsed") val tokensUsed: Int,

    // Tool calls (serialized as JSON array)
    @ColumnInfo(name = "toolCallsJson") val toolCallsJson: String?
)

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
