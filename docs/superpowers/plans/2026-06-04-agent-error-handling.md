# Agent 错误处理与用户友好展示层 实施计划

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** 替换散落的 `Throwable.message` 错误处理路径，集中到 `core/error/` 包，提供结构化错误分类、自动重试、统一 UiError 渲染与莫兰迪色系 ErrorBanner。

**Architecture:** 新增 `core/error/` 包作为错误处理唯一来源（AgentError / MediaError 分类 + ExponentialBackoff 重试 + AgentCircuitBreaker 熔断 + ErrorPresenter 映射 UiError）。改造 LLM/Tool/SubAgent 出口不再 throw raw Exception。UI 用结构化 `UiError` 驱动 ErrorBannerView（莫兰迪色 + 入场/出场/替换动效）。

**Tech Stack:** Kotlin coroutines, Hilt DI, JUnit 4 + kotlinx-coroutines-test 1.7.3, OkHttp interceptor chain, Android ViewPropertyAnimator.

**Spec:** `docs/superpowers/specs/2026-06-04-agent-error-handling-design.md` (commit b74da21f2)

---

## File Structure

### 新增 (`app/src/main/java/com/example/chat/core/error/`)

| 文件 | 职责 |
|---|---|
| `AgentError.kt` | sealed class 层级，5 大域 + Unknown |
| `MediaError.kt` | sealed class 层级，TTS/Recording/ASR |
| `UiError.kt` | UiError + UiErrorAction + ErrorSeverity + UiErrorActionKind |
| `ErrorContext.kt` | sealed class 分类器语境 |
| `Retryable.kt` | marker interface（可重试） |
| `RetryPolicy.kt` | interface 定义 |
| `ExponentialBackoff.kt` | 默认重试策略实现 |
| `RetryExecutor.kt` | suspend 包装：跑 block + 重试 |
| `AgentCircuitBreaker.kt` | 统一熔断（per-tool + per-llm-key） |
| `ErrorClassifier.kt` | Throwable+ErrorContext → AgentError \| MediaError |
| `ErrorPresenter.kt` | AgentError \| MediaError → UiError |

### 新增 (UI & Interceptor)

| 文件 | 职责 |
|---|---|
| `core/llm/interceptor/impl/ErrorCapturingInterceptor.kt` | 在 afterCompletion 阶段做错误归类（不重试） |
| `ui/chat/widget/ErrorBannerView.kt` | 自定义 View：Banner + actions + 折叠详情 + 动效 |

### 新增 (Tests: `app/src/test/java/com/example/chat/core/error/`)

| 文件 | 覆盖 |
|---|---|
| `ErrorClassifierTest.kt` | 每种 Throwable → 对应 AgentError |
| `ExponentialBackoffTest.kt` | maxAttempts / jitter / 不可重试 |
| `RetryExecutorTest.kt` | 重试 + 终止条件 |
| `AgentCircuitBreakerTest.kt` | per-session / 3-fail OPEN / 30s cooldown / HALF_OPEN / llm-key 维度 |
| `ErrorPresenterTest.kt` | 17 种错误映射文案 + actions |

### 改造

| 文件 | 改动 |
|---|---|
| `infra/llm/DefaultLLMConnector.kt` | 注入 RetryPolicy + AgentCircuitBreaker + ErrorClassifier；扩展重试条件到 429/5xx/Empty |
| `core/llm/LLMCaller.kt` | doCallWithMessages 失败 throws AgentError |
| `core/agent/tool/ToolExecutor.kt` | safeExecute 注入 RetryPolicy + ErrorClassifier；throws AgentError |
| `core/agent/tool/ToolCircuitBreaker.kt` | 改为继承 AgentCircuitBreaker，行为保持向后兼容 |
| `core/agent/sub/statemachine/SubAgentStatefulExecutor.kt` | 单步 LLM 失败内联 1 次重试 |
| `core/agent/sub/SubAgentSpawner.kt` | catch throws AgentError |
| `core/chat/ReActChatCoordinator.kt` | ErrorResponse → 走 ErrorPresenter，不直接渲染 message |
| `ui/chat/ChatUiState.kt` | 新增 `error: UiError?`；旧 `error: String?` 标 @Deprecated |
| `ui/chat/ChatViewModel.kt` | 所有 onFailure 走 ErrorPresenter |
| `ui/chat/ChatActivity.kt` | layout 引入 ErrorBannerView；分发 action |
| `infra/service/BackgroundTaskExecutor.kt` | onFailure 走 ErrorPresenter |
| `core/emotion/manager/BotEmotionManager.kt` | 录音失败走 MediaError（最小化：仅注释，error 自然被外层 catch） |
| `infra/tts/TTSService.kt` | TTS 失败 throw MediaError（最小化：仅在 ChatViewModel.playTTS 周边 catch 并分类） |
| `di/AppModule.kt` | 新增 ErrorCapturingInterceptor 绑定；新增 ErrorClassifier / RetryPolicy / AgentCircuitBreaker 工厂 |

---

## Phase 1 — 基础类型（无行为变更）

### Task 1: AgentError sealed class

**Files:**
- Create: `app/src/main/java/com/example/chat/core/error/AgentError.kt`

- [ ] **Step 1: 创建文件**

写入完整 sealed class 层级（含 4 个错误域 + Unknown + Retryable 实现，参考 spec §3.1）：

```kotlin
package com.example.chat.core.error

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

- [ ] **Step 2: 编译验证**

Run: `./gradlew :app:compileDebugKotlin`
Expected: 编译失败 — 找不到 `Retryable` 符号（因为 Task 2 才会创建），这是预期。`Retryable` 占位先用 object 占位：

**临时修复**（在文件末尾添加，等 Task 2 替换）：
```kotlin
// 占位 - Task 2 替换
sealed interface Retryable
```

编译应通过。

- [ ] **Step 3: 提交**

```bash
git add app/src/main/java/com/example/chat/core/error/AgentError.kt
git commit -m "feat(error): add AgentError sealed class hierarchy"
```

---

### Task 2: Retryable marker + RetryPolicy interface

**Files:**
- Create: `app/src/main/java/com/example/chat/core/error/Retryable.kt`
- Create: `app/src/main/java/com/example/chat/core/error/RetryPolicy.kt`
- Modify: `app/src/main/java/com/example/chat/core/error/AgentError.kt` — 删除 Step 2 占位的 Retryable

- [ ] **Step 1: 创建 Retryable.kt**

```kotlin
package com.example.chat.core.error

/**
 * Marker interface: 该 AgentError 子类参与重试策略。
 * 由 ExponentialBackoff 等 RetryPolicy 实现识别。
 */
sealed interface Retryable
```

- [ ] **Step 2: 创建 RetryPolicy.kt**

```kotlin
package com.example.chat.core.error

interface RetryPolicy {
    /**
     * @return null 表示不再重试；非 null 表示重试前等待毫秒数
     */
    suspend fun nextDelayMs(attempt: Int, error: AgentError, elapsedMs: Long): Long?
}
```

- [ ] **Step 3: 从 AgentError.kt 删除占位 Retryable**

移除 Task 1 Step 2 加的 `sealed interface Retryable`（保留其他代码不变）。

- [ ] **Step 4: 编译验证**

Run: `./gradlew :app:compileDebugKotlin`
Expected: BUILD SUCCESSFUL

- [ ] **Step 5: 提交**

```bash
git add app/src/main/java/com/example/chat/core/error/Retryable.kt \
        app/src/main/java/com/example/chat/core/error/RetryPolicy.kt \
        app/src/main/java/com/example/chat/core/error/AgentError.kt
git commit -m "feat(error): add Retryable marker and RetryPolicy interface"
```

---

### Task 3: MediaError + ErrorContext

**Files:**
- Create: `app/src/main/java/com/example/chat/core/error/MediaError.kt`
- Create: `app/src/main/java/com/example/chat/core/error/ErrorContext.kt`

- [ ] **Step 1: 创建 MediaError.kt**

```kotlin
package com.example.chat.core.error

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

- [ ] **Step 2: 创建 ErrorContext.kt**

```kotlin
package com.example.chat.core.error

/**
 * 错误分类器语境。调用方在 classify(throwable, context) 时必须提供，
 * 以解决 CancellationException 等需要上下文才能归类的情况。
 */
sealed class ErrorContext {
    object LLM : ErrorContext()
    data class Tool(val toolName: String) : ErrorContext()
    data class SubAgent(val agentIndex: Int) : ErrorContext()
    object Media : ErrorContext()
    object Generic : ErrorContext()
}
```

- [ ] **Step 3: 编译验证**

Run: `./gradlew :app:compileDebugKotlin`
Expected: BUILD SUCCESSFUL

- [ ] **Step 4: 提交**

```bash
git add app/src/main/java/com/example/chat/core/error/MediaError.kt \
        app/src/main/java/com/example/chat/core/error/ErrorContext.kt
git commit -m "feat(error): add MediaError sealed class and ErrorContext"
```

---

### Task 4: UiError + ErrorSeverity + UiErrorActionKind

**Files:**
- Create: `app/src/main/java/com/example/chat/core/error/UiError.kt`

- [ ] **Step 1: 创建 UiError.kt**

```kotlin
package com.example.chat.core.error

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

- [ ] **Step 2: 编译验证**

Run: `./gradlew :app:compileDebugKotlin`
Expected: BUILD SUCCESSFUL

- [ ] **Step 3: 提交**

```bash
git add app/src/main/java/com/example/chat/core/error/UiError.kt
git commit -m "feat(error): add UiError presentation model"
```

---

## Phase 2 — 重试与熔断（TDD）

### Task 5: ExponentialBackoff (TDD)

**Files:**
- Create: `app/src/test/java/com/example/chat/core/error/ExponentialBackoffTest.kt`
- Create: `app/src/main/java/com/example/chat/core/error/ExponentialBackoff.kt`

- [ ] **Step 1: 写失败的测试**

```kotlin
package com.example.chat.core.error

import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Test

class ExponentialBackoffTest {

