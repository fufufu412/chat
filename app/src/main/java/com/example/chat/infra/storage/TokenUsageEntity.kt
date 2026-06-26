package com.example.chat.infra.storage

import androidx.room.*
import kotlinx.coroutines.flow.Flow

@Entity(
    tableName = "token_usage_records",
    indices = [Index("callerTag"), Index("timestamp"), Index("provider")]
)
data class TokenUsageEntity(
    @PrimaryKey val id: String,
    @ColumnInfo(name = "callerTag") val callerTag: String,
    @ColumnInfo(name = "model") val model: String,
    @ColumnInfo(name = "provider") val provider: String = "",
    @ColumnInfo(name = "promptTokens") val promptTokens: Int,
    @ColumnInfo(name = "completionTokens") val completionTokens: Int,
    @ColumnInfo(name = "totalTokens") val totalTokens: Int,
    @ColumnInfo(name = "durationMs") val durationMs: Long,
    @ColumnInfo(name = "timestamp") val timestamp: Long,
    /** 本次 prompt 中命中服务端缓存的 token 数（OpenAI / DeepSeek / Anthropic 三种字段已聚合） */
    @ColumnInfo(name = "cachedTokens", defaultValue = "0") val cachedTokens: Int = 0,
    /** 本次新写入缓存的 token 数（仅 Anthropic 风格 API 会上报） */
    @ColumnInfo(name = "cacheCreatedTokens", defaultValue = "0") val cacheCreatedTokens: Int = 0
)

data class TokenCategorySummary(
    val category: String,
    val total: Long,
    val prompt: Long,
    val completion: Long,
    val callCount: Int
)

/**
 * 服务端 prompt cache 聚合统计（一次 SELECT 算完，避免多次 round-trip）。
 *
 * @property cachedTokens 该时间范围内被服务端复用的 token 总数
 * @property cacheCreatedTokens 该时间范围内新写入缓存的 token 总数
 * @property promptTokens 分母（用于算 hit rate）
 * @property callCount 调用次数
 */
data class CacheStats(
    val cachedTokens: Long,
    val cacheCreatedTokens: Long,
    val promptTokens: Long,
    val callCount: Int
) {
    /** 缓存命中率（0.0~1.0） */
    val hitRate: Float
        get() = if (promptTokens > 0) cachedTokens.toFloat() / promptTokens else 0f

    /** 节省的 prompt token 比例（命中 + 新写入 都算"省"） */
    val savedRate: Float
        get() = if (promptTokens > 0) (cachedTokens + cacheCreatedTokens).toFloat() / promptTokens else 0f
}

/**
 * 按 provider 拆分的 cache 统计（用于"换模型后命中率变化"面板）。
 */
data class ProviderCacheStats(
    val provider: String,
    val cachedTokens: Long,
    val cacheCreatedTokens: Long,
    val promptTokens: Long,
    val callCount: Int
) {
    val hitRate: Float
        get() = if (promptTokens > 0) cachedTokens.toFloat() / promptTokens else 0f
}

/**
 * 按 provider 拆分的 token 用量统计（用于 Token 消耗按 Provider 分组展示）。
 */
data class ProviderTokenSummary(
    val provider: String,
    val total: Long,
    val prompt: Long,
    val completion: Long,
    val callCount: Int
)

/**
 * 按日期分组的用量数据
 */
data class DailyTokenUsage(
    val date: String,      // 日期字符串 "MM-dd"
    val timestamp: Long,   // 日期起始时间戳（用于排序）
    val totalTokens: Long,
    val promptTokens: Long,
    val completionTokens: Long,
    val callCount: Int
)

/**
 * 按小时分组的用量数据（用于今日趋势图）
 */
