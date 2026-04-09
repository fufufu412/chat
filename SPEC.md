# AI Chat Robot - Technical Specification
**版本: 1.0** | **日期: 2026-04-04** | **状态: 草稿**

---

## 1. 项目概述与愿景

### 1.1 产品定位
一款**像素风格**的移动端AI多模态对话助手，支持MCP协议扩展，能以文字、语音、图片、表情包等多种形式回应用户。具备智能意图识别、角色自定义、模型灵活配置能力。

### 1.2 核心特性
- 多模态对话（文字/语音/图片/表情包）
- MCP (Model Context Protocol) 协议支持
- 意图识别引擎（底层实现）
- 自定义任务角色系统
- 多模型配置管理
- 像素风格UI
- 高性能/低内存占用

### 1.3 目标用户
- 普通用户：日常对话助手
- 开发者：MCP扩展调试
- 企业用户：定制化AI角色

---

## 2. 系统架构

```
┌─────────────────────────────────────────────────────────────┐
│                      PRESENTATION LAYER                     │
│  ┌─────────────┐  ┌─────────────┐  ┌─────────────┐        │
│  │ Pixel ChatUI │  │ Role Config │  │ MCP Manager │        │
│  └─────────────┘  └─────────────┘  └─────────────┘        │
├─────────────────────────────────────────────────────────────┤
│                      DOMAIN LAYER                            │
│  ┌─────────────┐  ┌─────────────┐  ┌─────────────┐        │
│  │IntentEngine │  │ResponseGen  │  │MemoryManager│        │
│  └─────────────┘  └─────────────┘  └─────────────┘        │
│  ┌─────────────┐  ┌─────────────┐  ┌─────────────┐        │
│  │ContextMgr   │  │SkillRouter │  │RoleManager  │        │
│  └─────────────┘  └─────────────┘  └─────────────┘        │
├─────────────────────────────────────────────────────────────┤
│                      INFRASTRUCTURE LAYER                   │
│  ┌─────────────┐  ┌─────────────┐  ┌─────────────┐        │
│  │MCPClient    │  │LLMConnector │  │TTS/ASR      │        │
│  └─────────────┘  └─────────────┘  └─────────────┘        │
│  ┌─────────────┐  ┌─────────────┐  ┌─────────────┐        │
│  │ImageGen    │  │CacheService │  │SecureStorage│        │
│  └─────────────┘  └─────────────┘  └─────────────┘        │
├─────────────────────────────────────────────────────────────┤
│                      PROTOCOL LAYER                         │
│  ┌─────────────────────────────────────────────────┐        │
│  │  MCP Protocol v1.0  │  Internal IPC Protocol   │        │
│  └─────────────────────────────────────────────────┘        │
└─────────────────────────────────────────────────────────────┘
```

---

## 3. 模块详细设计

### 3.1 IntentEngine - 意图识别引擎

**职责**：解析用户输入，识别核心意图、实体、情感

```kotlin
// 核心接口
interface IntentRecognizer {
    suspend fun recognize(input: UserInput): IntentResult
}

data class IntentResult(
    val intent: IntentType,           // 意图类型
    val entities: List<Entity>,        // 实体列表
    val sentiment: Sentiment,          // 情感分析
    val confidence: Float,             // 置信度 0.0-1.0
    val rawEntities: Map<String, Any>  // 原始实体数据
)

// 意图类型枚举
enum class IntentType {
    CHAT,              // 普通对话
    TASK_EXECUTION,    // 任务执行
    IMAGE_GENERATE,    // 图片生成
    VOICE_INPUT,       // 语音输入
    SYSTEM_COMMAND,    // 系统命令
    MCP_INVOKE,        // MCP调用
    ROLE_SWITCH,       // 角色切换
    UNKNOWN            // 未知
}
```