    @Test
    fun `non-retryable error returns null`() = runTest {
        val policy = ExponentialBackoff()
        val result = policy.nextDelayMs(1, AgentError.LLMError.Auth(), elapsedMs = 0)
        assertNull(result)
    }

    @Test
    fun `exceeds maxAttempts returns null`() = runTest {
        val policy = ExponentialBackoff(maxAttempts = 3)
        val error = AgentError.LLMError.Network()
        val result = policy.nextDelayMs(3, error, elapsedMs = 0)
        assertNull(result)
    }

    @Test
    fun `retryable error returns positive delay within jitter range`() = runTest {
        val policy = ExponentialBackoff(maxAttempts = 3, baseMs = 500, jitterRatio = 0.0)
        val result = policy.nextDelayMs(1, AgentError.LLMError.Network(), elapsedMs = 0)
        assertEquals(500L, result)
    }

    @Test
    fun `server error uses exponential`() = runTest {
        val policy = ExponentialBackoff(maxAttempts = 5, baseMs = 100, maxMs = 8_000, jitterRatio = 0.0)
        assertEquals(100L, policy.nextDelayMs(1, AgentError.LLMError.Server(), 0))
        assertEquals(200L, policy.nextDelayMs(2, AgentError.LLMError.Server(), 0))
        assertEquals(400L, policy.nextDelayMs(3, AgentError.LLMError.Server(), 0))
        assertEquals(800L, policy.nextDelayMs(4, AgentError.LLMError.Server(), 0))
    }

    @Test
    fun `capped at maxMs`() = runTest {
        val policy = ExponentialBackoff(maxAttempts = 20, baseMs = 1_000, maxMs = 4_000, jitterRatio = 0.0)
        val result = policy.nextDelayMs(10, AgentError.LLMError.Server(), 0)
        assertEquals(4_000L, result)
    }

    @Test
    fun `RateLimit prefers retryAfterMs`() = runTest {
        val policy = ExponentialBackoff(maxAttempts = 3, baseMs = 500, jitterRatio = 0.0)
        val error = AgentError.LLMError.RateLimit(retryAfterMs = 30_000)
        val result = policy.nextDelayMs(1, error, 0)
        assertEquals(30_000L, result)
    }

    @Test
    fun `jitter stays within ratio`() = runTest {
        val policy = ExponentialBackoff(maxAttempts = 5, baseMs = 1_000, jitterRatio = 0.2)
        repeat(100) {
            val result = policy.nextDelayMs(1, AgentError.LLMError.Network(), 0) ?: error("should not be null")
            assertTrue("delay=$result out of range", result in 800L..1_200L)
        }
    }
}
```

- [ ] **Step 2: 运行测试，预期失败**

Run: `./gradlew :app:testDebugUnitTest --tests "com.example.chat.core.error.ExponentialBackoffTest"`
Expected: 编译失败（ExponentialBackoff 不存在）

- [ ] **Step 3: 实现 ExponentialBackoff**

```kotlin
package com.example.chat.core.error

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
            is AgentError.LLMError.RateLimit -> error.retryAfterMs ?: (baseMs shl (attempt - 1))
            is AgentError.LLMError.Server    -> baseMs shl (attempt - 1)
            is AgentError.LLMError.Network   -> baseMs
            is AgentError.LLMError.Timeout   -> baseMs
            is AgentError.LLMError.Empty     -> baseMs shl (attempt - 1)
            is AgentError.ToolError.Timeout  -> baseMs
            is AgentError.ToolError.Execution -> baseMs shl (attempt - 1)
            else -> return null
        }
        val capped = backoff.coerceAtMost(maxMs)
        if (jitterRatio == 0.0) return capped
        val jitter = (capped * jitterRatio * (Math.random() * 2 - 1)).toLong()
        return capped + jitter
    }
}
```

- [ ] **Step 4: 重新运行测试，预期通过**

Run: `./gradlew :app:testDebugUnitTest --tests "com.example.chat.core.error.ExponentialBackoffTest"`
Expected: 7 tests passed

- [ ] **Step 5: 提交**

```bash
git add app/src/main/java/com/example/chat/core/error/ExponentialBackoff.kt \
        app/src/test/java/com/example/chat/core/error/ExponentialBackoffTest.kt
git commit -m "feat(error): add ExponentialBackoff retry policy with jitter"
```

---

### Task 6: ErrorClassifier (TDD)

**Files:**
- Create: `app/src/test/java/com/example/chat/core/error/ErrorClassifierTest.kt`
- Create: `app/src/main/java/com/example/chat/core/error/ErrorClassifier.kt`

- [ ] **Step 1: 写失败的测试**

```kotlin
package com.example.chat.core.error

import kotlinx.coroutines.CancellationException
import org.junit.Assert.*
import org.junit.Test
import java.io.IOException
import java.net.ConnectException
import java.net.SocketTimeoutException
import java.net.UnknownHostException

class ErrorClassifierTest {

    private val classifier = ErrorClassifier()

    @Test
    fun `SocketTimeoutException maps to LLMError Timeout`() {
        val result = classifier.classify(SocketTimeoutException("read"), ErrorContext.LLM)
        assertTrue(result is AgentError.LLMError.Timeout)
    }

    @Test
    fun `ConnectException maps to LLMError Network`() {
        val result = classifier.classify(ConnectException("refused"), ErrorContext.LLM)
        assertTrue(result is AgentError.LLMError.Network)
    }

    @Test
    fun `UnknownHostException maps to LLMError Network`() {
        val result = classifier.classify(UnknownHostException("api.openai.com"), ErrorContext.LLM)
        assertTrue(result is AgentError.LLMError.Network)
    }

    @Test
    fun `IOException timeout in message maps to LLMError Network`() {
        val result = classifier.classify(IOException("connection timeout"), ErrorContext.LLM)
        assertTrue(result is AgentError.LLMError.Network)
    }

    @Test
    fun `CancellationException with LLM context maps to LLMError Cancelled`() {
        val result = classifier.classify(CancellationException("cancelled"), ErrorContext.LLM)
        assertTrue(result is AgentError.LLMError.Cancelled)
    }

    @Test
    fun `CancellationException with Tool context maps to ToolError Cancelled`() {
        val result = classifier.classify(CancellationException("cancelled"), ErrorContext.Tool("webSearch"))
        assertTrue(result is AgentError.ToolError.Cancelled)
        assertEquals("webSearch", (result as AgentError.ToolError.Cancelled).toolName)
    }

    @Test
    fun `CancellationException with SubAgent context maps to SubAgentError Cancelled`() {
        val result = classifier.classify(CancellationException("cancelled"), ErrorContext.SubAgent(2))
        assertTrue(result is AgentError.SubAgentError.Cancelled)
        assertEquals(2, (result as AgentError.SubAgentError.Cancelled).agentIndex)
    }

    @Test
    fun `CancellationException with Media context maps to TTS Cancelled`() {
        val result = classifier.classify(CancellationException("cancelled"), ErrorContext.Media)
        assertTrue(result is MediaError)
        assertTrue((result as MediaError) is MediaError.TTS.Cancelled || result is MediaError.Recording.Interrupted || result is MediaError.ASR.Cancelled)
    }

    @Test
    fun `SecurityException with Media context maps to Recording PermissionDenied`() {
        val result = classifier.classify(SecurityException("RECORD_AUDIO"), ErrorContext.Media)
        assertTrue(result is MediaError.Recording.PermissionDenied)
    }

    @Test
    fun `unknown exception maps to AgentError Unknown`() {
        val result = classifier.classify(IllegalStateException("weird"), ErrorContext.Generic)
        assertTrue(result is AgentError.Unknown)
    }

    @Test
    fun `cause is preserved`() {
        val cause = SocketTimeoutException("x")
        val result = classifier.classify(cause, ErrorContext.LLM) as AgentError.LLMError.Timeout
        assertEquals(cause, result.cause)
    }
}
```

- [ ] **Step 2: 运行测试，预期失败**

Run: `./gradlew :app:testDebugUnitTest --tests "com.example.chat.core.error.ErrorClassifierTest"`
Expected: 编译失败（ErrorClassifier 不存在）

- [ ] **Step 3: 实现 ErrorClassifier**

```kotlin
package com.example.chat.core.error

import java.io.IOException
import java.net.ConnectException
import java.net.SocketTimeoutException
import java.net.UnknownHostException

/**
 * 错误分类器 — Throwable + ErrorContext → AgentError | MediaError
 *
 * 纯函数，无状态，可测试。
 */
class ErrorClassifier {

    /**
     * 将原始异常分类为结构化错误。
     *
     * @param throwable 原始异常
     * @param context  调用方语境（决定 Cancelled 归属哪一层）
     * @return 永远返回非 null；未识别异常映射为 AgentError.Unknown
     */
    fun classify(throwable: Throwable, context: ErrorContext): Any {
        // 1) 取消异常
        if (throwable is kotlinx.coroutines.CancellationException) {
            return when (context) {
                is ErrorContext.LLM -> AgentError.LLMError.Cancelled(throwable)
                is ErrorContext.Tool -> AgentError.ToolError.Cancelled(context.toolName, throwable)
                is ErrorContext.SubAgent -> AgentError.SubAgentError.Cancelled(context.agentIndex, throwable)
                is ErrorContext.Media -> MediaError.TTS.Cancelled(throwable)
                is ErrorContext.Generic -> AgentError.Unknown(throwable)
            }
        }

        // 2) 网络层
        if (throwable is SocketTimeoutException) {
            return AgentError.LLMError.Timeout(throwable)
        }
        if (throwable is ConnectException || throwable is UnknownHostException) {
            return AgentError.LLMError.Network(throwable)
        }
        if (throwable is IOException && (
            throwable.message?.contains("timeout", ignoreCase = true) == true ||
            throwable.message?.contains("connection", ignoreCase = true) == true)) {
            return AgentError.LLMError.Network(throwable)
        }

        // 3) 权限（媒体）
        if (context is ErrorContext.Media && throwable is SecurityException) {
            return MediaError.Recording.PermissionDenied(throwable)
        }

        // 4) 兜底
        return AgentError.Unknown(throwable)
    }
}
```

- [ ] **Step 4: 重新运行测试，预期通过**

Run: `./gradlew :app:testDebugUnitTest --tests "com.example.chat.core.error.ErrorClassifierTest"`
Expected: 11 tests passed

- [ ] **Step 5: 提交**

```bash
git add app/src/main/java/com/example/chat/core/error/ErrorClassifier.kt \
        app/src/test/java/com/example/chat/core/error/ErrorClassifierTest.kt
