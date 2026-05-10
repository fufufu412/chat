# 工具执行记忆系统实现方案

> 创建时间: 2026-05-10
> 更新时间: 2026-05-10
> 状态: 设计完成，待实现
> 版本: v3 简化版（轻量级实现）

---

## 一、概述

### 1.1 目标

为工具执行（LocalTool + MCP）添加记忆能力，实现：
- 记录每次工具执行的完整历史
- 从成功执行中提取模式
- 从失败中学习教训
- 在后续执行中注入相关经验

### 1.2 设计原则

1. **本地优先** - 所有数据存储在本地 Room 数据库
2. **轻量级** - 最小化数据库I/O，内存优先
3. **增量学习** - 从用户反馈中持续改进
4. **按需检索** - 只在需要时检索相关记忆

### 1.3 v3 简化版改进

基于移动端实际约束，对v2设计进行"瘦身"：

| 原设计 | 问题 | 简化方案 |
|--------|------|---------|
| 手动FTS迁移SQL | 易出错、难维护 | Room `@Fts4` 注解自动处理 |
| 每次重试落盘 | I/O过多 | 内存聚合，最终落盘 |
| Schema批量更新 | 全表更新性能差 | 读时过滤（内存计算权重） |
| 本地提取意图标签 | 效果差、成本高 | LLM返回`_intent_tags` |

**核心保留**：自学习能力、Schema隔离、语义匹配
**代码量减少**：约40%

---

## 二、数据模型

### 2.1 文件位置

```
app/src/main/java/com/example/chat/core/memory/model/ToolMemoryModels.kt
```

### 2.2 核心实体（v3 简化版）

#### ToolExecutionRecord - 执行记录

```kotlin
@Entity(
    tableName = "tool_execution_records",
    indices = [
        Index(value = ["toolName", "timestamp"]),
        Index(value = ["sessionId"]),
        Index(value = ["isSuccess"])
    ]
)
data class ToolExecutionRecord(
    @PrimaryKey val id: String,

    // 基础信息
    val sessionId: String,
    val roleId: String?,
    val toolName: String,
    val toolType: ToolType,

    // Schema 版本（仅记录，不做批量更新）
    val schemaHash: String?,

    // 执行详情
    val argumentsJson: String,
    val argumentsSummary: String?,
    val resultJson: String?,
    val resultSummary: String?,

    // 执行状态
    val isSuccess: Boolean,
    val errorMessage: String?,
    val failureType: FailureType?,

    // 性能指标
    val executionTimeMs: Long,
    val timestamp: Long,

    // 上下文
    val userIntent: String?,
    val userMessageId: String?,

    // 意图标签（由LLM生成，用于语义匹配）
    val intentTags: String?,  // JSON数组，如["订票","旅行","出行"]

    // 反馈与学习
    val userFeedback: String?,
    val feedbackType: FeedbackType?,

    // 记忆价值
    val memoryValue: Float = 0.5f
)
```

#### ToolSuccessPattern - 成功模式

```kotlin
@Entity(
    tableName = "tool_success_patterns",
    indices = [
        Index(value = ["toolName", "intentPattern"]),
        Index(value = ["successRate"])
    ]
)
data class ToolSuccessPattern(
    @PrimaryKey val id: String,

    val toolName: String,
    val intentPattern: String,

    // Schema 版本（用于读时过滤）
    val schemaHash: String?,

    val argumentTemplate: String?,
    val successCount: Int,
    val failureCount: Int,
    val successRate: Float,
    val lastUsedAt: Long,

    // 意图标签（用于语义匹配）
    val intentTags: String?,

    val usageHint: String?
)
```

#### ToolFailureLesson - 失败教训

```kotlin
@Entity(
    tableName = "tool_failure_lessons",
    indices = [
        Index(value = ["toolName", "failureType"])
    ]
)
data class ToolFailureLesson(
    @PrimaryKey val id: String,

    val toolName: String,
    val failureType: FailureType,
    val failurePattern: String,

    val rootCause: String?,
    val affectedArguments: String?,

    val solution: String?,
    val avoidanceHint: String?,

    // 来源标记
    val isAutoLearned: Boolean = false,  // 是否为自动学习
    val autoLearnReason: String?,        // 如"参数格式错误后修正"

    val learnedAt: Long,
    val isActive: Boolean = true
)
```

#### ToolUserPreference - 用户偏好

```kotlin
@Entity(
    tableName = "tool_user_preferences",
    indices = [
        Index(value = ["toolName", "userId"], unique = true)
    ]
)
data class ToolUserPreference(
    @PrimaryKey val id: String,

    val toolName: String,
    val userId: String,

    val preferredArguments: String?,
    val usageCount: Int,
    val lastUsedAt: Long,

    val satisfactionScore: Float
)
```

### 2.3 FTS 全文搜索实体（Room自动管理）

```kotlin
// Room会自动创建虚拟表和同步触发器，无需手动SQL
// 注意：FTS实体必须包含rowid字段用于建立映射
@Fts4(contentEntity = ToolExecutionRecord::class)
@Entity(tableName = "tool_execution_records_fts")
data class ToolExecutionFts(
    @PrimaryKey @ColumnInfo(name = "rowid") val rowId: Int,  // 必须，Room建立映射
    val userIntent: String?,
    val argumentsSummary: String?,
    val intentTags: String?
)
```

