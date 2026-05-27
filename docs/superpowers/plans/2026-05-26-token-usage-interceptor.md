# Token 用量拦截器 + 统计面板 实现计划

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** 在 AgentLLMCaller 层实现 Spring 风格拦截器链，内置 TokenTrackingInterceptor 将 token 用量持久化到 Room，并在设置页提供分类统计 UI。

**Architecture:** LLMCallInterceptor 接口（preHandle/postHandle/afterCompletion）+ LLMCallInterceptorChain 链执行器包裹 AgentLLMCaller 的实际 LLM 调用。TokenTrackingInterceptor 在 postHandle 中写入 Room 的 token_usage_records 表。TokenUsageActivity 从 DAO 查询按 callerTag 分组的统计数据并渲染。

**Tech Stack:** Kotlin, Room, Hilt DI, Android ViewBinding, OkHttp (已有)

**Important notes:**
- 所有新文件路径前缀: `app/src/main/java/com/example/chat/`
- ContextCompressor 是纯规则压缩，不调用 LLM，不需要 callerTag
- `AgentLLMCaller.call()` 委托给 `callWithMessages()`，callerTag 需要贯穿两个方法
- ChatDatabase 使用 `fallbackToDestructiveMigration()`，版本升级不需要写 Migration

---

### Task 1: Room 数据层 — Entity + DAO + DTO

**Files:**
- Create: `app/src/main/java/com/example/chat/infra/storage/TokenUsageEntity.kt`
- Modify: `app/src/main/java/com/example/chat/infra/storage/ChatDatabase.kt:12-67`

- [ ] **Step 1: 创建 TokenUsageEntity + TokenCategorySummary + TokenUsageDao**

创建 `app/src/main/java/com/example/chat/infra/storage/TokenUsageEntity.kt`:

```kotlin
package com.example.chat.infra.storage

import androidx.room.*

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

    @Query("SELECT COALESCE(SUM(totalTokens), 0) FROM token_usage_records")
    suspend fun getTotalTokens(): Long

    @Query("SELECT COALESCE(SUM(totalTokens), 0) FROM token_usage_records WHERE timestamp >= :todayStart")
    suspend fun getTodayTokens(todayStart: Long): Long

    @Query("SELECT COUNT(*) FROM token_usage_records")
    suspend fun getTotalCallCount(): Int

    @Query("DELETE FROM token_usage_records")
    suspend fun deleteAll()
}
```

- [ ] **Step 2: 修改 ChatDatabase — 注册 Entity + DAO + 升版本**

在 `app/src/main/java/com/example/chat/infra/storage/ChatDatabase.kt` 中：

1. `@Database` 注解的 `entities` 数组末尾添加 `TokenUsageEntity::class`
2. `version` 从 `22` 改为 `23`
3. 在 `abstract class ChatDatabase` 体内添加：`abstract fun tokenUsageDao(): TokenUsageDao`

具体修改：

```kotlin
// entities 数组末尾（ConversationExampleEntity::class 之后）添加：
        TokenUsageEntity::class

// version 22 → 23
    version = 23,

// ChatDatabase 类体内添加（conversationExampleDao 之后）：
    // Token 用量统计 DAO
    abstract fun tokenUsageDao(): TokenUsageDao
```

- [ ] **Step 3: 提交**

```bash
git add app/src/main/java/com/example/chat/infra/storage/TokenUsageEntity.kt app/src/main/java/com/example/chat/infra/storage/ChatDatabase.kt
git commit -m "feat: add TokenUsageEntity, DAO, and register in ChatDatabase (v23)"
```

---

### Task 2: 拦截器核心接口 — LLMCallContext + LLMCallInterceptor + Chain

**Files:**
- Create: `app/src/main/java/com/example/chat/core/agent/interceptor/LLMCallContext.kt`
- Create: `app/src/main/java/com/example/chat/core/agent/interceptor/LLMCallInterceptor.kt`
- Create: `app/src/main/java/com/example/chat/core/agent/interceptor/LLMCallInterceptorChain.kt`

- [ ] **Step 1: 创建 LLMCallContext**

创建 `app/src/main/java/com/example/chat/core/agent/interceptor/LLMCallContext.kt`:

```kotlin
package com.example.chat.core.agent.interceptor

/**
 * LLM 调用上下文（对标 Spring HttpServletRequest/Response）
 *
 * preHandle 阶段：请求字段可用（callerTag, model, messageCount 等）
 * postHandle 阶段：响应字段可用（totalTokens, durationMs, success 等）
 */
data class LLMCallContext(
    val callerTag: String,
    val model: String,
    val messageCount: Int,
    val toolCount: Int,
    val maxTokens: Int,
    val startTimeMs: Long = System.currentTimeMillis(),
    // 响应阶段填充
    var promptTokens: Int = 0,
    var completionTokens: Int = 0,
    var totalTokens: Int = 0,
    var durationMs: Long = 0,
    var success: Boolean = false,
    // Spring 风格扩展属性
    val attributes: MutableMap<String, Any> = mutableMapOf()
)
```