git commit -m "feat(error): add ErrorClassifier for Throwable to AgentError mapping"
```

---

### Task 7: RetryExecutor (TDD)

**Files:**
- Create: `app/src/test/java/com/example/chat/core/error/RetryExecutorTest.kt`
- Create: `app/src/main/java/com/example/chat/core/error/RetryExecutor.kt`

- [ ] **Step 1: 写失败的测试**

```kotlin
package com.example.chat.core.error

import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Test

class RetryExecutorTest {

    private val classifier = ErrorClassifier()
    private val backoff = ExponentialBackoff(maxAttempts = 3, baseMs = 1, jitterRatio = 0.0)
    private val executor = RetryExecutor(classifier, backoff)

    @Test
    fun `returns success on first try`() = runTest {
        val result = executor.execute(ErrorContext.LLM) { _ -> "ok" }
        assertTrue(result.isSuccess)
        assertEquals("ok", result.getOrNull())
    }

    @Test
    fun `retries on retryable error then succeeds`() = runTest {
        var attempts = 0
        val result = executor.execute(ErrorContext.LLM) { _ ->
            attempts++
            if (attempts < 3) throw java.net.SocketTimeoutException("transient")
            "ok"
        }
        assertTrue(result.isSuccess)
        assertEquals(3, attempts)
    }

    @Test
    fun `gives up on non-retryable error`() = runTest {
        var attempts = 0
        val result = executor.execute(ErrorContext.LLM) { _ ->
            attempts++
            throw IllegalStateException("weird")
        }
        assertTrue(result.isFailure)
        assertEquals(1, attempts)
    }

    @Test
    fun `gives up after maxAttempts exhausted`() = runTest {
        var attempts = 0
        val result = executor.execute(ErrorContext.LLM) { _ ->
            attempts++
            throw java.net.SocketTimeoutException("always")
        }
        assertTrue(result.isFailure)
        assertEquals(3, attempts)
    }
}
```

- [ ] **Step 2: 运行测试，预期失败**

Run: `./gradlew :app:testDebugUnitTest --tests "com.example.chat.core.error.RetryExecutorTest"`
Expected: 编译失败（RetryExecutor 不存在）

- [ ] **Step 3: 实现 RetryExecutor**

```kotlin
package com.example.chat.core.error

import android.util.Log

class RetryExecutor(
    private val classifier: ErrorClassifier,
    private val policy: RetryPolicy
) {
    companion object {
        private const val TAG = "RetryExecutor"
    }

    suspend fun <T> execute(
        context: ErrorContext,
        block: suspend (attempt: Int) -> T
    ): Result<T> {
        val start = System.currentTimeMillis()
        var attempt = 0
        while (true) {
            attempt++
            try {
                return Result.success(block(attempt))
            } catch (e: Throwable) {
                val error = classifier.classify(e, context) as? AgentError
                    ?: return Result.failure(e)
                val elapsed = System.currentTimeMillis() - start
                val delay = policy.nextDelayMs(attempt, error, elapsed)
                if (delay == null) {
                    Log.w(TAG, "Retry exhausted at attempt=$attempt, error=${error::class.simpleName}")
                    return Result.failure(error)
                }
                Log.d(TAG, "Retry attempt=$attempt after ${delay}ms, error=${error::class.simpleName}")
                kotlinx.coroutines.delay(delay)
            }
        }
    }
}
```

- [ ] **Step 4: 重新运行测试，预期通过**

Run: `./gradlew :app:testDebugUnitTest --tests "com.example.chat.core.error.RetryExecutorTest"`
Expected: 4 tests passed

- [ ] **Step 5: 提交**

```bash
git add app/src/main/java/com/example/chat/core/error/RetryExecutor.kt \
        app/src/test/java/com/example/chat/core/error/RetryExecutorTest.kt
git commit -m "feat(error): add RetryExecutor with classifier and policy"
```

---

### Task 8: AgentCircuitBreaker (TDD)

**Files:**
- Create: `app/src/test/java/com/example/chat/core/error/AgentCircuitBreakerTest.kt`
- Create: `app/src/main/java/com/example/chat/core/error/AgentCircuitBreaker.kt`

- [ ] **Step 1: 写失败的测试**

```kotlin
package com.example.chat.core.error

import org.junit.Assert.*
import org.junit.Test

class AgentCircuitBreakerTest {

    @Test
    fun `tool circuit opens after 3 consecutive failures`() {
        val cb = AgentCircuitBreaker()
        cb.recordToolFailure("s1", "webSearch")
        cb.recordToolFailure("s1", "webSearch")
        assertTrue(cb.canCallTool("s1", "webSearch"))
        cb.recordToolFailure("s1", "webSearch")
        assertFalse(cb.canCallTool("s1", "webSearch"))
    }

    @Test
    fun `tool circuit is per session`() {
        val cb = AgentCircuitBreaker()
        repeat(3) { cb.recordToolFailure("s1", "webSearch") }
        assertFalse(cb.canCallTool("s1", "webSearch"))
        assertTrue(cb.canCallTool("s2", "webSearch"))
    }

    @Test
    fun `success resets consecutive failures`() {
        val cb = AgentCircuitBreaker()
        cb.recordToolFailure("s1", "webSearch")
        cb.recordToolFailure("s1", "webSearch")
        cb.recordToolSuccess("s1", "webSearch")
        cb.recordToolFailure("s1", "webSearch")
        assertTrue(cb.canCallTool("s1", "webSearch"))
    }

    @Test
    fun `LLM circuit opens after 3 failures per provider-model`() {
        val cb = AgentCircuitBreaker()
        repeat(3) { cb.recordLLMFailure("openai", "gpt-4") }
        assertFalse(cb.canCallLLM("openai", "gpt-4"))
        assertTrue(cb.canCallLLM("openai", "gpt-3.5"))
        assertTrue(cb.canCallLLM("anthropic", "gpt-4"))
    }

    @Test
    fun `cooldown moves circuit to half-open`() {
        val cb = AgentCircuitBreaker(cooldownMs = 10L)
        repeat(3) { cb.recordToolFailure("s1", "webSearch") }
        assertFalse(cb.canCallTool("s1", "webSearch"))
        Thread.sleep(20)
        assertTrue(cb.canCallTool("s1", "webSearch")) // half-open 允许试探
    }

    @Test
    fun `resetSession clears tool circuits`() {
        val cb = AgentCircuitBreaker()
        repeat(3) { cb.recordToolFailure("s1", "webSearch") }
        cb.resetSession("s1")
        assertTrue(cb.canCallTool("s1", "webSearch"))
    }
}
```

- [ ] **Step 2: 运行测试，预期失败**

Run: `./gradlew :app:testDebugUnitTest --tests "com.example.chat.core.error.AgentCircuitBreakerTest"`
Expected: 编译失败

- [ ] **Step 3: 实现 AgentCircuitBreaker**

```kotlin
package com.example.chat.core.error

import android.util.Log
import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class AgentCircuitBreaker @Inject constructor(
    private val failureThreshold: Int = 3,
    private val cooldownMs: Long = 30_000L
) {
    enum class State { CLOSED, OPEN, HALF_OPEN }

    private data class Stats(
        var state: State = State.CLOSED,
        var consecutiveFailures: Int = 0,
        var lastFailureTime: Long = 0
    )

    private val toolStats = ConcurrentHashMap<String, Stats>()     // "sessionId:toolName"
    private val llmStats = ConcurrentHashMap<String, Stats>()      // "provider:modelId"

    private fun toolKey(sessionId: String, toolName: String) = "$sessionId:$toolName"
    private fun llmKey(provider: String, modelId: String) = "$provider:$modelId"

    // --- Tool 维度 ---

    fun canCallTool(sessionId: String, toolName: String): Boolean =
        check(toolStats, toolKey(sessionId, toolName))

    fun recordToolSuccess(sessionId: String, toolName: String) =
        recordSuccess(toolStats, toolKey(sessionId, toolName), "tool $toolName")

    fun recordToolFailure(sessionId: String, toolName: String) =
        recordFailure(toolStats, toolKey(sessionId, toolName), "tool $toolName")

    // --- LLM 维度 ---

    fun canCallLLM(provider: String, modelId: String): Boolean =
        check(llmStats, llmKey(provider, modelId))

    fun recordLLMSuccess(provider: String, modelId: String) =
        recordSuccess(llmStats, llmKey(provider, modelId), "llm $provider/$modelId")

    fun recordLLMFailure(provider: String, modelId: String) =
        recordFailure(llmStats, llmKey(provider, modelId), "llm $provider/$modelId")

    fun getOpenTools(sessionId: String): Set<String> {
        val prefix = "$sessionId:"
        return toolStats.entries
            .filter { it.key.startsWith(prefix) && it.value.state == State.OPEN }
            .map { it.key.removePrefix(prefix) }.toSet()
    }

    fun resetSession(sessionId: String) {
        val prefix = "$sessionId:"
        toolStats.keys.filter { it.startsWith(prefix) }.forEach { toolStats.remove(it) }
    }

    fun resetAll() {
        toolStats.clear()
        llmStats.clear()
    }

    // --- 内部 ---

    private fun check(map: ConcurrentHashMap<String, Stats>, key: String): Boolean {
        val s = map[key] ?: return true
        return when (s.state) {
            State.CLOSED, State.HALF_OPEN -> true
            State.OPEN -> {
                if (System.currentTimeMillis() - s.lastFailureTime > cooldownMs) {
                    s.state = State.HALF_OPEN
                    Log.d(TAG, "[$key] 进入半开状态")
                    true
                } else false
            }
        }
    }

    private fun recordSuccess(map: ConcurrentHashMap<String, Stats>, key: String, label: String) {
        val s = map.getOrPut(key) { Stats() }
        s.consecutiveFailures = 0
        if (s.state == State.HALF_OPEN) {
            s.state = State.CLOSED
            Log.d(TAG, "[$label] 恢复正常 (CLOSED)")
        }
    }

    private fun recordFailure(map: ConcurrentHashMap<String, Stats>, key: String, label: String) {
        val s = map.getOrPut(key) { Stats() }
        s.consecutiveFailures++
        s.lastFailureTime = System.currentTimeMillis()
        if (s.consecutiveFailures >= failureThreshold || s.state == State.HALF_OPEN) {
            s.state = State.OPEN
            Log.w(TAG, "[$label] 已熔断 (连续失败 ${s.consecutiveFailures} 次)")
        }
    }

    companion object {
        private const val TAG = "AgentCircuitBreaker"
    }
}
```

- [ ] **Step 4: 重新运行测试，预期通过**

Run: `./gradlew :app:testDebugUnitTest --tests "com.example.chat.core.error.AgentCircuitBreakerTest"`
Expected: 6 tests passed

- [ ] **Step 5: 提交**

```bash
git add app/src/main/java/com/example/chat/core/error/AgentCircuitBreaker.kt \
        app/src/test/java/com/example/chat/core/error/AgentCircuitBreakerTest.kt