**识别流程**：
```
用户输入 → 预处理(分词/清洗) → 规则匹配 → BERT/Embedding相似度 → 意图分类
                                                    ↓
                                              实体抽取(NER)
                                                    ↓
                                              情感分析
                                                    ↓
                                            IntentResult
```

**实现要点**：
- 使用 `Kotlin Coroutines + Flow` 处理异步
- 本地轻量模型优先（减少网络依赖）
- 结果缓存，避免重复识别相同输入
- 使用 `LinkedHashMap` 做LRU缓存，控制内存

### 3.2 ResponseGenerator - 响应生成器

**职责**：根据意图和上下文生成多模态响应

```kotlin
interface ResponseGenerator {
    suspend fun generate(request: GenerationRequest): Response
    fun canHandle(intent: IntentType): Boolean
}

data class GenerationRequest(
    val intent: IntentType,
    val context: ConversationContext,
    val role: BotRole,
    val constraints: GenerationConstraints
)

sealed class Response {
    data class TextResponse(val text: String, val metadata: TextMetadata) : Response()
    data class VoiceResponse(val audioData: ByteArray, val duration: Long) : Response()
    data class ImageResponse(val imageUrl: String, val prompt: String) : Response()
    data class EmojiResponse(val emojis: List<String>) : Response()
    data class MultiModalResponse(val components: List<Response>) : Response()
}
```

### 3.3 MemoryManager - 内存管理器

**核心原则**：
- **无泄漏**：使用弱引用(WeakReference)管理可回收对象
- **受控大小**：固定最大容量，LRU淘汰
- **分层存储**：热数据(内存) / 冷数据(SQLite)

```kotlin
interface ChatMemory {
    fun remember(message: Message)                    // 记忆存储
    fun recall(query: String, limit: Int): List<Message>  // 记忆检索
    fun forget(sessionId: String)                      // 清理会话
    fun gc()                                           // 主动垃圾回收
}

// 内存结构
class SlidingWindowMemory(
    private val maxSize: Int = 100,
    private val windowSize: Int = 20
) : ChatMemory {
    // 使用 ArrayDeque 实现滑动窗口
    // 超出 windowSize 的消息转入冷存储
}

// 对话上下文
data class ConversationContext(
    val sessionId: String,
    val messages: List<Message>,       // 最近N条
    val longTermSummary: String,       // 长期记忆摘要
    val metadata: ContextMetadata
)
```

**内存安全策略**：
1. 所有大数据对象使用 `byte[]` 而非 `ByteArray?` 的包装
2. 图片/音频使用 `LruCache` + 磁盘缓存
3. ViewModel 使用 `ViewModelScope`，Activity使用 `lifecycleScope`
4. 避免在主线程持有长生命周期引用

### 3.4 MCPClient - MCP协议客户端

**MCP (Model Context Protocol)** 是AI模型上下文交互标准协议

```kotlin
// MCP协议定义
interface MCPClient {
    val protocolVersion: String get() = "1.0"

    suspend fun connect(serverUri: String): ConnectionResult
    suspend fun invoke(tool: MCPTool, params: JsonObject): InvokeResult
    suspend fun listTools(): List<MCPTool>
    fun disconnect()
}

// MCP工具定义
data class MCPTool(
    val id: String,
    val name: String,
    val description: String,
    val inputSchema: JsonObject,
    val outputSchema: JsonObject
)

// MCP消息格式
@JsonClass(generateAdapter = true)
data class MCPMessage(
    val jsonrpc: String = "2.0",
    val id: String,
    val method: String,
    val params: JsonObject?,
    val result: JsonObject?,
    val error: MCPError?
)

@JsonClass(generateAdapter = true)
data class MCPError(
    val code: Int,
    val message: String,
    val data: JsonObject?
)
```

**MCP传输层**：
- Primary: HTTP/SSE (Server-Sent Events) 长时间连接
- Fallback: WebSocket
- 本地: Unix Socket (Android上用abstract socket)

### 3.5 RoleManager - 角色管理器