- [ ] **Step 2: 创建 LLMCallInterceptor**

创建 `app/src/main/java/com/example/chat/core/agent/interceptor/LLMCallInterceptor.kt`:

```kotlin
package com.example.chat.core.agent.interceptor

/**
 * LLM 调用拦截器（对标 Spring HandlerInterceptor）
 *
 * 生命周期：
 * - preHandle: 请求前。返回 false 中断调用链。
 * - postHandle: 调用成功后。仅成功时触发。
 * - afterCompletion: 无论成功失败都执行。用于资源清理、异常记录。
 */
interface LLMCallInterceptor {
    /** 请求前拦截。返回 false 则中断调用链，不执行实际 LLM 调用。 */
    suspend fun preHandle(context: LLMCallContext): Boolean = true

    /** LLM 调用成功后处理（仅成功时调用） */
    suspend fun postHandle(context: LLMCallContext) {}

    /** 无论成功失败都执行（类似 Spring afterCompletion） */
    suspend fun afterCompletion(context: LLMCallContext, exception: Throwable?) {}

    /** 拦截器排序，值越小越先执行（Spring @Order 语义） */
    fun getOrder(): Int = 0
}
```

- [ ] **Step 3: 创建 LLMCallInterceptorChain**

创建 `app/src/main/java/com/example/chat/core/agent/interceptor/LLMCallInterceptorChain.kt`:

```kotlin
package com.example.chat.core.agent.interceptor

import android.util.Log
import com.example.chat.core.agent.infra.AgentLLMCaller

/**
 * LLM 调用拦截器链（对标 Spring HandlerExecutionChain）
 *
 * 执行顺序（同 Spring）：
 * preHandle(1) → preHandle(2) → 实际 LLM 调用
 *   → postHandle(2) → postHandle(1)
 *   → afterCompletion(2) → afterCompletion(1)
 *
 * 如果 preHandle 返回 false：
 *   → afterCompletion(已执行的拦截器，逆序) → 返回 null
 */
class LLMCallInterceptorChain {
    companion object {
        private const val TAG = "LLMCallInterceptorChain"
    }

    private val interceptors: MutableList<LLMCallInterceptor> = mutableListOf()

    fun addInterceptor(interceptor: LLMCallInterceptor) {
        interceptors.add(interceptor)
        interceptors.sortBy { it.getOrder() }
    }

    suspend fun execute(
        context: LLMCallContext,
        actualCall: suspend () -> AgentLLMCaller.LLMCallResult?
    ): AgentLLMCaller.LLMCallResult? {
        val executed = mutableListOf<LLMCallInterceptor>()
        var exception: Throwable? = null

        // 1. preHandle 正序
        for (interceptor in interceptors) {
            try {
                if (!interceptor.preHandle(context)) {
                    Log.d(TAG, "preHandle 中断: ${interceptor::class.simpleName}")
                    triggerAfterCompletion(executed, context, null)
                    return null
                }
            } catch (e: Throwable) {
                Log.e(TAG, "preHandle 异常: ${e.message}")
                triggerAfterCompletion(executed, context, e)
                return null
            }
            executed.add(interceptor)
        }

        // 2. 实际 LLM 调用
        val result = try {
            actualCall()
        } catch (e: Throwable) {
            exception = e
            null
        }

        // 3. 填充 context 响应字段
        if (result != null) {
            context.totalTokens = result.tokensUsed
            context.durationMs = System.currentTimeMillis() - context.startTimeMs
            context.success = true
        }

        // 4. postHandle 逆序（仅成功时）
        if (exception == null && result != null) {
            for (interceptor in executed.reversed()) {
                try {
                    interceptor.postHandle(context)
                } catch (e: Throwable) {
                    Log.e(TAG, "postHandle 异常: ${e.message}")
                }
            }
        }

        // 5. afterCompletion 逆序（始终执行）
        triggerAfterCompletion(executed, context, exception)

        // 如果有异常，重新抛出
        if (exception != null) throw exception

        return result
    }

    private suspend fun triggerAfterCompletion(
        executed: List<LLMCallInterceptor>,
        context: LLMCallContext,
        exception: Throwable?
    ) {
        for (interceptor in executed.reversed()) {
            try {
                interceptor.afterCompletion(context, exception)
            } catch (e: Throwable) {
                Log.e(TAG, "afterCompletion 异常: ${e.message}")
            }
        }
    }
}
```

- [ ] **Step 4: 提交**

```bash
git add app/src/main/java/com/example/chat/core/agent/interceptor/
git commit -m "feat: add Spring-style LLMCallInterceptor chain (Context, Interface, Chain)"
```

---

### Task 3: TokenTrackingInterceptor 实现

**Files:**
- Create: `app/src/main/java/com/example/chat/core/agent/interceptor/impl/TokenTrackingInterceptor.kt`

- [ ] **Step 1: 创建 TokenTrackingInterceptor**