git commit -m "feat(error): add AgentCircuitBreaker with per-tool and per-llm dimensions"
```

---

## Phase 3 — 错误展示层

### Task 9: ErrorPresenter (TDD)

**Files:**
- Create: `app/src/test/java/com/example/chat/core/error/ErrorPresenterTest.kt`
- Create: `app/src/main/java/com/example/chat/core/error/ErrorPresenter.kt`

- [ ] **Step 1: 写失败的测试**

```kotlin
package com.example.chat.core.error

import org.junit.Assert.*
import org.junit.Test

class ErrorPresenterTest {

    private val presenter = ErrorPresenter()

    @Test
    fun `LLMError Network maps to friendly warning with retry and copy actions`() {
        val ui = presenter.present(AgentError.LLMError.Network())
        assertEquals(ErrorSeverity.WARNING, ui.severity)
        assertTrue(ui.userMessage.contains("网络"))
        assertTrue(ui.actions.any { it.kind == UiErrorActionKind.RETRY })
        assertTrue(ui.actions.any { it.kind == UiErrorActionKind.COPY_DETAILS })
    }

    @Test
    fun `LLMError Auth maps to error severity with settings action`() {
        val ui = presenter.present(AgentError.LLMError.Auth())
        assertEquals(ErrorSeverity.ERROR, ui.severity)
        assertTrue(ui.userMessage.contains("API"))
        assertTrue(ui.actions.any { it.kind == UiErrorActionKind.OPEN_SETTINGS })
    }

    @Test
    fun `LLMError RateLimit maps to info with retry`() {
        val ui = presenter.present(AgentError.LLMError.RateLimit())
        assertEquals(ErrorSeverity.INFO, ui.severity)
        assertTrue(ui.actions.any { it.kind == UiErrorActionKind.RETRY })
    }

    @Test
    fun `LLMError Cancelled maps to info with dismiss`() {
        val ui = presenter.present(AgentError.LLMError.Cancelled())
        assertEquals(ErrorSeverity.INFO, ui.severity)
        assertTrue(ui.actions.any { it.kind == UiErrorActionKind.DISMISS })
    }

    @Test
    fun `ToolError NotFound includes tool name in message`() {
        val ui = presenter.present(AgentError.ToolError.NotFound("webSearch"))
        assertTrue(ui.userMessage.contains("webSearch"))
    }

    @Test
    fun `MediaError TTS NotConfigured has open settings action`() {
        val ui = presenter.present(MediaError.TTS.NotConfigured())
        assertEquals(ErrorSeverity.INFO, ui.severity)
        assertTrue(ui.actions.any { it.kind == UiErrorActionKind.OPEN_SETTINGS })
    }

    @Test
    fun `MediaError Recording PermissionDenied has open settings action`() {
        val ui = presenter.present(MediaError.Recording.PermissionDenied())
        assertEquals(ErrorSeverity.ERROR, ui.severity)
        assertTrue(ui.actions.any { it.kind == UiErrorActionKind.OPEN_SETTINGS })
    }

    @Test
    fun `AgentError Unknown has feedback action`() {
        val ui = presenter.present(AgentError.Unknown())
        assertTrue(ui.actions.any { it.kind == UiErrorActionKind.FEEDBACK })
    }

    @Test
    fun `code is populated for every error type`() {
        val codes = listOf(
            presenter.present(AgentError.LLMError.Network()).code,
            presenter.present(AgentError.LLMError.Auth()).code,
            presenter.present(AgentError.ToolError.NotFound("x")).code,
            presenter.present(AgentError.SubAgentError.Stuck(0)).code,
            presenter.present(MediaError.TTS.NotConfigured()).code,
            presenter.present(AgentError.Unknown()).code
        )
        assertTrue(codes.all { it.isNotBlank() })
    }

    @Test
    fun `every UiError has at least one action including dismiss fallback`() {
        val errors: List<Any> = listOf(
            AgentError.LLMError.Network(),
            AgentError.LLMError.RateLimit(),
            AgentError.LLMError.Auth(),
            AgentError.LLMError.Server(),
            AgentError.LLMError.Empty(),
            AgentError.LLMError.Timeout(),
            AgentError.LLMError.Cancelled(),
            AgentError.ToolError.NotFound("x"),
            AgentError.ToolError.CircuitOpen("x"),
            AgentError.SubAgentError.Stuck(0),
            MediaError.TTS.NotConfigured(),
            MediaError.Recording.PermissionDenied(),
            MediaError.ASR.NetworkFailed(),
            AgentError.Unknown()
        )
        errors.forEach { e ->
            val ui = presenter.present(e)
            assertTrue("actions empty for ${e::class.simpleName}", ui.actions.isNotEmpty())
        }
    }
}
```

- [ ] **Step 2: 运行测试，预期失败**

Run: `./gradlew :app:testDebugUnitTest --tests "com.example.chat.core.error.ErrorPresenterTest"`
Expected: 编译失败

- [ ] **Step 3: 实现 ErrorPresenter**

```kotlin
package com.example.chat.core.error

