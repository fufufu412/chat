# Agent 错误处理与用户友好展示层 设计文档

- 日期：2026-06-04
- 状态：待用户审阅
- 关联：当前 `core/agent/` 架构稳定性、`ui/chat/` 错误显示原始异常问题
- 范围：错误分类、LLM/工具/SubAgent 重试、统一错误展示层（UiError + ErrorBanner）

---

## 1. 背景与目标

### 1.1 现状问题

| 模块 | 现状 | 风险 |
|---|---|---|
| `LLMCaller.doCallWithMessages` | 捕获异常后 `return null`，无重试、无错误分类 | 上游无法区分瞬时失败和真实错误 |
| `DefaultLLMConnector.complete` | 硬编码 `maxRetries=2`，仅对 timeout/connection 重试，500ms 固定退避 | 漏掉 HTTP 429 / 5xx；可能雪崩 |
| `ToolExecutor.safeExecute` | 异常 → `"错误: 执行失败 - ${e.message}"` | `e.message` 透传给 LLM 上下文，污染 prompt |
| `SubAgentStatefulExecutor` 单步 LLM 失败 | 仅触发一次 `LLMCallFailed` 事件后退出循环 | 没有"单步内重试 N 次再放弃"语义 |
| `SubAgentSpawner.spawnParallel` | try/catch 失败 → `"子 agent #$index 执行失败: ${e.message}"` | 原始异常泄漏 |
| `ReActChatCoordinator.processBotResponse` | `ErrorResponse` → `错误: ${message}` | 原始错误原样渲染 |
| `ChatViewModel.onFailure` | `error = error.message` | 异常堆栈进入 UI |
| `ChatUiState.error: String?` | 单字符串、无结构化 | 无法做"复制详情/重试/反馈"等动作 |
| `BackgroundTaskExecutor.onFailure` | 透传 `Throwable.message` | 同上 |
| TTS / 录音失败 | 散落在多个 controller 内 | 错误无统一处理 |

### 1.2 设计目标

1. **架构稳定性**：错误从产生到 UI 中间不允许出现裸 `Exception` 流转；统一重试策略；统一熔断维度。
2. **UI 友好性**：所有错误通过结构化 `UiError` 渲染，Banner 极简 + 行动按钮；技术细节默认折叠；Debug 与 Release 分级。
3. **扩展性**：新增错误类型只需在 `ErrorClassifier` / `ErrorPresenter` 加分支。
4. **不破坏现有 logcat 日志**：保留所有现有 `Log.d/w/e`，仅改造出口。

### 1.3 非目标

- 不做端到端自动化测试
- 不引入 Crashlytics / 错误埋点上报（独立 task）
- 不做错误文案 i18n（本版本只提供中文）

---

## 2. 架构总览

新增 `core/error/` 包，作为错误处理的唯一来源。

```
                ┌──────────────────────────────────────────────────────────┐
                │                    core/error/                            │
                │                                                            │
                │   AgentError (sealed)              MediaError (sealed)      │
                │   ├─ LLMError.{Network, RateLimit, Auth, Server,         │
                │   │           Empty, Timeout, Cancelled}                  │
                │   ├─ ToolError.{NotFound, Permission, CircuitOpen,       │
                │   │           Timeout, Execution, Cancelled}              │
                │   ├─ SubAgentError.{Budget, Stuck, Escalation,            │
                │   │                   Cancelled, LLMUnavailable}          │
                │   ├─ ChatError.{NoActiveRole, SessionExpired}             │
                │   ├─ Unknown(cause)                                        │
                │   └─ MediaError.{TTS, Recording, ASR}                      │
                │                                                            │
                │   ErrorClassifier    (Throwable → AgentError | MediaError) │
                │   ExponentialBackoff (RetryPolicy impl)                    │
                │   RetryExecutor      (suspend block + 自动重试)            │
                │   AgentCircuitBreaker (per-tool + per-llm-key)             │
                │   ErrorPresenter     (AgentError | MediaError → UiError)  │
                │   UiError            (顶层展示模型)                         │
                └──────────────────────────────────────────────────────────┘
                          ▲                  ▲                  ▲
                          │ 分类             │ 熔断             │ 重试
            ┌─────────────┴──────┐  ┌────────┴────────┐  ┌──────┴────────┐
            │ DefaultLLMConnector│  │ ToolExecutor    │  │ SubAgentState │
            │ LLMCaller          │  │ LocalToolCenter │  │ fulExecutor   │
            │ LLMCallInterceptor │  │ MCPManager      │  │ (单步内 1 次)  │
            │ (新增 ErrorCapture)│  │                 │  │                │
            └────────────────────┘  └─────────────────┘  └────────────────┘
                          │                  │                  │
                          └──── throws AgentError ────────────────┘
                                          │
                                          ▼
                            ChatViewModel / ErrorPresenter
                                          │
                                          ▼
                                    UiError → ErrorBannerView
```