创建 `app/src/main/java/com/example/chat/core/agent/interceptor/impl/TokenTrackingInterceptor.kt`:

```kotlin
package com.example.chat.core.agent.interceptor.impl

import android.util.Log
import com.example.chat.core.agent.interceptor.LLMCallContext
import com.example.chat.core.agent.interceptor.LLMCallInterceptor
import com.example.chat.infra.storage.TokenUsageDao
import com.example.chat.infra.storage.TokenUsageEntity
import java.util.UUID

/**
 * Token 用量统计拦截器
 *
 * 在 postHandle 阶段将每次 LLM 调用的 token 用量写入 Room 数据库。
 * order=100 确保在其他拦截器之后执行 preHandle（最后进入），
 * 但由于 postHandle 逆序执行，它会第一个记录结果。
 */
class TokenTrackingInterceptor(
    private val tokenUsageDao: TokenUsageDao
) : LLMCallInterceptor {

    companion object {
        private const val TAG = "TokenTrackingInterceptor"
    }

    override fun getOrder(): Int = 100

    override suspend fun postHandle(context: LLMCallContext) {
        try {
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
        } catch (e: Exception) {
            Log.e(TAG, "写入 token 用量记录失败: ${e.message}")
        }
    }
}
```

- [ ] **Step 2: 提交**

```bash
git add app/src/main/java/com/example/chat/core/agent/interceptor/impl/TokenTrackingInterceptor.kt
git commit -m "feat: add TokenTrackingInterceptor (writes usage to Room on postHandle)"
```

---

### Task 4: AgentLLMCaller 改造 — 注入 Chain + callerTag 传递

**Files:**
- Modify: `app/src/main/java/com/example/chat/core/agent/infra/AgentLLMCaller.kt`

- [ ] **Step 1: 修改 AgentLLMCaller — 注入 Chain，重构 callWithMessages**

在 `AgentLLMCaller.kt` 中做以下修改：

**1a. 新增 import（文件顶部）：**

```kotlin
import com.example.chat.core.agent.interceptor.LLMCallContext
import com.example.chat.core.agent.interceptor.LLMCallInterceptorChain
```

**1b. 构造函数新增参数：**

将:
```kotlin
class AgentLLMCaller @Inject constructor(
    private val preferencesStorage: PreferencesStorage,
    private val secureStorage: SecureStorage
) {
```
改为:
```kotlin
class AgentLLMCaller @Inject constructor(
    private val preferencesStorage: PreferencesStorage,
    private val secureStorage: SecureStorage,
    private val interceptorChain: LLMCallInterceptorChain
) {
```

**1c. `call()` 基础版（无 tools）增加 callerTag：**

将:
```kotlin
    suspend fun call(
        systemPrompt: String,
        userPrompt: String,
        maxTokens: Int = DEFAULT_MAX_TOKENS
    ): LLMCallResult? {
        return call(systemPrompt, userPrompt, tools = null, maxTokens = maxTokens)
    }
```
改为:
```kotlin
    suspend fun call(
        systemPrompt: String,
        userPrompt: String,
        maxTokens: Int = DEFAULT_MAX_TOKENS,
        callerTag: String = "unknown"
    ): LLMCallResult? {
        return call(systemPrompt, userPrompt, tools = null, maxTokens = maxTokens, callerTag = callerTag)
    }
```

**1d. `call()` 带 tools 版增加 callerTag 并透传：**

将:
```kotlin
    suspend fun call(
        systemPrompt: String,
        userPrompt: String,
        tools: List<ToolDefinition>?,
        imageBase64List: List<String> = emptyList(),
        maxTokens: Int = DEFAULT_MAX_TOKENS
    ): LLMCallResult? {
```
改为:
```kotlin
    suspend fun call(
        systemPrompt: String,
        userPrompt: String,
        tools: List<ToolDefinition>?,
        imageBase64List: List<String> = emptyList(),
        maxTokens: Int = DEFAULT_MAX_TOKENS,
        callerTag: String = "unknown"
    ): LLMCallResult? {
```

将该方法末尾的:
```kotlin
        return callWithMessages(messages, tools, maxTokens)
```
改为:
```kotlin
        return callWithMessages(messages, tools, maxTokens, callerTag)
```

**1e. `callWithMessages()` 增加 callerTag 并包裹 interceptorChain：**

将整个 `callWithMessages` 方法替换为：

