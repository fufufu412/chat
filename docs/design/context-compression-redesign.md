# 上下文压缩重新设计方案

> 目标：修正当前“固定 3000 token 预算”触发上下文压缩的实现，改为与**当前调用方模型最大上下文窗口**绑定，并参考 Hermes 双层压缩/结构化摘要/缓存感知的设计进行重新实现。
> 范围：仅方案设计，不进入编码。

---

## 一、当前实现的问题诊断

### 1.1 关键代码位置

| 文件 | 职责 | 问题 |
|------|------|------|
| `core/agent/infra/ContextCompressor.kt` | 工具调用记录的压缩 | `DEFAULT_TOKEN_BUDGET = 3000` 硬编码；仅做简单字符截断 + 拼接，无结构化摘要 |
| `core/agent/config/AgentConfigLoader.kt` | 读取 `assets/config/agent_config.json` | `ContextBudgetConfig.contextTokenBudget` 默认 3000；JSON 中写的是 `"context"`，但 DTO 字段是 `contextBudget`，无 `@SerializedName`，导致配置不生效 |
| `core/agent/react/ReactRunner.kt:611-664` | 主循环中触发压缩 | `maybeCompressMessages` 使用 `agentConfigLoader.contextBudget.contextTokenBudget` 作为绝对阈值，未关联模型实际窗口 |
| `core/role/ModelContextWindowMap.kt` | 维护 modelId → contextWindow 映射 | 已存在，但压缩逻辑未使用 |
| `ui/settings/helpers/AgentBehaviorHelper.kt` | 设置页显示/编辑上下文预算 | 只展示 config-level 的 3000，编辑后仅弹 Toast“需重启生效”，未写入 `PreferencesStorage` |
| `infra/storage/SecureStorage.kt`（内含 `PreferencesStorage`） | 用户偏好持久化 | 没有 context token budget 的 key |

### 1.2 核心缺陷

1. **预算是固定绝对值 3000**，与当前模型无关。对 8K 模型可能触发过早，对 200K 模型则在 3000 token 时就反复压缩，浪费上下文空间。
2. **配置不生效**：JSON key 与 DTO 字段名不匹配。
3. **压缩质量低**：仅按长度截断 thought/observation，然后用 `S{seq}:{toolName}()` 拼接成一行摘要，丢失目标、约束、进度、关键决策等语义。
4. **无工具对边界保护**：删除最旧消息时可能拆散 `assistant(tool_calls)` → `tool(tool_call_id)`，导致 API 报错。
5. **无输出 token 预留**：压缩目标没有为 `max_tokens` 留出余量，可能压完后仍触发 API 截断。
6. **设置项无意义**：用户改一个绝对值无法直观对应到当前模型窗口使用率。

---

## 二、Hermes 上下文压缩技术要点（参考 https://hermesagent.org.cn/docs/developer-guide/context-compression-and-caching）

### 2.1 双层压缩

| 层级 | 触发阈值 | 估算 token | 作用 |
|------|----------|------------|------|
| Gateway Session Hygiene | 模型窗口的 **85%** | 优先用 API 返回的实际 token，否则字符估算 | 安全网，防止跨轮次会话暴涨 |
| Agent ContextCompressor | 模型窗口的 **50%**（可配） | API 返回的实际 prompt token | 主压缩，在工具循环内运行 |

### 2.2 配置项

```yaml
compression:
  enabled: true
  threshold: 0.50        # 占 context window 的比例
  target_ratio: 0.20     # 压缩后保留的尾部预算 = threshold_tokens * target_ratio
  protect_last_n: 20     # 最近消息最小保留条数
  summary_model: null    # 可指定专门用于摘要的模型
```

### 2.3 四阶段压缩算法

1. **清除旧工具结果**：将超出保护尾部的长工具结果（>200 字符）替换为占位文本，低成本大幅降 token。
2. **确定边界**：
   - 保留前 `protect_first_n=3` 条（system + 首次交互）。
   - 从末尾向前按 token 预算累计尾部，预算 = `threshold_tokens * target_ratio`；若不够 `protect_last_n` 条，则强制保留 `protect_last_n`。
   - 边界对齐到完整 tool_call/tool_result 组。
