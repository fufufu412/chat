# Code Quality Optimization Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Implement 4 code quality optimizations for Prompt Runtime, tool invocation, emotion analysis, and UI architecture.

**Architecture:**
- Optimization 1: File naming convention for robust template loading
- Optimization 2: ConcurrentHashMap + ClassLoader weak reference for thread-safe method cache
- Optimization 3: Sealed class EmotionResult with timeout control
- Optimization 4: ChatOrchestrator + McpController + MediaController architecture

**Tech Stack:** Kotlin, Hilt DI, Coroutines, StateFlow, Android Architecture Components

---

## File Structure

### New Files
| File | Responsibility |
|------|---------------|
| `app/src/main/java/com/example/chat/infra/localtool/MethodCacheRegistry.kt` | Thread-safe method cache with ClassLoader tracking |
| `app/src/main/java/com/example/chat/core/chat/ChatOrchestrator.kt` | Business orchestration layer |
| `app/src/main/java/com/example/chat/core/mcp/McpController.kt` | MCP state management (scope injection) |
| `app/src/main/java/com/example/chat/core/media/MediaController.kt` | Media state management (scope injection) |

### Modified Files
| File | Changes |
|------|---------|
| `app/src/main/java/com/example/chat/core/prompt/PromptTemplateLoader.kt` | File naming convention logic |
| `app/src/main/java/com/example/chat/infra/localtool/ToolInvoker.kt` | Use MethodCacheRegistry |
| `app/src/main/java/com/example/chat/core/emotion/analyzer/EmotionAnalyzer.kt` | Sealed class result + timeout |
| `app/src/main/java/com/example/chat/core/emotion/model/EmotionResult.kt` | Convert to sealed class |
| `app/src/main/java/com/example/chat/ui/chat/ChatViewModel.kt` | Use new architecture |
| `app/src/main/java/com/example/chat/di/AppModule.kt` | Add new providers |
| `app/src/main/java/com/example/chat/ChatApplication.kt` | Add onLowMemory callback |
| `app/src/main/assets/prompts/*.json` | Rename to `*_template.json` |

---

## Task 1: PromptTemplateLoader File Naming Convention

**Files:**
- Modify: `app/src/main/java/com/example/chat/core/prompt/PromptTemplateLoader.kt`
- Rename: `app/src/main/assets/prompts/*.json` → `*_template.json`

### Step 1: Rename template files

```bash
cd app/src/main/assets/prompts
mv emotion_analysis.json emotion_analysis_template.json
mv intent_recognition.json intent_recognition_template.json
mv image_enhance.json image_enhance_template.json
mv chat_pronoun_guidance.json chat_pronoun_guidance_template.json
mv chat_style_guidance.json chat_style_guidance_template.json
mv chat_core_identity.json chat_core_identity_template.json
mv chat_location_time.json chat_location_time_template.json
mv chat_memory_hints.json chat_memory_hints_template.json
mv chat_examples.json chat_examples_template.json
mv chat_behavior_params.json chat_behavior_params_template.json
mv chat_system.json chat_system_template.json
mv chat_simple.json chat_simple_template.json
# device_control_tools.json stays unchanged
```

- [ ] **Step 2: Update PromptTemplateLoader constants**

Modify `app/src/main/java/com/example/chat/core/prompt/PromptTemplateLoader.kt`:

```kotlin
companion object {
    private const val TAG = "PromptTemplateLoader"
    private const val PROMPTS_DIR = "prompts"
    private const val TEMPLATE_SUFFIX = "_template.json"
    private const val TEMPLATES_SUFFIX = "_templates.jsonl"
    private const val TOOLS_SUFFIX = "_tools.json"
}
```

- [ ] **Step 3: Add file type detection methods**

Add to `PromptTemplateLoader.kt` after companion object:

```kotlin
/**
 * 判断是否为模板文件
 */
private fun isTemplateFile(fileName: String): Boolean {
    return fileName.endsWith(TEMPLATE_SUFFIX) || fileName.endsWith(TEMPLATES_SUFFIX)
}

/**
 * 判断是否为工具定义文件
 */
private fun isToolsFile(fileName: String): Boolean {
    return fileName.endsWith(TOOLS_SUFFIX)
}
```

- [ ] **Step 4: Update loadSingleTemplate method**

Replace the existing `loadSingleTemplate` method:

```kotlin
/**
 * 加载单个模板文件
 */
private fun loadSingleTemplate(fileName: String) {
    // 跳过工具定义文件
    if (isToolsFile(fileName)) {
        Log.d(TAG, "Skipping tools file: $fileName")
        return
    }

    // 只处理模板文件
    if (!isTemplateFile(fileName)) {
        Log.d(TAG, "Skipping non-template file: $fileName")
        return
    }

    try {
        val filePath = "$PROMPTS_DIR/$fileName"
        val json = context.assets.open(filePath).bufferedReader().use { it.readText() }
        val template = parseTemplate(json)

        if (template != null) {
            cacheTemplate(template)
        }
    } catch (e: Exception) {
        Log.e(TAG, "Failed to load template: $fileName", e)
    }
}
```

