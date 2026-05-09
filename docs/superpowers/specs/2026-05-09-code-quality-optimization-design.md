# 代码质量优化设计文档

**日期**: 2026-05-09
**作者**: Claude Opus 4.6
**状态**: 待审核（第二版 - 已修正架构问题）

---

## 概述

本文档描述 4 个代码质量优化点的实现设计，涵盖 Prompt Runtime、工具调用基础设施、情感分析模块和 UI 层架构。

---

## 优化点清单

| # | 问题 | 影响范围 | 风险等级 |
|---|------|---------|---------|
| 1 | PromptTemplateLoader JSON 解析脆弱 | Prompt Runtime 核心 | 中 |
| 2 | ToolInvoker 静态缓存内存泄漏风险 | 工具调用基础设施 | 中-高 |
| 3 | EmotionAnalyzer LLM 调用无超时控制 | 情感分析模块 | 低 |
| 4 | ChatViewModel 职责过重（9 个依赖） | UI 层架构 | 中 |

---

## 优化 1：PromptTemplateLoader JSON 解析改进

### 问题分析

当前代码使用字符串内容判断文件类型：

```kotlin
// PromptTemplateLoader.kt:147-157
if (trimmedJson.startsWith("[")) {
    return null  // 跳过数组格式
}
if (trimmedJson.contains("\"tools\"") && !trimmedJson.contains("\"id\"")) {
    return null  // 跳过工具定义
}
```

问题：
1. 如果模板内容恰好包含 `"tools"` 字符串会被误判
2. 数组格式的模板文件无法加载
3. 判断逻辑与文件内容耦合，不够健壮

### 设计方案

**文件命名约定**

```
assets/prompts/
├── emotion_analysis_template.json    → 模板文件（明确标识）
├── chat_system_template.json         → 模板文件
├── device_control_tools.json         → 工具定义文件（跳过）
└── ...
```

**命名规则：**
- 模板文件：`*_template.json` 或 `*_templates.jsonl`
- 工具定义：`*_tools.json`

**实现代码：**

```kotlin
companion object {
    private const val TEMPLATE_SUFFIX = "_template.json"
    private const val TEMPLATES_SUFFIX = "_templates.jsonl"
    private const val TOOLS_SUFFIX = "_tools.json"
}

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

**迁移计划：**

1. 重命名现有模板文件：
   - `emotion_analysis.json` → `emotion_analysis_template.json`
   - `intent_recognition.json` → `intent_recognition_template.json`
   - `image_enhance.json` → `image_enhance_template.json`
   - `chat_*.json` → `chat_*_template.json`

2. 保持 `device_control_tools.json` 不变（工具定义）

### 验证标准

- [ ] 所有模板文件正确加载
- [ ] 工具定义文件被正确跳过
- [ ] 日志输出清晰标识文件类型

---

## 优化 2：ToolInvoker 方法缓存改进

### 问题分析

当前静态缓存：

```kotlin
companion object {
    private val methodCache = mutableMapOf<String, MethodInfo>()
}
```

问题：
1. 静态缓存生命周期与应用进程相同，无法释放
2. 方法信息包含 `Method` 对象引用，可能导致 ClassLoader 泄漏
3. 非线程安全，多协程并发调用可能出问题
4. 无统计信息，无法监控缓存效率

### 设计方案

**生产级方案：MethodInfo 永久缓存 + ClassLoader 弱引用追踪**

> **关键设计决策**：
> - MethodInfo 是 JVM 元数据，热点稳定，不需要 WeakReference
> - ClassLoader 才需要 WeakReference（支持插件化场景）
> - 层级关系：MethodInfo → Class → ClassLoader

```kotlin
package com.example.chat.infra.localtool

import java.lang.ref.WeakReference
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong

/**
 * 方法缓存信息
 */
data class MethodInfo(
    val method: java.lang.reflect.Method,
    val paramNames: List<String>,
    val paramTypes: List<Class<*>>,
    val hasDangerousAnnotation: Boolean,
    val dangerousType: DangerousOperation?,
    val isSuspend: Boolean = false
)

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

**ToolInvoker 改动：**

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