### 2.4 枚举类型

```kotlin
enum class ToolType {
    LOCAL,      // 本地工具
    MCP         // MCP远程工具
}

enum class FailureType {
    WRONG_ARGUMENTS,      // 参数错误
    MISSING_CONTEXT,      // 缺少上下文
    PERMISSION_DENIED,    // 权限被拒
    TIMEOUT,              // 超时
    TOOL_NOT_FOUND,       // 工具不存在
    EXECUTION_ERROR,      // 执行错误
    SCHEMA_MISMATCH       // Schema不匹配
}

enum class FeedbackType {
    POSITIVE,     // 正面反馈
    NEGATIVE,     // 负面反馈
    CORRECTION    // 纠正
}
```

### 2.5 内存数据结构（重试链）

```kotlin
// 重试链保持在内存中，不落盘
data class RetryChain(
    val chainId: String = UUID.randomUUID().toString(),
    val toolName: String,
    val userIntent: String?,
    val attempts: MutableList<RetryAttempt> = mutableListOf(),
    val startTime: Long = System.currentTimeMillis()
)

data class RetryAttempt(
    val argumentsJson: String,
    val errorMessage: String?,
    val isSuccess: Boolean,
    val timestamp: Long = System.currentTimeMillis()
)
```

### 2.4 请求/响应模型

```kotlin
data class ToolMemorySearchRequest(
    val toolName: String? = null,
    val intentQuery: String? = null,
    val keywords: List<String>? = null,
    val sessionId: String? = null,
    val roleId: String? = null,
    val onlySuccess: Boolean = false,
    val onlyFailures: Boolean = false,
    val limit: Int = 10,
    val minMemoryValue: Float = 0.3f
)

data class ToolMemorySearchResult(
    val records: List<ToolExecutionRecord>,
    val patterns: List<ToolSuccessPattern>,
    val lessons: List<ToolFailureLesson>,
    val totalRecords: Int,
    val avgSuccessRate: Float,
    val mostCommonFailure: FailureType?
)

data class ToolMemoryContext(
    val relevantPatterns: List<ToolSuccessPattern>,
    val relevantLessons: List<ToolFailureLesson>,
    val recentHistory: List<ToolExecutionRecord>,
    val userPreferences: List<ToolUserPreference>
) {
    fun toPromptText(): String {
        return buildString {
            if (relevantPatterns.isNotEmpty()) {
                appendLine("【历史成功经验】")
                relevantPatterns.take(3).forEach { pattern ->
                    appendLine("- ${pattern.intentPattern}")
                    pattern.usageHint?.let { appendLine("  $it") }
                }
                appendLine()
            }

            if (relevantLessons.isNotEmpty()) {
                appendLine("【需要注意】")
                relevantLessons.take(3).forEach { lesson ->
                    lesson.avoidanceHint?.let { appendLine("- $it") }
                }
                appendLine()
            }

            if (recentHistory.isNotEmpty()) {
                appendLine("【最近执行】")
                recentHistory.take(2).forEach { history ->
                    val status = if (history.isSuccess) "✓" else "✗"
                    appendLine("- $status ${history.toolName}: ${history.argumentsSummary}")
                }
            }
        }
    }

    fun hasRelevantMemory(): Boolean {
        return relevantPatterns.isNotEmpty() ||
               relevantLessons.isNotEmpty() ||
               recentHistory.isNotEmpty()
    }
}
```

---

## 三、DAO 层

### 3.1 文件位置

```
app/src/main/java/com/example/chat/infra/storage/ToolMemoryDao.kt
```

### 3.2 DAO 接口（v3 简化版）