- [ ] **Step 5: Simplify parseTemplate method**

Replace the existing `parseTemplate` method (remove brittle string detection):

```kotlin
/**
 * 解析模板 JSON
 */
private fun parseTemplate(json: String): PromptTemplate? {
    return try {
        val dto = gson.fromJson(json, PromptTemplateDto::class.java)
        dto.toPromptTemplate()
    } catch (e: Exception) {
        Log.e(TAG, "Failed to parse template json: ${json.take(100)}", e)
        null
    }
}
```

- [ ] **Step 6: Commit optimization 1**

```bash
git add app/src/main/assets/prompts/*.json
git add app/src/main/java/com/example/chat/core/prompt/PromptTemplateLoader.kt
git commit -m "feat: add file naming convention for PromptTemplateLoader

- Rename template files to *_template.json suffix
- Add isTemplateFile() and isToolsFile() detection
- Remove brittle string content detection
- Keep device_control_tools.json unchanged

Co-Authored-By: Claude Opus 4.6 <noreply@anthropic.com>"
```

---

## Task 2: MethodCacheRegistry Implementation

**Files:**
- Create: `app/src/main/java/com/example/chat/infra/localtool/MethodCacheRegistry.kt`
- Modify: `app/src/main/java/com/example/chat/infra/localtool/ToolInvoker.kt`
- Modify: `app/src/main/java/com/example/chat/ChatApplication.kt`

### Step 1: Create MethodCacheRegistry

Create `app/src/main/java/com/example/chat/infra/localtool/MethodCacheRegistry.kt`:

```kotlin
package com.example.chat.infra.localtool

import java.lang.ref.WeakReference
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong

/**
 * 缓存统计信息
 */
data class CacheStats(
    val size: Int,
    val hitCount: Long,
    val missCount: Long
)

/**
 * 方法缓存注册表（进程级共享）
 *
 * 设计考量：
 * 1. ConcurrentHashMap 保证线程安全
 * 2. MethodInfo 永久缓存（热点稳定，不需要淘汰）
 * 3. ClassLoader 弱引用追踪（支持插件化场景）
 *
 * 层级关系：
 * - MethodInfo: 不需要 Weak（小对象，长期使用）
 * - Class: 不需要 Weak（JVM 元数据）
 * - ClassLoader: 需要 Weak（插件卸载时释放）
 *
 * 未来演进方向：
 * - MethodHandle 替代 Method 反射（Java 8+ MethodHandles.lookup()）
 * - 最终形态：ToolDefinition -> InvokerFactory -> MethodHandle -> Direct Call Site
 */
object MethodCacheRegistry {

    // MethodInfo 永久缓存（热点稳定，不需要淘汰）
    private val cache = ConcurrentHashMap<String, MethodInfo>()

    // ClassLoader 弱引用追踪（用于插件卸载检测）
    private val classLoaderRefs = ConcurrentHashMap<String, WeakReference<ClassLoader>>()

    // 统计信息
    private val hitCount = AtomicLong(0)
    private val missCount = AtomicLong(0)

    /**
     * 获取缓存的方法信息
     */
    fun get(key: String): MethodInfo? {
        val info = cache[key]
        if (info != null) {
            hitCount.incrementAndGet()
            return info
        }
        missCount.incrementAndGet()
        return null
    }

    /**
     * 存入方法信息
     * @param classLoader 可选，用于插件化场景的 ClassLoader 追踪
     */
    fun put(key: String, info: MethodInfo, classLoader: ClassLoader? = null) {
        cache[key] = info
        // 追踪 ClassLoader（用于插件卸载检测）
        if (classLoader != null) {
            classLoaderRefs[key] = WeakReference(classLoader)
        }
    }

    /**
     * 清理已卸载插件的缓存
     * 当 ClassLoader 被 GC 时，清理对应的方法缓存
     * 建议在低内存时或定期调用
     */
    fun cleanupOrphanedEntries() {
        val orphanedKeys = mutableListOf<String>()
        classLoaderRefs.forEach { (key, ref) ->
            if (ref.get() == null) {
                orphanedKeys.add(key)
            }
        }
        orphanedKeys.forEach { key ->
            cache.remove(key)
            classLoaderRefs.remove(key)
        }
    }

    /**
     * 获取缓存统计信息
     */
    fun getStats(): CacheStats {
        return CacheStats(
            size = cache.size,
            hitCount = hitCount.get(),
            missCount = missCount.get()
        )
    }

    /**
     * 清空缓存
     */
    fun clear() {
        cache.clear()
        classLoaderRefs.clear()
        hitCount.set(0)
        missCount.set(0)
    }
}
```

- [ ] **Step 2: Update ToolInvoker to use MethodCacheRegistry**

In `ToolInvoker.kt`, modify `findMethodCached`:

```kotlin
/**
 * 查找方法（带缓存）
 */
private fun findMethodCached(clazz: Class<*>, methodName: String, args: Map<String, Any?>): MethodInfo? {
    val cacheKey = "${clazz.name}.$methodName(${args.size})"

    // 使用进程级共享缓存
    val cached = MethodCacheRegistry.get(cacheKey)
    if (cached != null && validateArgs(cached, args)) {
        return cached
    }

    val methodInfo = findMethod(clazz, methodName, args)
    if (methodInfo != null) {
        // 传入 ClassLoader 用于插件化场景
        MethodCacheRegistry.put(cacheKey, methodInfo, clazz.classLoader)
        Log.d(TAG, "Cached method: $cacheKey")
    }

    return methodInfo
}
```

- [ ] **Step 3: Update clearCache and add getCacheStats in ToolInvoker**

Replace existing `clearCache` method:

```kotlin
/**
 * 清除方法缓存
 */
fun clearCache() {
    MethodCacheRegistry.clear()
    Log.d(TAG, "Method cache cleared")
}

/**
 * 获取缓存统计信息
 */
fun getCacheStats(): CacheStats {
    return MethodCacheRegistry.getStats()
}
```

- [ ] **Step 4: Remove static methodCache from ToolInvoker companion object**

Remove this line from companion object:

```kotlin
// REMOVE: private val methodCache = mutableMapOf<String, MethodInfo>()
```

- [ ] **Step 5: Add import for MethodCacheRegistry**

Add at top of `ToolInvoker.kt`:

```kotlin
import com.example.chat.infra.localtool.MethodCacheRegistry
import com.example.chat.infra.localtool.CacheStats
```

- [ ] **Step 6: Add onLowMemory callback to ChatApplication**

Add to `ChatApplication.kt`:

```kotlin
override fun onLowMemory() {
    super.onLowMemory()
    // 清理已卸载插件的方法缓存
    com.example.chat.infra.localtool.MethodCacheRegistry.cleanupOrphanedEntries()
}
```

- [ ] **Step 7: Commit optimization 2**

```bash
git add app/src/main/java/com/example/chat/infra/localtool/MethodCacheRegistry.kt
git add app/src/main/java/com/example/chat/infra/localtool/ToolInvoker.kt
git add app/src/main/java/com/example/chat/ChatApplication.kt
git commit -m "feat: add MethodCacheRegistry for thread-safe method caching

- Create MethodCacheRegistry with ConcurrentHashMap
- Add ClassLoader weak reference tracking for plugin support
- Update ToolInvoker to use shared cache
- Add onLowMemory callback for orphaned entry cleanup

Co-Authored-By: Claude Opus 4.6 <noreply@anthropic.com>"
```

---

## Task 3: EmotionAnalyzer Timeout Control

**Files:**
- Modify: `app/src/main/java/com/example/chat/core/emotion/model/EmotionResult.kt`
- Modify: `app/src/main/java/com/example/chat/core/emotion/analyzer/EmotionAnalyzer.kt`

### Step 1: Convert EmotionResult to sealed class

Replace `app/src/main/java/com/example/chat/core/emotion/model/EmotionResult.kt`:

```kotlin
package com.example.chat.core.emotion.model

/**
 * 情感分析结果（区分成功、超时、错误）
 */
sealed class EmotionResult {
    abstract val emotionVector: EmotionVector
    abstract val trend: EmotionTrend

    /** 成功分析 */
    data class Success(
        override val emotionVector: EmotionVector,
        override val trend: EmotionTrend,
        val cause: String?,
        val recommendedStrategies: List<String>,
        val rawAnalysis: String?
    ) : EmotionResult()

    /** 超时降级 */
    data class Timeout(
        override val emotionVector: EmotionVector = EmotionVector.neutral(),
        override val trend: EmotionTrend = EmotionTrend.STABLE,
        val timeoutMs: Long
    ) : EmotionResult()

    /** 错误降级 */
    data class Error(
        override val emotionVector: EmotionVector = EmotionVector.neutral(),
        override val trend: EmotionTrend = EmotionTrend.STABLE,
        val errorMessage: String
    ) : EmotionResult()

    companion object {
        fun neutral(): EmotionResult = Success(
            emotionVector = EmotionVector.neutral(),
            trend = EmotionTrend.STABLE,
            cause = null,
            recommendedStrategies = emptyList(),
            rawAnalysis = null
        )
    }
}
```

- [ ] **Step 2: Add timeout constant to EmotionAnalyzer**

Add to `EmotionAnalyzer.kt` companion object:

```kotlin
companion object {
    private const val TAG = "EmotionAnalyzer"
    private const val LLM_TIMEOUT_MS = 30_000L  // 30 秒超时
}
```

- [ ] **Step 3: Add import for TimeoutCancellationException**

Add to imports in `EmotionAnalyzer.kt`:

```kotlin
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.withTimeout
```

- [ ] **Step 4: Update analyze method with timeout control**

Replace the `analyze` method in `EmotionAnalyzer.kt`:

```kotlin
/**
 * 分析文本的情感（使用LLM）
 * @param text 待分析文本
 * @param context 上下文信息（可选）
 * @return 情感分析结果
 */
suspend fun analyze(text: String, context: String? = null): EmotionResult = withContext(Dispatchers.Default) {
    try {
        val llmResult = withTimeout(LLM_TIMEOUT_MS) {
            analyzeWithLLM(text, context)
        }

        if (llmResult != null) {
            llmResult
        } else {
            EmotionResult.Error(errorMessage = "LLM returned null")
        }
    } catch (e: TimeoutCancellationException) {
        Log.w(TAG, "Emotion analysis timeout after ${LLM_TIMEOUT_MS}ms")
        EmotionResult.Timeout(timeoutMs = LLM_TIMEOUT_MS)
    } catch (e: Exception) {
        Log.e(TAG, "Emotion analysis failed: ${e.message}")
        EmotionResult.Error(errorMessage = e.message ?: "Unknown error")
    }
}
```

- [ ] **Step 5: Update parseLLMEmotionResponse to return Success**

Modify `parseLLMEmotionResponse` to return `EmotionResult.Success`:

```kotlin
private fun parseLLMEmotionResponse(content: String, originalText: String): EmotionResult {
    return try {
        val jsonStr = extractJson(content)
        val parsed = json.decodeFromString<LLMSimpleEmotionResponse>(jsonStr)

        val emotions = mutableMapOf<EmotionType, Float>()
        try {
            val emotionType = EmotionType.valueOf(parsed.emotion.uppercase())
            emotions[emotionType] = parsed.intensity.coerceIn(0f, 1f)
        } catch (e: Exception) {
            Log.w(TAG, "Unknown emotion type: ${parsed.emotion}")
        }

        val emotionVector = if (emotions.isNotEmpty()) {
            EmotionVector(emotions)
        } else {
            EmotionVector.neutral()
        }

        EmotionResult.Success(
            emotionVector = emotionVector,
            trend = EmotionTrend.STABLE,
            cause = null,
            recommendedStrategies = emptyList(),
            rawAnalysis = null
        )
    } catch (e: Exception) {
        Log.e(TAG, "Parse LLM response failed: ${e.message}")
        EmotionResult.Error(errorMessage = e.message ?: "Parse failed")
    }
}
```

- [ ] **Step 6: Commit optimization 3**

```bash
git add app/src/main/java/com/example/chat/core/emotion/model/EmotionResult.kt
git add app/src/main/java/com/example/chat/core/emotion/analyzer/EmotionAnalyzer.kt
git commit -m "feat: add timeout control and sealed class EmotionResult

- Convert EmotionResult to sealed class (Success/Timeout/Error)
- Add 30s timeout for LLM emotion analysis
- Distinguish timeout from error for UI handling

Co-Authored-By: Claude Opus 4.6 <noreply@anthropic.com>"
```

---

## Task 4: ChatOrchestrator Implementation

**Files:**
- Create: `app/src/main/java/com/example/chat/core/chat/ChatOrchestrator.kt`

### Step 1: Create ChatOrchestrator

Create `app/src/main/java/com/example/chat/core/chat/ChatOrchestrator.kt`:

```kotlin
package com.example.chat.core.chat

import com.example.chat.core.emotion.manager.BotEmotionManager
import com.example.chat.core.emotion.model.BotEmotionState
import com.example.chat.core.emotion.sticker.StickerSelector
import com.example.chat.core.message.MessageContextBuilder
import com.example.chat.core.message.MessageManager
import com.example.chat.core.response.Response
import com.example.chat.core.response.ResponseGenerator
import com.example.chat.core.session.SessionManager
import com.example.chat.ui.chat.ChatUiMessage
import com.example.chat.ui.chat.QuotedMessage
import kotlinx.coroutines.flow.Flow
import javax.inject.Inject
import javax.inject.Singleton

/**
 * 聊天业务编排器
 * 统一管理消息处理、会话、情绪等业务逻辑
 *
 * 职责：
 * - 消息处理编排
 * - 会话管理
 * - 情绪状态管理
 * - 表情包选择
 */
@Singleton
class ChatOrchestrator @Inject constructor(
    private val chatCoordinator: ChatCoordinator,
    private val messageManager: MessageManager,
    private val messageContextBuilder: MessageContextBuilder,
    private val sessionManager: SessionManager,
    private val botEmotionManager: BotEmotionManager,
    private val stickerSelector: StickerSelector
) {
    /**
     * 处理用户消息
     */
    suspend fun processUserMessage(
        text: String,
        imageUri: String?,
        quotedMessage: QuotedMessage?,
        sessionId: String,
        toolCallback: ResponseGenerator.ToolExecutionCallback
    ): Result<Response> {
        return chatCoordinator.processUserMessage(
            text = text,
            imageUri = imageUri,
            quotedMessage = quotedMessage,
            sessionId = sessionId,
            toolExecutionCallback = toolCallback
        )
    }

    /**
     * 处理 Bot 响应
     */
    suspend fun processBotResponse(
        response: Response,
        sessionId: String,
        messageId: String
    ): Result<List<ChatUiMessage>> {
        return chatCoordinator.processBotResponse(response, sessionId, messageId)
    }

    /**
     * 初始化会话
     */
    suspend fun initializeSession(roleId: String): Result<String> {
        return sessionManager.initializeSessionForRole(roleId)
    }

    /**
     * 获取当前角色
     */
    fun getCurrentRole() = sessionManager.getCurrentRole()

    /**
     * 切换角色
     */
    suspend fun switchRole(roleId: String): Result<String> {
        return sessionManager.switchRole(roleId)
    }

    /**
     * 观察消息
     */
    fun observeMessages(sessionId: String): Flow<List<ChatUiMessage>> {
        return sessionManager.observeMessages(sessionId)
    }

    /**
     * 保存消息
     */
    fun saveMessage(message: ChatUiMessage, sessionId: String) {
        messageManager.saveMessage(message, sessionId)
    }

    /**
     * 获取草稿
     */
    fun getDraft(sessionId: String): String? {
        return sessionManager.getDraft(sessionId)
    }

    /**
     * 保存草稿
     */
    fun saveDraft(sessionId: String, draft: String) {
        sessionManager.saveDraft(sessionId, draft)
    }

    /**
     * 清空会话
     */
    fun clearSession(sessionId: String) {
        sessionManager.clearSession(sessionId)
    }

    /**
     * 获取 Bot 情绪状态
     */
    fun getBotEmotionState(): BotEmotionState {
        return botEmotionManager.getCurrentState()
    }

    /**
     * 选择表情包
     */
    fun selectSticker(text: String, emotionState: BotEmotionState): String? {
        return stickerSelector.selectSticker(text, emotionState)
    }

    /**
     * 创建用户 UI 消息
     */
    fun createUserUiMessage(
        text: String,
        imageUri: String?,
        quotedMessage: QuotedMessage?,
        hideTextInBubble: Boolean = false
    ): ChatUiMessage {
        return messageContextBuilder.createUserUiMessage(
            text = text,
            imageUri = imageUri,
            quotedMessage = quotedMessage,
            hideTextInBubble = hideTextInBubble
        )
    }
}
```