3. **结构化摘要**：中间轮次用辅助 LLM 生成结构化摘要：
   - 目标 / 约束与偏好 / 进度（已完成/进行中/阻塞项） / 关键决策 / 相关文件 / 下一步 / 关键上下文。
   - 摘要预算动态：压缩内容 token × 0.20，最小 2000，最大 `min(context_window × 0.05, 12000)`。
   - 再次压缩时把**上一次摘要传入并要求更新**，避免信息丢失。
4. **组装与清理**：
   - 头部（首次压缩时在 system prompt 后追加说明）。
   - 摘要消息（注意避免连续同角色）。
   - 尾部消息（保持不变）。
   - `_sanitize_tool_pairs()`：删除 dangling tool_call / tool_result。

### 2.4 与提示词缓存的兼容

- 系统提示作为稳定缓存断点，不要在中途修改。
- 压缩会失效压缩区的缓存，但 system prompt 缓存保留。
- 不要在中间插入/删除消息，只替换/删除连续块。

---

## 三、重新设计目标

1. **预算必须与当前模型最大上下文窗口绑定**，不再使用固定 3000。
2. **默认采用比例阈值**（默认 50%），同时允许高级用户覆盖为绝对值或关闭压缩。
3. **引入结构化 LLM 摘要**，替代当前的简单截断 + 拼接。
4. **保护工具对完整性**，避免拆散 `assistant(tool_calls)` 与 `tool(tool_call_id)`。
5. **预留输出 token**，确保压缩后仍有足够空间给 `ORCHESTRATOR_MAX_TOKENS`。
6. **修复配置生效路径**：统一 JSON key、DTO 字段、`PreferencesStorage` key。
7. **设置页改为显示“上下文使用率”和阈值比例**，让用户直观理解。
8. **保持可测试性**：新增纯 Kotlin 单元测试覆盖预算计算、边界对齐、摘要消息组装。

---

## 四、详细设计方案

### 4.1 数据模型与配置层

#### 4.1.1 新增/修改 DTO

在 `AgentConfigLoader.kt` 中替换 `ContextBudgetConfig`：

```kotlin
data class ContextBudgetConfig(
    /** 上下文压缩开关 */
    val compressionEnabled: Boolean = true,
    /**
     * 压缩阈值：占模型最大上下文窗口的比例。
     * 例如 0.5 表示在 prompt token 达到窗口 50% 时触发。
     */
    val compressionThresholdRatio: Double = 0.50,
    /**
     * 压缩后尾部保留预算：占阈值 token 的比例。
     * 例如 0.2 表示在 threshold_tokens 中保留 20% 给最近消息。
     */
    val compressionTargetRatio: Double = 0.20,
    /** 最小保留的最近消息条数（工具对按 assistant+tool 算 1 条时建议按轮数理解） */
    val protectLastN: Int = 20,
    /** 始终保留的前 N 条消息（system + 首次交互） */
    val protectFirstN: Int = 3,
    /** 输出 token 预留，防止压完后无法输出 */
    val outputReserveTokens: Int = 8_000,
    /** 系统提示 token 预留（实际 system prompt 会单独估算） */
    val systemPromptReserveTokens: Int = 2_000,
    /** 用于结构化摘要的模型配置；null 表示使用当前主模型 */
    val summaryModel: SummaryModelConfig? = null,
    /** 旧 observation 截断配置 */
    val observation: ObservationConfig = ObservationConfig()
)

data class SummaryModelConfig(
    val provider: String,
    val modelId: String,
    val apiKey: String? = null,
    val baseUrl: String? = null
)
```

#### 4.1.2 修复 JSON 配置

`assets/config/agent_config.json` 改为：

```json
{
  "react": { ... },
  "tool": { ... },
  "reflector": { ... },
  "contextBudget": {
    "compressionEnabled": true,
    "compressionThresholdRatio": 0.50,
    "compressionTargetRatio": 0.20,
    "protectLastN": 20,
    "protectFirstN": 3,
    "outputReserveTokens": 8000,
    "systemPromptReserveTokens": 2000,
    "summaryModel": null,
    "observation": {
      "defaultMaxChars": 6000,
      "heavyMaxChars": 2000,
      "headRatio": 0.66
    }
  },
  "fileRead": { ... }
}
```

> 同步修改 `Defaults.contextBudget`，保持代码兜底与 JSON 一致。

