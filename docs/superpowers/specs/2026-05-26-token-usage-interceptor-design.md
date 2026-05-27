# Token 用量拦截器 + 统计面板设计

## 概述

在 `AgentLLMCaller` 层实现 Spring 风格的拦截器链（Interceptor Chain），对所有 LLM 调用进行前后拦截。内置 `TokenTrackingInterceptor` 将 token 用量持久化到 Room 数据库，并在设置页面提供分类统计 UI。

## 核心目标

1. **拦截器链机制**：参照 Spring `HandlerInterceptor`，在 `AgentLLMCaller` 中引入可扩展的拦截器链
2. **Token 埋点**：每次 LLM 调用自动记录 prompt/completion/total tokens，按 callerTag 分类
3. **持久化**：写入 Room 数据库，跨会话保留
4. **统计 UI**：设置页新增入口，展示分类用量（编排器 / 各 skill 子Agent / 摘要器 / 压缩器）

---

## 1. 拦截器核心接口（Spring 风格）

### 1.1 LLMCallContext — 调用上下文

对标 Spring 的 `HttpServletRequest` + `HttpServletResponse` 组合体。

```kotlin
// core/agent/interceptor/LLMCallContext.kt
data class LLMCallContext(
    val callerTag: String,              // "orchestrator" / "subagent:device_control_a11y_agent" / "summarizer" / "compressor"
    val model: String,
    val messageCount: Int,
    val toolCount: Int,
    val maxTokens: Int,
    val startTimeMs: Long = System.currentTimeMillis(),
    // postHandle 阶段可用
    var promptTokens: Int = 0,
    var completionTokens: Int = 0,
    var totalTokens: Int = 0,
    var durationMs: Long = 0,
    var success: Boolean = false,
    // Spring 风格扩展属性
    val attributes: MutableMap<String, Any> = mutableMapOf()
)
```

### 1.2 LLMCallInterceptor — 拦截器接口

对标 Spring `HandlerInterceptor`，三个生命周期回调：

```kotlin
// core/agent/interceptor/LLMCallInterceptor.kt
interface LLMCallInterceptor {
    /** 请求前拦截。返回 false 则中断调用链。 */
    suspend fun preHandle(context: LLMCallContext): Boolean = true

    /** LLM 调用成功后处理（仅成功时调用） */
    suspend fun postHandle(context: LLMCallContext) {}

    /** 无论成功失败都执行（类似 Spring afterCompletion） */
    suspend fun afterCompletion(context: LLMCallContext, exception: Throwable?) {}

    /** 拦截器排序，值越小越先执行（Spring @Order 语义） */
    fun getOrder(): Int = 0
}
```

### 1.3 LLMCallInterceptorChain — 链执行器

对标 Spring `HandlerExecutionChain`：

```kotlin
// core/agent/interceptor/LLMCallInterceptorChain.kt
class LLMCallInterceptorChain {
    private val interceptors: MutableList<LLMCallInterceptor> = mutableListOf()

    fun addInterceptor(interceptor: LLMCallInterceptor) {
        interceptors.add(interceptor)
        interceptors.sortBy { it.getOrder() }
    }

    /**
     * 执行拦截器链 + 实际 LLM 调用。
     *
     * 执行顺序（同 Spring）：
     * preHandle(1) → preHandle(2) → actualCall
     *   → postHandle(2) → postHandle(1)
     *   → afterCompletion(2) → afterCompletion(1)
     *
     * 如果 preHandle 返回 false：
     *   → afterCompletion(已执行的拦截器，逆序) → 返回 null
     */
    suspend fun execute(
        context: LLMCallContext,
        actualCall: suspend () -> AgentLLMCaller.LLMCallResult?
    ): AgentLLMCaller.LLMCallResult? { ... }
}
```

**执行流程伪代码：**