```kotlin
    /**
     * 多轮消息 LLM 调用
     *
     * 支持完整的多轮对话，包括 assistant(tool_calls) + tool(result) 消息。
     * 用于 SubAgent 的 tool_call 迭代循环。
     *
     * @param callerTag 调用方标识，用于拦截器链中的分类统计
     * @param maxTokens 最大输出 token 数，不同调用方按角色传入：
     *   编排器 3500、设备操控子代理 2000、简单子代理 1200、摘要生成 800
     */
    suspend fun callWithMessages(
        messages: List<Any>,
        tools: List<ToolDefinition>?,
        maxTokens: Int = DEFAULT_MAX_TOKENS,
        callerTag: String = "unknown"
    ): LLMCallResult? {
        val context = LLMCallContext(
            callerTag = callerTag,
            model = preferencesStorage.currentModelId ?: "",
            messageCount = messages.size,
            toolCount = tools?.size ?: 0,
            maxTokens = maxTokens
        )
        return interceptorChain.execute(context) {
            doCallWithMessages(messages, tools, maxTokens)
        }
    }

    /**
     * 实际 LLM 调用逻辑（从原 callWithMessages 提取）
     */
    private suspend fun doCallWithMessages(
        messages: List<Any>,
        tools: List<ToolDefinition>?,
        maxTokens: Int
    ): LLMCallResult? {
        return try {
            val currentProvider = preferencesStorage.currentProvider
            val currentModelId = preferencesStorage.currentModelId ?: ""
            val currentBaseUrl = preferencesStorage.currentBaseUrl

            var apiKey = secureStorage.getModelApiKey(currentProvider)
            if (apiKey.isNullOrBlank()) {
                apiKey = secureStorage.getApiKey()
            }
            if (apiKey.isNullOrBlank()) {
                Log.e(TAG, "No API key configured")
                return null
            }

            val modelConfig = ModelConfig.create(
                provider = currentProvider,
                modelId = currentModelId,
                apiKey = apiKey,
                baseUrl = currentBaseUrl
            )
            val connector = getOrCreateConnector(currentProvider, modelConfig)

            if (tools != null) {
                Log.d(TAG, "携带 ${tools.size} 个工具定义，${messages.size} 条消息调用 LLM")
            }

            val request = ChatCompletionRequest(
                model = modelConfig.modelId,
                messages = messages,
                stream = false,
                temperature = 0.3f,
                maxTokens = maxTokens,
                tools = tools,
                apiKey = modelConfig.apiKey ?: "",
                url = "${modelConfig.baseUrl.trimEnd('/')}/chat/completions"
            )

            val result = connector.complete(request)
            result.getOrNull()?.let { response ->
                val choice = response.choices.firstOrNull()
                LLMCallResult(
                    content = choice?.message?.content ?: "",
                    tokensUsed = response.usage.totalTokens,
                    toolCalls = choice?.let { it.message.toolCalls ?: it.toolCalls },
                    finishReason = choice?.finishReason
                )
            }
        } catch (e: Exception) {
            Log.e(TAG, "LLM 调用失败: ${e.message}", e)
            null
        }
    }
```

- [ ] **Step 2: 提交**

```bash
git add app/src/main/java/com/example/chat/core/agent/infra/AgentLLMCaller.kt
git commit -m "feat: integrate interceptor chain into AgentLLMCaller with callerTag"
```

---

### Task 5: 调用方传入 callerTag

**Files:**
- Modify: `app/src/main/java/com/example/chat/core/agent/orchestrator/OrchestratorPlanner.kt:71`
- Modify: `app/src/main/java/com/example/chat/core/agent/sub/SubAgent.kt:93`
- Modify: `app/src/main/java/com/example/chat/core/agent/infra/AgentSummarizer.kt:46`

- [ ] **Step 1: OrchestratorPlanner — 传入 callerTag = "orchestrator"**

在 `OrchestratorPlanner.kt` 第 71 行，将:
```kotlin
            llmResult = llmCaller.call(
                systemPrompt, userPrompt, tools, imageBase64List,
                maxTokens = AgentLLMCaller.ORCHESTRATOR_MAX_TOKENS
            )
```
改为:
```kotlin
            llmResult = llmCaller.call(
                systemPrompt, userPrompt, tools, imageBase64List,
                maxTokens = AgentLLMCaller.ORCHESTRATOR_MAX_TOKENS,
                callerTag = "orchestrator"
            )
```

- [ ] **Step 2: SubAgent — 传入 callerTag = "subagent:{skillId}"**

在 `SubAgent.kt` 第 93 行，将:
```kotlin
            val llmResult = llmCaller.callWithMessages(messages, toolDefs, task.maxTokens)
```
改为:
```kotlin
            val callerTag = "subagent:${task.skillId ?: "general"}"
            val llmResult = llmCaller.callWithMessages(messages, toolDefs, task.maxTokens, callerTag)
```

- [ ] **Step 3: AgentSummarizer — 传入 callerTag = "summarizer"**

在 `AgentSummarizer.kt` 第 46 行，将:
```kotlin
                val llmResult = llmCaller.call(
                    summarizePrompt, userPrompt,
                    maxTokens = AgentLLMCaller.SUMMARIZER_MAX_TOKENS
                )
```
改为:
```kotlin
                val llmResult = llmCaller.call(
                    summarizePrompt, userPrompt,
                    maxTokens = AgentLLMCaller.SUMMARIZER_MAX_TOKENS,
                    callerTag = "summarizer"
                )
```

- [ ] **Step 4: 提交**