```kotlin
interface RoleManager {
    fun createRole(config: RoleConfig): BotRole
    fun updateRole(roleId: String, config: RoleConfig)
    fun deleteRole(roleId: String)
    fun getRole(roleId: String): BotRole?
    fun listRoles(): List<BotRole>
    fun setActiveRole(roleId: String)
}

// 角色配置
data class RoleConfig(
    val id: String = UUID.randomUUID().toString(),
    val name: String,
    val description: String,
    val avatar: String?,              // 头像资源路径
    val personality: Personality,
    val skills: List<Skill>,           // 技能列表
    val defaultModel: ModelConfig,
    val promptTemplate: String,        // 系统提示词模板
    val mcpServers: List<MCPServerConfig>
)

data class Personality(
    val traits: List<PersonalityTrait>,  // 外向/内向等
    val speakingStyle: SpeakingStyle,    // 正式/休闲
    val responseLength: ResponseLength   // 简短/详细
)

data class Skill(
    val id: String,
    val name: String,
    val description: String,
    val intentFilter: IntentFilter,      // 什么意图触发此技能
    val executor: SkillExecutor
)

interface SkillExecutor {
    suspend fun execute(context: ExecutionContext): SkillResult
}

// ModelConfig - 模型配置，支持多种AI提供商
data class ModelConfig(
    val modelId: String,           // 模型ID，如 "gpt-4o", "doubao-pro-32k", "qwen-turbo"
    val provider: String,          // 提供商: openai, doubao, qwen, deepseek, anthropic, local
    val apiKey: String?,           // API密钥（加密存储）
    val baseUrl: String,           // API基础URL
    val maxTokens: Int = 4000,     // 最大生成token数
    val temperature: Float = 0.7f  // 采样温度
) {
    companion object {
        // 支持的提供商及默认配置
        object Defaults {
            const val OPENAI_BASE_URL = "https://api.openai.com/v1"
            const val OPENAI_DEFAULT_MODEL = "gpt-4o"

            const val DOUBAO_BASE_URL = "https://ark.cn-beijing.volces.com/api/v3"
            const val DOUBAO_DEFAULT_MODEL = "doubao-pro-32k"

            const val QWEN_BASE_URL = "https://dashscope.aliyuncs.com/compatible-mode/v1"
            const val QWEN_DEFAULT_MODEL = "qwen-turbo"

            const val DEEPSEEK_BASE_URL = "https://api.deepseek.com/v1"
            const val DEEPSEEK_DEFAULT_MODEL = "deepseek-chat"

            const val ANTHROPIC_BASE_URL = "https://api.anthropic.com/v1"
            const val ANTHROPIC_DEFAULT_MODEL = "claude-3-5-sonnet-20241022"

            const val LOCAL_BASE_URL = "http://localhost:11434/v1"
            const val LOCAL_DEFAULT_MODEL = "llama3"
        }

        fun create(provider: String, modelId: String? = null, apiKey: String? = null, baseUrl: String? = null): ModelConfig
    }
}

// LLMProviderFactory - LLM提供商工厂
object LLMProviderFactory {
    fun create(provider: String, config: ModelConfig): LLMConnector
    fun supportedProviders(): List<ProviderInfo>
}

data class ProviderInfo(
    val id: String,
    val name: String,       // 显示名称
    val models: String,     // 支持的模型列表
    val defaultBaseUrl: String
)

// 支持的提供商:
// - openai: OpenAI GPT-4, GPT-4o, GPT-3.5
// - doubao: 豆包 (ByteDance Volcano Engine)
// - qwen: 千问 (Alibaba Cloud DashScope)
// - deepseek: DeepSeek V3, DeepSeek-Coder
// - anthropic: Anthropic Claude 3.5, Claude 3
// - local: 本地模型 (Ollama, vLLM等)
```

---

## 4. 协议规范

### 4.1 内部IPC协议