```
val executedInterceptors = mutableListOf<LLMCallInterceptor>()
var exception: Throwable? = null

// 1. preHandle 正序
for (interceptor in interceptors) {
    if (!interceptor.preHandle(context)) {
        // 中断：逆序 afterCompletion
        executedInterceptors.reversed().forEach { it.afterCompletion(context, null) }
        return null
    }
    executedInterceptors.add(interceptor)
}

// 2. 实际调用
val result = try {
    actualCall()
} catch (e: Throwable) {
    exception = e; null
}

// 3. 填充 context 响应字段
if (result != null) {
    context.totalTokens = result.tokensUsed
    context.durationMs = System.currentTimeMillis() - context.startTimeMs
    context.success = true
}

// 4. postHandle 逆序（仅成功时）
if (exception == null && result != null) {
    executedInterceptors.reversed().forEach { it.postHandle(context) }
}

// 5. afterCompletion 逆序（始终执行）
executedInterceptors.reversed().forEach { it.afterCompletion(context, exception) }

return result
```

---

## 2. TokenTrackingInterceptor 实现

```kotlin
// core/agent/interceptor/impl/TokenTrackingInterceptor.kt
class TokenTrackingInterceptor(
    private val tokenUsageDao: TokenUsageDao
) : LLMCallInterceptor {

    override fun getOrder(): Int = 100  // 低优先级，最后执行 preHandle

    override suspend fun postHandle(context: LLMCallContext) {
        // 写入 Room（在 IO 协程中，由 AgentLLMCaller 保证）
        tokenUsageDao.insert(
            TokenUsageEntity(
                id = UUID.randomUUID().toString(),
                callerTag = context.callerTag,
                model = context.model,
                promptTokens = context.promptTokens,
                completionTokens = context.completionTokens,
                totalTokens = context.totalTokens,
                durationMs = context.durationMs,
                timestamp = System.currentTimeMillis()
            )
        )
    }
}
```

---

## 3. callerTag 命名规范

| 调用方 | callerTag | 说明 |
|---|---|---|
| OrchestratorPlanner | `"orchestrator"` | 编排器规划调用 |
| SubAgent (有 skillId) | `"subagent:{skillId}"` | 如 `"subagent:device_control_a11y_agent"` |
| SubAgent (无 skillId) | `"subagent:general"` | 兜底 |
| AgentSummarizer | `"summarizer"` | 摘要生成 |
| ContextCompressor | `"compressor"` | 上下文压缩 |

**SubAgent 中构造方式：**

```kotlin
val callerTag = "subagent:${task.skillId ?: "general"}"
```

---

## 4. Room 数据层

### 4.1 Entity

```kotlin
// infra/storage/TokenUsageEntity.kt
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
```

### 4.2 Summary DTO

```kotlin
data class TokenCategorySummary(
    val category: String,
    val total: Long,
    val prompt: Long,
    val completion: Long,
    val callCount: Int
)
```

### 4.3 DAO

```kotlin
@Dao
interface TokenUsageDao {
    @Insert
    suspend fun insert(record: TokenUsageEntity)

    // 一级分类汇总（subagent:* 合并为 "subagent"）
    @Query("""
        SELECT
            CASE WHEN callerTag LIKE 'subagent:%' THEN 'subagent' ELSE callerTag END as category,
            SUM(totalTokens) as total,
            SUM(promptTokens) as prompt,
            SUM(completionTokens) as completion,
            COUNT(*) as callCount
        FROM token_usage_records
        GROUP BY category
        ORDER BY total DESC
    """)
    suspend fun getUsageByCategory(): List<TokenCategorySummary>

    // 二级分类：子Agent 按 skillId 拆分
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

    // 总计
    @Query("SELECT COALESCE(SUM(totalTokens), 0) FROM token_usage_records")
    suspend fun getTotalTokens(): Long

    // 今日用量
    @Query("SELECT COALESCE(SUM(totalTokens), 0) FROM token_usage_records WHERE timestamp >= :todayStart")
    suspend fun getTodayTokens(todayStart: Long): Long

    // 调用总次数
    @Query("SELECT COUNT(*) FROM token_usage_records")
    suspend fun getTotalCallCount(): Int

    // 清除所有
    @Query("DELETE FROM token_usage_records")
    suspend fun deleteAll()
}
```