```bash
git add app/src/main/java/com/example/chat/core/agent/orchestrator/OrchestratorPlanner.kt app/src/main/java/com/example/chat/core/agent/sub/SubAgent.kt app/src/main/java/com/example/chat/core/agent/infra/AgentSummarizer.kt
git commit -m "feat: pass callerTag from orchestrator, subagent, and summarizer"
```

---

### Task 6: DI 注册 — AppModule

**Files:**
- Modify: `app/src/main/java/com/example/chat/di/AppModule.kt`

- [ ] **Step 1: 添加 imports 和 Provides 方法**

在 `AppModule.kt` 顶部 import 区域添加：

```kotlin
import com.example.chat.core.agent.interceptor.LLMCallInterceptorChain
import com.example.chat.core.agent.interceptor.impl.TokenTrackingInterceptor
import com.example.chat.infra.storage.TokenUsageDao
```

在 `AppModule` object 内（`provideConversationExampleDao` 之后）添加三个 Provides 方法：

```kotlin
    // Token 用量统计
    @Provides
    @Singleton
    fun provideTokenUsageDao(database: ChatDatabase): TokenUsageDao =
        database.tokenUsageDao()

    @Provides
    @Singleton
    fun provideTokenTrackingInterceptor(dao: TokenUsageDao): TokenTrackingInterceptor =
        TokenTrackingInterceptor(dao)

    @Provides
    @Singleton
    fun provideLLMCallInterceptorChain(
        tokenTrackingInterceptor: TokenTrackingInterceptor
    ): LLMCallInterceptorChain {
        val chain = LLMCallInterceptorChain()
        chain.addInterceptor(tokenTrackingInterceptor)
        return chain
    }
```

- [ ] **Step 2: 提交**

```bash
git add app/src/main/java/com/example/chat/di/AppModule.kt
git commit -m "feat: register TokenUsageDao, TokenTrackingInterceptor, and Chain in DI"
```

---

### Task 7: Settings UI — 入口按钮

**Files:**
- Modify: `app/src/main/res/layout/activity_settings.xml:970-971`
- Modify: `app/src/main/java/com/example/chat/ui/settings/SettingsActivity.kt:279-280`

- [ ] **Step 1: 在 activity_settings.xml "数据"卡片内顶部插入 Token 用量行**

在 `activity_settings.xml` 第 970 行（`android:orientation="vertical">` 之后，`<!-- 清除聊天 -->` 之前）插入：

```xml
                <!-- Token 用量统计 -->
                <LinearLayout
                    android:id="@+id/btnTokenUsage"
                    android:layout_width="match_parent"
                    android:layout_height="wrap_content"
                    android:background="?attr/selectableItemBackground"
                    android:clickable="true"
                    android:focusable="true"
                    android:gravity="center_vertical"
                    android:orientation="horizontal"
                    android:paddingHorizontal="12dp"
                    android:paddingVertical="10dp">

                    <TextView
                        android:layout_width="0dp"
                        android:layout_height="wrap_content"
                        android:layout_weight="1"
                        android:text="Token 用量统计"
                        android:textColor="@color/text_primary"
                        android:textSize="13sp" />

                    <TextView
                        android:layout_width="wrap_content"
                        android:layout_height="wrap_content"
                        android:text="查看"
                        android:textColor="@color/text_secondary"
                        android:textSize="12sp" />
                </LinearLayout>

                <View
                    android:layout_width="match_parent"
                    android:layout_height="0.5dp"
                    android:layout_marginStart="12dp"
                    android:background="@color/divider" />
```

- [ ] **Step 2: 在 SettingsActivity 添加跳转逻辑**

在 `SettingsActivity.kt` 的 `setupListeners()` 方法中，在 `// ==================== 数据管理 ====================` 注释之后、`btnClearChat.setOnClickListener` 之前添加：

```kotlin
            btnTokenUsage.setOnClickListener {
                startActivity(Intent(this@SettingsActivity, TokenUsageActivity::class.java))
            }
```

在文件顶部添加 import：
```kotlin
import com.example.chat.ui.settings.TokenUsageActivity
```

- [ ] **Step 3: 提交**

```bash
git add app/src/main/res/layout/activity_settings.xml app/src/main/java/com/example/chat/ui/settings/SettingsActivity.kt
git commit -m "feat: add Token usage button in Settings data section"
```

---

### Task 8: TokenUsageActivity 布局

**Files:**
- Create: `app/src/main/res/layout/activity_token_usage.xml`

- [ ] **Step 1: 创建布局文件**

创建 `app/src/main/res/layout/activity_token_usage.xml`:

```xml
<?xml version="1.0" encoding="utf-8"?>
<LinearLayout xmlns:android="http://schemas.android.com/apk/res/android"
    xmlns:app="http://schemas.android.com/apk/res-auto"
    android:layout_width="match_parent"
    android:layout_height="match_parent"
    android:background="@color/miku_bg"
    android:orientation="vertical">

    <!-- Toolbar -->
    <androidx.appcompat.widget.Toolbar
        android:id="@+id/toolbar"
        android:layout_width="match_parent"
        android:layout_height="56dp"
        android:layout_marginTop="24dp"
        android:background="@color/miku_bg"
        android:elevation="0dp"
        app:titleTextColor="@color/text_primary" />

    <ScrollView
        android:layout_width="match_parent"
        android:layout_height="match_parent"
        android:clipToPadding="false"
        android:overScrollMode="never">

        <LinearLayout
            android:layout_width="match_parent"
            android:layout_height="wrap_content"
            android:orientation="vertical"
            android:paddingBottom="24dp">

            <!-- ==================== 汇总卡片 ==================== -->
            <LinearLayout
                android:layout_width="match_parent"
                android:layout_height="wrap_content"
                android:layout_marginHorizontal="12dp"
                android:layout_marginTop="8dp"
                android:background="@drawable/settings_card_bg"
                android:orientation="vertical"
                android:padding="16dp">

                <TextView
                    android:id="@+id/textTotalTokens"
                    android:layout_width="wrap_content"
                    android:layout_height="wrap_content"
                    android:text="总计: 0 tokens"
                    android:textColor="@color/text_primary"
                    android:textSize="18sp"
                    android:textStyle="bold" />

                <LinearLayout
                    android:layout_width="wrap_content"
                    android:layout_height="wrap_content"
                    android:layout_marginTop="4dp"
                    android:orientation="horizontal">

                    <TextView
                        android:id="@+id/textTotalCalls"
                        android:layout_width="wrap_content"
                        android:layout_height="wrap_content"
                        android:text="调用: 0次"
                        android:textColor="@color/text_secondary"
                        android:textSize="12sp" />

                    <TextView
                        android:layout_width="wrap_content"
                        android:layout_height="wrap_content"
                        android:layout_marginHorizontal="8dp"
                        android:text="|"
                        android:textColor="@color/text_secondary"
                        android:textSize="12sp" />

                    <TextView
                        android:id="@+id/textTodayTokens"
                        android:layout_width="wrap_content"
                        android:layout_height="wrap_content"
                        android:text="今日: 0"
                        android:textColor="@color/text_secondary"
                        android:textSize="12sp" />
                </LinearLayout>
            </LinearLayout>

            <!-- ==================== 分类用量 ==================== -->
            <TextView
                android:layout_width="wrap_content"
                android:layout_height="wrap_content"
                android:layout_marginStart="16dp"
                android:layout_marginTop="14dp"
                android:text="分类用量"
                android:textColor="@color/text_secondary"
                android:textSize="11sp" />

            <LinearLayout
                android:id="@+id/layoutCategories"
                android:layout_width="match_parent"
                android:layout_height="wrap_content"
                android:layout_marginHorizontal="12dp"
                android:layout_marginTop="4dp"
                android:background="@drawable/settings_card_bg"
                android:orientation="vertical"
                android:padding="12dp" />

            <!-- ==================== 子Agent 明细 ==================== -->
            <LinearLayout
                android:id="@+id/layoutSubAgentSection"
                android:layout_width="match_parent"
                android:layout_height="wrap_content"
                android:layout_marginHorizontal="12dp"
                android:layout_marginTop="8dp"
                android:background="@drawable/settings_card_bg"
                android:orientation="vertical"
                android:padding="12dp"
                android:visibility="gone">

                <TextView
                    android:layout_width="wrap_content"
                    android:layout_height="wrap_content"
                    android:text="子Agent 明细"
                    android:textColor="@color/text_secondary"
                    android:textSize="11sp" />

                <LinearLayout
                    android:id="@+id/layoutSubAgentDetails"
                    android:layout_width="match_parent"
                    android:layout_height="wrap_content"
                    android:layout_marginTop="8dp"
                    android:orientation="vertical" />
            </LinearLayout>

            <!-- ==================== 清除按钮 ==================== -->
            <LinearLayout
                android:id="@+id/btnClearTokenUsage"
                android:layout_width="match_parent"
                android:layout_height="wrap_content"
                android:layout_marginHorizontal="12dp"
                android:layout_marginTop="16dp"
                android:background="@drawable/settings_card_bg"
                android:clickable="true"
                android:focusable="true"
                android:gravity="center"
                android:paddingVertical="12dp">

                <TextView
                    android:layout_width="wrap_content"
                    android:layout_height="wrap_content"
                    android:text="清除统计数据"
                    android:textColor="#E53935"
                    android:textSize="13sp" />
            </LinearLayout>

            <!-- ==================== 空状态 ==================== -->
            <TextView
                android:id="@+id/textEmptyState"
                android:layout_width="match_parent"
                android:layout_height="wrap_content"
                android:layout_marginTop="48dp"
                android:gravity="center"
                android:text="暂无统计数据"
                android:textColor="@color/text_secondary"
                android:textSize="14sp"
                android:visibility="gone" />

        </LinearLayout>
    </ScrollView>
</LinearLayout>
```