### 2.1 关键不变量

- 错误从产生到 UI 中间不允许出现裸 `Exception` 流转。`LLMCaller` / `ToolExecutor` / `SubAgentStatefulExecutor` / `BackgroundTaskExecutor` 出口要么是成功结果，要么是 `AgentError` / `MediaError`。
- `Throwable.message` 只在 logcat 出现，**不进入** LLM 上下文，**不进入** UI 顶行 Banner 文本。
- `AgentError` / `MediaError` 内部保留 `cause: Throwable?` 用于"技术详情"折叠区（仅 debug build 或用户主动展开可见）。

---

## 3. 错误分类体系

### 3.1 `AgentError` sealed class

```kotlin
sealed class AgentError(
    open val cause: Throwable? = null,
    open val occurredAt: Long = System.currentTimeMillis()
) {
    sealed class LLMError(cause: Throwable? = null) : AgentError(cause) {
        class Network(cause: Throwable? = null) : LLMError(cause), Retryable
        class RateLimit(val retryAfterMs: Long? = null, cause: Throwable? = null) : LLMError(cause), Retryable
        class Auth(cause: Throwable? = null) : LLMError(cause)
        class Server(val statusCode: Int? = null, cause: Throwable? = null) : LLMError(cause), Retryable
        class Empty(cause: Throwable? = null) : LLMError(cause), Retryable
        class Timeout(cause: Throwable? = null) : LLMError(cause), Retryable
        class Cancelled(cause: Throwable? = null) : LLMError(cause)
    }

    sealed class ToolError(cause: Throwable? = null) : AgentError(cause) {
        class NotFound(val toolName: String, cause: Throwable? = null) : ToolError(cause)
        class Permission(val toolName: String, val operation: String, cause: Throwable? = null) : ToolError(cause)
        class CircuitOpen(val toolName: String, cause: Throwable? = null) : ToolError(cause)
        class Timeout(val toolName: String, cause: Throwable? = null) : ToolError(cause), Retryable
        class Execution(val toolName: String, cause: Throwable? = null) : ToolError(cause), Retryable
        class Cancelled(val toolName: String, cause: Throwable? = null) : ToolError(cause)
    }

    sealed class SubAgentError(cause: Throwable? = null) : AgentError(cause) {
        class Budget(cause: Throwable? = null) : SubAgentError(cause)
        class Stuck(val agentIndex: Int, cause: Throwable? = null) : SubAgentError(cause)
        class Escalation(val agentIndex: Int, cause: Throwable? = null) : SubAgentError(cause)
        class LLMUnavailable(val agentIndex: Int, cause: Throwable? = null) : SubAgentError(cause)
        class Cancelled(val agentIndex: Int, cause: Throwable? = null) : SubAgentError(cause)
    }

    sealed class ChatError(cause: Throwable? = null) : AgentError(cause) {
        class NoActiveRole(cause: Throwable? = null) : ChatError(cause)
        class SessionExpired(val sessionId: String, cause: Throwable? = null) : ChatError(cause)
    }

    class Unknown(cause: Throwable? = null) : AgentError(cause)
}
```

### 3.2 `MediaError` sealed class