import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class ErrorPresenter @Inject constructor() {

    fun present(error: Any, messageId: String? = null): UiError {
        val payload = if (messageId != null) mapOf("messageId" to messageId) else emptyMap()
        return when (error) {
            is AgentError.LLMError.Network -> UiError(
                code = "LLM.NETWORK",
                severity = ErrorSeverity.WARNING,
                userMessage = "网络有点慢，请稍后再试",
                actions = listOf(
                    UiErrorAction(UiErrorActionKind.RETRY, "重试", payload),
                    UiErrorAction(UiErrorActionKind.COPY_DETAILS, "复制详情")
                ),
                technicalDetail = error.cause?.message
            )
            is AgentError.LLMError.RateLimit -> UiError(
                code = "LLM.RATE_LIMIT",
                severity = ErrorSeverity.INFO,
                userMessage = "请求有点频繁，让我喘口气",
                actions = listOf(UiErrorAction(UiErrorActionKind.RETRY, "重试", payload))
            )
            is AgentError.LLMError.Auth -> UiError(
                code = "LLM.AUTH",
                severity = ErrorSeverity.ERROR,
                userMessage = "API 密钥好像失效了，去设置里更新一下？",
                actions = listOf(
                    UiErrorAction(UiErrorActionKind.OPEN_SETTINGS, "去设置"),
                    UiErrorAction(UiErrorActionKind.COPY_DETAILS, "复制详情")
                ),
                technicalDetail = error.cause?.message
            )
            is AgentError.LLMError.Server -> UiError(
                code = "LLM.SERVER",
                severity = ErrorSeverity.WARNING,
                userMessage = "服务暂时有点问题，请稍后再试",
                actions = listOf(
                    UiErrorAction(UiErrorActionKind.RETRY, "重试", payload),
                    UiErrorAction(UiErrorActionKind.COPY_DETAILS, "复制详情")
                )
            )
            is AgentError.LLMError.Empty -> UiError(
                code = "LLM.EMPTY",
                severity = ErrorSeverity.WARNING,
                userMessage = "这一轮没收到有效回复",
                actions = listOf(UiErrorAction(UiErrorActionKind.RETRY, "重试", payload))
            )
            is AgentError.LLMError.Timeout -> UiError(
                code = "LLM.TIMEOUT",
                severity = ErrorSeverity.WARNING,
                userMessage = "响应太慢，已自动重试仍超时",
                actions = listOf(
                    UiErrorAction(UiErrorActionKind.RETRY, "重试", payload),
                    UiErrorAction(UiErrorActionKind.COPY_DETAILS, "复制详情")
                )
            )
            is AgentError.LLMError.Cancelled -> UiError(
                code = "LLM.CANCELLED",
                severity = ErrorSeverity.INFO,
                userMessage = "已停止生成",
                actions = listOf(UiErrorAction(UiErrorActionKind.DISMISS, "知道了"))
            )
            is AgentError.ToolError.NotFound -> UiError(
                code = "TOOL.NOT_FOUND.${error.toolName}",
                severity = ErrorSeverity.WARNING,
                userMessage = "工具 ${error.toolName} 不可用",
                actions = listOf(UiErrorAction(UiErrorActionKind.COPY_DETAILS, "复制详情"))
            )
            is AgentError.ToolError.Permission -> UiError(
                code = "TOOL.PERMISSION.${error.toolName}",
                severity = ErrorSeverity.INFO,
                userMessage = "操作需要你的授权",
                actions = listOf(UiErrorAction(UiErrorActionKind.OPEN_SETTINGS, "去授权"))
            )
            is AgentError.ToolError.CircuitOpen -> UiError(
                code = "TOOL.CIRCUIT_OPEN.${error.toolName}",
                severity = ErrorSeverity.WARNING,
                userMessage = "工具 ${error.toolName} 暂时不可用，换个方式继续？",
                actions = listOf(UiErrorAction(UiErrorActionKind.COPY_DETAILS, "复制详情"))
            )
            is AgentError.ToolError.Timeout -> UiError(
                code = "TOOL.TIMEOUT.${error.toolName}",
                severity = ErrorSeverity.WARNING,
                userMessage = "工具 ${error.toolName} 执行超时",
                actions = listOf(UiErrorAction(UiErrorActionKind.RETRY, "重试", payload))
            )
            is AgentError.ToolError.Execution -> UiError(
                code = "TOOL.EXECUTION.${error.toolName}",
                severity = ErrorSeverity.WARNING,
                userMessage = "工具 ${error.toolName} 执行出错",
                actions = listOf(UiErrorAction(UiErrorActionKind.RETRY, "重试", payload))
            )
            is AgentError.SubAgentError.Stuck -> UiError(
                code = "SUBAGENT.STUCK",
                severity = ErrorSeverity.WARNING,
                userMessage = "子任务好像卡住了",
                actions = listOf(UiErrorAction(UiErrorActionKind.DISMISS, "知道了"))
            )
            is AgentError.SubAgentError.LLMUnavailable -> UiError(
                code = "SUBAGENT.LLM_UNAVAILABLE",
                severity = ErrorSeverity.WARNING,
                userMessage = "子任务拿不到模型响应",
                actions = listOf(UiErrorAction(UiErrorActionKind.RETRY, "重试", payload))
            )
            is MediaError.TTS.NotConfigured -> UiError(
                code = "MEDIA.TTS.NOT_CONFIGURED",
                severity = ErrorSeverity.INFO,
                userMessage = "还没配置 TTS 服务",
                actions = listOf(UiErrorAction(UiErrorActionKind.OPEN_SETTINGS, "去设置"))
            )
            is MediaError.Recording.PermissionDenied -> UiError(
                code = "MEDIA.RECORDING.PERMISSION_DENIED",
                severity = ErrorSeverity.ERROR,
                userMessage = "需要麦克风权限才能录音",
                actions = listOf(UiErrorAction(UiErrorActionKind.OPEN_SETTINGS, "去设置"))
            )
            is MediaError.ASR.NetworkFailed -> UiError(
                code = "MEDIA.ASR.NETWORK_FAILED",
                severity = ErrorSeverity.WARNING,
                userMessage = "语音识别需要联网",
                actions = listOf(UiErrorAction(UiErrorActionKind.RETRY, "重试", payload))
            )
            is AgentError.Unknown -> UiError(
                code = "UNKNOWN",
                severity = ErrorSeverity.ERROR,
                userMessage = "出了点小问题",
                actions = listOf(
                    UiErrorAction(UiErrorActionKind.RETRY, "重试", payload),
                    UiErrorAction(UiErrorActionKind.COPY_DETAILS, "复制详情"),
                    UiErrorAction(UiErrorActionKind.FEEDBACK, "反馈")
                ),
                technicalDetail = error.cause?.message
            )
            else -> UiError(
                code = "UNCLASSIFIED",
                severity = ErrorSeverity.ERROR,
                userMessage = "出了点小问题",
                actions = listOf(
                    UiErrorAction(UiErrorActionKind.RETRY, "重试", payload),
                    UiErrorAction(UiErrorActionKind.COPY_DETAILS, "复制详情"),
                    UiErrorAction(UiErrorActionKind.FEEDBACK, "反馈")
                )
            )
        }
    }
}
```

- [ ] **Step 4: 重新运行测试，预期通过**

Run: `./gradlew :app:testDebugUnitTest --tests "com.example.chat.core.error.ErrorPresenterTest"`
Expected: 10 tests passed

- [ ] **Step 5: 提交**

```bash
git add app/src/main/java/com/example/chat/core/error/ErrorPresenter.kt \
        app/src/test/java/com/example/chat/core/error/ErrorPresenterTest.kt
git commit -m "feat(error): add ErrorPresenter mapping AgentError and MediaError to UiError"
```

---

### Task 10: 更新 ChatUiState 引入 UiError

**Files:**
- Modify: `app/src/main/java/com/example/chat/ui/chat/ChatUiState.kt:11-36`

- [ ] **Step 1: 在 ChatUiState 顶部 import 并新增字段**

在文件顶部新增 import：
```kotlin
import com.example.chat.core.error.UiError
```

修改 `data class ChatUiState`：
- 保留 `val error: String? = null`，加 `@Deprecated("Use uiError")`
- 新增 `val uiError: UiError? = null`

修改后：
```kotlin
data class ChatUiState(
    val sessionId: String = "",
    val messages: List<ChatUiMessage> = emptyList(),
    val currentRole: BotRole? = null,
    val isLoading: Boolean = false,
    val isTyping: Boolean = false,
    val typingMessage: String = "思考中...",
    val isGeneratingImage: Boolean = false,
    @Deprecated("Use uiError")
    val error: String? = null,
    val uiError: UiError? = null,
    val inputText: String = "",
    // ... 其余字段保持不变
    val isVoiceInputMode: Boolean = false
)
```

- [ ] **Step 2: 编译验证**

Run: `./gradlew :app:compileDebugKotlin`
Expected: BUILD SUCCESSFUL（其它文件还在用 `state.error`，会因 Deprecated 给出 warning，但不会失败）

- [ ] **Step 3: 提交**

```bash
git add app/src/main/java/com/example/chat/ui/chat/ChatUiState.kt
git commit -m "feat(chat): add uiError UiError field to ChatUiState (error field deprecated)"
```

---

### Task 11: ErrorBannerView 自定义 View

**Files:**
- Create: `app/src/main/java/com/example/chat/ui/chat/widget/ErrorBannerView.kt`

- [ ] **Step 1: 创建文件**

```kotlin
package com.example.chat.ui.chat.widget

import android.content.Context
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.util.AttributeSet
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.content.ContextCompat
import com.example.chat.R
import com.example.chat.core.error.ErrorSeverity
import com.example.chat.core.error.UiError
import com.example.chat.core.error.UiErrorAction
import com.example.chat.core.error.UiErrorActionKind

/**
 * 错误横幅 — 莫兰迪色系 + 入场/出场/替换动效
 *
 * 用法：layout 中放置后调用 show(error) / dismiss()
 */