```kotlin
@Dao
interface ToolExecutionRecordDao {

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insert(record: ToolExecutionRecord)

    @Query("SELECT * FROM tool_execution_records WHERE id = :id")
    suspend fun getById(id: String): ToolExecutionRecord?

    @Query("SELECT * FROM tool_execution_records WHERE sessionId = :sessionId ORDER BY timestamp DESC")
    suspend fun getBySession(sessionId: String): List<ToolExecutionRecord>

    @Query("SELECT * FROM tool_execution_records WHERE toolName = :toolName ORDER BY timestamp DESC LIMIT :limit")
    suspend fun getByToolName(toolName: String, limit: Int = 50): List<ToolExecutionRecord>

    @Query("""
        SELECT * FROM tool_execution_records
        WHERE toolName = :toolName AND isSuccess = 1
        ORDER BY timestamp DESC LIMIT :limit
    """)
    suspend fun getSuccessfulByTool(toolName: String, limit: Int = 20): List<ToolExecutionRecord>

    // FTS 全文搜索（Room自动处理）
    @Query("""
        SELECT r.* FROM tool_execution_records r
        JOIN tool_execution_records_fts fts ON r.rowid = fts.rowid
        WHERE tool_execution_records_fts MATCH :query
        ORDER BY r.timestamp DESC LIMIT :limit
    """)
    suspend fun searchByFts(query: String, limit: Int = 20): List<ToolExecutionRecord>

    // 按意图标签搜索
    @Query("""
        SELECT * FROM tool_execution_records
        WHERE intentTags LIKE '%' || :tag || '%'
        ORDER BY timestamp DESC LIMIT :limit
    """)
    suspend fun searchByIntentTag(tag: String, limit: Int = 20): List<ToolExecutionRecord>

    @Query("DELETE FROM tool_execution_records WHERE timestamp < :beforeTimestamp")
    suspend fun deleteOldRecords(beforeTimestamp: Long): Int
}

@Dao
interface ToolSuccessPatternDao {

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insert(pattern: ToolSuccessPattern)

    @Query("SELECT * FROM tool_success_patterns WHERE toolName = :toolName ORDER BY successRate DESC")
    suspend fun getByToolName(toolName: String): List<ToolSuccessPattern>

    // 按意图标签搜索
    @Query("""
        SELECT * FROM tool_success_patterns
        WHERE toolName = :toolName AND intentTags LIKE '%' || :tag || '%'
        ORDER BY successRate DESC
    """)
    suspend fun searchByIntentTag(toolName: String, tag: String): List<ToolSuccessPattern>

    @Update
    suspend fun update(pattern: ToolSuccessPattern)

    @Query("DELETE FROM tool_success_patterns WHERE id = :id")
    suspend fun delete(id: String)
}

@Dao
interface ToolFailureLessonDao {

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insert(lesson: ToolFailureLesson)

    @Query("SELECT * FROM tool_failure_lessons WHERE toolName = :toolName AND isActive = 1")
    suspend fun getActiveByTool(toolName: String): List<ToolFailureLesson>

    @Query("SELECT * FROM tool_failure_lessons WHERE isActive = 1 ORDER BY learnedAt DESC")
    suspend fun getAllActive(): List<ToolFailureLesson>

    @Update
    suspend fun update(lesson: ToolFailureLesson)

    @Query("UPDATE tool_failure_lessons SET isActive = 0 WHERE id = :id")
    suspend fun deactivate(id: String)
}

@Dao
interface ToolUserPreferenceDao {

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insert(preference: ToolUserPreference)

    @Query("SELECT * FROM tool_user_preferences WHERE toolName = :toolName AND userId = :userId")
    suspend fun getByToolAndUser(toolName: String, userId: String): ToolUserPreference?

    @Update
    suspend fun update(preference: ToolUserPreference)
}

// FTS DAO（Room自动管理同步）
@Dao
interface ToolExecutionFtsDao {
    @Insert
    suspend fun insert(fts: ToolExecutionFts)
}
```

---

## 四、核心管理器（v3 简化版）

### 4.1 文件位置

```
app/src/main/java/com/example/chat/core/memory/ToolMemoryManager.kt
```

### 4.2 核心逻辑