```kotlin
sealed class MediaError(cause: Throwable? = null) {
    sealed class TTS(cause: Throwable? = null) : MediaError(cause) {
        class NotConfigured(cause: Throwable? = null) : TTS(cause)
        class ServiceUnavailable(cause: Throwable? = null) : TTS(cause)
        class Cancelled(cause: Throwable? = null) : TTS(cause)
    }
    sealed class Recording(cause: Throwable? = null) : MediaError(cause) {
        class PermissionDenied(cause: Throwable? = null) : Recording(cause)
        class NoMic(cause: Throwable? = null) : Recording(cause)
        class Interrupted(cause: Throwable? = null) : Recording(cause)
    }
    sealed class ASR(cause: Throwable? = null) : MediaError(cause) {
        class NetworkFailed(cause: Throwable? = null) : ASR(cause)
        class NoSpeech(cause: Throwable? = null) : ASR(cause)
        class Cancelled(cause: Throwable? = null) : ASR(cause)
    }
}
```

### 3.3 `ErrorClassifier` 纯函数映射

调用约定：`classify(throwable, context: ErrorContext)`，由调用方在调用前提供语境。`ErrorContext` 是 sealed class：

```kotlin
sealed class ErrorContext {
    object LLM : ErrorContext()
    data class Tool(val toolName: String) : ErrorContext()
    data class SubAgent(val agentIndex: Int) : ErrorContext()
    object Media : ErrorContext()
    object Generic : ErrorContext()
}
```

| 输入 + Context | 输出 |
|---|---|
| `SocketTimeoutException` + 任意 | `LLMError.Timeout` |
| `ConnectException` / `UnknownHostException` + 任意 | `LLMError.Network` |
| `HttpException(429)` + 任意 | `LLMError.RateLimit(retryAfter)` |
| `HttpException(401/403)` + 任意 | `LLMError.Auth` |
| `HttpException(5xx)` + 任意 | `LLMError.Server(code)` |
| LLM 返回 `content=="" && toolCalls==null` + `LLM` | `LLMError.Empty` |
| `CancellationException` + `LLM` | `LLMError.Cancelled` |
| `CancellationException` + `Tool` | `ToolError.Cancelled(toolName)` |
| `CancellationException` + `SubAgent` | `SubAgentError.Cancelled(agentIndex)` |
| `CancellationException` + `Media` | 视具体 media 子类生成（`TTS.Cancelled` / `Recording.Interrupted` / `ASR.Cancelled`） |
| `mcpManager.getServerIdByToolName == null` + `Tool` | `ToolError.NotFound(toolName)` |
| `circuitBreaker.getStatus == OPEN` + `Tool` | `ToolError.CircuitOpen(toolName)` |
| `TTSParams` 未配置 / `getDoubaoTTSConfig() == null` + `Media` | `MediaError.TTS.NotConfigured` |
| `SecurityException` + `Media` | `MediaError.Recording.PermissionDenied` |
| 其它 + 任意 | `AgentError.Unknown` |

---

## 4. 重试策略

### 4.1 `RetryPolicy` 接口

```kotlin
interface RetryPolicy {
    suspend fun nextDelayMs(attempt: Int, error: AgentError, elapsedMs: Long): Long?
}
```

`null` 表示不再重试；非 null 表示重试前的等待时长。

### 4.2 `ExponentialBackoff` 实现

```kotlin
class ExponentialBackoff(
    private val maxAttempts: Int = 3,
    private val baseMs: Long = 500L,
    private val maxMs: Long = 8_000L,
    private val jitterRatio: Double = 0.2
) : RetryPolicy {
    override suspend fun nextDelayMs(attempt: Int, error: AgentError, elapsedMs: Long): Long? {
        if (attempt >= maxAttempts) return null
        if (error !is Retryable) return null
        val backoff = when (error) {
            is AgentError.LLMError.RateLimit ->
                error.retryAfterMs ?: (baseMs shl (attempt - 1))
            is AgentError.LLMError.Server -> baseMs shl (attempt - 1)
            is AgentError.LLMError.Network -> baseMs
            is AgentError.LLMError.Timeout  -> baseMs
            is AgentError.LLMError.Empty    -> baseMs shl (attempt - 1)
            is AgentError.ToolError.Timeout -> baseMs
            is AgentError.ToolError.Execution -> baseMs shl (attempt - 1)
            else -> return null
        }
        val capped = backoff.coerceAtMost(maxMs)
        val jitter = (capped * jitterRatio * (Math.random() * 2 - 1)).toLong()
        return capped + jitter
    }
}

sealed interface Retryable
```