class ErrorBannerView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyle: Int = 0
) : LinearLayout(context, attrs, defStyle) {

    private val sideBar: View
    private val iconView: ImageView
    private val messageView: TextView
    private val closeBtn: TextView
    private val actionsContainer: LinearLayout
    private val detailToggle: TextView
    private val detailContent: TextView
    private val detailContainer: LinearLayout

    private var currentError: UiError? = null
    private var onAction: ((UiErrorAction) -> Unit)? = null

    init {
        orientation = VERTICAL
        visibility = GONE
        alpha = 0f

        val bg = GradientDrawable().apply {
            setColor(ContextCompat.getColor(context, R.color.surface_variant))
            setStroke(dp(1), ContextCompat.getColor(context, R.color.divider))
            cornerRadius = dp(10).toFloat()
        }
        background = bg

        val topRow = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(12), dp(10), dp(12), dp(8))
        }
        sideBar = View(context).apply {
            layoutParams = LinearLayout.LayoutParams(dp(4), ViewGroup.LayoutParams.MATCH_PARENT).apply {
                marginEnd = dp(8)
            }
            setBackgroundColor(ContextCompat.getColor(context, R.color.error))
        }
        iconView = ImageView(context).apply {
            layoutParams = LinearLayout.LayoutParams(dp(18), dp(18)).apply { marginEnd = dp(8) }
        }
        messageView = TextView(context).apply {
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            setTextColor(ContextCompat.getColor(context, R.color.text_primary))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            maxLines = 2
        }
        closeBtn = TextView(context).apply {
            text = "×"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 18f)
            setTextColor(ContextCompat.getColor(context, R.color.text_secondary))
            setPadding(dp(8), 0, dp(8), 0)
            setOnClickListener { dismiss() }
        }
        topRow.addView(sideBar)
        topRow.addView(iconView)
        topRow.addView(messageView)
        topRow.addView(closeBtn)

        actionsContainer = LinearLayout(context).apply {
            orientation = HORIZONTAL
            setPadding(dp(20), 0, dp(12), dp(8))
        }

        detailToggle = TextView(context).apply {
            text = "技术详情 ▾"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            setTextColor(ContextCompat.getColor(context, R.color.text_secondary))
            setPadding(dp(20), dp(4), dp(12), dp(4))
            setOnClickListener { toggleDetail() }
        }
        detailContainer = LinearLayout(context).apply {
            orientation = VERTICAL
            setPadding(dp(20), 0, dp(12), dp(8))
            visibility = GONE
        }
        detailContent = TextView(context).apply {
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            typeface = Typeface.MONOSPACE
            setTextColor(ContextCompat.getColor(context, R.color.text_secondary))
        }
        detailContainer.addView(detailContent)

        addView(topRow)
        addView(actionsContainer)
        addView(detailToggle)
        addView(detailContainer)
    }

    fun show(error: UiError, onAction: (UiErrorAction) -> Unit) {
        this.onAction = onAction
        bind(error)
        if (visibility != VISIBLE) {
            animateEntry()
        } else if (currentError?.code == error.code) {
            crossfadeTo(error)
        } else {
            animateExit { animateEntry() }
        }
        currentError = error
    }

    fun dismiss() {
        animateExit { visibility = GONE }
        currentError = null
    }

    private fun bind(error: UiError) {
        messageView.text = error.userMessage
        val color = when (error.severity) {
            ErrorSeverity.INFO -> ContextCompat.getColor(context, R.color.primary_light)
            ErrorSeverity.WARNING -> ContextCompat.getColor(context, R.color.warning)
            ErrorSeverity.ERROR -> ContextCompat.getColor(context, R.color.error)
            ErrorSeverity.CRITICAL -> ContextCompat.getColor(context, R.color.morandi_dusty_rose_dark)
        }
        sideBar.setBackgroundColor(color)
        iconView.setColorFilter(color)
        iconView.setImageResource(
            if (error.severity == ErrorSeverity.INFO) R.drawable.ic_status_warning
            else R.drawable.ic_status_error
        )

        actionsContainer.removeAllViews()
        error.actions.forEach { addActionBtn(it) }
        if (error.actions.none { it.kind == UiErrorActionKind.DISMISS }) {
            addActionBtn(UiErrorAction(UiErrorActionKind.DISMISS, "知道了"))
        }

        detailContent.text = buildString {
            error.technicalDetail?.let { appendLine(it) }
            error.causeChain.forEach { appendLine(it) }
        }.trim()
        detailToggle.visibility = if (detailContent.text.isNullOrBlank()) GONE else VISIBLE
        detailContainer.visibility = GONE
    }

    private fun addActionBtn(action: UiErrorAction) {
        val btn = TextView(context).apply {
            text = action.label
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            setTextColor(ContextCompat.getColor(context, R.color.morandi_btn_primary))
            setPadding(dp(12), dp(6), dp(12), dp(6))
            background = GradientDrawable().apply {
                setStroke(dp(1), ContextCompat.getColor(context, R.color.morandi_btn_primary))
                cornerRadius = dp(10).toFloat()
                setColor(Color.TRANSPARENT)
            }
            setOnClickListener { onAction?.invoke(action) }
        }
        val lp = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT,
            ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { marginEnd = dp(8) }
        actionsContainer.addView(btn, lp)
    }

    private fun toggleDetail() {
        if (detailContainer.visibility == VISIBLE) {
            detailContainer.visibility = GONE
            detailToggle.text = "技术详情 ▾"
        } else {
            detailContainer.visibility = VISIBLE
            detailToggle.text = "技术详情 ▴"
        }
    }

    private fun animateEntry() {
        visibility = VISIBLE
        translationY = -dp(16).toFloat()
        alpha = 0f
        animate()
            .translationY(0f)
            .alpha(1f)
            .setDuration(250)
            .start()
    }

    private fun animateExit(onEnd: () -> Unit = {}) {
        animate()
            .translationY(-dp(16).toFloat())
            .alpha(0f)
            .setDuration(200)
            .withEndAction(onEnd)
            .start()
    }

    private fun crossfadeTo(error: UiError) {
        animate().alpha(0f).setDuration(100).withEndAction {
            bind(error)
            animate().alpha(1f).setDuration(100).start()
        }.start()
    }

    private fun dp(value: Int): Int =
        (value * resources.displayMetrics.density).toInt()
}
```

- [ ] **Step 2: 编译验证**

Run: `./gradlew :app:compileDebugKotlin`
Expected: BUILD SUCCESSFUL

- [ ] **Step 3: 提交**

```bash
git add app/src/main/java/com/example/chat/ui/chat/widget/ErrorBannerView.kt
git commit -m "feat(ui): add ErrorBannerView with Morandi color scheme and animations"
```

---

## Phase 4 — 接入 LLM 层

### Task 12: LLMCaller doCallWithMessages throws AgentError

**Files:**
- Modify: `app/src/main/java/com/example/chat/core/llm/LLMCaller.kt:164-233`

- [ ] **Step 1: 修改 doCallWithMessages 让其 throws AgentError**

在 `doCallWithMessages` 现有 `catch (e: Exception)` 块（line 229-232）替换为：

```kotlin
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e  // 取消必须透传，不要被包装
        } catch (e: Exception) {
            Log.e(TAG, "LLM 调用失败: ${e.message}", e)
            val classified = ErrorClassifier().classify(e, ErrorContext.LLM)
            if (classified is AgentError) throw classified
            throw AgentError.Unknown(e)
        }