#### 4.1.3 PreferencesStorage 新增 key

在 `PreferencesStorage` 增加：

```kotlin
private const val KEY_CONTEXT_COMPRESSION_ENABLED = "context_compression_enabled"
private const val KEY_CONTEXT_COMPRESSION_THRESHOLD_RATIO = "context_compression_threshold_ratio"
private const val KEY_CONTEXT_COMPRESSION_TARGET_RATIO = "context_compression_target_ratio"
private const val KEY_CONTEXT_COMPRESSION_PROTECT_LAST_N = "context_compression_protect_last_n"

var contextCompressionEnabled: Boolean
    get() = prefs.getBoolean(KEY_CONTEXT_COMPRESSION_ENABLED, true)
    set(value) = prefs.edit().putBoolean(KEY_CONTEXT_COMPRESSION_ENABLED, value).apply()

var contextCompressionThresholdRatio: Float
    get() = prefs.getFloat(KEY_CONTEXT_COMPRESSION_THRESHOLD_RATIO, 0.50f)
    set(value) = prefs.edit().putFloat(KEY_CONTEXT_COMPRESSION_THRESHOLD_RATIO, value).apply()

var contextCompressionTargetRatio: Float
    get() = prefs.getFloat(KEY_CONTEXT_COMPRESSION_TARGET_RATIO, 0.20f)
    set(value) = prefs.edit().putFloat(KEY_CONTEXT_COMPRESSION_TARGET_RATIO, value).apply()

var contextCompressionProtectLastN: Int
    get() = prefs.getInt(KEY_CONTEXT_COMPRESSION_PROTECT_LAST_N, 20)
    set(value) = prefs.edit().putInt(KEY_CONTEXT_COMPRESSION_PROTECT_LAST_N, value).apply()
```

#### 4.1.4 AgentConfigLoader 增加 effective 方法

```kotlin
fun effectiveCompressionEnabled(preferencesStorage: PreferencesStorage): Boolean =
    preferencesStorage.contextCompressionEnabled

fun effectiveCompressionThresholdRatio(preferencesStorage: PreferencesStorage): Double =
    preferencesStorage.contextCompressionThresholdRatio.toDouble()
        .takeIf { it in 0.05..0.95 } ?: snapshot.contextBudget.compressionThresholdRatio

fun effectiveCompressionTargetRatio(preferencesStorage: PreferencesStorage): Double = ...
fun effectiveProtectLastN(preferencesStorage: PreferencesStorage): Int = ...
```

---

### 4.2 上下文窗口预算计算

新增一个纯工具类 `ContextBudgetCalculator`（建议放在 `core/llm` 或 `core/agent/context`）：

```kotlin
object ContextBudgetCalculator {
    /**
     * 计算当前应使用的压缩阈值（token 数）。
     *
     * @param contextWindow 模型最大上下文窗口
     * @param thresholdRatio 阈值比例
     * @param outputReserve 输出预留
     * @param systemPromptReserve 系统提示预留
     * @return 触发压缩的 prompt token 上限
     */
    fun thresholdTokens(
        contextWindow: Int,
        thresholdRatio: Double,
        outputReserve: Int,
        systemPromptReserve: Int
    ): Int {
        val usable = maxOf(0, contextWindow - outputReserve - systemPromptReserve)
        return (usable * thresholdRatio.coerceIn(0.0, 1.0)).toInt()
    }

    /** 压缩后尾部保留预算 */
    fun tailBudgetTokens(thresholdTokens: Int, targetRatio: Double): Int =
        (thresholdTokens * targetRatio.coerceIn(0.1, 0.8)).toInt()

    /** 摘要最大 token */
    fun summaryBudgetTokens(contextWindow: Int, contentTokens: Int): Int {
        val maxByWindow = (contextWindow * 0.05).toInt()
        return contentTokens.coerceAtLeast(2_000)
            .coerceAtMost(minOf(maxByWindow, 12_000))
    }
}
```

> 设计理由：
> - 阈值基于 **可用上下文**（窗口 - 输出预留 - 系统预留），而非直接乘以窗口。这样压缩触发时已经扣除了输出空间。
> - `thresholdTokens` 是触发线；达到该线后，压缩目标是把 prompt 降到 `tailBudgetTokens` 以下。

---

### 4.3 ContextCompressor 重新设计