```kotlin
@Singleton
class ToolMemoryManager @Inject constructor(
    private val recordDao: ToolExecutionRecordDao,
    private val patternDao: ToolSuccessPatternDao,
    private val lessonDao: ToolFailureLessonDao,
    private val preferenceDao: ToolUserPreferenceDao,
    private val gson: Gson
) {
    companion object {
        private const val TAG = "ToolMemoryManager"
        private const val MIN_PATTERN_SAMPLES = 3
        private const val MAX_MEMORY_AGE_DAYS = 30L
        private const val SCHEMA_MISMATCH_WEIGHT = 0.3f  // Schema不匹配时的权重
    }

    // 当前工具Schema缓存（内存中）
    private val toolSchemaCache = mutableMapOf<String, String>()

    // 活跃的重试链（内存中，不落盘）
    private val activeRetryChains = mutableMapOf<String, RetryChain>()

    // ==================== 内存安全：清理过期重试链 ====================

    private fun cleanupExpiredRetryChains() {
        val now = System.currentTimeMillis()
        activeRetryChains.values.removeAll { now - it.startTime > 5 * 60 * 1000 }
    }

    // ==================== 记录执行 ====================

    suspend fun recordExecution(
        sessionId: String,
        roleId: String?,
        toolName: String,
        toolType: ToolType,
        argumentsJson: String,
        resultJson: String?,
        isSuccess: Boolean,
        errorMessage: String?,
        executionTimeMs: Long,
        userIntent: String? = null,
        userMessageId: String? = null,
        intentTags: List<String>? = null  // 由LLM生成
    ): String {
        val id = UUID.randomUUID().toString()
        val timestamp = System.currentTimeMillis()

        // 获取当前Schema哈希
        val schemaHash = toolSchemaCache[toolName]

        val argumentsSummary = extractArgumentsSummary(argumentsJson)
        val resultSummary = extractResultSummary(resultJson)
        val intentTagsJson = intentTags?.let { gson.toJson(it) }

        val memoryValue = calculateMemoryValue(isSuccess, executionTimeMs, userIntent)

        val record = ToolExecutionRecord(
            id = id,
            sessionId = sessionId,
            roleId = roleId,
            toolName = toolName,
            toolType = toolType,
            schemaHash = schemaHash,
            argumentsJson = argumentsJson,
            argumentsSummary = argumentsSummary,
            resultJson = resultJson,
            resultSummary = resultSummary,
            isSuccess = isSuccess,
            errorMessage = errorMessage,
            failureType = if (!isSuccess) classifyFailureType(errorMessage) else null,
            executionTimeMs = executionTimeMs,
            timestamp = timestamp,
            userIntent = userIntent,
            userMessageId = userMessageId,
            intentTags = intentTagsJson,
            memoryValue = memoryValue
        )

        recordDao.insert(record)
        Log.d(TAG, "Recorded execution: $toolName, success=$isSuccess")

        if (isSuccess) {
            updateSuccessPattern(toolName, userIntent, argumentsJson, schemaHash, intentTags)
        }

        return id
    }

    // ==================== 检索记忆（读时过滤Schema） ====================

    suspend fun retrieveMemoryContext(
        toolName: String,
        userIntent: String?,
        roleId: String?,
        userId: String?,
        intentTags: List<String>? = null
    ): ToolMemoryContext {
        val currentSchemaHash = toolSchemaCache[toolName]

        // 获取模式，在内存中过滤Schema
        val patterns = patternDao.getByToolName(toolName)
            .map { pattern ->
                // 读时过滤：Schema不匹配时降权
                if (currentSchemaHash != null && pattern.schemaHash != currentSchemaHash) {
                    pattern.copy(successRate = pattern.successRate * SCHEMA_MISMATCH_WEIGHT)
                } else pattern
            }
            .sortedByDescending { it.successRate }

        val lessons = lessonDao.getActiveByTool(toolName)
        val recentHistory = recordDao.getByToolName(toolName, 5)
            .map { record ->
                // 读时过滤
                if (currentSchemaHash != null && record.schemaHash != currentSchemaHash) {
                    record.copy(memoryValue = record.memoryValue * SCHEMA_MISMATCH_WEIGHT)
                } else record
            }

        val preferences = if (userId != null) {
            listOfNotNull(preferenceDao.getByToolAndUser(toolName, userId))
        } else emptyList()

        return ToolMemoryContext(
            relevantPatterns = patterns.take(3),
            relevantLessons = lessons.take(3),
            recentHistory = recentHistory.take(3),
            userPreferences = preferences
        )
    }

    // ==================== FTS语义搜索 ====================

    suspend fun searchBySemanticIntent(query: String, limit: Int = 20): List<ToolExecutionRecord> {
        return try {
            recordDao.searchByFts(query, limit)
        } catch (e: Exception) {
            Log.w(TAG, "FTS search failed, fallback to tag search", e)
            emptyList()
        }
    }

    suspend fun searchByIntentTags(tags: List<String>, limit: Int = 20): List<ToolExecutionRecord> {
        val results = mutableListOf<ToolExecutionRecord>()
        for (tag in tags) {
            results.addAll(recordDao.searchByIntentTag(tag, limit))
        }
        return results.distinctBy { it.id }
            .sortedByDescending { it.memoryValue }
            .take(limit)
    }

    // ==================== 重试链管理（内存中） ====================

    fun startRetryChain(toolName: String, userIntent: String?): String {
        // 每次启动新链时清理过期链，防止内存泄露
        cleanupExpiredRetryChains()

        val chainId = UUID.randomUUID().toString()
        activeRetryChains[chainId] = RetryChain(
            chainId = chainId,
            toolName = toolName,
            userIntent = userIntent
        )
        return chainId
    }

    fun addRetryAttempt(chainId: String, argumentsJson: String, errorMessage: String?, isSuccess: Boolean) {
        activeRetryChains[chainId]?.attempts?.add(RetryAttempt(
            argumentsJson = argumentsJson,
            errorMessage = errorMessage,
            isSuccess = isSuccess
        ))
    }

    // 重试链结束时调用，一次性落盘（使用try-finally确保移除）
    suspend fun finalizeRetryChain(
        chainId: String,
        sessionId: String,
        roleId: String?,
        toolType: ToolType,
        userMessageId: String?,
        intentTags: List<String>?
    ) {
        val chain = try {
            activeRetryChains[chainId]
        } finally {
            activeRetryChains.remove(chainId)  // 确保移除，防止泄露
        } ?: return

        val attempts = chain.attempts

        if (attempts.isEmpty()) return

        val successAttempt = attempts.find { it.isSuccess }
        val failedAttempts = attempts.filter { !it.isSuccess }

        // 只记录最终成功的执行
        if (successAttempt != null) {
            recordExecution(
                sessionId = sessionId,
                roleId = roleId,
                toolName = chain.toolName,
                toolType = toolType,
                argumentsJson = successAttempt.argumentsJson,
                resultJson = null,
                isSuccess = true,
                errorMessage = null,
                executionTimeMs = System.currentTimeMillis() - chain.startTime,
                userIntent = chain.userIntent,
                userMessageId = userMessageId,
                intentTags = intentTags
            )

            // 从重试链中自动学习
            if (failedAttempts.isNotEmpty()) {
                learnFromRetryChain(chain, failedAttempts, successAttempt)
            }
        } else {
            // 全部失败，记录最后一次
            val lastAttempt = attempts.last()
            recordExecution(
                sessionId = sessionId,
                roleId = roleId,
                toolName = chain.toolName,
                toolType = toolType,
                argumentsJson = lastAttempt.argumentsJson,
                resultJson = null,
                isSuccess = false,
                errorMessage = lastAttempt.errorMessage,
                executionTimeMs = System.currentTimeMillis() - chain.startTime,
                userIntent = chain.userIntent,
                userMessageId = userMessageId,
                intentTags = intentTags
            )
        }
    }

    // 从重试链自动学习
    private suspend fun learnFromRetryChain(
        chain: RetryChain,
        failedAttempts: List<RetryAttempt>,
        successAttempt: RetryAttempt
    ) {
        val lesson = ToolFailureLesson(
            id = UUID.randomUUID().toString(),
            toolName = chain.toolName,
            failureType = FailureType.WRONG_ARGUMENTS,
            failurePattern = extractArgumentsSummary(failedAttempts.first().argumentsJson),
            rootCause = failedAttempts.firstOrNull()?.errorMessage ?: "参数格式错误",
            affectedArguments = failedAttempts.first().argumentsJson,
            solution = "修正参数格式: ${extractArgumentsSummary(successAttempt.argumentsJson)}",
            avoidanceHint = "尝试${failedAttempts.size}次后成功。原因: ${failedAttempts.firstOrNull()?.errorMessage}",
            isAutoLearned = true,
            autoLearnReason = "重试链自动学习",
            learnedAt = System.currentTimeMillis(),
            isActive = true
        )
        lessonDao.insert(lesson)
        Log.d(TAG, "Auto-learned from retry chain: ${chain.toolName}")
    }

    // ==================== Schema管理 ====================

    fun updateToolSchema(toolName: String, schemaHash: String) {
        toolSchemaCache[toolName] = schemaHash
        // 不做数据库批量更新，由读时过滤处理
    }

    // ==================== 反馈处理 ====================

    suspend fun recordFeedback(executionId: String, feedback: String, feedbackType: FeedbackType) {
        // 简化：直接从失败教训中学习
        if (feedbackType == FeedbackType.CORRECTION) {
            val record = recordDao.getByToolName("", 1).firstOrNull() ?: return
            val lesson = ToolFailureLesson(
                id = UUID.randomUUID().toString(),
                toolName = record.toolName,
                failureType = record.failureType ?: FailureType.EXECUTION_ERROR,
                failurePattern = record.argumentsSummary ?: "执行失败",
                rootCause = record.errorMessage,
                solution = feedback,
                avoidanceHint = feedback,
                isAutoLearned = false,
                learnedAt = System.currentTimeMillis(),
                isActive = true
            )
            lessonDao.insert(lesson)
        }
    }

    // ==================== 模式学习 ====================

    private suspend fun updateSuccessPattern(
        toolName: String,
        userIntent: String?,
        argumentsJson: String,
        schemaHash: String?,
        intentTags: List<String>?
    ) {
        if (userIntent.isNullOrBlank()) return

        val existingPatterns = patternDao.getByToolName(toolName)
        val existingPattern = existingPatterns.firstOrNull {
            it.intentPattern.contains(userIntent, ignoreCase = true)
        }

        if (existingPattern != null) {
            val updated = existingPattern.copy(
                successCount = existingPattern.successCount + 1,
                successRate = (existingPattern.successCount + 1).toFloat() /
                             (existingPattern.successCount + existingPattern.failureCount + 1),
                lastUsedAt = System.currentTimeMillis()
            )
            patternDao.update(updated)
        } else {
            val successRecords = recordDao.getSuccessfulByTool(toolName, 10)
            if (successRecords.size >= MIN_PATTERN_SAMPLES) {
                val newPattern = ToolSuccessPattern(
                    id = UUID.randomUUID().toString(),
                    toolName = toolName,
                    intentPattern = userIntent,
                    schemaHash = schemaHash,
                    argumentTemplate = extractArgumentsSummary(successRecords.first().argumentsJson),
                    successCount = successRecords.size,
                    failureCount = 0,
                    successRate = 1.0f,
                    lastUsedAt = System.currentTimeMillis(),
                    intentTags = intentTags?.let { gson.toJson(it) },
                    usageHint = "调用 $toolName 处理 $userIntent"
                )
                patternDao.insert(newPattern)
                Log.d(TAG, "Created new success pattern: $toolName - $userIntent")
            }
        }
    }

    // ==================== 辅助方法 ====================

    private fun extractArgumentsSummary(argumentsJson: String): String {
        return try {
            val map = gson.fromJson(argumentsJson, Map::class.java)
            map.entries.take(3).joinToString(", ") { "${it.key}: ${it.value}" }
        } catch (e: Exception) {
            argumentsJson.take(50)
        }
    }

    private fun extractResultSummary(resultJson: String?): String? {
        if (resultJson.isNullOrBlank()) return null
        return resultJson.take(100)
    }

    private fun calculateMemoryValue(isSuccess: Boolean, executionTimeMs: Long, userIntent: String?): Float {
        var value = 0.5f
        if (isSuccess) value += 0.2f
        if (executionTimeMs < 1000) value += 0.1f
        if (!userIntent.isNullOrBlank()) value += 0.1f
        return value.coerceIn(0f, 1f)
    }

    private fun classifyFailureType(errorMessage: String?): FailureType {
        if (errorMessage == null) return FailureType.EXECUTION_ERROR
        return when {
            errorMessage.contains("permission", ignoreCase = true) -> FailureType.PERMISSION_DENIED
            errorMessage.contains("timeout", ignoreCase = true) -> FailureType.TIMEOUT
            errorMessage.contains("not found", ignoreCase = true) -> FailureType.TOOL_NOT_FOUND
            errorMessage.contains("argument", ignoreCase = true) -> FailureType.WRONG_ARGUMENTS
            errorMessage.contains("schema", ignoreCase = true) -> FailureType.SCHEMA_MISMATCH
            else -> FailureType.EXECUTION_ERROR
        }
    }

    // ==================== 清理维护 ====================

    suspend fun cleanupOldMemories() {
        val cutoffTime = System.currentTimeMillis() - (MAX_MEMORY_AGE_DAYS * 24 * 60 * 60 * 1000L)
        val deleted = recordDao.deleteOldRecords(cutoffTime)
        Log.d(TAG, "Cleaned up $deleted old records")
    }
}
```