```kotlin
// App内部组件通信
sealed class IPCMessage {
    @JsonClass(generateAdapter = true)
    data class Request(
        val id: String = UUID.randomUUID().toString(),
        val type: MessageType,
        val payload: JsonObject,
        val timestamp: Long = System.currentTimeMillis(),
        val source: String,
        val target: String
    )

    @JsonClass(generateAdapter = true)
    data class Response(
        val requestId: String,
        val status: Status,
        val payload: JsonObject?,
        val error: String?
    )
}

enum class MessageType {
    INTENT_RECOGNIZE,
    GENERATE_RESPONSE,
    MCP_INVOKE,
    MEMORY_QUERY,
    ROLE_SWITCH,
    MODEL_SWITCH
}

enum class Status {
    SUCCESS,
    ERROR,
    PARTIAL,
    TIMEOUT
}
```

### 4.2 对话消息协议

```json
// 消息格式 (JSON)
{
  "msg_id": "uuid-v4",
  "session_id": "uuid-v4",
  "sender": "user|bot",
  "type": "text|voice|image|emoji|multi",
  "content": {
    "text": "消息文本",
    "audio_url": "可选，音频URL",
    "image_url": "可选，图片URL",
    "emojis": ["😀", "🎉"],
    "raw_data": "可选，原始数据base64"
  },
  "metadata": {
    "intent": "chat|task|...",
    "confidence": 0.95,
    "model": "gpt-4",
    "role_id": "role-uuid",
    "timestamp": 1712222222222,
    "extra": {}
  },
  "references": [
    {
      "type": "mcp_tool",
      "tool_id": "tool-uuid",
      "result": {}
    }
  ]
}
```

### 4.3 API接口协议

```
POST /api/v1/chat/completion
Content-Type: application/json
Authorization: Bearer <token>

Request:
{
  "model": "string",
  "messages": [Message],
  "stream": false,
  "temperature": 0.7,
  "max_tokens": 1000,
  "tools": [ToolDefinition],
  "context_window": 10
}

Response:
{
  "id": "chatcmpl-xxx",
  "object": "chat.completion",
  "created": 1712222222,
  "model": "gpt-4",
  "choices": [{
    "index": 0,
    "message": Message,
    "finish_reason": "stop"
  }],
  "usage": {
    "prompt_tokens": 100,
    "completion_tokens": 50,
    "total_tokens": 150
  }
}
```

---

## 5. 多线程与异步架构

### 5.1 线程模型

```
┌──────────────────────────────────────────────────────┐
│                    MAIN THREAD                        │
│   UI渲染 / 轻量交互 / 动画                             │
└────────────────────────┬─────────────────────────────┘
                         │ Dispatchers.Main
                         ▼
┌──────────────────────────────────────────────────────┐
│              Coroutine Dispatchers                     │
│  ┌────────────────┬────────────────┬─────────────┐    │
│  │   IO Thread    │ Default Thread │  Unconfined │    │
│  │  (网络/磁盘)    │  (计算密集)     │   (特殊)    │    │
│  └────────────────┴────────────────┴─────────────┘    │
└──────────────────────────────────────────────────────┘
```

### 5.2 并发安全 - JUC工具

```kotlin
// 1. ConcurrentHashMap - 多线程安全配置存储
val modelConfigs = ConcurrentHashMap<String, ModelConfig>()

// 2. ReadWriteLock - 角色配置读写
private val roleLock = ReentrantReadWriteLock()

// 3. AtomicBoolean/AtomicInteger - 状态标记
private val isConnecting = AtomicBoolean(false)

// 4. CompletableFuture - 非阻塞结果
suspend fun fetchWithTimeout(): Result<T> = withTimeoutOrNull(5_000) {
    suspendCancellableCoroutine { cont ->
        // async operation
    }
} ?: Result.failure(TimeoutException())

// 5. Flow - 响应式数据流
interface MessageStream {
    fun subscribe(): Flow<Message>
    fun publish(message: Message)
}

// 6. Channel - 协程间通信
val messageChannel = Channel<Message>(Channel.BUFFERED)
```

