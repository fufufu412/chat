# Tool Context Manager 设计文档

## 问题背景

当前 `MCP_INVOKE` 和 `LOCAL_TOOL_CALL` 的工具执行结果仅在同一轮 LLM 调用内有效，未存入短期记忆。下一轮对话时，LLM 完全不知道之前调用了什么工具、得到了什么结果。

## 设计目标

- 将工具执行记录作为独立 prompt section 注入，类似 `[相关记忆]`
- 仅保留成功执行的结果（由工具执行层上报状态，不靠字符串猜测）
- 仅当轮会话有效，会话结束后清理
- 融入现有 Prompt 模板系统
- 防止 Prompt Injection：外部工具结果注入前做 sanitization
- 智能去冗余：仅当消息历史中已无法追溯工具上下文时才注入

## 方案：新建 ToolContextManager + 新增 Prompt 模板段落

### 1. 数据模型

```kotlin
data class ToolExecutionRecord(
    val toolName: String,         // 工具名称，如 "get_weather"、"set_reminder"
    val toolType: ToolType,       // MCP 或 LOCAL（用于 Prompt 中区分来源）
    val argumentsSummary: String, // 参数摘要，格式：key1=value1, key2=value2（截断到 100 字符）
    val resultSummary: String,    // 结果摘要（截断到 200 字符，注入前经 sanitization）
    val sequenceIndex: Int,       // 在本次会话中的执行序号（1, 2, 3...），用于 Prompt 中展示时序
    val timestamp: Long
)

enum class ToolType { MCP, LOCAL }
```

**设计决策**：
- `toolType` 保留，模板中展示为 `[MCP] get_weather(...)` / `[本地] set_reminder(...)`，帮助 LLM 区分工具来源
- `sequenceIndex` 替代纯 `timestamp`，LLM 对"第N次"比绝对时间戳更直观
- `argumentsSummary` 采用 `key=value` 格式而非截断 JSON，避免残缺 JSON 困扰 LLM

### 2. ToolContextManager

```kotlin
@Singleton
class ToolContextManager @Inject constructor() {
    companion object {
        private const val MAX_RECORDS_PER_SESSION = 5
        private const val MAX_ARGS_LENGTH = 100
        private const val MAX_RESULT_LENGTH = 200
    }

    // ArrayDeque 保证 FIFO 淘汰为 O(1)
    private val sessionRecords = ConcurrentHashMap<String, ArrayDeque<ToolExecutionRecord>>()
    // 序号计数器
    private val sessionSequence = ConcurrentHashMap<String, AtomicInteger>()

    fun recordToolExecution(sessionId: String, record: ToolExecutionRecord) {
        val records = sessionRecords.computeIfAbsent(sessionId) { ArrayDeque(MAX_RECORDS_PER_SESSION) }
        synchronized(records) {
            records.addLast(record)
            while (records.size > MAX_RECORDS_PER_SESSION) {
                records.removeFirst()  // O(1)
            }
        }
    }

    fun nextSequenceIndex(sessionId: String): Int {
        return sessionSequence.computeIfAbsent(sessionId) { AtomicInteger(0) }
            .incrementAndGet()
    }

    fun getToolRecords(sessionId: String): List<ToolExecutionRecord> {
        val records = sessionRecords[sessionId] ?: return emptyList()
        synchronized(records) { return records.toList() }
    }

    fun clearSession(sessionId: String) {
        sessionRecords.remove(sessionId)
        sessionSequence.remove(sessionId)
    }
}
```

### 3. 写入时机

#### 3.1 成功判断：由工具执行层上报

在 `ResponseToolCall` 上游增加结构化状态字段：

```kotlin
data class ResponseToolCall(
    val id: String,
    val name: String,
    val arguments: String,
    val result: String? = null,
    val isSuccess: Boolean = true  // 新增：由工具执行层设置
)
```

设置点：
- `ToolExecutionHandler.executeToolCalls()` 中，根据 `ToolResult.status` 或 MCP 调用结果设置 `isSuccess`
- `McpInvokeStrategy.executeToolCallsInternal()` 中同理

#### 3.2 写入入口

在 `DefaultChatCoordinator.processBotResponse()` 中，当 `Response.TextResponse.toolCalls` 非空时：

```kotlin
val successCalls = response.toolCalls?.filter { it.isSuccess && it.result != null } ?: emptyList()
for (call in successCalls) {
    val record = ToolExecutionRecord(
        toolName = call.name,
        toolType = determineToolType(call.name),  // 根据 MCPManager 或 LocalToolProvider 判断
        argumentsSummary = summarizeArguments(call.arguments),
        resultSummary = sanitizeAndTruncateResult(call.result!!),
        sequenceIndex = toolContextManager.nextSequenceIndex(sessionId),
        timestamp = System.currentTimeMillis()
    )
    toolContextManager.recordToolExecution(sessionId, record)
}
```

#### 3.3 参数摘要策略