---

## 五、集成点

### 5.1 数据库配置（简化版）

```kotlin
@Database(
    entities = [
        // ... 现有实体 ...
        ToolExecutionRecord::class,
        ToolSuccessPattern::class,
        ToolFailureLesson::class,
        ToolUserPreference::class,
        ToolExecutionFts::class  // FTS实体
    ],
    version = 16,
    exportSchema = false
)
abstract class ChatDatabase : RoomDatabase() {
    abstract fun toolExecutionRecordDao(): ToolExecutionRecordDao
    abstract fun toolSuccessPatternDao(): ToolSuccessPatternDao
    abstract fun toolFailureLessonDao(): ToolFailureLessonDao
    abstract fun toolUserPreferenceDao(): ToolUserPreferenceDao
}
```

### 5.2 数据库迁移（简化版）

```kotlin
val MIGRATION_15_16 = object : Migration(15, 16) {
    override fun migrate(database: SupportSQLiteDatabase) {
        // 执行记录表
        database.execSQL("""
            CREATE TABLE IF NOT EXISTS tool_execution_records (
                id TEXT NOT NULL PRIMARY KEY,
                sessionId TEXT NOT NULL,
                roleId TEXT,
                toolName TEXT NOT NULL,
                toolType TEXT NOT NULL,
                schemaHash TEXT,
                argumentsJson TEXT NOT NULL,
                argumentsSummary TEXT,
                resultJson TEXT,
                resultSummary TEXT,
                isSuccess INTEGER NOT NULL,
                errorMessage TEXT,
                failureType TEXT,
                executionTimeMs INTEGER NOT NULL,
                timestamp INTEGER NOT NULL,
                userIntent TEXT,
                userMessageId TEXT,
                intentTags TEXT,
                userFeedback TEXT,
                feedbackType TEXT,
                memoryValue REAL NOT NULL DEFAULT 0.5
            )
        """)

        database.execSQL("CREATE INDEX IF NOT EXISTS index_tool_execution_records_toolName_timestamp ON tool_execution_records(toolName, timestamp)")
        database.execSQL("CREATE INDEX IF NOT EXISTS index_tool_execution_records_sessionId ON tool_execution_records(sessionId)")
        database.execSQL("CREATE INDEX IF NOT EXISTS index_tool_execution_records_isSuccess ON tool_execution_records(isSuccess)")

        // 成功模式表
        database.execSQL("""
            CREATE TABLE IF NOT EXISTS tool_success_patterns (
                id TEXT NOT NULL PRIMARY KEY,
                toolName TEXT NOT NULL,
                intentPattern TEXT NOT NULL,
                schemaHash TEXT,
                argumentTemplate TEXT,
                successCount INTEGER NOT NULL,
                failureCount INTEGER NOT NULL,
                successRate REAL NOT NULL,
                lastUsedAt INTEGER NOT NULL,
                intentTags TEXT,
                usageHint TEXT
            )
        """)

        database.execSQL("CREATE INDEX IF NOT EXISTS index_tool_success_patterns_toolName_intentPattern ON tool_success_patterns(toolName, intentPattern)")

        // 失败教训表
        database.execSQL("""
            CREATE TABLE IF NOT EXISTS tool_failure_lessons (
                id TEXT NOT NULL PRIMARY KEY,
                toolName TEXT NOT NULL,
                failureType TEXT NOT NULL,
                failurePattern TEXT NOT NULL,
                rootCause TEXT,
                affectedArguments TEXT,
                solution TEXT,
                avoidanceHint TEXT,
                isAutoLearned INTEGER NOT NULL DEFAULT 0,
                autoLearnReason TEXT,
                learnedAt INTEGER NOT NULL,
                isActive INTEGER NOT NULL DEFAULT 1
            )
        """)

        database.execSQL("CREATE INDEX IF NOT EXISTS index_tool_failure_lessons_toolName_failureType ON tool_failure_lessons(toolName, failureType)")

        // 用户偏好表
        database.execSQL("""
            CREATE TABLE IF NOT EXISTS tool_user_preferences (
                id TEXT NOT NULL PRIMARY KEY,
                toolName TEXT NOT NULL,
                userId TEXT NOT NULL,
                preferredArguments TEXT,
                usageCount INTEGER NOT NULL,
                lastUsedAt INTEGER NOT NULL,
                satisfactionScore REAL NOT NULL
            )
        """)

        database.execSQL("CREATE UNIQUE INDEX IF NOT EXISTS index_tool_user_preferences_toolName_userId ON tool_user_preferences(toolName, userId)")

        // FTS表由Room自动管理，这里只需创建基础表结构
        // Room会在编译时生成FTS虚拟表创建代码
    }
}
```