#### 4.3.1 输入输出

保留 `CompressedContext` 语义，但扩展字段：

```kotlin
data class CompressedContext(
    /** 结构化摘要文本（可能为空） */
    val summary: String?,
    /** 压缩后的中间记录（已 condense） */
    val condensedRecords: List<ToolCallRecord>,
    /** 最近保留的完整记录 */
    val recentRecords: List<ToolCallRecord>,
    /** 首次压缩时附加在系统提示后的说明 */
    val compactionNotice: String? = null,
    /** 是否实际发生了 LLM 摘要 */
    val didSummarize: Boolean = false,
    /** 删除/替换的 tool_call_id 集合，供上层清理 dangling 消息 */
    val removedToolCallIds: Set<String> = emptySet()
)
```

#### 4.3.2 接口变化

```kotlin
class ContextCompressor @Inject constructor(
    private val llmCaller: LLMCaller
) {
    /**
     * 按 token 预算压缩工具调用记录。
     *
     * @param records 完整工具调用历史
     * @param contextWindow 当前模型最大上下文窗口
     * @param thresholdTokens 触发压缩的 prompt token 上限
     * @param tailBudgetTokens 压缩后尾部应保留的 token 预算
     * @param protectLastN 最小保留最近消息数
     * @param protectFirstN 始终保留前 N 条（system + 首次交互由 ReactRunner 控制，这里作用于 records）
     * @param previousSummary 上一次摘要，供迭代更新
     */
    suspend fun compress(
        records: List<ToolCallRecord>,
        contextWindow: Int,
        thresholdTokens: Int,
        tailBudgetTokens: Int,
        protectLastN: Int,
        protectFirstN: Int = 3,
        previousSummary: String? = null
    ): CompressedContext
}
```

> 删除旧的 `compress()` 和 `compressByToken()` 固定预算接口；目前 `compressByToken()` 只在 `ReactRunner` 中调用，改动面可控。

#### 4.3.3 四阶段算法伪代码

```kotlin
suspend fun compress(...): CompressedContext {
    if (records.size <= protectFirstN) {
        return CompressedContext(null, emptyList(), records)
    }

    // 阶段 1：清除旧工具结果（placeholder）
    val clearedRecords = records.mapIndexed { idx, record ->
        val isProtected = idx >= records.size - protectLastN || idx < protectFirstN
        if (!isProtected && record.observation.length > 200) {
            record.copy(observation = "[旧工具输出已清除以节省上下文空间]")
        } else record
    }

    // 阶段 2：确定边界
    val tailRecords = takeTailByTokens(clearedRecords, tailBudgetTokens, protectLastN)
    val tailCount = tailRecords.size
    val headRecords = clearedRecords.take(protectFirstN)
    val middleRecords = clearedRecords.drop(protectFirstN).dropLast(tailCount)

    if (middleRecords.isEmpty()) {
        return CompressedContext(null, emptyList(), tailRecords)
    }

    // 阶段 3：结构化摘要（仅当中间轮次较多或 token 仍超限时）
    val summary = if (shouldSummarize(middleRecords, thresholdTokens)) {
        generateStructuredSummary(middleRecords, contextWindow, previousSummary)
    } else {
        buildCompactSummary(middleRecords) // 低成本兜底
    }

    // 阶段 4：组装
    return CompressedContext(
        summary = summary,
        condensedRecords = emptyList(), // 中间已摘要，不再保留中间记录
        recentRecords = tailRecords,
        compactionNotice = if (previousSummary == null) COMPACTION_NOTICE else null,
        didSummarize = summary != null
    )
}
```

> 注意：
> - `tailRecords` 按 token 预算从后往前累计，**对齐到完整工具对**。
> - 若中间轮次较少，可用低成本 `buildCompactSummary` 避免 LLM 调用。
> - 摘要结果本身也是一条 `assistant` 或 `system` 消息，需避免与相邻消息出现连续同角色。

#### 4.3.4 边界对齐 `_alignBoundaryBackward`