- [ ] **Step 2: 提交**

```bash
git add app/src/main/res/layout/activity_token_usage.xml
git commit -m "feat: add activity_token_usage.xml layout"
```

---

### Task 9: TokenUsageActivity 实现

**Files:**
- Create: `app/src/main/java/com/example/chat/ui/settings/TokenUsageActivity.kt`
- Modify: `app/src/main/AndroidManifest.xml`

- [ ] **Step 1: 创建 TokenUsageActivity**

创建 `app/src/main/java/com/example/chat/ui/settings/TokenUsageActivity.kt`:

```kotlin
package com.example.chat.ui.settings

import android.os.Bundle
import android.view.MenuItem
import android.view.View
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import com.example.chat.R
import com.example.chat.databinding.ActivityTokenUsageBinding
import com.example.chat.infra.storage.TokenCategorySummary
import com.example.chat.infra.storage.TokenUsageDao
import com.example.chat.ui.components.ModernDialogHelper
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.launch
import java.text.NumberFormat
import java.util.Calendar
import java.util.Locale
import javax.inject.Inject

@AndroidEntryPoint
class TokenUsageActivity : AppCompatActivity() {

    private lateinit var binding: ActivityTokenUsageBinding

    @Inject
    lateinit var tokenUsageDao: TokenUsageDao

    private val numberFormat = NumberFormat.getNumberInstance(Locale.getDefault())

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityTokenUsageBinding.inflate(layoutInflater)
        setContentView(binding.root)

        setupToolbar()
        setupListeners()
        loadData()
    }

    private fun setupToolbar() {
        setSupportActionBar(binding.toolbar)
        supportActionBar?.apply {
            setDisplayHomeAsUpEnabled(true)
            setDisplayShowHomeEnabled(true)
            title = "Token 用量统计"
        }
    }

    private fun setupListeners() {
        binding.btnClearTokenUsage.setOnClickListener {
            ModernDialogHelper.showConfirmDialog(
                context = this,
                title = "清除统计数据",
                message = "确定要清除所有 Token 用量统计数据吗？此操作不可撤销。"
            ) {
                lifecycleScope.launch {
                    tokenUsageDao.deleteAll()
                    loadData()
                }
            }
        }
    }

    private fun loadData() {
        lifecycleScope.launch {
            val totalTokens = tokenUsageDao.getTotalTokens()
            val totalCalls = tokenUsageDao.getTotalCallCount()

            val todayStart = Calendar.getInstance().apply {
                set(Calendar.HOUR_OF_DAY, 0)
                set(Calendar.MINUTE, 0)
                set(Calendar.SECOND, 0)
                set(Calendar.MILLISECOND, 0)
            }.timeInMillis
            val todayTokens = tokenUsageDao.getTodayTokens(todayStart)

            val categories = tokenUsageDao.getUsageByCategory()
            val subAgentDetails = tokenUsageDao.getSubAgentUsageBySkill()

            // 更新汇总
            binding.textTotalTokens.text = "总计: ${numberFormat.format(totalTokens)} tokens"
            binding.textTotalCalls.text = "调用: ${numberFormat.format(totalCalls)}次"
            binding.textTodayTokens.text = "今日: ${numberFormat.format(todayTokens)}"

            // 空状态
            if (totalTokens == 0L) {
                binding.textEmptyState.visibility = View.VISIBLE
                binding.layoutCategories.visibility = View.GONE
                binding.layoutSubAgentSection.visibility = View.GONE
                binding.btnClearTokenUsage.visibility = View.GONE
                return@launch
            }

            binding.textEmptyState.visibility = View.GONE
            binding.layoutCategories.visibility = View.VISIBLE
            binding.btnClearTokenUsage.visibility = View.VISIBLE

            // 渲染分类
            renderCategories(categories, totalTokens)

            // 渲染子Agent明细
            if (subAgentDetails.isNotEmpty()) {
                binding.layoutSubAgentSection.visibility = View.VISIBLE
                val subAgentTotal = categories.find { it.category == "subagent" }?.total ?: 1L
                renderSubAgentDetails(subAgentDetails, subAgentTotal)
            } else {
                binding.layoutSubAgentSection.visibility = View.GONE
            }
        }
    }

    private fun renderCategories(categories: List<TokenCategorySummary>, total: Long) {
        val container = binding.layoutCategories
        container.removeAllViews()

        val categoryNames = mapOf(
            "orchestrator" to "编排器",
            "subagent" to "子Agent",
            "summarizer" to "摘要器",
            "compressor" to "压缩器"
        )

        for (summary in categories) {
            val displayName = categoryNames[summary.category] ?: summary.category
            val percentage = if (total > 0) (summary.total * 100 / total).toInt() else 0
            addCategoryRow(container, displayName, summary.total, summary.callCount, percentage)
        }
    }

    private fun renderSubAgentDetails(details: List<TokenCategorySummary>, subAgentTotal: Long) {
        val container = binding.layoutSubAgentDetails
        container.removeAllViews()

        for (detail in details) {
            val percentage = if (subAgentTotal > 0) (detail.total * 100 / subAgentTotal).toInt() else 0
            addCategoryRow(container, detail.category, detail.total, detail.callCount, percentage)
        }
    }

    private fun addCategoryRow(
        container: LinearLayout,
        name: String,
        tokens: Long,
        callCount: Int,
        percentage: Int
    ) {
        val row = layoutInflater.inflate(R.layout.item_token_usage_row, container, false)

        row.findViewById<TextView>(R.id.textCategoryName).text = name
        row.findViewById<TextView>(R.id.textTokenCount).text =
            "${numberFormat.format(tokens)} ($percentage%)"
        row.findViewById<TextView>(R.id.textCallCount).text = "${callCount}次调用"

        val progressBar = row.findViewById<ProgressBar>(R.id.progressCategory)
        progressBar.max = 100
        progressBar.progress = percentage

        container.addView(row)
    }

    override fun onOptionsItemSelected(item: MenuItem): Boolean {
        return when (item.itemId) {
            android.R.id.home -> { finish(); true }
            else -> super.onOptionsItemSelected(item)
        }
    }
}
```