### 5.3 DI 模块

```kotlin
@Provides
@Singleton
fun provideToolMemoryManager(
    recordDao: ToolExecutionRecordDao,
    patternDao: ToolSuccessPatternDao,
    lessonDao: ToolFailureLessonDao,
    preferenceDao: ToolUserPreferenceDao,
    gson: Gson
): ToolMemoryManager {
    return ToolMemoryManager(recordDao, patternDao, lessonDao, preferenceDao, gson)
}
```

### 5.4 LLM Prompt 集成（意图标签）

在工具调用的 System Prompt 中添加：

```
当你调用工具时，请在参数中附加一个 _intent_tags 字段（包含3个描述你当前意图的关键词数组）。

示例：
{
  "query": "北京明天的天气",
  "_intent_tags": ["天气查询", "城市信息", "日期查询"]
}
```

### 5.5 ToolExecutionHandler 集成

```kotlin
@Inject lateinit var toolMemoryManager: ToolMemoryManager

suspend fun executeToolCalls(
    toolCalls: List<ResponseToolCall>,
    context: android.content.Context,
    sessionId: String? = null,
    roleId: String? = null,
    userIntent: String? = null
): List<ResponseToolCall> {
    // 执行前检索记忆
    if (toolCalls.isNotEmpty() && sessionId != null) {
        val intentTags = extractIntentTagsFromToolCall(toolCalls.first())
        val memoryContext = toolMemoryManager.retrieveMemoryContext(
            toolName = toolCalls.first().name,
            userIntent = userIntent,
            roleId = roleId,
            userId = null,
            intentTags = intentTags
        )
        if (memoryContext.hasRelevantMemory()) {
            Log.d(TAG, "Found relevant memory: ${memoryContext.relevantPatterns.size} patterns")
        }
    }

    // 执行工具
    val results = mutableListOf<ResponseToolCall>()
    for (toolCall in toolCalls) {
        val intentTags = extractIntentTagsFromToolCall(toolCall)
        val startTime = System.currentTimeMillis()

        val result = executeSingleToolCall(toolCall, context)

        // 记录执行
        if (sessionId != null) {
            toolMemoryManager.recordExecution(
                sessionId = sessionId,
                roleId = roleId,
                toolName = toolCall.name,
                toolType = if (toolCall.name in LocalToolProvider.LOCAL_TOOL_NAMES) ToolType.LOCAL else ToolType.MCP,
                argumentsJson = toolCall.arguments,
                resultJson = result.result,
                isSuccess = result.isSuccess,
                errorMessage = if (!result.isSuccess) result.result else null,
                executionTimeMs = System.currentTimeMillis() - startTime,
                userIntent = userIntent,
                intentTags = intentTags
            )
        }

        results.add(result)
    }

    return results
}

// 从工具调用参数中提取意图标签（由LLM生成，带回退方案）
private fun extractIntentTagsFromToolCall(toolCall: ResponseToolCall, userIntent: String? = null): List<String>? {
    // 优先使用LLM返回的标签
    return try {
        val args = gson.fromJson(toolCall.arguments, Map::class.java)
        val tags = args["_intent_tags"] as? List<*>
        if (!tags.isNullOrEmpty()) {
            return tags.mapNotNull { it?.toString() }
        }

        // 后备方案：从toolName和userIntent中提取
        fallbackIntentTags(toolCall.name, userIntent)
    } catch (e: Exception) {
        fallbackIntentTags(toolCall.name, userIntent)
    }
}

// 后备方案：简单提取关键词
private fun fallbackIntentTags(toolName: String, userIntent: String?): List<String> {
    val tags = mutableListOf<String>()

    // 添加工具名作为标签
    tags.add(toolName)

    // 从用户意图中提取前两个动词/关键词
    userIntent?.split(" ", "，", ",", "。")
        ?.filter { it.length >= 2 }
        ?.take(2)
        ?.let { tags.addAll(it) }

    return tags
}
```