### 4.4 ChatDatabase 变更

- `entities` 新增 `TokenUsageEntity::class`
- `version` 22 → 23
- 新增 `abstract fun tokenUsageDao(): TokenUsageDao`

---

## 5. AgentLLMCaller 改造

### 变更点

1. 构造函数新增 `interceptorChain: LLMCallInterceptorChain` 参数
2. `callWithMessages()` 新增 `callerTag: String = "unknown"` 参数
3. 实际 LLM 调用包裹在 `interceptorChain.execute()` 中

```kotlin
suspend fun callWithMessages(
    messages: List<Any>,
    tools: List<ToolDefinition>?,
    maxTokens: Int = DEFAULT_MAX_TOKENS,
    callerTag: String = "unknown"       // 新增
): LLMCallResult? {
    val context = LLMCallContext(
        callerTag = callerTag,
        model = preferencesStorage.currentModelId ?: "",
        messageCount = messages.size,
        toolCount = tools?.size ?: 0,
        maxTokens = maxTokens
    )
    return interceptorChain.execute(context) {
        // 原有 LLM 调用逻辑
        doCallWithMessages(messages, tools, maxTokens)
    }
}
```

### 调用方改动

| 文件 | 改动 |
|---|---|
| `OrchestratorPlanner.plan()` | 传入 `callerTag = "orchestrator"` |
| `SubAgent.run()` | 传入 `callerTag = "subagent:${task.skillId ?: "general"}"` |
| `AgentSummarizer` | 传入 `callerTag = "summarizer"` |
| `ContextCompressor` | 传入 `callerTag = "compressor"` |

---

## 6. DI 注册（AppModule）

```kotlin
@Provides @Singleton
fun provideTokenUsageDao(database: ChatDatabase): TokenUsageDao =
    database.tokenUsageDao()

@Provides @Singleton
fun provideTokenTrackingInterceptor(dao: TokenUsageDao): TokenTrackingInterceptor =
    TokenTrackingInterceptor(dao)

@Provides @Singleton
fun provideLLMCallInterceptorChain(
    tokenTrackingInterceptor: TokenTrackingInterceptor
): LLMCallInterceptorChain {
    val chain = LLMCallInterceptorChain()
    chain.addInterceptor(tokenTrackingInterceptor)
    return chain
}
```

`AgentLLMCaller` 构造函数新增 `LLMCallInterceptorChain` 参数，由 Hilt `@Inject` 自动注入。

---

## 7. Settings UI

### 7.1 设置页入口

在 `activity_settings.xml` 的"数据"分组中，在"清除聊天"上方新增一行：

```xml
<!-- Token 用量统计 -->
<LinearLayout
    android:id="@+id/btnTokenUsage"
    style: 与现有 btnClearChat 完全一致
    ...>
    <TextView text="Token 用量统计" />
    <TextView android:id="@+id/textTokenUsageStatus" text="查看" />
    <ImageView src="@drawable/ic_chevron_right" />  <!-- 箭头指示可跳转 -->
</LinearLayout>
```

`SettingsActivity.setupListeners()` 新增：

```kotlin
btnTokenUsage.setOnClickListener {
    startActivity(Intent(this@SettingsActivity, TokenUsageActivity::class.java))
}
```

### 7.2 TokenUsageActivity 布局