### 5.3 协程最佳实践

```kotlin
// ViewModel中
class ChatViewModel(
    private val intentEngine: IntentRecognizer,
    private val responseGen: ResponseGenerator
) : ViewModel() {

    private val _uiState = MutableStateFlow(ChatUiState())
    val uiState: StateFlow<ChatUiState> = _uiState.asStateFlow()

    // 自动取消，无需手动清理
    fun sendMessage(text: String) {
        viewModelScope.launch {
            _uiState.update { it.copy(isLoading = true) }

            val intent = intentEngine.recognize(UserInput(text))
            val response = responseGen.generate(
                GenerationRequest(
                    intent = intent,
                    context = currentContext,
                    role = activeRole
                )
            )

            _uiState.update {
                it.copy(
                    isLoading = false,
                    messages = it.messages + response
                )
            }
        }
    }
}

// 防止内存泄漏：所有协程必须在作用域内
// - ViewModel → viewModelScope
// - Activity/Fragment → lifecycleScope
// - 独立组件 → CustomCoroutineScope (手动管理)
```

---

## 6. 内存管理方案

### 6.1 分层缓存

```
┌─────────────────────────────────────────────┐
│           L1: Memory (LruCache)              │
│    近期对话 / 活跃角色 / 热门配置              │
│              ~50 items max                   │
└────────────────────┬────────────────────────┘
                     │ LRU eviction
                     ▼
┌─────────────────────────────────────────────┐
│        L2: Disk Cache (SQLite/LevelDB)        │
│    历史会话 / 角色定义 / 模型配置             │
│             ~10MB max                        │
└────────────────────┬────────────────────────┘
                     │ TTL eviction
                     ▼
┌─────────────────────────────────────────────┐
│              L3: Remote Cache                │
│           模型返回的大型响应                   │
│           (即时清理，不持久化)                │
└─────────────────────────────────────────────┘
```

### 6.2 内存泄漏防护

```kotlin
// 1. 避免匿名内部类持有外部引用
// ❌ 错误
class Outer {
    val handler = object : Handler(Looper.getMainLooper()) {
        override fun handleMessage(msg: Message) {
            outerReference.doSomething() // 隐式持有Outer引用
        }
    }
}

// ✅ 正确：使用弱引用或静态内部类
class Outer {
    private val handler = Handler(Looper.getMainLooper()) {
        // it 是 Message
        true
    }
}

// 2. Handler + Looper 管理
class ChatManager {
    private val mainHandler = Handler(Looper.getMainLooper())
    private val workThread = HandlerThread("ChatWork").apply { start() }
    private val workHandler = Handler(workThread.looper)

    // 清理时必须移除所有回调
    fun cleanup() {
        mainHandler.removeCallbacksAndMessages(null)
        workThread.quitSafely()
    }
}

// 3. 清理自定义View的绘制缓存
class PixelChatView @JvmOverloads constructor(
    context: Context, attrs: AttributeSet? = null
) : View(context, attrs) {
    private var bitmapCache: Bitmap? = null

    fun release() {
        bitmapCache?.recycle()
        bitmapCache = null
    }
}

// 4. 使用 LeakCanary 主动检测 (dev only)
debugImplementation "com.squareup.leakcanary:leakcanary-android:2.12"
```

### 6.3 大数据对象处理

```kotlin
// 图片/音频使用后立即释放
suspend fun processLargeImage(bytes: ByteArray): ProcessedImage {
    return withContext(Dispatchers.IO) {
        val bitmap = BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
        try {
            // 处理...
            processBitmap(bitmap)
        } finally {
            bitmap.recycle() // 立即回收
            // 不要持有bytes引用，超出作用域自动GC
        }
    }
}

// 使用池化技术复用缓冲区
object ByteBufferPool {
    private val pool = ConcurrentLinkedQueue<ByteBuffer>()
    private const val MAX_POOL_SIZE = 10

    fun acquire(size: Int): ByteBuffer {
        return pool.poll()?.takeIf { it.capacity() >= size }
            ?: ByteBuffer.allocateDirect(size)
    }

    fun release(buffer: ByteBuffer) {
        buffer.clear()
        if (pool.size < MAX_POOL_SIZE) {
            pool.offer(buffer)
        }
    }
}
```