### 4.3 `RetryExecutor` 包装

```kotlin
suspend fun <T> RetryExecutor.execute(
    policy: RetryPolicy,
    errorClassifier: ErrorClassifier,
    block: suspend (attempt: Int) -> T
): Result<T>
```

每次失败：分类 → 查询 policy → delay 或返回。

### 4.4 各调用点的重试边界

| 调用方 | 策略 | maxAttempts | 备注 |
|---|---|---|---|
| `DefaultLLMConnector.complete` | ExponentialBackoff | 3 | 兼容现有 `maxRetries=2` 改造 |
| `ToolExecutor.safeExecute` | ExponentialBackoff | 2 | 工具重试 1 次后放弃 |
| `SubAgentStatefulExecutor` 单步 LLM 失败 | 内联 backoff | 1 | 单步最多 1 次重试，仍失败就 StepFailed 退出循环 |
| `LLMCallInterceptorChain.ErrorCapture` | 只分类不重试 | — | 单纯做错误归类埋点 |

### 4.5 不可重试（fail-fast）的错误

- `LLMError.Auth`（用户必须更新 API key）
- `ToolError.NotFound` / `ToolError.Permission`
- `ToolError.CircuitOpen`（熔断中，给上层 LLM 决策）
- `SubAgentError.Budget` / `SubAgentError.Stuck`
- `MediaError.*`（不参与重试，呈现给用户）

---

## 5. 统一熔断器 `AgentCircuitBreaker`

在现有 `ToolCircuitBreaker`（per-session、CLOSED/OPEN/HALF_OPEN、3 次失败/30s 冷却）基础上扩展：

- **维度 1**：`sessionId:toolName`（行为与现有一致，保持兼容）
- **维度 2**：`provider:modelId`（LLM 维度，按 provider+model 隔离）
- 失败统计入口：
  - `recordToolFailure(sessionId, toolName)`
  - `recordLLMFailure(provider, modelId)`
- 调用方：注入到 `DefaultLLMConnector`（在 `recordFailure` 前先查 `canCall`）和 `ToolExecutor`（已存在，扩展调用）

---

## 6. 错误展示层

### 6.1 `UiError` 数据模型

```kotlin
enum class ErrorSeverity { INFO, WARNING, ERROR, CRITICAL }

enum class UiErrorActionKind { RETRY, COPY_DETAILS, OPEN_SETTINGS, FEEDBACK, DISMISS, NONE }

data class UiErrorAction(
    val kind: UiErrorActionKind,
    val label: String,
    val payload: Map<String, Any> = emptyMap()
)

data class UiError(
    val code: String,
    val severity: ErrorSeverity,
    val userMessage: String,
    val technicalDetail: String? = null,
    val actions: List<UiErrorAction> = emptyList(),
    val causeChain: List<String> = emptyList(),
    val isDebugOnly: Boolean = false
)
```

### 6.2 视觉规则（莫兰迪色系，亮 / 暗模式）