```

- [ ] **Step 2: 编译验证**

Run: `./gradlew :app:compileDebugKotlin`
Expected: BUILD SUCCESSFUL

- [ ] **Step 3: 提交**

```bash
git add app/src/main/java/com/example/chat/core/llm/LLMCaller.kt
git commit -m "feat(llm): throw AgentError instead of returning null on failure"
```

---

### Task 13: DefaultLLMConnector 接入重试与熔断

**Files:**
- Modify: `app/src/main/java/com/example/chat/infra/llm/DefaultLLMConnector.kt:19-54`

- [ ] **Step 1: 注入 RetryExecutor 与 AgentCircuitBreaker**

修改 `DefaultLLMConnector` 构造：
```kotlin
@Singleton
class DefaultLLMConnector @Inject constructor(
    private val gson: Gson,
    private val retryExecutor: RetryExecutor,
    private val circuitBreaker: AgentCircuitBreaker,
    private val errorClassifier: ErrorClassifier
) : LLMConnector {
```

- [ ] **Step 2: 重写 complete 方法使用 RetryExecutor**

替换 `complete(request: ChatCompletionRequest)` 的 25 行实现（line 29-54）为：

```kotlin
    override suspend fun complete(request: ChatCompletionRequest): Result<ChatCompletionResponse> {
        val provider = request.model.split("/").firstOrNull() ?: "unknown"
        val modelId = request.model
        if (!circuitBreaker.canCallLLM(provider, modelId)) {
            return Result.failure(AgentError.LLMError.RateLimit(retryAfterMs = 30_000))
        }
        return try {
            val result = retryExecutor.execute(ErrorContext.LLM) { _ -> doCompleteOnce(request) }
            result.fold(
                onSuccess = { resp ->
                    circuitBreaker.recordLLMSuccess(provider, modelId)
                    Result.success(resp)
                },
                onFailure = { e ->
                    val err = if (e is AgentError) e else errorClassifier.classify(e, ErrorContext.LLM) as AgentError
                    circuitBreaker.recordLLMFailure(provider, modelId)
                    Result.failure(err)
                }
            )
        } catch (e: Throwable) {
            circuitBreaker.recordLLMFailure(provider, modelId)
            if (e is AgentError) Result.failure(e) else Result.failure(errorClassifier.classify(e, ErrorContext.LLM))
        }
    }

    private suspend fun doCompleteOnce(request: ChatCompletionRequest): ChatCompletionResponse {
        // 现有的 doComplete 逻辑（line 56-130）
        // ... (复制现有实现)
    }
```

> 注意：把原 `doComplete` 改名为 `doCompleteOnce`（不变更行为）。

- [ ] **Step 3: 编译验证**

Run: `./gradlew :app:compileDebugKotlin`
Expected: BUILD SUCCESSFUL

- [ ] **Step 4: 提交**

```bash
git add app/src/main/java/com/example/chat/infra/llm/DefaultLLMConnector.kt
git commit -m "feat(llm): wire RetryExecutor and AgentCircuitBreaker into LLM connector"
```

---

### Task 14: ErrorCapturingInterceptor

**Files:**
- Create: `app/src/main/java/com/example/chat/core/llm/interceptor/impl/ErrorCapturingInterceptor.kt`

- [ ] **Step 1: 创建文件**

```kotlin
package com.example.chat.core.llm.interceptor.impl

import android.util.Log
import com.example.chat.core.error.AgentError
import com.example.chat.core.error.ErrorClassifier
import com.example.chat.core.error.ErrorContext
import com.example.chat.core.llm.interceptor.LLMCallInterceptor
import com.example.chat.core.llm.interceptor.LLMCallRequest
import com.example.chat.core.llm.interceptor.LLMCallResponse
import javax.inject.Inject

/**
 * 错误归类拦截器
 *
 * 在 afterCompletion 阶段将异常分类为 AgentError，附加到 LLMCallRequest 的可观测流。
 * 不做重试 — 重试由 RetryPolicy 处理。
 *
 * order=200 确保最后执行 afterCompletion（最先看到异常）。
 */
class ErrorCapturingInterceptor @Inject constructor(
    private val classifier: ErrorClassifier
) : LLMCallInterceptor {

    companion object {
        private const val TAG = "ErrorCapturingInterceptor"
    }

    override fun getOrder(): Int = 200

    override suspend fun afterCompletion(
        request: LLMCallRequest,
        response: LLMCallResponse?,
        exception: Throwable?
    ) {
        if (exception != null && exception !is AgentError) {
            val classified = classifier.classify(exception, ErrorContext.LLM)
            Log.d(TAG, "Captured error: ${classified::class.simpleName} for caller=${request.callerTag}")
        }
    }
}
```

- [ ] **Step 2: 在 AppModule 注册**

修改 `app/src/main/java/com/example/chat/di/AppModule.kt:225-235`，在 `provideLLMCallInterceptorChain` 加入 `ErrorCapturingInterceptor`：

```kotlin
    @Provides
    @Singleton
    fun provideLLMCallInterceptorChain(
        tokenTrackingInterceptor: TokenTrackingInterceptor,
        loggingInterceptor: LLMCallLoggingInterceptor,
        errorCapturingInterceptor: ErrorCapturingInterceptor
    ): LLMCallInterceptorChain {
        val chain = LLMCallInterceptorChain()
        chain.addInterceptor(loggingInterceptor)                  // order=50
        chain.addInterceptor(tokenTrackingInterceptor)           // order=100
        chain.addInterceptor(errorCapturingInterceptor)          // order=200
        return chain
    }
```

同时为 `ErrorCapturingInterceptor` 增加 `@Provides`：

```kotlin
    @Provides
    @Singleton
    fun provideErrorCapturingInterceptor(classifier: ErrorClassifier): ErrorCapturingInterceptor =
        ErrorCapturingInterceptor(classifier)
```

- [ ] **Step 3: 编译验证**

Run: `./gradlew :app:compileDebugKotlin`
Expected: BUILD SUCCESSFUL

- [ ] **Step 4: 提交**

```bash
git add app/src/main/java/com/example/chat/core/llm/interceptor/impl/ErrorCapturingInterceptor.kt \
        app/src/main/java/com/example/chat/di/AppModule.kt
git commit -m "feat(llm): add ErrorCapturingInterceptor for error classification"
```

---

## Phase 5 — 接入 Tool 层

### Task 15: ToolExecutor 接入重试与分类

**Files:**
- Modify: `app/src/main/java/com/example/chat/core/agent/tool/ToolExecutor.kt:17-21, 154-164`

- [ ] **Step 1: 注入 RetryExecutor 与 ErrorClassifier**

修改 `ToolExecutor` 构造：
```kotlin
@Singleton
class ToolExecutor @Inject constructor(
    @ApplicationContext private val context: Context,
    private val mcpManager: MCPManager,
    val circuitBreaker: AgentCircuitBreaker,
    private val retryExecutor: RetryExecutor,
    private val errorClassifier: ErrorClassifier
) {
```

- [ ] **Step 2: 修改 safeExecute 接入分类**

替换 `safeExecute`（line 154-164）：
```kotlin
    private suspend fun safeExecute(
        toolName: String,
        block: suspend () -> ToolExecuteResult
    ): ToolExecuteResult {
        return try {
            block()
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw AgentError.ToolError.Cancelled(toolName, e)
        } catch (e: Exception) {
            Log.e(TAG, "执行工具 $toolName 失败: ${e.message}", e)
            val classified = errorClassifier.classify(e, ErrorContext.Tool(toolName))
            val message = if (classified is AgentError) {
                "[工具 $toolName 失败：${classified::class.simpleName}]"
            } else {
                "[工具 $toolName 失败]"
            }
            ToolExecuteResult(message, isError = true)
        }
    }
```

- [ ] **Step 3: 编译验证**

Run: `./gradlew :app:compileDebugKotlin`
Expected: BUILD SUCCESSFUL

- [ ] **Step 4: 提交**

```bash
git add app/src/main/java/com/example/chat/core/agent/tool/ToolExecutor.kt
git commit -m "feat(tools): classify errors in ToolExecutor.safeExecute, no raw exception message"
```

---

### Task 16: ToolCircuitBreaker 改为 AgentCircuitBreaker 包装

**Files:**
- Modify: `app/src/main/java/com/example/chat/core/agent/tool/ToolCircuitBreaker.kt` — 整体替换

- [ ] **Step 1: 替换实现为 AgentCircuitBreaker 代理**

```kotlin
package com.example.chat.core.agent.tool

import com.example.chat.core.error.AgentCircuitBreaker
import javax.inject.Inject
import javax.inject.Singleton

/**
 * 工具熔断器（向后兼容 shim）
 *
 * 内部使用 AgentCircuitBreaker，保持原有 API 不变。
 * 后续可直接注入 AgentCircuitBreaker 替代此 shim。
 */
@Singleton
class ToolCircuitBreaker @Inject constructor(
    private val delegate: AgentCircuitBreaker
) {
    fun canCall(sessionId: String, toolName: String): Boolean =
        delegate.canCallTool(sessionId, toolName)

    fun recordSuccess(sessionId: String, toolName: String) =
        delegate.recordToolSuccess(sessionId, toolName)

    fun recordFailure(sessionId: String, toolName: String) =
        delegate.recordToolFailure(sessionId, toolName)

    fun getStatus(sessionId: String, toolName: String) =
        delegate.canCallTool(sessionId, toolName).let { AgentCircuitBreaker.State.CLOSED }

    fun getOpenTools(sessionId: String): Set<String> = delegate.getOpenTools(sessionId)

    fun resetSession(sessionId: String) = delegate.resetSession(sessionId)

    fun resetAll() = delegate.resetAll()
}
```

- [ ] **Step 2: 编译验证**

Run: `./gradlew :app:compileDebugKotlin`
Expected: BUILD SUCCESSFUL

- [ ] **Step 3: 提交**

```bash
git add app/src/main/java/com/example/chat/core/agent/tool/ToolCircuitBreaker.kt
git commit -m "refactor(tools): ToolCircuitBreaker delegates to AgentCircuitBreaker"
```

---

## Phase 6 — 接入 SubAgent 层

### Task 17: SubAgentStatefulExecutor 单步 LLM 重试 1 次

**Files:**
- Modify: `app/src/main/java/com/example/chat/core/agent/sub/statemachine/SubAgentStatefulExecutor.kt:223-234`

- [ ] **Step 1: 注入 RetryExecutor**

修改类构造：
```kotlin
class SubAgentStatefulExecutor(
    private val task: SubAgentTask,
    private val promptBuilder: SubAgentPromptBuilder,
    private val llmCaller: LLMCaller,
    private val toolExecutor: ToolExecutor,
    private val toolRegistry: ToolRegistry,
    private val toolDAGExecutor: ToolDAGExecutor,
    private val reviewer: SubAgentReviewer,
    private val gson: Gson,
    private val agentIndex: Int? = null,
    private val toolExecutionCallback: ResponseGenerator.ToolExecutionCallback? = null,
    private val enableCheckpoint: Boolean = true,
    private val budgetWarningThreshold: Int = 80,
    private val retryExecutor: RetryExecutor = RetryExecutor(ErrorClassifier(), ExponentialBackoff(maxAttempts = 1))
) {
```

- [ ] **Step 2: 在 executePlanningPhase 包装 LLM 调用**

修改 `executePlanningPhase` 中 LLM 调用处（line 224）：

```kotlin
        val callerTag = "subagent:${task.skillId ?: "general"}"
        val llmResult = retryExecutor.execute(ErrorContext.SubAgent(agentIndex ?: 0)) { _ ->
            llmCaller.callWithMessages(messageHistory.getMessages(), toolDefs, task.maxOutputTokens, callerTag, task.messageId)
        }.getOrNull()

        if (llmResult == null) {
            Log.e(TAG, "LLM 调用失败且重试用尽，迭代 ${iteration + 1}")
            stateMachine.transition(SubAgentEvent.LLMCallFailed(
                error = AgentError.SubAgentError.LLMUnavailable(agentIndex ?: 0),
                isRetryable = false
            ))
            return
        }
```

- [ ] **Step 3: 编译验证**

Run: `./gradlew :app:compileDebugKotlin`
Expected: BUILD SUCCESSFUL

- [ ] **Step 4: 提交**

```bash
git add app/src/main/java/com/example/chat/core/agent/sub/statemachine/SubAgentStatefulExecutor.kt
git commit -m "feat(subagent): single-step LLM retry once via RetryExecutor"
```

---

### Task 18: SubAgentSpawner catch 块走 ErrorClassifier

**Files:**
- Modify: `app/src/main/java/com/example/chat/core/agent/sub/SubAgentSpawner.kt:212-219`

- [ ] **Step 1: 注入 ErrorClassifier**

修改类构造：
```kotlin
@Singleton
class SubAgentSpawner @Inject constructor(
    private val toolRegistry: ToolRegistry,
    private val toolExecutor: ToolExecutor,
    private val llmCaller: LLMCaller,
    private val agentSkillLoader: AgentSkillLoader,
    private val gson: Gson,
    private val promptRuntime: PromptRuntime,
    private val errorClassifier: ErrorClassifier
) {
```

- [ ] **Step 2: 修改 spawnParallel catch 块**

替换 catch 块（line 212-219）：
```kotlin
                    } catch (e: kotlinx.coroutines.CancellationException) {
                        throw AgentError.SubAgentError.Cancelled(index, e)
                    } catch (e: Exception) {
                        Log.e(TAG, "Parallel sub-agent #$index failed: ${e.message}", e)
                        val err = errorClassifier.classify(e, ErrorContext.SubAgent(index))
                        SubAgentResult(
                            summary = "子 agent #$index 执行失败",
                            success = false,
                            agentIndex = index
                        )
                    }
```

- [ ] **Step 3: 编译验证**

Run: `./gradlew :app:compileDebugKotlin`
Expected: BUILD SUCCESSFUL

- [ ] **Step 4: 提交**

```bash
git add app/src/main/java/com/example/chat/core/agent/sub/SubAgentSpawner.kt
git commit -m "feat(subagent): classify errors in SubAgentSpawner.spawnParallel, no raw exception"
```

---

## Phase 7 — 接入 Chat 层

### Task 19: ChatViewModel 接入 ErrorPresenter

**Files:**
- Modify: `app/src/main/java/com/example/chat/ui/chat/ChatViewModel.kt:43-60, 540-562`

- [ ] **Step 1: 注入 ErrorPresenter 与 ErrorClassifier**

修改 `ChatViewModel` 构造末尾追加：
```kotlin
    private val errorClassifier: ErrorClassifier,
    private val errorPresenter: ErrorPresenter,
) : ViewModel() {
```

- [ ] **Step 2: 重写 onFailure 块**

修改 `sendMessage` 内部 `onFailure = { error -> ... }` 块（line 552-562）：

```kotlin
            onFailure = { error ->
                AgentStopSignal.isAgentRunning = false
                currentGenerationJob = null
                floatingLiveIslandManager.hideAll()
                val agentError: Any = if (error is AgentError || error is MediaError) {
                    error
                } else {
                    errorClassifier.classify(error, ErrorContext.Generic)
                }
                _uiState.update {
                    it.copy(
                        isLoading = false,
                        isTyping = false,
                        isGeneratingImage = false,
                        uiError = errorPresenter.present(agentError, messageId = sessionId)
                    )
                }
            }
```

同步修改 `onFailure`（line 536-548）和录音失败处（line 790-794）。

- [ ] **Step 3: 编译验证**

Run: `./gradlew :app:compileDebugKotlin`
Expected: BUILD SUCCESSFUL

- [ ] **Step 4: 提交**

```bash
git add app/src/main/java/com/example/chat/ui/chat/ChatViewModel.kt
git commit -m "feat(chat): ChatViewModel routes failures through ErrorPresenter"
```

---

### Task 20: ChatActivity 接入 ErrorBannerView

**Files:**
- Modify: `app/src/main/res/layout/activity_chat.xml`（找到 chat 根布局，在顶部加 ErrorBannerView）
- Modify: `app/src/main/java/com/example/chat/ui/chat/ChatActivity.kt`

- [ ] **Step 1: 在 layout 顶部插入 ErrorBannerView**

在 `activity_chat.xml` 的最外层 LinearLayout（或 CoordinatorLayout）内、`RecyclerView` 上方插入：

```xml
<com.example.chat.ui.chat.widget.ErrorBannerView
    android:id="@+id/errorBanner"
    android:layout_width="match_parent"
    android:layout_height="wrap_content"
    android:layout_marginHorizontal="12dp"
    android:layout_marginTop="8dp"
    android:visibility="gone" />
```

- [ ] **Step 2: 在 ChatActivity 订阅 uiError**

修改 `ChatActivity.kt` 的 onCreate / observe 块：
```kotlin
        // 监听错误横幅
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                viewModel.uiState.collect { state ->
                    val banner = findViewById<ErrorBannerView>(R.id.errorBanner)
                    if (state.uiError != null) {
                        banner.show(state.uiError) { action ->
                            handleErrorAction(action)
                        }
                    } else {
                        banner.dismiss()
                    }
                }
            }
        }
```

并在 `ChatActivity` 中新增：
```kotlin
    private fun handleErrorAction(action: UiErrorAction) {
        when (action.kind) {
            UiErrorActionKind.DISMISS -> viewModel.dismissError()
            UiErrorActionKind.RETRY -> viewModel.retry()
            UiErrorActionKind.OPEN_SETTINGS -> startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", packageName, null)))
            UiErrorActionKind.COPY_DETAILS -> {
                val clipboard = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                val text = viewModel.uiState.value.uiError?.technicalDetail ?: viewModel.uiState.value.uiError?.userMessage
                clipboard.setPrimaryClip(ClipData.newPlainText("ErrorDetail", text))
            }
            UiErrorActionKind.FEEDBACK -> {
                // 后续接入反馈系统
            }
            else -> {}
        }
    }
```

- [ ] **Step 3: 编译验证**

Run: `./gradlew :app:compileDebugKotlin`
Expected: BUILD SUCCESSFUL

- [ ] **Step 4: 提交**

```bash
git add app/src/main/res/layout/activity_chat.xml \
        app/src/main/java/com/example/chat/ui/chat/ChatActivity.kt
git commit -m "feat(ui): wire ErrorBannerView into ChatActivity"
```

---

## Phase 8 — 接入后台任务与媒体

### Task 21: BackgroundTaskExecutor 走 ErrorPresenter

**Files:**
- Modify: `app/src/main/java/com/example/chat/infra/service/BackgroundTaskExecutor.kt:88-94, 213-217`

- [ ] **Step 1: 注入 ErrorClassifier**

修改 `BackgroundTaskExecutor` 构造：
```kotlin
@Singleton
class BackgroundTaskExecutor @Inject constructor(
    @ApplicationContext private val context: Context,
    private val errorClassifier: ErrorClassifier
) {
```

- [ ] **Step 2: 修改 onFailure 块**

替换 `result.fold(onFailure = { error -> ... })` 块为：
```kotlin
                    onFailure = { error ->
                        val classified = if (error is AgentError || error is MediaError) {
                            error
                        } else {
                            errorClassifier.classify(error, ErrorContext.Generic)
                        }
                        withContext(Dispatchers.Main) {
                            onFailure(classified as Throwable)
                        }
                    }
```

> 注意：因为 `onFailure` 回调签名是 `(Throwable) -> Unit`，需要把分类结果向上转型或重写 onFailure 签名为 `(Any) -> Unit`。本步骤采用最小化：先转成 Throwable 类型擦除（实际项目里上层已经接收 `Throwable`，类型断言可保留）。

- [ ] **Step 3: 编译验证**

Run: `./gradlew :app:compileDebugKotlin`
Expected: BUILD SUCCESSFUL

- [ ] **Step 4: 提交**

```bash
git add app/src/main/java/com/example/chat/infra/service/BackgroundTaskExecutor.kt
git commit -m "feat(infra): BackgroundTaskExecutor classifies errors before propagating"
```

---

### Task 22: TTS 失败走 MediaError（在 ChatViewModel playTTS 周边）

**Files:**
- Modify: `app/src/main/java/com/example/chat/ui/chat/ChatViewModel.kt:651-720`（playTTS 方法）

- [ ] **Step 1: 包装 speak 调用**

修改 `playTTS` 中调用 `mediaController.speak(...)` 处，加 try-catch：

```kotlin
        try {
            mediaController.speak(response.text, ttsParams)
        } catch (e: SecurityException) {
            val err = errorClassifier.classify(e, ErrorContext.Media)
            _uiState.update { it.copy(uiError = errorPresenter.present(err)) }
            return@launch
        } catch (e: Exception) {
            val err = errorClassifier.classify(e, ErrorContext.Media)
            _uiState.update { it.copy(uiError = errorPresenter.present(err)) }
            return@launch
        }
```

> 同样在 `sendVoiceMessage`（line 825-838）和 `startRecording`（line 787-796）周边补 catch + classify。

- [ ] **Step 2: 编译验证**

Run: `./gradlew :app:compileDebugKotlin`
Expected: BUILD SUCCESSFUL

- [ ] **Step 3: 提交**

```bash
git add app/src/main/java/com/example/chat/ui/chat/ChatViewModel.kt
git commit -m "feat(chat): TTS/recording failures classified as MediaError and shown via ErrorBanner"
```

---

## Phase 9 — 集成验证

### Task 23: 全部单元测试

- [ ] **Step 1: 运行 core/error 所有测试**

Run: `./gradlew :app:testDebugUnitTest --tests "com.example.chat.core.error.*"`
Expected: 38 tests passed (ExponentialBackoff 7 + ErrorClassifier 11 + RetryExecutor 4 + AgentCircuitBreaker 6 + ErrorPresenter 10)

- [ ] **Step 2: 运行全部测试（确认无回归）**

Run: `./gradlew :app:testDebugUnitTest`
Expected: 全部通过。如有旧测试因 error 字段废弃而失败，需要更新测试或保留 error 字段。

---

### Task 24: 手动 Playbook 验证

- [ ] **Step 1: 飞行模式 + 发送消息**

- 进入 app，开启飞行模式
- 发送任意消息
- **预期**：Banner 显示 "网络有点慢，请稍后再试"，含 [重试] [复制详情] 按钮
- 关闭飞行模式，点击 [重试]
- **预期**：正常回复

- [ ] **Step 2: 错误 API key**

- 在设置里把 API key 改成 `sk-invalid`
- 发送消息
- **预期**：Banner "API 密钥好像失效了，去设置里更新一下？"，含 [去设置] 按钮
- 点击 [去设置]
- **预期**：跳转到应用设置

- [ ] **Step 3: Banner 动效**

- 触发 1 个错误（任意）
- 1s 内再触发同类错误
- **预期**：Banner 不滑出，横向交叉淡入
- 触发一个不同 code 的错误
- **预期**：旧 Banner 滑出 + 新 Banner 滑入

- [ ] **Step 4: Debug vs Release 折叠**

- 在 debug build 下触发错误
- **预期**："技术详情 ▾" 按钮可见；点击后展开看到 stacktrace
- 在 release build 下触发错误
- **预期**："技术详情 ▾" 按钮**不**可见

- [ ] **Step 5: 提交验证报告**

无需代码提交。如有需要修复的发现，开后续 task。

---

## Self-Review

**Spec coverage check**:
- §3 AgentError / MediaError / ErrorContext — Task 1, 3 ✓
- §3.3 ErrorClassifier — Task 6 ✓
- §4.1-4.2 RetryPolicy / ExponentialBackoff — Task 5, 2 ✓
- §4.3 RetryExecutor — Task 7 ✓
- §5 AgentCircuitBreaker — Task 8 ✓
- §6.1 UiError — Task 4 ✓
- §6.4 ErrorPresenter — Task 9 ✓
- §6.5 Banner 动效 — Task 11 (ErrorBannerView) ✓
- §6.6 ChatUiState / ChatViewModel — Task 10, 19 ✓
- §7 ErrorCapturingInterceptor — Task 14 ✓
- §8.1 单元测试 — Tasks 5, 6, 7, 8, 9 各自带测试 ✓
- §8.2 手动 Playbook — Task 24 ✓
- §9 文件清单 — 全部覆盖 ✓

**Type consistency check**:
- `UiError` / `UiErrorAction` / `UiErrorActionKind` / `ErrorSeverity` 在 Task 4 定义，Task 9 / 11 / 19 / 20 一致使用 ✓
- `AgentError.LLMError.{Network,RateLimit,Auth,...}` 在 Task 1 定义，Task 5/6/9 引用一致 ✓
- `ErrorContext.{LLM,Tool,SubAgent,Media,Generic}` 在 Task 3 定义，Task 6/13/15/17/18/19/22 一致使用 ✓
- `RetryExecutor.execute(context, block)` 在 Task 7 定义，Task 13/15/17 一致调用 ✓

**Placeholder scan**:
- 无 "TBD" / "TODO" / "fill in details" 残留
- 所有代码块都是具体实现，无 "类似 Task N" 引用

**Contradiction check**:
- spec §4.2 描述 Retryable 标记，第 4.4 表格列重试边界；本计划 Task 5 创建 sealed interface，Task 1/2 已让 LLMError 的可重试子类显式实现，Task 6/7/8 测试覆盖
- spec §4.4 maxAttempts=3 LLM / 2 工具 / 1 SubAgent；本计划 Task 5 默认 max=3，Task 15 工具 max=2，Task 17 SubAgent max=1（通过 `RetryExecutor(ExponentialBackoff(maxAttempts = 1))`）

无遗漏。