---

## 7. 安全方案

### 7.1 数据安全

```kotlin
// 1. 敏感数据加密存储
class SecureStorage(context: Context) {
    private val encryptedPrefs = EncryptedSharedPreferences.create(
        context,
        "secure_prefs",
        MasterKey.Builder(context)
            .setKeyScheme(MasterKey.KeyScheme.AES256_GCM)
            .build(),
        EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
        EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM
    )

    fun storeApiKey(key: String) {
        encryptedPrefs.edit().putString("api_key", key).apply()
    }

    fun getApiKey(): String? = encryptedPrefs.getString("api_key", null)
}

// 2. 网络安全配置
<network-security-config>
    <domain-config cleartextTrafficPermitted="false">
        <domain includeSubdomains="true">api.openai.com</domain>
        <domain includeSubdomains="true">api.anthropic.com</domain>
    </domain-config>
</network-security-config>

// 3. 请求签名
data class SignedRequest(
    val timestamp: Long,
    val nonce: String,
    val signature: String  // HMAC-SHA256(timestamp + nonce + body, secret)
)
```

### 7.2 输入安全

```kotlin
// 1. 输入内容过滤
object InputSanitizer {
    private val dangerousPatterns = listOf(
        Regex("<script[^>]*>.*?</script>", RegexOption.IGNORE_CASE),
        Regex("javascript:", RegexOption.IGNORE_CASE),
        Regex("on\\w+\\s*=", RegexOption.IGNORE_CASE)
    )

    fun sanitize(text: String): String {
        var result = text
        dangerousPatterns.forEach { pattern ->
            result = result.replace(pattern, "")
        }
        return result
    }
}

// 2. 速率限制
class RateLimiter(
    private val maxRequests: Int = 60,
    private val windowSeconds: Long = 60
) {
    private val timestamps = ConcurrentLinkedDeque<Long>()

    fun tryAcquire(): Boolean {
        val now = System.currentTimeMillis()
        val windowStart = now - windowSeconds * 1000

        // 清理过期记录
        while (timestamps.peekFirstOrNull()?.let { it < windowStart } == true) {
            timestamps.pollFirst()
        }

        return if (timestamps.size < maxRequests) {
            timestamps.addLast(now)
            true
        } else false
    }
}
```

---

## 8. UI设计 - 像素风格

### 8.1 设计规范

```
像素密度: 8px 基准网格
字体: 像素风格字体 (Press Start 2P / Noto Sans JP)
图标: 16x16 / 32x32 / 64x64 像素完美图标
颜色:
  - 主色: #4A90D9 (像素蓝)
  - 辅色: #5D4E60 (暗紫)
  - 强调: #F5A623 (金色)
  - 背景: #1A1A2E (深夜蓝)
  - 文字: #EAEAEA (亮灰)
  - 错误: #E74C3C (像素红)
  - 成功: #2ECC71 (像素绿)

圆角: 0px (纯像素风格) 或 4px (轻微圆角)
边框: 2px solid (像素边框效果)
阴影: 4px offset, 无模糊 (hard shadow像素风)
```

### 8.2 组件规范