| 元素 | 亮色 | 暗色 |
|---|---|---|
| Banner 背景 | `surface_variant` #F5F4F2 | `morandi_surface_dark` #363129 |
| 边框 | `divider` #E8E6E3 1dp | 同上 alpha 0.4 |
| 严重度侧条（INFO） | #A8B89F 4dp | `morandi_accent_dark` #7A9080 |
| 严重度侧条（WARNING） | `warning` #E8C4A5 4dp | 同上 alpha 0.7 |
| 严重度侧条（ERROR） | `error` #C79B9B 4dp | 同上 alpha 0.7 |
| 严重度侧条（CRITICAL） | `morandi_dusty_rose_dark` #B88888 4dp | 同上 |
| 图标 | `ic_status_error` / `ic_status_warning` 18dp | 同色映射 |
| 顶行文案色 | `text_primary` #3D3D3D | `morandi_text_primary_dark` #D8D0C6 |
| 详情区背景 | `background` #FAFAF8 | `morandi_bg_dark` #2E2A27 |
| 详情区文字 | `text_secondary` #8A8A8A 12sp monospace | `morandi_text_secondary_dark` #9C9088 |
| 主操作按钮 | `morandi_btn_primary` #8C9E8E 雾绿 圆角 10dp | `morandi_btn_primary_dark` #7A9080 |
| 次操作按钮 | 透明 + #8C9E8E 描边 1dp 圆角 10dp | 同色 |
| 关闭按钮 | `text_secondary` #8A8A8A 16dp | 同上 |

### 6.3 ErrorBanner 布局示意（亮色模式）

```
┌────────────────────────────────────────────────────┐
│▏⚠  网络不太稳定，请检查网络后重试        ×  │  ← 4dp 灰粉侧条 + 18dp 灰粉图标 + 关闭
│▏[重试]  [复制详情 ▾]                                │  ← 主按钮雾绿 + 次按钮描边
│▏  ┄┄┄┄┄┄┄┄┄┄┄┄┄┄┄┄┄┄┄┄┄┄┄┄┄┄┄┄┄┄┄┄┄┄┄┄┄┄┄┄┄ │  ← 折叠分隔线
│▏  SocketTimeoutException                         │  ← 12sp 灰字 monospace
│▏  at DefaultLLMConnector.doComplete(…:91)        │  ← 仅 debug 或用户主动展开
└────────────────────────────────────────────────────┘
   ▏  ← 左侧 4dp 颜色条
```

### 6.4 ErrorPresenter 映射表

| 错误 | userMessage | severity | 默认 actions |
|---|---|---|---|
| `LLMError.Network` | "网络有点慢，请稍后再试" | WARNING | `[重试, 复制详情]` |
| `LLMError.RateLimit` | "请求有点频繁，让我喘口气" | INFO | `[重试]` |
| `LLMError.Auth` | "API 密钥好像失效了，去设置里更新一下？" | ERROR | `[去设置, 复制详情]` |
| `LLMError.Server` | "服务暂时有点问题，请稍后再试" | WARNING | `[重试, 复制详情]` |
| `LLMError.Empty` | "这一轮没收到有效回复" | WARNING | `[重试]` |
| `LLMError.Timeout` | "响应太慢，已自动重试仍超时" | WARNING | `[重试, 复制详情]` |
| `LLMError.Cancelled` | "已停止生成" | INFO | `[知道了]` |
| `ToolError.NotFound` | "工具 {toolName} 不可用" | WARNING | `[复制详情]` |
| `ToolError.Permission` | "操作需要你的授权" | INFO | `[去授权]` |
| `ToolError.CircuitOpen` | "工具 {toolName} 暂时不可用，换个方式继续？" | WARNING | `[复制详情]` |
| `ToolError.Timeout` | "工具 {toolName} 执行超时" | WARNING | `[重试]` |
| `SubAgentError.Stuck` | "子任务好像卡住了" | WARNING | `[知道了]` |
| `SubAgentError.LLMUnavailable` | "子任务拿不到模型响应" | WARNING | `[重试]` |
| `MediaError.TTS.NotConfigured` | "还没配置 TTS 服务" | INFO | `[去设置]` |
| `MediaError.Recording.PermissionDenied` | "需要麦克风权限才能录音" | ERROR | `[去设置]` |
| `MediaError.ASR.NetworkFailed` | "语音识别需要联网" | WARNING | `[重试]` |
| `AgentError.Unknown` | "出了点小问题" | ERROR | `[重试, 复制详情, 反馈]` |

### 6.5 入场/出场动效