```
┌──────────────────────────────────────┐
│  ← Token 用量统计                     │  Toolbar（miku_bg 背景）
├──────────────────────────────────────┤
│  ┌──────────────────────────────┐    │
│  │  总计: 125,430 tokens        │    │  汇总卡片（settings_card_bg）
│  │  调用: 342次  |  今日: 12,300│    │
│  └──────────────────────────────┘    │
├──────────────────────────────────────┤
│  编排器                               │  一级分类卡片
│  ████████████████████  68,200 (54%)  │  ProgressBar + 百分比
├──────────────────────────────────────┤
│  子Agent ▼                            │  可展开/折叠
│  ██████████████       42,100 (34%)   │
│  ┌────────────────────────────────┐  │
│  │ device_control_a11y   18,200   │  │  二级：按 skillId
│  │ ████████████                   │  │
│  │ mcp_filesystem        12,300   │  │
│  │ ████████                       │  │
│  │ general                8,400   │  │
│  │ █████                          │  │
│  │ mcp_weather             3,200  │  │
│  │ ██                             │  │
│  └────────────────────────────────┘  │
├──────────────────────────────────────┤
│  摘要器                               │
│  ████████            12,800 (10%)    │
├──────────────────────────────────────┤
│  压缩器                               │
│  ███                  2,330 (2%)     │
├──────────────────────────────────────┤
│          [清除统计数据]               │  确认弹窗后清空
└──────────────────────────────────────┘
```

**样式规范：**
- 背景: `@color/miku_bg`
- 卡片: `@drawable/settings_card_bg`
- 文字: `13sp` / `@color/text_primary` / `@color/text_secondary`
- 进度条: `@color/accent`
- 分隔线: `@color/divider` / `0.5dp`
- 间距: `marginHorizontal=12dp`, `paddingVertical=10dp`

### 7.3 TokenUsageActivity 实现

- `@AndroidEntryPoint`
- 注入 `TokenUsageDao`
- `onCreate` 中通过 `lifecycleScope.launch` 查询数据并渲染
- 清除按钮弹出 `ModernDialogHelper.showConfirmDialog()` 确认后调用 `dao.deleteAll()`

---

## 8. 文件清单

### 新增文件（7个）

| 文件 | 说明 |
|---|---|
| `core/agent/interceptor/LLMCallInterceptor.kt` | 拦截器接口 |
| `core/agent/interceptor/LLMCallContext.kt` | 调用上下文 |
| `core/agent/interceptor/LLMCallInterceptorChain.kt` | 链执行器 |
| `core/agent/interceptor/impl/TokenTrackingInterceptor.kt` | Token 统计拦截器 |
| `infra/storage/TokenUsageEntity.kt` | Entity + DAO + DTO |
| `ui/settings/TokenUsageActivity.kt` | 统计展示页面 |
| `res/layout/activity_token_usage.xml` | 页面布局 |

### 修改文件（6个）

| 文件 | 改动 |
|---|---|
| `infra/storage/ChatDatabase.kt` | 新增 Entity + DAO，version 22→23 |
| `core/agent/infra/AgentLLMCaller.kt` | 注入 Chain，callWithMessages 加 callerTag |
| `di/AppModule.kt` | 提供 Chain + Interceptor + DAO |
| `ui/settings/SettingsActivity.kt` | 新增 btnTokenUsage 点击跳转 |
| `res/layout/activity_settings.xml` | 新增 Token 用量行 |
| `AndroidManifest.xml` | 注册 TokenUsageActivity |

### 调用方传 callerTag（4个文件）

| 文件 | callerTag |
|---|---|
| `core/agent/orchestrator/OrchestratorPlanner.kt` | `"orchestrator"` |
| `core/agent/sub/SubAgent.kt` | `"subagent:${task.skillId ?: "general"}"` |
| `core/agent/infra/AgentSummarizer.kt` | `"summarizer"` |
| `core/agent/infra/ContextCompressor.kt` | `"compressor"` |

---

## 9. 数据库版本

- `ChatDatabase` version: 22 → 23
- 新增表: `token_usage_records`
- 继续使用 `fallbackToDestructiveMigration()`（与现有策略一致）