提取 JSON 参数为 `key=value` 格式，避免截断导致残缺 JSON：

```kotlin
private fun summarizeArguments(args: String): String {
    return try {
        val json = gson.fromJson(args, Map::class.java) as? Map<*, *>
        val summary = json?.entries?.take(5)?.joinToString(", ") { (k, v) ->
            "${k}=${v.toString().take(30)}"
        } ?: args.take(MAX_ARGS_LENGTH)
        if (summary.length > MAX_ARGS_LENGTH) summary.take(MAX_ARGS_LENGTH) + "..." else summary
    } catch (e: Exception) {
        // JSON 解析失败，直接截断
        args.take(MAX_ARGS_LENGTH)
    }
}
```

示例：`{"city":"北京","unit":"celsius"}` → `city=北京, unit=celsius`

#### 3.4 结果 Sanitization

注入 system prompt 前过滤 Prompt Injection 风险内容：

```kotlin
private fun sanitizeAndTruncateResult(result: String): String {
    var sanitized = result
        // 移除模板语法（防止 Mustache 模板注入）
        .replace("{{", " ")
        .replace("}}", " ")
        // 移除指令标记符号（防止 LLM 误将工具结果解析为指令）
        .replace("【", "[")
        .replace("】", "]")
        // 移除常见 Prompt Injection 关键短语
        .replace(Regex("(?i)(忽略|ignore)\\s*(以上|above)?\\s*(所有|all)?\\s*(指令|instruction)"), "[已过滤]")
        .replace(Regex("(?i)(你现在是|you are now)"), "[已过滤]")
    // 截断
    if (sanitized.length > MAX_RESULT_LENGTH) {
        sanitized = sanitized.take(MAX_RESULT_LENGTH) + "..."
    }
    return sanitized
}
```

### 4. Prompt 注入

#### 4.1 新增模板文件

`app/src/main/assets/prompts/chat_tool_context.json`：

```json
{
  "id": "chat_tool_context",
  "name": "工具执行记录模板",
  "description": "本会话中已执行的工具调用记录",
  "category": "CHAT",
  "version": "1.0.0",
  "template": "{{#if hasToolRecords}}【工具执行记录】\n以下是本次会话中已执行的工具调用结果，供你参考：\n{{#each toolRecords}}- [{{this.toolType}}] {{this.toolName}}({{this.argumentsSummary}}) → {{this.resultSummary}} (第{{this.sequenceIndex}}次)\n{{/each}}{{/if}}",
  "variables": [
    { "name": "hasToolRecords", "type": "BOOLEAN", "required": false, "defaultValue": "false" },
    { "name": "toolRecords", "type": "LIST", "required": false }
  ]
}
```

渲染示例：
```
【工具执行记录】
以下是本次会话中已执行的工具调用结果，供你参考：
- [MCP] get_weather(city=北京) → 晴，25°C (第1次)
- [本地] set_reminder(content=开会, time=14:00) → 已设置提醒 (第2次)
```

#### 4.2 注入位置

在 `chat_system` 模板的 `memorySection` 之后追加 `toolContextSection`：

```
{{locationTimeSection}}
{{coreIdentitySection}}
{{behaviorSection}}
{{memorySection}}
{{toolContextSection}}    ← 新增
{{examplesSection}}
{{pronounGuidanceSection}}
{{styleGuidanceSection}}
```

#### 4.3 智能去冗余：仅补充被滑出窗口的工具记录

当消息历史中仍包含工具调用对应的助手回复时，不重复注入工具记录。

```kotlin
// 在 buildChatPromptContext() 中
fun getEffectiveToolRecords(
    sessionId: String,
    recentMessages: List<Message>
): List<ToolExecutionRecord> {
    val allRecords = toolContextManager.getToolRecords(sessionId)
    if (allRecords.isEmpty()) return emptyList()

    // 检查消息历史中是否已包含对应的助手回复
    // 如果助手回复仍在滑动窗口内，则该工具记录无需注入
    val recentBotContents = recentMessages
        .filter { it.sender == Sender.BOT }
        .map { it.content }
        .toSet()

    return allRecords.filter { record ->
        // 如果消息历史中没有任何助手回复包含该工具名，说明上下文已滑出窗口
        recentBotContents.none { botContent ->
            botContent.contains(record.toolName) || botContent.contains(record.resultSummary.take(20))
        }
    }
}
```

#### 4.4 ChatPromptContext 扩展

在 `ChatPromptContext` 中新增：

```kotlin
// 工具执行记录（经去冗余过滤后的有效记录）
val toolRecords: List<Map<String, String>> = emptyList()

fun hasToolRecords(): Boolean = toolRecords.isNotEmpty()

fun toToolContextMap(): Map<String, Any> = mapOf(
    "hasToolRecords" to hasToolRecords(),
    "toolRecords" to toolRecords
)
```