| 阶段 | 动效 | 时长 | 缓动 |
|---|---|---|---|
| 入场（首现） | 顶部向下滑入 16dp + 透明度 0→1 | 250ms | `FastOutSlowInInterpolator` |
| 出场（dismiss / 重试成功） | 向上滑出 16dp + 透明度 1→0 | 200ms | `FastOutLinearInInterpolator` |
| 替换（同类错误连续出现） | 横向交叉淡入（不滑出） | 200ms | `LinearOutSlowInInterpolator` |
| 升级（severity ↑） | 旧滑出 + 新滑入 | 250ms | 入场相同 |
| 详情区展开 | 高度 0 → content + 透明度 0→1 | 200ms | `AccelerateDecelerateInterpolator` |
| 详情区折叠 | 反向 | 200ms | 同上 |
| 主按钮按下 | 缩放 1.0 → 0.97 + 透明度 0.85 | 100ms | `LinearInterpolator` |
| 主按钮松开 | 缩放 0.97 → 1.0 | 150ms | `OvershootInterpolator(2f)` |

- 系统级动效缩放为 0 时自动退化为即时显示。
- 减动效触发条件：`Settings.Global.ANIMATOR_DURATION_SCALE == 0`。

### 6.6 `ChatViewModel` 改造

- `ChatUiState.error: String?` → `error: UiError?`（旧字段保留 `@Deprecated` 过渡期）
- 所有 `onFailure(Throwable)` 走 `ErrorPresenter.present(ErrorClassifier.classify(e))`
- `retry()` 接收 `UiError`，从 `actions[RETRY].payload["messageId"]` 拿到原始消息上下文后重发
- `dismissError()` 触发 `ErrorBannerView.dismiss()` 动效

---

## 7. 拦截器集成

在 `core/llm/interceptor/` 中新增：

```kotlin
class ErrorCapturingInterceptor @Inject constructor(
    private val classifier: ErrorClassifier
) : LLMCallInterceptor {
    override suspend fun intercept(
        request: LLMCallRequest,
        chain: suspend () -> LLMCallResult?
    ): LLMCallResult? {
        return try {
            chain()
        } catch (e: Throwable) {
            val error = classifier.classify(e)
            // 只分类不重试；调用方已通过 RetryPolicy 处理重试
            throw error
        }
    }
}
```

注册到 `LLMCallInterceptorChain` 末尾（确保能捕获所有上游拦截器错误）。

---

## 8. 测试策略

### 8.1 单元测试

`core/error/src/test/`：

| 文件 | 覆盖 |
|---|---|
| `ErrorClassifierTest` | 每种 Throwable 子类 → 对应 `AgentError` 分支 |
| `ExponentialBackoffTest` | maxAttempts、jitter 范围、不可重试返回 null、RateLimit 优先 retryAfter |
| `ErrorPresenterTest` | 17 种错误类型映射到预期文案；Auth/NotConfigured 必含 `OPEN_SETTINGS` |
| `AgentCircuitBreakerTest` | per-session 隔离、3 次失败 → OPEN、30s 冷却、HALF_OPEN 试探成功 → CLOSED、LLM-key 维度 |

### 8.2 集成测试（手动 Playbook）

| 场景 | 操作 | 预期 |
|---|---|---|
| 网络断开 | 飞行模式 → 发送消息 | Banner "网络有点慢"，重试可点；切回网络再点重试正常回复 |
| 错误 API key | 改成失效 key → 发送 | Banner "API 密钥好像失效了"；跳设置 |
| 高频调用 | 免费模型额度耗尽 | Banner "请求有点频繁"；30s 内自动恢复 |
| 工具不存在 | 引导调用 `nonexistent_tool` | 工具结果消息不含原始异常；LLM 收到 `[工具 nonexistent_tool 不可用]` |
| 工具熔断 | 连续让 webSearch 失败 3 次 | 后续 SubAgent 调用 webSearch 直接拿到"暂时不可用" |
| SubAgent 卡死 | 构造无法收敛的子任务 | "子任务好像卡死了" Banner；不显示原始 maxIterations |
| TTS 未配置 | 关闭 TTS 服务 | TTS 错误入 TTS_AUDIO_LOADING 消息元数据，不弹 Banner |
| 录音权限拒绝 | 关闭麦克风权限 | Banner "需要麦克风权限"；"去设置" 跳转应用详情 |
| Debug 折叠 | debug build 触发错误 | 默认显示"复制详情"按钮；展开后看到 stacktrace |
| Release 折叠 | release build 触发错误 | 仅看到友好文案 + 复制按钮；不出现 technicalDetail |
| Banner 动效 | 触发错误 1s 后同类 | 交叉淡入；不同类错误，旧滑出 + 新滑入 |
| 入场降级 | 系统动效缩放 0% | Banner 立即出现/消失 |