```kotlin
private fun alignBoundaryBackward(records: List<ToolCallRecord>, desiredTailCount: Int): Int {
    // ToolCallRecord 是单个工具调用粒度；需要确保尾部开始处不落在一次 assistant 多 tool_call 的中间。
    // 简化策略：如果 desiredTailCount 所在记录与前一条同属一次 LLM 响应（seq 相同或 toolCallId 连续），
    // 则向前扩展到该 assistant 消息的第一条 tool。
    // 若记录本身不携带分组信息，可给 ToolCallRecord 增加 `roundIndex` 字段。
    TODO("按实际 ToolCallRecord 结构实现")
}
```

> **建议前置改动**：给 `ToolCallRecord` 增加 `roundIndex: Int`（表示第几轮 assistant→tool），这样对齐逻辑简单可靠。

#### 4.3.5 结构化摘要提示词（中文）

```text
你是一名上下文压缩助手。请根据下面的历史工具调用记录生成一份结构化摘要。
这份摘要将替代原始记录放入后续对话，因此必须保留关键信息、约束和进度。

要求：
1. 不要编造未出现的内容。
2. 保留具体文件路径、命令、错误信息、关键决策。
3. 如果提供了“ previous_summary”，请基于它进行更新，而不是重新从头总结。

输出格式（严格按以下标题）：
## 目标
## 约束与偏好
## 进度
### 已完成
### 进行中
### 阻塞项
## 关键决策
## 相关文件
## 下一步
## 关键上下文

Previous Summary（若有）：
{previousSummary}

历史记录：
{middleRecords}
```

> 摘要调用使用 `LLMCaller.call()`，max_tokens 由 `ContextBudgetCalculator.summaryBudgetTokens` 计算。

---

### 4.4 ReactRunner 集成

#### 4.4.1 获取当前模型窗口

```kotlin
private fun currentContextWindow(): Int {
    val modelId = preferencesStorage.currentModelId ?: ""
    val provider = preferencesStorage.currentProvider
    return ModelContextWindowMap.getContextWindow(modelId, provider)
}
```

#### 4.4.2 修改 `maybeCompressMessages`

```kotlin
private suspend fun maybeCompressMessages(state: ReactLoopState, config: AgentConfig) {
    if (!agentConfigLoader.effectiveCompressionEnabled(preferencesStorage)) return
    if (state.messages.size <= 2) return

    val contextWindow = currentContextWindow()
    val thresholdRatio = agentConfigLoader.effectiveCompressionThresholdRatio(preferencesStorage)
    val targetRatio = agentConfigLoader.effectiveCompressionTargetRatio(preferencesStorage)
    val protectLastN = agentConfigLoader.effectiveProtectLastN(preferencesStorage)

    val thresholdTokens = ContextBudgetCalculator.thresholdTokens(
        contextWindow = contextWindow,
        thresholdRatio = thresholdRatio,
        outputReserve = LLMCaller.ORCHESTRATOR_MAX_TOKENS,
        systemPromptReserve = ContextWindowGuard.SYSTEM_PROMPT_RESERVE_TOKENS
    )

    val currentTokens = estimateMessagesTokens(state.messages)
    if (currentTokens <= thresholdTokens) return

    val tailBudgetTokens = ContextBudgetCalculator.tailBudgetTokens(thresholdTokens, targetRatio)

    Log.i(FLOW_TAG, "context.budget_exceeded tokens=$currentTokens threshold=$thresholdTokens window=$contextWindow")

    val compressed = contextCompressor.compress(
        records = state.toolCallHistory,
        contextWindow = contextWindow,
        thresholdTokens = thresholdTokens,
        tailBudgetTokens = tailBudgetTokens,
        protectLastN = protectLastN,
        protectFirstN = 3,
        previousSummary = state.lastContextSummary
    )
    state.lastContextSummary = compressed.summary

    // 用压缩结果重建 messages：
    // 1. 保留 system + 首次 user（前 2 条）
    // 2. 插入 compactionNotice（首次压缩）
    // 3. 插入摘要消息（角色选 system 或 assistant，避免连续同角色）
    // 4. 追加 tailRecords 对应的 tool 消息（按 toolCallId 替换 observation）
    // 5. 删除 dangling tool_call/tool_result
    rebuildMessages(state, compressed)

    val remainingTokens = estimateMessagesTokens(state.messages)
    Log.i(FLOW_TAG, "context.compressed tokens=$remainingTokens threshold=$thresholdTokens")
}
```

#### 4.4.3 新增 `rebuildMessages`