- [ ] **Step 2: Commit ChatOrchestrator**

```bash
git add app/src/main/java/com/example/chat/core/chat/ChatOrchestrator.kt
git commit -m "feat: add ChatOrchestrator for business orchestration

- Unify message processing, session, emotion management
- Provide clean API for ChatViewModel
- Reduce ViewModel complexity

Co-Authored-By: Claude Opus 4.6 <noreply@anthropic.com>"
```

---

## Task 5: McpController Implementation

**Files:**
- Create: `app/src/main/java/com/example/chat/core/mcp/McpController.kt`

### Step 1: Create McpController

Create `app/src/main/java/com/example/chat/core/mcp/McpController.kt`:

```kotlin
package com.example.chat.core.mcp

import android.util.Log
import com.example.chat.core.protocol.MCPManager
import com.example.chat.core.protocol.ToolInfo
import com.example.chat.infra.storage.SecureStorage
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import javax.inject.Inject
import javax.inject.Singleton

/**
 * MCP 工具控制器
 * 负责管理 MCP 服务器的连接、工具状态
 *
 * 设计原则：
 * - 纯状态 + suspend API
 * - 不拥有生命周期，由 ViewModel 传入 CoroutineScope
 * - 不使用 GlobalScope
 */
@Singleton
class McpController @Inject constructor(
    private val mcpManager: MCPManager,
    private val secureStorage: SecureStorage
) {
    companion object {
        private const val TAG = "McpController"
    }

    private val _availableTools = MutableStateFlow<List<ToolInfo>>(emptyList())
    val availableTools: StateFlow<List<ToolInfo>> = _availableTools.asStateFlow()

    private val _enabledTools = MutableStateFlow<Set<String>>(emptySet())
    val enabledTools: StateFlow<Set<String>> = _enabledTools.asStateFlow()

    /**
     * 初始化 MCP（同步）
     */
    fun initialize() {
        val savedServers = secureStorage.getMCPServers()
        mcpManager.loadServers(savedServers)
        Log.d(TAG, "MCP servers loaded: ${savedServers.size}")
    }

    /**
     * 观察工具状态（由 ViewModel 传入 scope）
     */
    fun observeTools(scope: CoroutineScope) {
        scope.launch {
            mcpManager.availableTools.collect { tools ->
                _availableTools.value = tools
            }
        }
        scope.launch {
            mcpManager.enabledTools.collect { enabledIds ->
                _enabledTools.value = enabledIds
            }
        }
    }

    /**
     * 连接所有已启用的服务器（suspend）
     */
    suspend fun connectAllEnabled() {
        mcpManager.connectAllEnabled()
    }

    /**
     * 切换工具启用状态
     */
    fun toggleTool(toolId: String) {
        mcpManager.toggleTool(toolId)
    }

    /**
     * 刷新所有工具（suspend）
     */
    suspend fun refreshTools() {
        mcpManager.refreshAllTools()
    }
}
```

- [ ] **Step 2: Commit McpController**

```bash
git add app/src/main/java/com/example/chat/core/mcp/McpController.kt
git commit -m "feat: add McpController with scope injection

- Pure state + suspend API pattern
- No GlobalScope, scope injected by ViewModel
- Manage MCP server connection and tool state

Co-Authored-By: Claude Opus 4.6 <noreply@anthropic.com>"
```