```xml
<!-- 像素风格按钮 -->
<style name="PixelButton" parent="Widget.AppCompat.Button">
    <item name="android:background">@drawable/pixel_button_bg</item>
    <item name="android:textColor">#EAEAEA</item>
    <item name="android:textSize">12sp</item>
    <item name="android:padding">12dp</item>
    <item name="android:minHeight">48dp</item>
</style>

<!-- 像素风格聊天气泡 -->
<style name="PixelBubble">
    <item name="android:background">@drawable/pixel_bubble_user</item>
    <item name="android:padding">8dp</item>
    <item name="android:textColor">#1A1A2E</item>
</style>

<!-- 像素对话框 -->
<style name="PixelDialog">
    <item name="android:windowBackground">@drawable/pixel_dialog_bg</item>
    <item name="android:windowNoTitle">true</item>
    <item name="android:windowIsFloating">false</item>
</style>
```

### 8.3 动画效果

```kotlin
// 像素风动画 - 逐帧动画
class PixelTypingIndicator {
    private val frames = listOf(
        R.drawable.typing_1,  // ●○○
        R.drawable.typing_2,  // ○●○
        R.drawable.typing_3  // ○○●
    )

    fun start(imageView: ImageView) {
        imageView.setImageResource(frames[0])
        val animator = AnnularArrayObjectAnimator.ofInt(
            0, 1, 2
        ).apply {
            duration = 300
            addListener(object : AnimatorListenerAdapter() {
                override fun onAnimationUpdate(value: Int) {
                    imageView.setImageResource(frames[value])
                }
            })
            repeatCount = INFINITE
        }
        animator.start()
    }
}

// 消息出现动画 - 像素滑入
fun animateMessageIn(view: View) {
    view.translationX = 100f
    view.alpha = 0f
    view.animate()
        .translationX(0f)
        .alpha(1f)
        .setDuration(200)
        .setInterpolator(DiscreteInterpolator()) // 像素感
        .start()
}
```

---

## 9. 目录结构

```
com.example.chat/
├── app/
│   └── ChatApplication.kt          # Application类
│
├── core/                            # 核心层
│   ├── intent/
│   │   ├── IntentRecognizer.kt
│   │   ├── IntentType.kt
│   │   ├── EntityExtractor.kt
│   │   └── SentimentAnalyzer.kt
│   ├── memory/
│   │   ├── ChatMemory.kt
│   │   ├── SlidingWindowMemory.kt
│   │   ├── MemoryCache.kt
│   │   └── ContextManager.kt
│   ├── response/
│   │   ├── ResponseGenerator.kt
│   │   ├── MultimodalComposer.kt
│   │   └── ResponseFilter.kt
│   ├── role/
│   │   ├── RoleManager.kt
│   │   ├── RoleConfig.kt
│   │   └── SkillRouter.kt
│   └── protocol/
│       ├── IPCProtocol.kt
│       ├── MessageProtocol.kt
│       └── MCPClient.kt
│
├── infra/                           # 基础设施层
│   ├── llm/
│   │   ├── LLMConnector.kt
│   │   ├── ModelConfig.kt
│   │   └── providers/
│   │       ├── OpenAIProvider.kt
│   │       ├── AnthropicProvider.kt
│   │       └── LocalProvider.kt
│   ├── mcp/
│   │   ├── MCPClientImpl.kt
│   │   ├── MCPToolRegistry.kt
│   │   └── transports/
│   │       ├── HTTPTransport.kt
│   │       └── WebSocketTransport.kt
│   ├── tts/
│   │   └── TTSService.kt
│   ├── asr/
│   │   └── ASRService.kt
│   ├── image/
│   │   └── ImageGenerationService.kt
│   ├── storage/
│   │   ├── SecureStorage.kt
│   │   └── ChatDatabase.kt
│   └── cache/
│       ├── MemoryCache.kt
│       └── DiskCache.kt
│
├── ui/                              # 表现层
│   ├── chat/
│   │   ├── ChatActivity.kt
│   │   ├── ChatViewModel.kt
│   │   └── ChatUiState.kt
│   ├── role/
│   │   ├── RoleListActivity.kt
│   │   └── RoleEditActivity.kt
│   ├── settings/
│   │   └── SettingsActivity.kt
│   └── widget/
│       ├── PixelChatView.kt
│       ├── PixelBubbleView.kt
│       ├── PixelButton.kt
│       └── PixelDialog.kt
│
├── util/                            # 工具类
│   ├── SecurityUtils.kt
│   ├── JsonUtils.kt
│   ├── CoroutineUtils.kt
│   └── PixelArtUtils.kt
│
└── di/                              # 依赖注入
    ├── AppModule.kt
    ├── ViewModelFactory.kt
    └── Navigator.kt
```