### 8.3 回归保护

- 保留所有现有 logcat TAG（不删 Log.d/Log.w）
- `ChatUiState.error: String?` 在过渡期保留为 `@Deprecated`
- `ToolCircuitBreaker` 旧 key `"sessionId:toolName"` 行为不变，新增 `provider:modelId` 维度不污染

---

## 9. 文件变更清单（实施时使用，本次不直接落代码）

新增：
- `core/error/AgentError.kt`
- `core/error/MediaError.kt`
- `core/error/UiError.kt`
- `core/error/ErrorClassifier.kt`
- `core/error/RetryPolicy.kt`
- `core/error/ExponentialBackoff.kt`
- `core/error/RetryExecutor.kt`
- `core/error/AgentCircuitBreaker.kt`
- `core/error/ErrorPresenter.kt`
- `core/error/src/test/...`（4 个测试类）
- `core/llm/interceptor/impl/ErrorCapturingInterceptor.kt`
- `ui/chat/widget/ErrorBannerView.kt`
- `ui/chat/widget/ErrorBannerAttrs.kt`（自定义属性）

改造：
- `infra/llm/DefaultLLMConnector.kt`：注入 RetryPolicy + ErrorClassifier，扩展重试条件
- `core/llm/LLMCaller.kt`：doCallWithMessages 出口改为 throws AgentError
- `core/agent/tool/ToolExecutor.kt`：safeExecute 注入 RetryPolicy + 错误分类
- `core/agent/tool/ToolCircuitBreaker.kt`：抽象出 `AgentCircuitBreaker` 基类
- `core/agent/sub/statemachine/SubAgentStatefulExecutor.kt`：单步 LLM 失败内联重试 1 次
- `core/agent/sub/SubAgentSpawner.kt`：catch 块改为 throws AgentError
- `core/chat/ReActChatCoordinator.kt`：processBotResponse 中 ErrorResponse 处理
- `ui/chat/ChatUiState.kt`：error 字段类型
- `ui/chat/ChatViewModel.kt`：所有 onFailure 改走 ErrorPresenter
- `ui/chat/ChatActivity.kt`：新增 ErrorBannerView 接入
- `infra/service/BackgroundTaskExecutor.kt`：onFailure 走 ErrorPresenter
- `core/emotion/manager/BotEmotionManager.kt`：录音失败走 ErrorPresenter
- `infra/tts/TTSService.kt`：TTS 失败走 ErrorPresenter

---

## 10. 决策日志

- **2026-06-04** 选定方案 A（集中式错误层），放弃方案 B（局部加固）— 后者分类散落难以扩展。
- **2026-06-04** 选定静默快速重试 — 用户偏好"无感重试"体验。
- **2026-06-04** SubAgent 错误策略选"依赖 LLM 自愈" — 单步内 1 次重试，仍失败由 LLM 决策。
- **2026-06-04** UI 粒度选"极简 + 行动按钮" — Banner 友好文案 + RETRY/COPY/FEEDBACK。
- **2026-06-04** 视觉风格沿用莫兰迪色系（与现有 bubble、live island、status indicator 一致）。
- **2026-06-04** 动效采用"入场/出场/替换/展开"四类切换，与现有 message 动效时长对齐。
- **2026-06-04** BackgroundTaskExecutor.onFailure、TTS/录音失败均纳入统一错误层。

---

## 11. 后续建议（不在本设计范围）

- Crashlytics / 错误埋点上报（独立 task）
- 错误文案 i18n
- E2E 自动化测试基建
- `UiErrorAction.FEEDBACK` 接入反馈系统