```kotlin
private fun rebuildMessages(state: ReactLoopState, compressed: CompressedContext) {
    val systemIndex = state.messages.indexOfFirst { it.role == "system" }
    val firstUserIndex = state.messages.indexOfFirst { it.role == "user" }

    // 1. 头部保留
    val head = mutableListOf<APIMessage>()
    if (systemIndex >= 0) head += state.messages[systemIndex]
    if (firstUserIndex >= 0) head += state.messages[firstUserIndex]

    // 2. 首次压缩通知（只加一次）
    compressed.compactionNotice?.let {
        head += APIMessage(role = "system", content = it)
    }

    // 3. 摘要消息（避免连续同角色）
    compressed.summary?.let { summaryText ->
        val lastHeadRole = head.lastOrNull()?.role
        val role = if (lastHeadRole == "system") "assistant" else "system"
        head += APIMessage(role = role, content = "【历史摘要】\n$summaryText")
    }

    // 4. 尾部消息：只保留与 compressed.recentRecords 对应的 tool 结果和生成它们的 assistant(tool_calls)
    val keepToolCallIds = compressed.recentRecords.map { it.toolCallId }.toSet()
    val tailMessages = state.messages.filter { msg ->
        when (msg.role) {
            "tool" -> msg.toolCallId in keepToolCallIds
            "assistant" -> msg.toolCalls?.any { it.id in keepToolCallIds } == true
            else -> false
        }
    }

    // 5. 用压缩后的 observation 替换 tail 中 tool 消息内容
    val observationById = compressed.recentRecords.associateBy({ it.toolCallId }, { it.observation })
    val replacedTail = tailMessages.map { msg ->
        if (msg.role == "tool" && msg.toolCallId in observationById) {
            msg.copy(content = observationById[msg.toolCallId]!!)
        } else msg
    }

    // 6. 清理 dangling tool pairs：
    //    - 若 assistant 的 toolCalls 中某 id 没有对应 tool 消息，则注入占位 tool 结果
    //    - 若 tool 消息的 toolCallId 没有对应 assistant toolCalls，则删除该 tool 消息
    val sanitizedTail = sanitizeToolPairs(replacedTail)

    state.messages.clear()
    state.messages.addAll(head)
    state.messages.addAll(sanitizedTail)
}
```

#### 4.4.4 给 `ReactLoopState` 增加摘要状态

```kotlin
class ReactLoopState {
    ...
    /** 上次上下文压缩产生的结构化摘要，用于迭代更新 */
    var lastContextSummary: String? = null
}
```

---

### 4.5 设置页重新设计

#### 4.5.1 移除“上下文 token 预算”绝对值设置

当前 `AgentBehaviorHelper` 中的 `btnContextTokenBudget` 展示 3000 tokens，改为：

- **新增 `ContextWindowUsageHelper`**（或合并到现有 helper）：
  - 显示当前模型及窗口大小。
  - 显示当前 prompt token / threshold / 使用率进度条。
  - 提供“压缩阈值比例”滑块（10% ~ 90%，默认 50%）。
  - 提供“压缩后保留比例”滑块（10% ~ 80%，默认 20%）。
  - 提供“最小保留最近消息数”输入（默认 20）。
  - 提供“启用上下文压缩”开关。

#### 4.5.2 AgentBehaviorHelper 改动

```kotlin
behaviorBinding.textContextTokenBudget.text =
    "阈值 ${(prefs.contextCompressionThresholdRatio * 100).toInt()}%，保留 ${(prefs.contextCompressionTargetRatio * 100).toInt()}%"

behaviorBinding.btnContextTokenBudget.setOnClickListener {
    showCompressionSettingsDialog()
}
```

#### 4.5.3 新增 Dialog

使用 `ModernDialogHelper` 实现一个自定义布局 Dialog：

- `SeekBar` for threshold ratio (0.10 ~ 0.90)
- `SeekBar` for target ratio (0.10 ~ 0.80)
- `EditText` for protectLastN (1 ~ 100)
- `Switch` for enabled

保存时写入 `PreferencesStorage` 对应 key，立即生效（无需重启）。

---

### 4.6 安全网/网关层（可选第二阶段）

Hermes 有双层压缩：Agent 层 50% + Gateway 层 85%。当前 App 只有 Agent 层。建议在 `LLMCaller.doCallWithMessages` 的 `ContextLengthExceededException` 重试前增加一层粗粒度清理：