- [ ] **Step 2: 创建行布局 item_token_usage_row.xml**

创建 `app/src/main/res/layout/item_token_usage_row.xml`:

```xml
<?xml version="1.0" encoding="utf-8"?>
<LinearLayout xmlns:android="http://schemas.android.com/apk/res/android"
    android:layout_width="match_parent"
    android:layout_height="wrap_content"
    android:orientation="vertical"
    android:paddingVertical="6dp">

    <LinearLayout
        android:layout_width="match_parent"
        android:layout_height="wrap_content"
        android:gravity="center_vertical"
        android:orientation="horizontal">

        <TextView
            android:id="@+id/textCategoryName"
            android:layout_width="0dp"
            android:layout_height="wrap_content"
            android:layout_weight="1"
            android:textColor="@color/text_primary"
            android:textSize="13sp" />

        <TextView
            android:id="@+id/textTokenCount"
            android:layout_width="wrap_content"
            android:layout_height="wrap_content"
            android:textColor="@color/text_primary"
            android:textSize="13sp" />
    </LinearLayout>

    <ProgressBar
        android:id="@+id/progressCategory"
        style="?android:attr/progressBarStyleHorizontal"
        android:layout_width="match_parent"
        android:layout_height="6dp"
        android:layout_marginTop="4dp"
        android:max="100"
        android:progressDrawable="@drawable/token_usage_progress" />

    <TextView
        android:id="@+id/textCallCount"
        android:layout_width="wrap_content"
        android:layout_height="wrap_content"
        android:layout_marginTop="2dp"
        android:textColor="@color/text_secondary"
        android:textSize="11sp" />
</LinearLayout>
```

- [ ] **Step 3: 创建进度条 drawable**

创建 `app/src/main/res/drawable/token_usage_progress.xml`:

```xml
<?xml version="1.0" encoding="utf-8"?>
<layer-list xmlns:android="http://schemas.android.com/apk/res/android">
    <item android:id="@android:id/background">
        <shape android:shape="rectangle">
            <corners android:radius="3dp" />
            <solid android:color="#1A000000" />
        </shape>
    </item>
    <item android:id="@android:id/progress">
        <clip>
            <shape android:shape="rectangle">
                <corners android:radius="3dp" />
                <solid android:color="@color/accent" />
            </shape>
        </clip>
    </item>
</layer-list>
```

- [ ] **Step 4: 在 AndroidManifest.xml 注册 Activity**

在 `AndroidManifest.xml` 中，找到 `UITreeBlacklistActivity` 注册行附近，在其后添加：

```xml
        <activity
            android:name=".ui.settings.TokenUsageActivity"
            android:exported="false"
            android:parentActivityName=".ui.settings.SettingsActivity" />
```

- [ ] **Step 5: 提交**

```bash
git add app/src/main/java/com/example/chat/ui/settings/TokenUsageActivity.kt app/src/main/res/layout/item_token_usage_row.xml app/src/main/res/drawable/token_usage_progress.xml app/src/main/AndroidManifest.xml
git commit -m "feat: add TokenUsageActivity with categorized usage display"
```

---

### Task 10: 构建验证

- [ ] **Step 1: 运行 Gradle 构建**

```bash
cd D:/APP/chat && ./gradlew assembleDebug 2>&1 | tail -20
```

预期: BUILD SUCCESSFUL

- [ ] **Step 2: 如有编译错误，修复并提交**

常见问题：
- import 路径错误 → 修正 import
- ViewBinding 未生成 `btnTokenUsage` → 确认 XML 中 id 正确
- Hilt 依赖注入错误 → 确认 AppModule 中 provides 方法签名

- [ ] **Step 3: 最终提交（如有修复）**

```bash
git add -A && git commit -m "fix: resolve build issues for token usage interceptor"
```