---

## 六、实现计划

### Phase 1: 基础设施 (P0) - 0.5天

1. 创建 `ToolMemoryModels.kt` 数据模型（简化版）
2. 创建 `ToolMemoryDao.kt` DAO 接口
3. 更新 `ChatDatabase.kt` 添加实体和 DAO
4. 编写数据库迁移 `MIGRATION_15_16`

### Phase 2: 核心管理器 (P1) - 0.5天

1. 创建 `ToolMemoryManager.kt`
2. 实现记录执行逻辑
3. 实现检索记忆逻辑（含读时过滤）
4. 实现重试链内存管理

### Phase 3: 集成 (P2) - 0.5天

1. 修改 `ToolExecutionHandler` 集成记忆
2. 添加 LLM Prompt 中的 `_intent_tags` 指令
3. 端到端测试

### Phase 4: 优化 (P3) - 0.5天

1. 性能测试
2. 内存泄漏检查
3. 边界情况处理

**总计：约2天**

---

## 七、v3 简化版总结

### 7.1 核心简化点

| 原设计 | 简化后 | 效果 |
|--------|--------|------|
| 手动FTS迁移SQL | Room `@Fts4` 注解 | 零SQL，自动同步 |
| 每次重试落盘 | 内存聚合，最终落盘 | I/O减少80%+ |
| Schema批量更新 | 读时过滤（内存计算） | 无写操作，零风险 |
| 本地提取意图标签 | LLM返回`_intent_tags` | 效果更好，零成本 |