```kotlin
// 在 catch ContextLengthExceededException 时
val contextWindow = ModelContextWindowMap.getContextWindow(...)
val currentTokens = estimateMessagesTokens(currentMessages)
if (currentTokens > contextWindow * 0.85) {
    // 比现有“drop 25%”更激进：保留 system + 最近 3 对 + 删除所有中间 tool 结果
    currentMessages = aggressiveTrim(currentMessages)
}
```

> 该层作为 **第二阶段** 实现，第一阶段先完成 Agent 层改造。

---

### 4.7 测试策略

新增 `ContextCompressorTest` / `ContextBudgetCalculatorTest`：

1. `thresholdTokens` 计算：8K 窗口 → 阈值约为 `(8192 - 8000 - 2000) * 0.5` 边界处理；200K 窗口 → 阈值合理。
2. `tailBudgetTokens` 计算：阈值 10K × 0.2 = 2K。
3. 边界对齐：模拟多 tool_call 同轮场景，确保尾部不拆分轮次。
4. `sanitizeToolPairs`：dangling tool_call / tool_result 清理。
5. `rebuildMessages`：system + user + summary + tail 顺序正确，无连续同角色。
6. 结构化摘要 prompt 包含 `previousSummary` 时，输出包含更新指令。

---

## 五、改动清单（按优先级）

### P0：核心预算绑定
1. 新增 `ContextBudgetCalculator`。
2. 修改 `AgentConfigLoader.ContextBudgetConfig`，新增压缩配置字段。
3. 修复 `assets/config/agent_config.json` 的 `contextBudget` key。
4. `PreferencesStorage` 新增 4 个压缩相关 key 和 effective 方法。
5. 修改 `ReactRunner.maybeCompressMessages`，使用 `ModelContextWindowMap` + `ContextBudgetCalculator`。

### P1：压缩质量
6. 重写 `ContextCompressor`，实现四阶段算法和结构化摘要。
7. 给 `ToolCallRecord` 增加 `roundIndex` 字段，用于边界对齐。
8. 修改 `ReactLoopState` 保存 `lastContextSummary`。
9. 实现 `rebuildMessages` 和 `sanitizeToolPairs`。

### P2：UI 与配置
10. 改造 `AgentBehaviorHelper` 的上下文压缩设置项。
11. 新增压缩设置 Dialog。
12. 更新设置页文案和提示。

### P3：安全网与测试
13. （可选第二阶段）在 `LLMCaller` 增加 85% 阈值的安全网裁剪。
14. 新增单元测试覆盖预算计算、边界对齐、消息重建。

---

## 六、风险与回退

| 风险 | 缓解 |
|------|------|
| 结构化摘要引入额外 LLM 调用，增加延迟/成本 | 提供 `compressionEnabled` 开关；中间轮次少时用低成本兜底；可配置 `summaryModel` 使用便宜模型 |
| 摘要质量差导致丢失关键上下文 | 保留最近 N 条完整记录；提示词强制保留文件路径/错误/决策；迭代更新减少丢失 |
| 新配置字段与旧 JSON 不兼容 | `AgentConfigLoader` 已使用默认值兜底，缺失字段不崩溃 |
| 边界对齐实现复杂 | 先增加 `roundIndex` 字段；如不可行，初期可按 assistant 消息分组对齐 |
| 模型窗口未知时（`ModelContextWindowMap` 返回 8192） | 使用保守全局兜底 8192，仍优于固定 3000 |

---

## 七、验收标准

1. 删除 `ContextCompressor` 中的 `DEFAULT_TOKEN_BUDGET = 3000` 和所有对固定 3000 的依赖。
2. 运行期压缩阈值能随当前模型切换而变化（如 8K/128K/200K 模型显示不同阈值）。
3. `agent_config.json` 中修改 `compressionThresholdRatio` 后生效。
4. 设置页修改压缩比例后立即生效（无需重启）。
5. 压缩后消息列表无 dangling tool_call/tool_result。
6. 压缩触发后日志打印 `context.budget_exceeded tokens=X threshold=Y window=Z` 且 `threshold` 与模型窗口成正比。
7. 新增单元测试覆盖预算计算和边界对齐。