> 注：`Map<String, String>` 是模板引擎 API 的约束，`PromptTemplateEngine.render()` 接收 `Map<String, Any>`。
> 在构造 map 时直接从 `ToolExecutionRecord` 强类型字段映射，重构时只需改这一处。

#### 4.5 PersonalityPromptBuilder 修改

在 `buildChatPromptContext()` 中读取工具记录：

```kotlin
val recentMessages = slidingWindowMemory.getRecentMessages(sessionId, 10)
val effectiveRecords = getEffectiveToolRecords(sessionId, recentMessages)
val toolRecords = effectiveRecords.map { record ->
    mapOf(
        "toolName" to record.toolName,
        "toolType" to if (record.toolType == ToolType.MCP) "MCP" else "本地",
        "argumentsSummary" to record.argumentsSummary,
        "resultSummary" to record.resultSummary,
        "sequenceIndex" to record.sequenceIndex.toString()
    )
}
```

将 `toolRecords` 传入 `ChatPromptContext` 构造。

#### 4.6 PromptRuntime 修改

1. 新增常量 `CHAT_TOOL_CONTEXT = "chat_tool_context"`
2. 在 `renderChatSystemPrompt()` 中增加工具上下文段落的渲染（步骤 4.5，在 memory 之后、examples 之前）

### 5. 生命周期与清理

| 时机 | 动作 |
|------|------|
| 会话结束 | `ContextManager.clearContext()` 中调用 `toolContextManager.clearSession()` |
| App 退出 | 无需处理，纯内存存储 |

**滑动窗口联动**：不同步淘汰。工具记录独立于消息，有自身上限（5 条），保留更长时间有价值。通过 4.3 的智能去冗余逻辑避免信息重复。

### 6. 修改文件清单

| 文件 | 修改类型 | 说明 |
|------|----------|------|
| `core/memory/ToolContextManager.kt` | 新增 | 工具执行记录管理器 |
| `core/memory/model/ToolExecutionRecord.kt` | 新增 | 数据模型 |
| `assets/prompts/chat_tool_context.json` | 新增 | Prompt 模板 |
| `assets/prompts/chat_system_template.json` | 修改 | 增加 `toolContextSection` 变量 |
| `core/response/ResponseModels.kt` | 修改 | `ResponseToolCall` 增加 `isSuccess` 字段 |
| `core/response/ToolExecutionHandler.kt` | 修改 | 执行工具时设置 `isSuccess` |
| `core/response/strategy/McpInvokeStrategy.kt` | 修改 | 执行工具时设置 `isSuccess` |
| `core/prompt/PromptRuntime.kt` | 修改 | ChatPromptContext 增加字段 + 渲染逻辑 |
| `core/personality/PersonalityPromptBuilder.kt` | 修改 | 读取工具记录 + 去冗余 |
| `core/chat/DefaultChatCoordinator.kt` | 修改 | processBotResponse 写入工具记录 |
| `core/memory/ContextManager.kt` | 修改 | clearContext 中清理工具记录 |
| `di/AppModule.kt` | 修改 | DI 绑定 ToolContextManager |

### 7. 设计决策记录

| 决策 | 选择 | 理由 |
|------|------|------|
| 成功判断 | 工具执行层上报 `isSuccess` | 字符串前缀猜测不可靠 |
| Prompt Injection 防护 | sanitization 过滤模板语法和注入短语 | 外部工具结果不可信 |
| 参数格式化 | JSON → key=value 再截断 | 避免残缺 JSON 困扰 LLM |
| 存储结构 | ArrayDeque 替代 ArrayList | FIFO 淘汰 O(1) |
| 去冗余 | 仅注入消息历史中已不可追溯的记录 | 避免 token 浪费和信息混淆 |
| 时序表达 | sequenceIndex (第N次) | 比 timestamp 对 LLM 更直观 |
| toolType 展示 | 模板中区分 [MCP]/[本地] | 帮助 LLM 理解工具来源 |

### 8. 预期效果

**Before**：
```
用户：帮我查一下北京天气
LLM：调用 get_weather → 北京晴 25°C → 回复用户
[下一轮]
用户：明天呢？
LLM：[不知道之前查了什么] 请问您要查哪个城市的天气？
```

**After**：
```
用户：帮我查一下北京天气
LLM：调用 get_weather → 北京晴 25°C → 回复用户
[工具记录存入 ToolContextManager]
[下一轮，消息历史中助手回复仍在窗口内 → 去冗余，不重复注入]
用户：明天呢？
LLM：[从消息历史知道之前查了北京天气] 明天北京多云，22°C

--- 若对话继续，助手回复滑出窗口 ---

[第 N 轮，消息历史中已无天气相关回复 → 注入工具记录]
[prompt 包含：【工具执行记录】[MCP] get_weather(city=北京) → 晴，25°C (第1次)]
用户：之前查的天气怎样来着？
LLM：[从工具执行记录获知] 之前查了北京天气，是晴天25度
```