---

## 10. 依赖配置

```kotlin
// build.gradle.kts (app)
dependencies {
    // Core
    implementation("androidx.core:core-ktx:1.12.0")
    implementation("androidx.appcompat:appcompat:1.6.1")
    implementation("androidx.activity:activity-ktx:1.8.2")
    implementation("androidx.fragment:fragment-ktx:1.6.2")
    implementation("androidx.lifecycle:lifecycle-viewmodel-ktx:2.7.0")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.7.0")

    // UI
    implementation("com.google.android.material:material:1.11.0")
    implementation("androidx.constraintlayout:constraintlayout:2.1.4")
    implementation("androidx.recyclerview:recyclerview:1.3.2")

    // Coroutines
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-core:1.7.3")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.7.3")

    // Networking
    implementation("com.squareup.okhttp3:okhttp:4.12.0")
    implementation("com.squareup.okhttp3:logging-interceptor:4.12.0")
    implementation("com.squareup.retrofit2:retrofit:2.9.0")
    implementation("com.squareup.retrofit2:converter-gson:2.9.0")

    // JSON
    implementation("com.google.code.gson:gson:2.10.1")

    // Database
    implementation("androidx.room:room-runtime:2.6.1")
    implementation("androidx.room:room-ktx:2.6.1")
    annotationProcessor("androidx.room:room-compiler:2.6.1")

    // Security
    implementation("androidx.security:security-crypto:1.1.0-alpha06")

    // DI
    implementation("com.google.dagger:hilt-android:2.50")
    kapt("com.google.dagger:hilt-compiler:2.50")

    // Image
    implementation("io.coil-kt:coil:2.5.0")

    // WebSocket
    implementation("org.java-websocket:Java-WebSocket:1.5.6")

    // Debug
    debugImplementation("com.squareup.leakcanary:leakcanary-android:2.12")
}
```

---

## 11. 实现优先级

### Phase 1 - MVP (2-3周)
1. 基础架构搭建 (DI, 路由)
2. IntentEngine 核心实现
3. 基础Chat UI (像素风)
4. 单模型对接 (OpenAI)
5. 文字对话功能

### Phase 2 - 多模态 (2-3周)
1. TTS/ASR 集成
2. 图片生成/展示
3. 表情包系统
4. MultiModal Response Composer

### Phase 3 - MCP & 角色 (2-3周)
1. MCP Client 实现
2. Role Manager 实现
3. 角色配置页面
4. MCP Server 管理页面

### Phase 4 - 优化 (持续)
1. 内存优化
2. 性能调优
3. 安全审计
4. 崩溃监控

---

## 12. 测试策略

```
单元测试 (JVM):
  - IntentEngine 逻辑测试
  - Memory 管理测试
  - 协议序列化测试

集成测试 (Android):
  - UI 交互测试
  - 数据库测试
  - 网络请求测试

E2E 测试:
  - 完整对话流程
  - MCP 调用流程
  - 多角色切换

性能测试:
  - 内存占用分析
  - 响应时间基准
  - 并发压力测试
```

---

## 13. 关键指标

| 指标 | 目标值 |
|------|--------|
| 冷启动时间 | < 2s |
| 意图识别延迟 | < 100ms (本地) |
| 消息响应延迟 | < 3s (网络依赖) |
| 内存峰值 | < 200MB |
| 崩溃率 | < 0.1% |
| 电池消耗 | < 5%/小时 |

---

*文档版本: 1.0 | 最后更新: 2026-04-04*