**清理时机：**

在 `ChatApplication.kt` 中添加低内存回调：

```kotlin
override fun onLowMemory() {
    super.onLowMemory()
    MethodCacheRegistry.cleanupOrphanedEntries()
}
```

### 验证标准

- [ ] 多协程并发调用无并发问题
- [ ] 缓存命中率统计正常
- [ ] 低内存时 cleanup 正常执行
- [ ] 现有功能不受影响

---

## 优化 3：EmotionAnalyzer LLM 调用超时控制

### 问题分析

当前代码：

```kotlin
suspend fun analyze(text: String, context: String? = null): EmotionResult = withContext(Dispatchers.Default) {
    val llmResult = analyzeWithLLM(text, context)  // 无超时控制
    ...
}
```

问题：
1. LLM 调用可能无限等待（网络问题、服务端超时）
2. 用户等待时间不可控
3. 可能导致协程资源泄漏

### 设计方案

**添加 withTimeout 超时控制 + 区分 Timeout 和 Error**

```kotlin
companion object {
    private const val TAG = "EmotionAnalyzer"
    private const val LLM_TIMEOUT_MS = 30_000L  // 30 秒超时
}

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
        fun neutral() = Success(
            emotionVector = EmotionVector.neutral(),
            trend = EmotionTrend.STABLE,
            cause = null,
            recommendedStrategies = emptyList(),
            rawAnalysis = null
        )
    }
}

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

**超时时间选择：**
- 30 秒：平衡用户体验和分析质量
- 情感分析是辅助功能，超时降级为中性是合理的

**降级策略：**
- 超时 → 返回 `EmotionResult.Timeout`（UI 可做降级动画）
- 错误 → 返回 `EmotionResult.Error`（UI 可显示错误提示）
- 不影响主流程

**UI 使用示例：**

```kotlin
when (val result = emotionAnalyzer.analyze(text)) {
    is EmotionResult.Success -> {
        // 正常处理
    }
    is EmotionResult.Timeout -> {
        // 可显示"分析超时"提示或降级动画
    }
    is EmotionResult.Error -> {
        // 可显示错误信息
    }
}
```

### 验证标准

- [ ] 正常调用返回正确结果
- [ ] 超时时返回 Timeout 结果
- [ ] 错误时返回 Error 结果
- [ ] 日志正确记录超时/错误事件
- [ ] 不影响主对话流程

---

## 优化 4：ChatViewModel 职责拆分

### 问题分析

当前 ChatViewModel 有 9 个依赖注入，职责混杂：

```kotlin
@HiltViewModel
class ChatViewModel @Inject constructor(
    private val chatCoordinator: ChatCoordinator,
    private val messageManager: MessageManager,
    private val messageContextBuilder: MessageContextBuilder,
    private val mediaManager: MediaManager,        // 媒体控制
    private val sessionManager: SessionManager,
    private val mcpManager: MCPManager,            // MCP 工具
    private val botEmotionManager: BotEmotionManager,
    private val stickerSelector: StickerSelector,
    private val preferencesStorage: PreferencesStorage,
    private val secureStorage: SecureStorage
) : ViewModel()
```

**本质问题**：ViewModel = Mini Service Layer，而不是 UI State Holder

### 设计方案

**目标架构：ViewModel 只保留 UiState + Intent dispatch**

```
ChatViewModel (UiState + Intent dispatch)
       ↓
ChatOrchestrator (业务编排)
       ↓
[Message / Session / Emotion / Tool]
       ↓
McpController / MediaController (状态管理)
```

#### 4.1 ChatOrchestrator（业务编排层）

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

#### 4.2 McpController（纯状态 + suspend API）

> **关键设计决策**：Controller 不拥有生命周期，由 ViewModel 传入 CoroutineScope

```kotlin
package com.example.chat.core.mcp

import android.util.Log
import com.example.chat.core.protocol.MCPManager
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

#### 4.3 MediaController（纯状态 + suspend API）