---

## Task 6: MediaController Implementation

**Files:**
- Create: `app/src/main/java/com/example/chat/core/media/MediaController.kt`

### Step 1: Create MediaController

Create `app/src/main/java/com/example/chat/core/media/MediaController.kt`:

```kotlin
package com.example.chat.core.media

import android.util.Log
import com.example.chat.infra.storage.PreferencesStorage
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import javax.inject.Inject
import javax.inject.Singleton

/**
 * 媒体控制器
 * 负责管理 ASR/TTS 媒体状态
 *
 * 设计原则：
 * - 纯状态 + suspend API
 * - 不拥有生命周期，由 ViewModel 传入 CoroutineScope
 * - 不使用 GlobalScope
 */
@Singleton
class MediaController @Inject constructor(
    private val mediaManager: MediaManager,
    private val preferencesStorage: PreferencesStorage
) {
    companion object {
        private const val TAG = "MediaController"
    }

    // 媒体状态
    private val _isRecording = MutableStateFlow(false)
    val isRecording: StateFlow<Boolean> = _isRecording.asStateFlow()

    private val _transcription = MutableStateFlow("")
    val transcription: StateFlow<String> = _transcription.asStateFlow()

    private val _recordingDuration = MutableStateFlow(0L)
    val recordingDuration: StateFlow<Long> = _recordingDuration.asStateFlow()

    private val _isSpeaking = MutableStateFlow(false)
    val isSpeaking: StateFlow<Boolean> = _isSpeaking.asStateFlow()

    private val _ttsEnabled = MutableStateFlow(false)
    val ttsEnabled: StateFlow<Boolean> = _ttsEnabled.asStateFlow()

    private val _asrError = MutableStateFlow<String?>(null)
    val asrError: StateFlow<String?> = _asrError.asStateFlow()

    /**
     * 初始化媒体控制器（同步）
     */
    fun initialize() {
        _ttsEnabled.value = preferencesStorage.ttsEnabled
        Log.d(TAG, "MediaController initialized, ttsEnabled=${_ttsEnabled.value}")
    }

    /**
     * 观察媒体管理器状态（由 ViewModel 传入 scope）
     */
    fun observeMediaStates(scope: CoroutineScope) {
        scope.launch {
            mediaManager.isRecording.collect { isRecording ->
                _isRecording.value = isRecording
            }
        }
        scope.launch {
            mediaManager.transcription.collect { text ->
                _transcription.value = text
            }
        }
        scope.launch {
            mediaManager.recordingDuration.collect { duration ->
                _recordingDuration.value = duration
            }
        }
        scope.launch {
            mediaManager.asrError.collect { error ->
                _asrError.value = error
            }
        }
        scope.launch {
            mediaManager.isSpeaking.collect { isSpeaking ->
                _isSpeaking.value = isSpeaking
            }
        }
        scope.launch {
            mediaManager.ttsEnabled.collect { enabled ->
                _ttsEnabled.value = enabled
            }
        }
    }

    /**
     * 开始录音（suspend）
     */
    suspend fun startRecording(): Result<Unit> {
        return mediaManager.startRecording()
    }

    /**
     * 停止录音
     */
    fun stopRecording(): String {
        return mediaManager.stopRecording()
    }

    /**
     * 取消录音
     */
    fun cancelRecording() {
        mediaManager.cancelRecording()
    }

    /**
     * 切换 TTS 启用状态
     */
    fun toggleTtsEnabled() {
        mediaManager.toggleTtsEnabled()
    }

    /**
     * 播放语音
     */
    fun speak(text: String) {
        mediaManager.speak(text)
    }

    /**
     * 释放资源
     */
    fun release() {
        mediaManager.release()
    }
}
```

- [ ] **Step 2: Commit MediaController**

```bash
git add app/src/main/java/com/example/chat/core/media/MediaController.kt
git commit -m "feat: add MediaController with scope injection

- Pure state + suspend API pattern
- No GlobalScope, scope injected by ViewModel
- Manage ASR/TTS media state

Co-Authored-By: Claude Opus 4.6 <noreply@anthropic.com>"
```

---

## Task 7: Update AppModule DI Configuration

**Files:**
- Modify: `app/src/main/java/com/example/chat/di/AppModule.kt`

### Step 1: Add import statements

Add to imports in `AppModule.kt`:

```kotlin
import com.example.chat.core.chat.ChatOrchestrator
import com.example.chat.core.mcp.McpController
import com.example.chat.core.media.MediaController
```

### Step 2: Add provider methods

Add to `AppModule.kt` before the closing brace:

```kotlin
// ==================== 新架构组件 ====================

// ChatOrchestrator - 业务编排层
@Provides
@Singleton
fun provideChatOrchestrator(
    chatCoordinator: ChatCoordinator,
    messageManager: MessageManager,
    messageContextBuilder: MessageContextBuilder,
    sessionManager: SessionManager,
    botEmotionManager: com.example.chat.core.emotion.manager.BotEmotionManager,
    stickerSelector: com.example.chat.core.emotion.sticker.StickerSelector
): ChatOrchestrator = ChatOrchestrator(
    chatCoordinator = chatCoordinator,
    messageManager = messageManager,
    messageContextBuilder = messageContextBuilder,
    sessionManager = sessionManager,
    botEmotionManager = botEmotionManager,
    stickerSelector = stickerSelector
)

// McpController - MCP 状态管理
@Provides
@Singleton
fun provideMcpController(
    mcpManager: MCPManager,
    secureStorage: SecureStorage
): McpController = McpController(mcpManager, secureStorage)

// MediaController - 媒体状态管理
@Provides
@Singleton
fun provideMediaController(
    mediaManager: MediaManager,
    preferencesStorage: PreferencesStorage
): MediaController = MediaController(mediaManager, preferencesStorage)
```

- [ ] **Step 3: Commit AppModule update**

```bash
git add app/src/main/java/com/example/chat/di/AppModule.kt
git commit -m "feat: add DI providers for new architecture components

- Add ChatOrchestrator provider
- Add McpController provider
- Add MediaController provider

Co-Authored-By: Claude Opus 4.6 <noreply@anthropic.com>"
```

---

## Task 8: Refactor ChatViewModel

**Files:**
- Modify: `app/src/main/java/com/example/chat/ui/chat/ChatViewModel.kt`

### Step 1: Update imports

Replace imports in `ChatViewModel.kt`:

```kotlin
package com.example.chat.ui.chat

import android.content.Context
import android.util.Log
import com.example.chat.core.chat.ChatOrchestrator
import com.example.chat.core.emotion.behavior.BehaviorParamsCalculator
import com.example.chat.core.emotion.manager.BotEmotionManager
import com.example.chat.core.emotion.sticker.StickerSelector
import com.example.chat.core.mcp.McpController
import com.example.chat.core.media.MediaController
import com.example.chat.core.memory.Sender
import com.example.chat.core.protocol.MCPManager
import com.example.chat.core.response.Response
import com.example.chat.core.response.ResponseGenerator
import com.example.chat.infra.notification.NotificationHelper
import com.example.chat.infra.storage.PreferencesStorage
import com.example.chat.infra.storage.SecureStorage
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import java.util.UUID
import javax.inject.Inject
```

### Step 2: Update constructor

Replace the constructor:

```kotlin
@HiltViewModel
class ChatViewModel @Inject constructor(
    @ApplicationContext private val context: Context,
    private val orchestrator: ChatOrchestrator,
    private val preferencesStorage: PreferencesStorage,
    private val mcpController: McpController,
    private val mediaController: MediaController,
    private val botEmotionManager: BotEmotionManager
) : ViewModel() {
```

### Step 3: Update init block

Replace the init block:

```kotlin
init {
    // 初始化 MCP（传入 viewModelScope）
    mcpController.initialize()
    mcpController.observeTools(viewModelScope)
    viewModelScope.launch {
        mcpController.connectAllEnabled()
    }

    // 初始化媒体（传入 viewModelScope）
    mediaController.initialize()
    mediaController.observeMediaStates(viewModelScope)

    // 初始化当前角色
    _uiState.update {
        it.copy(
            currentRole = orchestrator.getCurrentRole(),
            ttsEnabled = preferencesStorage.ttsEnabled
        )
    }

    // 初始化会话
    viewModelScope.launch {
        initializeSession()
    }

    // 观察状态
    observeMediaStates()
    observeMcpTools()
}
```

### Step 4: Update observeMediaStates

Replace the method:

```kotlin
/**
 * 观察媒体状态
 */
private fun observeMediaStates() {
    viewModelScope.launch {
        mediaController.isRecording.collect { isRecording ->
            _uiState.update { it.copy(isRecording = isRecording) }
        }
    }

    viewModelScope.launch {
        mediaController.transcription.collect { text ->
            if (_uiState.value.isRecording) {
                _uiState.update { it.copy(liveTranscription = text) }
            }
        }
    }

    viewModelScope.launch {
        mediaController.recordingDuration.collect { duration ->
            _uiState.update { it.copy(recordingDuration = duration) }
        }
    }

    viewModelScope.launch {
        mediaController.asrError.collect { error ->
            error?.let {
                _uiState.update { state -> state.copy(error = it) }
            }
        }
    }

    viewModelScope.launch {
        mediaController.isSpeaking.collect { isSpeaking ->
            _uiState.update { it.copy(isSpeaking = isSpeaking) }
        }
    }

    viewModelScope.launch {
        mediaController.ttsEnabled.collect { enabled ->
            _uiState.update { it.copy(ttsEnabled = enabled) }
        }
    }
}
```

### Step 5: Update observeMcpTools

Replace the method:

```kotlin
/**
 * 观察 MCP 工具状态
 */
private fun observeMcpTools() {
    viewModelScope.launch {
        mcpController.availableTools.collect { tools ->
            _uiState.update { it.copy(availableTools = tools) }
        }
    }

    viewModelScope.launch {
        mcpController.enabledTools.collect { enabledIds ->
            _uiState.update { it.copy(enabledToolIds = enabledIds) }
        }
    }
}
```