data class HourlyTokenUsage(
    val hour: String,      // 小时字符串 "HH:00"
    val timestamp: Long,   // 小时起始时间戳（用于排序）
    val totalTokens: Long,
    val promptTokens: Long,
    val completionTokens: Long,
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

    // ==================== 按时间范围查询 ====================

    /** 获取指定时间范围内的总 token 数 */
    @Query("SELECT COALESCE(SUM(totalTokens), 0) FROM token_usage_records WHERE timestamp >= :startTime AND timestamp < :endTime")
    suspend fun getTokensInRange(startTime: Long, endTime: Long): Long

    /** 获取指定时间范围内的调用次数 */
    @Query("SELECT COUNT(*) FROM token_usage_records WHERE timestamp >= :startTime AND timestamp < :endTime")
    suspend fun getCallCountInRange(startTime: Long, endTime: Long): Int

    /** 获取指定时间范围内的分类用量 */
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
        WHERE timestamp >= :startTime AND timestamp < :endTime
        GROUP BY category
        ORDER BY total DESC
    """)
    suspend fun getUsageByCategoryInRange(startTime: Long, endTime: Long): List<TokenCategorySummary>

    /** 按日期分组获取用量（用于折线图） */
    @Query("""
        SELECT
            strftime('%m-%d', datetime(timestamp / 1000, 'unixepoch', 'localtime')) as date,
            (timestamp - (timestamp % 86400000)) as timestamp,
            SUM(totalTokens) as totalTokens,
            SUM(promptTokens) as promptTokens,
            SUM(completionTokens) as completionTokens,
            COUNT(*) as callCount
        FROM token_usage_records
        WHERE timestamp >= :startTime AND timestamp < :endTime
        GROUP BY date
        ORDER BY timestamp ASC
    """)
    suspend fun getDailyUsageInRange(startTime: Long, endTime: Long): List<DailyTokenUsage>

    // ==================== Flow 版本（实时观察） ====================

    @Query("SELECT COALESCE(SUM(totalTokens), 0) FROM token_usage_records")
    fun observeTotalTokens(): Flow<Long>

    @Query("SELECT COUNT(*) FROM token_usage_records")
    fun observeTotalCallCount(): Flow<Int>

    @Query("SELECT COALESCE(SUM(totalTokens), 0) FROM token_usage_records WHERE timestamp >= :todayStart")
    fun observeTodayTokens(todayStart: Long): Flow<Long>

    // ==================== Prompt cache 命中率统计 ====================

    /** 时间范围内的 cache 聚合（一次 SELECT 算完） */
    @Query("""
        SELECT
            COALESCE(SUM(cachedTokens), 0)        AS cachedTokens,
            COALESCE(SUM(cacheCreatedTokens), 0)   AS cacheCreatedTokens,
            COALESCE(SUM(promptTokens), 0)         AS promptTokens,
            COUNT(*)                               AS callCount
        FROM token_usage_records
        WHERE timestamp >= :startTime AND timestamp < :endTime
    """)
    fun observeCacheStatsInRange(startTime: Long, endTime: Long): Flow<CacheStats>

    /** 时间范围内按 provider 拆分的 cache 聚合 */
    @Query("""
        SELECT
            COALESCE(NULLIF(provider, ''), 'unknown') AS provider,
            COALESCE(SUM(cachedTokens), 0)        AS cachedTokens,
            COALESCE(SUM(cacheCreatedTokens), 0)   AS cacheCreatedTokens,
            COALESCE(SUM(promptTokens), 0)         AS promptTokens,
            COUNT(*)                               AS callCount
        FROM token_usage_records
        WHERE timestamp >= :startTime AND timestamp < :endTime
        GROUP BY provider
        ORDER BY cachedTokens DESC
    """)
    fun observeCacheStatsByProviderInRange(startTime: Long, endTime: Long): Flow<List<ProviderCacheStats>>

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

    /** 按日期分组获取用量（Flow 版本） */
    @Query("""
        SELECT
            strftime('%m-%d', datetime(timestamp / 1000, 'unixepoch', 'localtime')) as date,
            (timestamp - (timestamp % 86400000)) as timestamp,
            SUM(totalTokens) as totalTokens,
            SUM(promptTokens) as promptTokens,
            SUM(completionTokens) as completionTokens,
            COUNT(*) as callCount
        FROM token_usage_records
        WHERE timestamp >= :startTime AND timestamp < :endTime
        GROUP BY date
        ORDER BY timestamp ASC
    """)
    fun observeDailyUsageInRange(startTime: Long, endTime: Long): Flow<List<DailyTokenUsage>>

    /** 按小时分组获取用量（Flow 版本，用于今日趋势图） */
    @Query("""
        SELECT
            strftime('%H:00', datetime(timestamp / 1000, 'unixepoch', 'localtime')) as hour,
            (timestamp - (timestamp % 3600000)) as timestamp,
            SUM(totalTokens) as totalTokens,
            SUM(promptTokens) as promptTokens,
            SUM(completionTokens) as completionTokens,
            COUNT(*) as callCount
        FROM token_usage_records
        WHERE timestamp >= :startTime AND timestamp < :endTime
        GROUP BY hour
        ORDER BY timestamp ASC
    """)
    fun observeHourlyUsageInRange(startTime: Long, endTime: Long): Flow<List<HourlyTokenUsage>>

    /** 获取时间范围内的分类用量（Flow 版本） */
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
        WHERE timestamp >= :startTime AND timestamp < :endTime
        GROUP BY category
        ORDER BY total DESC
    """)
    fun observeUsageByCategoryInRange(startTime: Long, endTime: Long): Flow<List<TokenCategorySummary>>

    /** 获取时间范围内的总 token 数（Flow 版本） */
    @Query("SELECT COALESCE(SUM(totalTokens), 0) FROM token_usage_records WHERE timestamp >= :startTime AND timestamp < :endTime")
    fun observeTokensInRange(startTime: Long, endTime: Long): Flow<Long>

    /** 获取时间范围内的调用次数（Flow 版本） */
    @Query("SELECT COUNT(*) FROM token_usage_records WHERE timestamp >= :startTime AND timestamp < :endTime")
    fun observeCallCountInRange(startTime: Long, endTime: Long): Flow<Int>

    /** 获取时间范围内的编排器阶段用量（Flow 版本） */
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
        WHERE (callerTag = 'orchestrator' OR callerTag LIKE 'orchestrator:%')
          AND timestamp >= :startTime AND timestamp < :endTime
        GROUP BY category
        ORDER BY total DESC
    """)
    fun observeOrchestratorUsageByStageInRange(startTime: Long, endTime: Long): Flow<List<TokenCategorySummary>>

    /** 时间范围内按 provider 拆分的 token 用量统计 */
    @Query("""
        SELECT
            COALESCE(NULLIF(provider, ''), 'unknown') AS provider,
            SUM(totalTokens) as total,
            SUM(promptTokens) as prompt,
            SUM(completionTokens) as completion,
            COUNT(*) as callCount
        FROM token_usage_records
        WHERE timestamp >= :startTime AND timestamp < :endTime
        GROUP BY provider
        ORDER BY total DESC
    """)
    fun observeTokenByProviderInRange(startTime: Long, endTime: Long): Flow<List<ProviderTokenSummary>>

    /** 获取时间范围内的子Agent用量（Flow 版本） */
    @Query("""
        SELECT
            SUBSTR(callerTag, 10) as category,
            SUM(totalTokens) as total,
            SUM(promptTokens) as prompt,
            SUM(completionTokens) as completion,
            COUNT(*) as callCount
        FROM token_usage_records
        WHERE callerTag LIKE 'subagent:%'
          AND timestamp >= :startTime AND timestamp < :endTime
        GROUP BY callerTag
        ORDER BY total DESC
    """)
    fun observeSubAgentUsageBySkillInRange(startTime: Long, endTime: Long): Flow<List<TokenCategorySummary>>

    // ==================== 按单个 Provider 过滤（用于 Token 详情页） ====================

    /** 指定 provider + 时间范围的 token 总数 */
    @Query("SELECT COALESCE(SUM(totalTokens), 0) FROM token_usage_records WHERE provider = :provider AND timestamp >= :startTime AND timestamp < :endTime")
    fun observeTokensByProviderInRange(provider: String, startTime: Long, endTime: Long): Flow<Long>

    /** 指定 provider + 时间范围的调用次数 */
    @Query("SELECT COUNT(*) FROM token_usage_records WHERE provider = :provider AND timestamp >= :startTime AND timestamp < :endTime")
    fun observeCallCountByProviderInRange(provider: String, startTime: Long, endTime: Long): Flow<Int>

    /** 指定 provider + 时间范围的分类用量 */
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
        WHERE provider = :provider AND timestamp >= :startTime AND timestamp < :endTime
        GROUP BY category
        ORDER BY total DESC
    """)
    fun observeUsageByCategoryAndProviderInRange(provider: String, startTime: Long, endTime: Long): Flow<List<TokenCategorySummary>>

    /** 指定 provider + 时间范围的 cache 聚合 */
    @Query("""
        SELECT
            COALESCE(SUM(cachedTokens), 0)        AS cachedTokens,
            COALESCE(SUM(cacheCreatedTokens), 0)   AS cacheCreatedTokens,
            COALESCE(SUM(promptTokens), 0)         AS promptTokens,
            COUNT(*)                               AS callCount
        FROM token_usage_records
        WHERE provider = :provider AND timestamp >= :startTime AND timestamp < :endTime
    """)
    fun observeCacheStatsBySingleProviderInRange(provider: String, startTime: Long, endTime: Long): Flow<CacheStats>

    /** 指定 provider + 时间范围的按小时分组 */
    @Query("""
        SELECT
            strftime('%H:00', datetime(timestamp / 1000, 'unixepoch', 'localtime')) as hour,
            (timestamp - (timestamp % 3600000)) as timestamp,
            SUM(totalTokens) as totalTokens,
            SUM(promptTokens) as promptTokens,
            SUM(completionTokens) as completionTokens,
            COUNT(*) as callCount
        FROM token_usage_records
        WHERE provider = :provider AND timestamp >= :startTime AND timestamp < :endTime
        GROUP BY hour
        ORDER BY timestamp ASC
    """)
    fun observeHourlyUsageByProviderInRange(provider: String, startTime: Long, endTime: Long): Flow<List<HourlyTokenUsage>>

    /** 指定 provider + 时间范围的按日期分组 */
    @Query("""
        SELECT
            strftime('%m-%d', datetime(timestamp / 1000, 'unixepoch', 'localtime')) as date,
            (timestamp - (timestamp % 86400000)) as timestamp,
            SUM(totalTokens) as totalTokens,
            SUM(promptTokens) as promptTokens,
            SUM(completionTokens) as completionTokens,
            COUNT(*) as callCount
        FROM token_usage_records
        WHERE provider = :provider AND timestamp >= :startTime AND timestamp < :endTime
        GROUP BY date
        ORDER BY timestamp ASC
    """)
    fun observeDailyUsageByProviderInRange(provider: String, startTime: Long, endTime: Long): Flow<List<DailyTokenUsage>>
}