```kotlin
package com.example.chat.core.media

import android.util.Log
import com.example.chat.core.media.MediaManager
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

#### 4.4 重构后的 ChatViewModel

```kotlin
@HiltViewModel
class ChatViewModel @Inject constructor(
    @ApplicationContext private val context: Context,
    private val orchestrator: ChatOrchestrator,
    private val preferencesStorage: PreferencesStorage,
    private val mcpController: McpController,
    private val mediaController: MediaController
) : ViewModel() {

    companion object {
        private const val TAG = "ChatViewModel"
    }

    private val _uiState = MutableStateFlow(ChatUiState())
    val uiState: StateFlow<ChatUiState> = _uiState.asStateFlow()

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

    // ... 其他方法委托给 Orchestrator 和 Controller ...

    private fun toggleTool(toolId: String) {
        mcpController.toggleTool(toolId)
    }

    private fun refreshTools() {
        viewModelScope.launch {
            mcpController.refreshTools()
        }
    }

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

    override fun onCleared() {
        super.onCleared()
        mediaController.release()
    }
}
```

#### 4.5 依赖注入配置

```kotlin
// AppModule.kt 添加
@Provides
@Singleton
fun provideChatOrchestrator(
    chatCoordinator: ChatCoordinator,
    messageManager: MessageManager,
    messageContextBuilder: MessageContextBuilder,
    sessionManager: SessionManager,
    botEmotionManager: BotEmotionManager,
    stickerSelector: StickerSelector
): ChatOrchestrator {
    return ChatOrchestrator(
        chatCoordinator = chatCoordinator,
        messageManager = messageManager,
        messageContextBuilder = messageContextBuilder,
        sessionManager = sessionManager,
        botEmotionManager = botEmotionManager,
        stickerSelector = stickerSelector
    )
}

@Provides
@Singleton
fun provideMcpController(
    mcpManager: MCPManager,
    secureStorage: SecureStorage
): McpController {
    return McpController(mcpManager, secureStorage)
}

@Provides
@Singleton
fun provideMediaController(
    mediaManager: MediaManager,
    preferencesStorage: PreferencesStorage
): MediaController {
    return MediaController(mediaManager, preferencesStorage)
}
```

### 拆分后的职责边界

| 组件 | 职责 | 依赖数量 |
|------|------|---------|
| **ChatViewModel** | UiState + Intent dispatch | 4（大幅减少） |
| **ChatOrchestrator** | 业务编排 | 6 |
| **McpController** | MCP 状态管理 | 2 |
| **MediaController** | 媒体状态管理 | 2 |

### 验证标准

- [ ] MCP 工具功能正常
- [ ] ASR/TTS 功能正常
- [ ] 录音功能正常
- [ ] 现有对话流程不受影响
- [ ] 无内存泄漏
- [ ] ViewModel 销毁时协程正确取消

---

## 实施顺序

按模块分步实施，每个优化点独立验证：

1. **优化 1**：PromptTemplateLoader JSON 解析改进
   - 重命名模板文件
   - 修改解析逻辑
   - 验证模板加载

2. **优化 2**：ToolInvoker 方法缓存改进
   - 创建 MethodCacheRegistry
   - 修改 ToolInvoker
   - 添加低内存清理

3. **优化 3**：EmotionAnalyzer 超时控制
   - 修改 EmotionResult 为 sealed class
   - 添加 withTimeout
   - 添加异常处理

4. **优化 4**：ChatViewModel 职责拆分
   - 创建 ChatOrchestrator
   - 创建 McpController
   - 创建 MediaController
   - 重构 ChatViewModel
   - 更新依赖注入

---

## 风险与注意事项

1. **优化 1**：需要重命名现有模板文件，确保不影响线上用户
2. **优化 2**：ClassLoader 弱引用追踪需在插件化场景下验证
3. **优化 3**：超时时间可根据实际 LLM 响应时间调整
4. **优化 4**：Controller 不使用 GlobalScope，由 ViewModel 传入 CoroutineScope

---

## 后续建议

1. 监控 MethodCacheRegistry 的缓存命中率
2. 考虑将超时时间配置化（从 PreferencesStorage 读取）
3. 未来演进：MethodHandle 替代 Method 反射
4. 考虑为 Controller 添加生命周期感知（LifecycleOwner）