### Step 6: Update media control methods

Replace the media control methods:

```kotlin
private fun startRecording() {
    viewModelScope.launch {
        val result = mediaController.startRecording()
        if (result.isFailure) {
            _uiState.update {
                it.copy(error = result.exceptionOrNull()?.message ?: "录音启动失败")
            }
        }
    }
}

private fun stopRecording() {
    val text = mediaController.stopRecording()
    _uiState.update {
        it.copy(
            recordingDuration = 0,
            liveTranscription = "",
            inputText = text
        )
    }
}

private fun cancelRecording() {
    mediaController.cancelRecording()
    _uiState.update {
        it.copy(
            inputText = "",
            recordingDuration = 0,
            liveTranscription = ""
        )
    }
}

private fun toggleSpeaker() {
    mediaController.toggleTtsEnabled()
}
```

### Step 7: Update MCP methods

Replace the MCP methods:

```kotlin
private fun toggleTool(toolId: String) {
    mcpController.toggleTool(toolId)
}

private fun refreshTools() {
    viewModelScope.launch {
        mcpController.refreshTools()
    }
}
```

### Step 8: Update onCleared

Replace the method:

```kotlin
override fun onCleared() {
    super.onCleared()
    mediaController.release()
}
```

### Step 9: Update sendMessage to use orchestrator

In the `sendMessage` method, replace:

```kotlin
// 使用 MessageContextBuilder 创建用户消息
val userMessage = messageContextBuilder.createUserUiMessage(...)
```

with:

```kotlin
// 使用 Orchestrator 创建用户消息
val userMessage = orchestrator.createUserUiMessage(
    text = text,
    imageUri = imageUri,
    quotedMessage = quotedMessage,
    hideTextInBubble = hideTextInBubble
)
```

And replace:

```kotlin
// 调用协调器处理消息
val result = chatCoordinator.processUserMessage(...)
```

with:

```kotlin
// 使用 Orchestrator 处理消息
val result = orchestrator.processUserMessage(
    text = text,
    imageUri = imageUri,
    quotedMessage = quotedMessage,
    sessionId = sessionId,
    toolCallback = toolCallback
)
```

### Step 10: Update handleBotResponse to use orchestrator

Replace:

```kotlin
val result = chatCoordinator.processBotResponse(response, sessionId, botMessageId)
```

with:

```kotlin
val result = orchestrator.processBotResponse(response, sessionId, botMessageId)
```

### Step 11: Update handleAutoEmoji to use orchestrator

Replace:

```kotlin
val botEmotionState = botEmotionManager.getCurrentState()
val stickerFileName = stickerSelector.selectSticker(botText, botEmotionState)
```

with:

```kotlin
val botEmotionState = orchestrator.getBotEmotionState()
val stickerFileName = orchestrator.selectSticker(botText, botEmotionState)
```

### Step 12: Commit ChatViewModel refactor

```bash
git add app/src/main/java/com/example/chat/ui/chat/ChatViewModel.kt
git commit -m "refactor: simplify ChatViewModel with new architecture

- Use ChatOrchestrator for business logic
- Use McpController for MCP state management
- Use MediaController for media state management
- Reduce dependencies from 9 to 6
- Remove GlobalScope usage

Co-Authored-By: Claude Opus 4.6 <noreply@anthropic.com>"
```

---

## Task 9: Final Verification and Integration Commit

### Step 1: Build and verify

```bash
./gradlew assembleDebug
```

Expected: BUILD SUCCESSFUL

### Step 2: Run tests (if available)

```bash
./gradlew test
```

Expected: All tests pass

### Step 3: Create integration commit

```bash
git add -A
git commit -m "feat: complete code quality optimization

## Summary

### Optimization 1: PromptTemplateLoader
- File naming convention: *_template.json for templates
- Robust file type detection instead of string content

### Optimization 2: MethodCacheRegistry
- Thread-safe ConcurrentHashMap for method caching
- ClassLoader weak reference tracking for plugin support
- onLowMemory callback for orphaned entry cleanup

### Optimization 3: EmotionAnalyzer
- Sealed class EmotionResult (Success/Timeout/Error)
- 30s timeout for LLM calls
- Clear error distinction for UI handling

### Optimization 4: ChatViewModel Architecture
- ChatOrchestrator for business orchestration
- McpController with scope injection (no GlobalScope)
- MediaController with scope injection
- Reduced ViewModel dependencies from 9 to 6

Co-Authored-By: Claude Opus 4.6 <noreply@anthropic.com>"
```

---

## Verification Checklist

- [ ] All template files renamed to `*_template.json`
- [ ] `device_control_tools.json` unchanged
- [ ] MethodCacheRegistry compiles without errors
- [ ] EmotionResult sealed class compiles
- [ ] ChatOrchestrator compiles without errors
- [ ] McpController compiles without errors
- [ ] MediaController compiles without errors
- [ ] AppModule providers added correctly
- [ ] ChatViewModel compiles without errors
- [ ] Build succeeds
- [ ] No GlobalScope usage in new code
- [ ] All scope injection uses viewModelScope
