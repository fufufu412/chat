package com.example.chat.infra.storage

import androidx.room.*
import kotlinx.coroutines.flow.Flow

@Entity(
    tableName = "token_usage_records",
    indices = [Index("callerTag"), Index("timestamp")]
)
data class TokenUsageEntity(
    @PrimaryKey val id: String,
    @ColumnInfo(name = "callerTag") val callerTag: String,
    @ColumnInfo(name = "model") val model: String,
    @ColumnInfo(name = "promptTokens") val promptTokens: Int,
    @ColumnInfo(name = "completionTokens") val completionTokens: Int,
    @ColumnInfo(name = "totalTokens") val totalTokens: Int,
    @ColumnInfo(name = "durationMs") val durationMs: Long,
    @ColumnInfo(name = "timestamp") val timestamp: Long
)

data class TokenCategorySummary(
    val category: String,
    val total: Long,
    val prompt: Long,
    val completion: Long,
    val callCount: Int
)

@Dao
interface TokenUsageDao {
    @Insert
    suspend fun insert(record: TokenUsageEntity)

    @Query("""
        SELECT
            CASE
                WHEN callerTag LIKE 'subagent:%' THEN 'subagent'
                WHEN callerTag LIKE 'orchestrator:%' THEN 'orchestrator'
                ELSE callerTag
            END as category,
            SUM(totalTokens) as total,
            SUM(promptTokens) as prompt,
            SUM(completionTokens) as completion,
            COUNT(*) as callCount
        FROM token_usage_records
        GROUP BY category
        ORDER BY total DESC
    """)
    suspend fun getUsageByCategory(): List<TokenCategorySummary>

    @Query("""
        SELECT
            SUBSTR(callerTag, 10) as category,
            SUM(totalTokens) as total,
            SUM(promptTokens) as prompt,
            SUM(completionTokens) as completion,
            COUNT(*) as callCount
        FROM token_usage_records
        WHERE callerTag LIKE 'subagent:%'
        GROUP BY callerTag
        ORDER BY total DESC
    """)
    suspend fun getSubAgentUsageBySkill(): List<TokenCategorySummary>

    @Query("""
        SELECT
            CASE
                WHEN callerTag = 'orchestrator' THEN 'legacy'
                ELSE SUBSTR(callerTag, 14)
            END as category,
            SUM(totalTokens) as total,
            SUM(promptTokens) as prompt,
            SUM(completionTokens) as completion,
            COUNT(*) as callCount
        FROM token_usage_records
        WHERE callerTag = 'orchestrator' OR callerTag LIKE 'orchestrator:%'
        GROUP BY category
        ORDER BY total DESC
    """)
    suspend fun getOrchestratorUsageByStage(): List<TokenCategorySummary>

    @Query("SELECT COALESCE(SUM(totalTokens), 0) FROM token_usage_records")
    suspend fun getTotalTokens(): Long

    @Query("SELECT COALESCE(SUM(totalTokens), 0) FROM token_usage_records WHERE timestamp >= :todayStart")
    suspend fun getTodayTokens(todayStart: Long): Long

    @Query("SELECT COUNT(*) FROM token_usage_records")
    suspend fun getTotalCallCount(): Int

    @Query("DELETE FROM token_usage_records")
    suspend fun deleteAll()

    // ==================== Flow 版本（实时观察） ====================

    @Query("SELECT COALESCE(SUM(totalTokens), 0) FROM token_usage_records")
    fun observeTotalTokens(): Flow<Long>

    @Query("SELECT COUNT(*) FROM token_usage_records")
    fun observeTotalCallCount(): Flow<Int>

    @Query("SELECT COALESCE(SUM(totalTokens), 0) FROM token_usage_records WHERE timestamp >= :todayStart")
    fun observeTodayTokens(todayStart: Long): Flow<Long>

    @Query("""
        SELECT
            CASE
                WHEN callerTag LIKE 'subagent:%' THEN 'subagent'
                WHEN callerTag LIKE 'orchestrator:%' THEN 'orchestrator'
                ELSE callerTag
            END as category,
            SUM(totalTokens) as total,
            SUM(promptTokens) as prompt,
            SUM(completionTokens) as completion,
            COUNT(*) as callCount
        FROM token_usage_records
        GROUP BY category
        ORDER BY total DESC
    """)
    fun observeUsageByCategory(): Flow<List<TokenCategorySummary>>

    @Query("""
        SELECT
            CASE
                WHEN callerTag = 'orchestrator' THEN 'legacy'
                ELSE SUBSTR(callerTag, 14)
            END as category,
            SUM(totalTokens) as total,
            SUM(promptTokens) as prompt,
            SUM(completionTokens) as completion,
            COUNT(*) as callCount
        FROM token_usage_records
        WHERE callerTag = 'orchestrator' OR callerTag LIKE 'orchestrator:%'
        GROUP BY category
        ORDER BY total DESC
    """)
    fun observeOrchestratorUsageByStage(): Flow<List<TokenCategorySummary>>

    @Query("""
        SELECT
            SUBSTR(callerTag, 10) as category,
            SUM(totalTokens) as total,
            SUM(promptTokens) as prompt,
            SUM(completionTokens) as completion,
            COUNT(*) as callCount
        FROM token_usage_records
        WHERE callerTag LIKE 'subagent:%'
        GROUP BY callerTag
        ORDER BY total DESC
    """)
    fun observeSubAgentUsageBySkill(): Flow<List<TokenCategorySummary>>
}