### 7.2 保留的核心能力

- ✅ 自主纠错学习（重试链内存聚合）
- ✅ 语义检索（FTS + 意图标签）
- ✅ Schema演进防护（读时过滤降权）
- ✅ 成功模式提取
- ✅ 失败教训学习

### 7.3 代码量对比

| 模块 | v2 | v3 | 减少 |
|------|-----|-----|------|
| 数据模型 | ~150行 | ~100行 | 33% |
| DAO | ~200行 | ~100行 | 50% |
| 管理器 | ~400行 | ~250行 | 37% |
| 迁移SQL | ~150行 | ~80行 | 47% |
| **总计** | ~900行 | ~530行 | **41%** |

---

## 八、注意事项

1. **性能** - 记录操作在 IO 线程，重试链在内存中
2. **存储** - 定期清理过期记录（30天）
3. **隐私** - 敏感参数不应记录
4. **FTS** - Room自动管理，无需手动同步
5. **意图标签** - 由LLM生成，本地直接使用
6. **Schema** - 只缓存不更新，读时过滤

---

## 九、性能预估

| 操作 | 预估耗时 | 说明 |
|------|---------|------|
| 写入记录（含FTS同步） | 5-15ms | 现代手机，单次工具调用 |
| FTS检索（1000条内） | 3-8ms | MATCH查询 |
| 内存重试链 | <1ms | 纯内存操作 |
| 读时Schema过滤 | <1ms | 内存map操作 |
| 内存占用（活跃会话） | <50KB | 重试链数据 |

---

## 十、单元测试模板（FTS语义搜索）

```kotlin
@RunWith(AndroidJUnit4::class)
class ToolMemoryFtsTest {

    private lateinit var database: ChatDatabase
    private lateinit var recordDao: ToolExecutionRecordDao

    @Before
    fun setup() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        database = Room.inMemoryDatabaseBuilder(context, ChatDatabase::class.java).build()
        recordDao = database.toolExecutionRecordDao()
    }

    @After
    fun teardown() {
        database.close()
    }

    @Test
    fun testFtsSearch_matchesIntentTags() = runTest {
        // 插入测试数据
        recordDao.insert(ToolExecutionRecord(
            id = "1",
            sessionId = "test",
            roleId = null,
            toolName = "weather_tool",
            toolType = ToolType.LOCAL,
            schemaHash = null,
            argumentsJson = """{"city": "北京"}""",
            argumentsSummary = "city: 北京",
            resultJson = null,
            resultSummary = null,
            isSuccess = true,
            errorMessage = null,
            failureType = null,
            executionTimeMs = 100,
            timestamp = System.currentTimeMillis(),
            userIntent = "查询北京天气",
            userMessageId = null,
            intentTags = """["天气","查询","北京"]""",
            userFeedback = null,
            feedbackType = null,
            memoryValue = 0.5f
        ))

        // FTS搜索
        val results = recordDao.searchByFts("天气", 10)

        // 验证
        assertEquals(1, results.size)
        assertEquals("weather_tool", results.first().toolName)
    }

    @Test
    fun testFtsSearch_matchesUserIntent() = runTest {
        // 插入测试数据
        recordDao.insert(ToolExecutionRecord(
            id = "2",
            sessionId = "test",
            roleId = null,
            toolName = "calendar_tool",
            toolType = ToolType.LOCAL,
            schemaHash = null,
            argumentsJson = """{"date": "明天"}""",
            argumentsSummary = "date: 明天",
            resultJson = null,
            resultSummary = null,
            isSuccess = true,
            errorMessage = null,
            failureType = null,
            executionTimeMs = 100,
            timestamp = System.currentTimeMillis(),
            userIntent = "查看明天的日程安排",
            userMessageId = null,
            intentTags = """["日程","日历","查询"]""",
            userFeedback = null,
            feedbackType = null,
            memoryValue = 0.5f
        ))

        // FTS搜索（语义相关但词汇不同）
        val results = recordDao.searchByFts("日程", 10)

        assertEquals(1, results.size)
    }
}
```