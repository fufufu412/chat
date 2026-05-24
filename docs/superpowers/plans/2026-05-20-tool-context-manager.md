# Tool Context Manager 实现计划

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** 实现 ToolContextManager，将 MCP_INVOKE 和 LOCAL_TOOL_CALL 的工具执行记录存入会话级内存，并通过 Prompt 模板注入到 LLM 上下文中。

**Architecture:** 新建 `ToolContextManager` 单例管理工具执行记录（ArrayDeque 存储，FIFO 淘汰），在 `ResponseToolCall` 增加 `isSuccess` 字段由工具执行层设置，在 `DefaultChatCoordinator.processBotResponse()` 写入记录，在 `PersonalityPromptBuilder` 读取并去冗余后注入 Prompt。

**Tech Stack:** Kotlin, Hilt DI, Gson, Mustache 模板引擎

---

## 文件结构

| 文件 | 职责 |
|------|------|
| `core/memory/model/ToolExecutionRecord.kt` | 数据模型：工具执行记录 |
| `core/memory/ToolContextManager.kt` | 管理器：记录存储/读取/清理 |
| `core/response/ResponseModels.kt` | 修改：增加 `isSuccess` 字段 |
| `core/response/ToolExecutionHandler.kt` | 修改：设置 `isSuccess` |
| `core/response/strategy/McpInvokeStrategy.kt` | 修改：设置 `isSuccess` |
| `assets/prompts/chat_tool_context.json` | 新增：Prompt 模板 |
| `assets/prompts/chat_system_template.json` | 修改：增加 `toolContextSection` 变量 |
| `core/prompt/PromptRuntime.kt` | 修改：ChatPromptContext 增加字段 + 渲染逻辑 |
| `core/personality/PersonalityPromptBuilder.kt` | 修改：读取工具记录 + 去冗余 |
| `core/chat/DefaultChatCoordinator.kt` | 修改：processBotResponse 写入工具记录 |
| `core/memory/ContextManager.kt` | 修改：clearContext 中清理工具记录 |
| `di/AppModule.kt` | 修改：DI 绑定 ToolContextManager |

---

### Task 1: 创建数据模型 ToolExecutionRecord

**Files:**
- Create: `app/src/main/java/com/example/chat/core/memory/model/ToolExecutionRecord.kt`

- [ ] **Step 1: 创建 ToolExecutionRecord.kt 文件**

```kotlin
package com.example.chat.core.memory.model

/**
 * 工具执行记录
 * 用于存储在会话级内存中，供 LLM 参考
 */
data class ToolExecutionRecord(
    val toolName: String,         // 工具名称，如 "get_weather"、"set_reminder"
    val toolType: ToolType,       // MCP 或 LOCAL（用于 Prompt 中区分来源）
    val argumentsSummary: String,  // 参数摘要，格式：key1=value1, key2=value2（截断到 100 字符）
    val resultSummary: String,     // 结果摘要（截断到 200 字符，注入前经 sanitization）
    val sequenceIndex: Int,       // 在本次会话中的执行序号（1, 2, 3...），用于 Prompt 中展示时序
    val timestamp: Long
)

/**
 * 工具类型
 */
enum class ToolType {
    MCP,    // MCP 远程工具
    LOCAL   // 本地设备工具
}
```

- [ ] **Step 2: 验证文件创建成功**

Run: `ls -la "D:/APP/chat/app/src/main/java/com/example/chat/core/memory/model/"`
Expected: `ToolExecutionRecord.kt` 文件存在

- [ ] **Step 3: 提交**

```bash
cd "D:/APP/chat" && git add app/src/main/java/com/example/chat/core/memory/model/ToolExecutionRecord.kt && git commit -m "$(cat <<'EOF'
feat(tool-context): add ToolExecutionRecord data model

Co-Authored-By: Claude Opus 4.6 <noreply@anthropic.com>
EOF
)"
```

---

### Task 2: 创建 ToolContextManager

**Files:**
- Create: `app/src/main/java/com/example/chat/core/memory/ToolContextManager.kt`

- [ ] **Step 1: 创建 ToolContextManager.kt 文件**

```kotlin
package com.example.chat.core.memory

import com.example.chat.core.memory.model.ToolExecutionRecord
import com.example.chat.core.memory.model.ToolType
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import javax.inject.Inject
import javax.inject.Singleton

/**
 * 工具执行记录管理器
 *
 * 职责：
 * - 按会话存储工具执行记录
 * - 提供 FIFO 淘汰（最多 5 条/会话）
 * - 提供序号生成
 * - 会话结束时清理
 */
@Singleton
class ToolContextManager @Inject constructor() {
    companion object {
        private const val TAG = "ToolContextManager"
        private const val MAX_RECORDS_PER_SESSION = 5
        const val MAX_ARGS_LENGTH = 100
        const val MAX_RESULT_LENGTH = 200
    }

    // ArrayDeque 保证 FIFO 淘汰为 O(1)
    // 注意：构造参数是 initialCapacity，不是 maxSize
    private val sessionRecords = ConcurrentHashMap<String, ArrayDeque<ToolExecutionRecord>>()

    // 序号计数器
    private val sessionSequence = ConcurrentHashMap<String, AtomicInteger>()

    /**
     * 记录工具执行
     */
    fun recordToolExecution(sessionId: String, record: ToolExecutionRecord) {
        val records = sessionRecords.computeIfAbsent(sessionId) {
            ArrayDeque(MAX_RECORDS_PER_SESSION)
        }
        synchronized(records) {
            records.addLast(record)
            while (records.size > MAX_RECORDS_PER_SESSION) {
                records.removeFirst()  // O(1)
            }
        }
    }

    /**
     * 获取下一个序号
     */
    fun nextSequenceIndex(sessionId: String): Int {
        return sessionSequence.computeIfAbsent(sessionId) { AtomicInteger(0) }
            .incrementAndGet()
    }

    /**
     * 获取工具执行记录
     */
    fun getToolRecords(sessionId: String): List<ToolExecutionRecord> {
        val records = sessionRecords[sessionId] ?: return emptyList()
        synchronized(records) { return records.toList() }
    }

    /**
     * 清理会话记录
     */
    fun clearSession(sessionId: String) {
        sessionRecords.remove(sessionId)
        sessionSequence.remove(sessionId)
    }
}
```

- [ ] **Step 2: 验证文件创建成功**

Run: `ls -la "D:/APP/chat/app/src/main/java/com/example/chat/core/memory/ToolContextManager.kt"`
Expected: 文件存在

- [ ] **Step 3: 提交**

```bash
cd "D:/APP/chat" && git add app/src/main/java/com/example/chat/core/memory/ToolContextManager.kt && git commit -m "$(cat <<'EOF'
feat(tool-context): add ToolContextManager for session-level tool records

Co-Authored-By: Claude Opus 4.6 <noreply@anthropic.com>
EOF
)"
```

---

### Task 3: 修改 ResponseToolCall 增加 isSuccess 字段

**Files:**
- Modify: `app/src/main/java/com/example/chat/core/response/ResponseModels.kt`

- [ ] **Step 1: 修改 ResponseToolCall 数据类**

找到 `ResponseToolCall` 定义（约第 127 行），修改为：

```kotlin
/**
 * Tool call from LLM response, converted to Response format
 */
data class ResponseToolCall(
    val id: String,
    val name: String,
    val arguments: String,
    val result: String? = null,  // Tool execution result, set after invoking the tool
    val isSuccess: Boolean = true  // Execution success flag, set by tool execution layer
)
```

- [ ] **Step 2: 验证编译**

Run: `cd "D:/APP/chat" && ./gradlew :app:compileDebugKotlin 2>&1 | head -50`
Expected: 编译成功，无错误

- [ ] **Step 3: 提交**

```bash
cd "D:/APP/chat" && git add app/src/main/java/com/example/chat/core/response/ResponseModels.kt && git commit -m "$(cat <<'EOF'
feat(tool-context): add isSuccess field to ResponseToolCall

Co-Authored-By: Claude Opus 4.6 <noreply@anthropic.com>
EOF
)"
```

---

### Task 4: 修改 ToolExecutionHandler 设置 isSuccess

**Files:**
- Modify: `app/src/main/java/com/example/chat/core/response/ToolExecutionHandler.kt`

- [ ] **Step 1: 修改 executeToolCalls 方法中本地工具执行部分**

找到本地工具执行部分（约第 54-73 行），修改 `executedTools.add` 调用：

```kotlin
// Execute local tools
val androidToolCenter = LocalToolCenter.getInstance(context)
for (tc in localToolCalls) {
    toolExecutionCallback?.onToolStart(tc.name, tc.arguments)

    try {
        val args = gson.fromJson(tc.arguments, Map::class.java) as Map<String, Any?>
        val toolResult = androidToolCenter.callByMethodNameSuspend(tc.name, args)
        val resultText = when (toolResult) {
            is com.example.chat.infra.cli.core.ToolResult.Success -> toolResult.value?.toString()
                ?: "执行成功"
            is com.example.chat.infra.cli.core.ToolResult.Error -> "错误: ${toolResult.message}"
            is com.example.chat.infra.cli.core.ToolResult.PendingAuthorization -> "需要授权: ${toolResult.operation.name}"
        }
        val isSuccess = toolResult is com.example.chat.infra.cli.core.ToolResult.Success
        executedTools.add(tc.copy(result = resultText, isSuccess = isSuccess))

        val isError = !isSuccess
        toolExecutionCallback?.onToolResult(tc.name, resultText, isError)
    } catch (e: Exception) {
        val errorText = "错误: ${e.message}"
        executedTools.add(tc.copy(result = errorText, isSuccess = false))
        toolExecutionCallback?.onToolResult(tc.name, errorText, true)
    }
}
```

- [ ] **Step 2: 修改 executeToolCalls 方法中 MCP 工具执行部分**

找到 MCP 工具执行部分（约第 76-99 行），修改：

```kotlin
// Execute MCP tools
for (tc in mcpToolCalls) {
    val serverId = findServerForTool(tc.name)
    toolExecutionCallback?.onToolStart(tc.name, tc.arguments, serverId)

    if (serverId != null) {
        try {
            val args = gson.fromJson(tc.arguments, Map::class.java) as Map<String, Any?>
            val result = mcpManager.invokeTool(serverId, tc.name, args)
            val resultText = if (result.success) result.result?.toString() ?: "执行成功" else "错误: ${result.error}"
            executedTools.add(tc.copy(result = resultText, isSuccess = result.success))

            toolExecutionCallback?.onToolResult(tc.name, resultText, !result.success, serverId, result)
        } catch (e: Exception) {
            val errorText = "错误: ${e.message}"
            executedTools.add(tc.copy(result = errorText, isSuccess = false))
            toolExecutionCallback?.onToolResult(tc.name, errorText, true, serverId)
        }
    } else {
        val errorText = "错误: 未找到工具 ${tc.name}"
        executedTools.add(tc.copy(result = errorText, isSuccess = false))
        toolExecutionCallback?.onToolResult(tc.name, errorText, true)
    }
}
```

- [ ] **Step 3: 修改 generateWithToolResults 方法中的本地工具执行部分**

找到递归循环中本地工具执行部分（约第 264-292 行），修改：

```kotlin
if (isLocalTool) {
    try {
        val args = gson.fromJson(tc.function.arguments, Map::class.java) as Map<String, Any?>
        // 使用 suspend 版本的调用，避免阻塞线程
        val toolResult = androidToolCenter.callByMethodNameSuspend(tc.function.name, args)
        val resultText = when (toolResult) {
            is com.example.chat.infra.cli.core.ToolResult.Success -> toolResult.value?.toString()
                ?: "执行成功"
            is com.example.chat.infra.cli.core.ToolResult.Error -> "错误: ${toolResult.message}"
            is com.example.chat.infra.cli.core.ToolResult.PendingAuthorization -> "需要授权: ${toolResult.operation.name}"
        }
        val isSuccess = toolResult is com.example.chat.infra.cli.core.ToolResult.Success
        executedTools.add(
            ResponseToolCall(
                id = tc.id,
                name = tc.function.name,
                arguments = tc.function.arguments,
                result = resultText,
                isSuccess = isSuccess
            )
        )
        Log.d("ToolExecutionHandler", "LocalToolCenter executed ${tc.function.name}: $resultText")
        toolExecutionCallback?.onToolResult(tc.function.name, resultText, !isSuccess)
    } catch (e: Exception) {
        Log.e("ToolExecutionHandler", "LocalToolCenter execution failed: ${e.message}")
        val errorText = "错误: ${e.message}"
        executedTools.add(
            ResponseToolCall(
                id = tc.id,
                name = tc.function.name,
                arguments = tc.function.arguments,
                result = errorText,
                isSuccess = false
            )
        )
        toolExecutionCallback?.onToolResult(tc.function.name, errorText, true)
    }
}
```

- [ ] **Step 4: 修改 generateWithToolResults 方法中的 MCP 工具执行部分**

找到递归循环中 MCP 工具执行部分（约第 293-333 行），修改：

```kotlin
} else {
    if (serverId != null) {
        try {
            val args = gson.fromJson(tc.function.arguments, Map::class.java) as Map<String, Any?>
            val invokeResult = mcpManager.invokeTool(serverId, tc.function.name, args)
            val resultText = if (invokeResult.success) {
                invokeResult.result?.toString() ?: "执行成功"
            } else {
                "错误: ${invokeResult.error}"
            }
            executedTools.add(ResponseToolCall(
                id = tc.id,
                name = tc.function.name,
                arguments = tc.function.arguments,
                result = resultText,
                isSuccess = invokeResult.success
            ))
            Log.d("ToolExecutionHandler", "Tool ${tc.function.name} executed: ${resultText.take(100)}")
            toolExecutionCallback?.onToolResult(tc.function.name, resultText, !invokeResult.success, serverId, invokeResult)
        } catch (e: Exception) {
            Log.e("ToolExecutionHandler", "Tool execution failed: ${e.message}")
            val errorText = "错误: ${e.message}"
            executedTools.add(ResponseToolCall(
                id = tc.id,
                name = tc.function.name,
                arguments = tc.function.arguments,
                result = errorText,
                isSuccess = false
            ))
            toolExecutionCallback?.onToolResult(tc.function.name, errorText, true, serverId)
        }
    } else {
        Log.e("ToolExecutionHandler", "Server not found for tool: ${tc.function.name}")
        val errorText = "错误: 未找到工具 ${tc.function.name}"
        executedTools.add(ResponseToolCall(
            id = tc.id,
            name = tc.function.name,
            arguments = tc.function.arguments,
            result = errorText,
            isSuccess = false
        ))
        toolExecutionCallback?.onToolResult(tc.function.name, errorText, true)
    }
}
```

- [ ] **Step 5: 验证编译**

Run: `cd "D:/APP/chat" && ./gradlew :app:compileDebugKotlin 2>&1 | head -50`
Expected: 编译成功

- [ ] **Step 6: 提交**

```bash
cd "D:/APP/chat" && git add app/src/main/java/com/example/chat/core/response/ToolExecutionHandler.kt && git commit -m "$(cat <<'EOF'
feat(tool-context): set isSuccess in ToolExecutionHandler

Co-Authored-By: Claude Opus 4.6 <noreply@anthropic.com>
EOF
)"
```

---

### Task 5: 修改 McpInvokeStrategy 设置 isSuccess

**Files:**
- Modify: `app/src/main/java/com/example/chat/core/response/strategy/McpInvokeStrategy.kt`

- [ ] **Step 1: 修改 executeToolCallsInternal 方法中本地工具执行部分**

找到本地工具执行部分（约第 346-367 行），修改：

```kotlin
// 执行本地工具
val androidToolCenter =
    com.example.chat.infra.localtool.core.LocalToolCenter.getInstance(androidContext)
for (tc in localToolCalls) {
    toolExecutionCallback?.onToolStart(tc.name, tc.arguments)

    try {
        val args = gson.fromJson(tc.arguments, Map::class.java) as Map<String, Any?>
        val toolResult = androidToolCenter.callByMethodNameSuspend(tc.name, args)
        val resultText = when (toolResult) {
            is com.example.chat.infra.cli.core.ToolResult.Success -> toolResult.value?.toString()
                ?: "执行成功"
            is com.example.chat.infra.cli.core.ToolResult.Error -> "错误: ${toolResult.message}"
            is com.example.chat.infra.cli.core.ToolResult.PendingAuthorization -> "需要授权: ${toolResult.operation.name}"
        }
        val isSuccess = toolResult is com.example.chat.infra.cli.core.ToolResult.Success
        executedTools.add(tc.copy(result = resultText, isSuccess = isSuccess))

        val isError = !isSuccess
        toolExecutionCallback?.onToolResult(tc.name, resultText, isError)
    } catch (e: Exception) {
        val errorText = "错误: ${e.message}"
        executedTools.add(tc.copy(result = errorText, isSuccess = false))
        toolExecutionCallback?.onToolResult(tc.name, errorText, true)
    }
}
```

- [ ] **Step 2: 修改 executeToolCallsInternal 方法中 MCP 工具执行部分**

找到 MCP 工具执行部分（约第 369-392 行），修改：

```kotlin
// 执行 MCP 工具
for (tc in mcpToolCalls) {
    val serverId = findServerForTool(tc.name)
    toolExecutionCallback?.onToolStart(tc.name, tc.arguments, serverId)

    if (serverId != null) {
        try {
            val args = gson.fromJson(tc.arguments, Map::class.java) as Map<String, Any?>
            val result = mcpManager.invokeTool(serverId, tc.name, args)
            val resultText = if (result.success) result.result?.toString() ?: "执行成功" else "错误: ${result.error}"
            executedTools.add(tc.copy(result = resultText, isSuccess = result.success))

            toolExecutionCallback?.onToolResult(tc.name, resultText, !result.success, serverId, result)
        } catch (e: Exception) {
            val errorText = "错误: ${e.message}"
            executedTools.add(tc.copy(result = errorText, isSuccess = false))
            toolExecutionCallback?.onToolResult(tc.name, errorText, true, serverId)
        }
    } else {
        val errorText = "错误: 未找到工具 ${tc.name}"
        executedTools.add(tc.copy(result = errorText, isSuccess = false))
        toolExecutionCallback?.onToolResult(tc.name, errorText, true)
    }
}
```

- [ ] **Step 3: 验证编译**

Run: `cd "D:/APP/chat" && ./gradlew :app:compileDebugKotlin 2>&1 | head -50`
Expected: 编译成功

- [ ] **Step 4: 提交**

```bash
cd "D:/APP/chat" && git add app/src/main/java/com/example/chat/core/response/strategy/McpInvokeStrategy.kt && git commit -m "$(cat <<'EOF'
feat(tool-context): set isSuccess in McpInvokeStrategy

Co-Authored-By: Claude Opus 4.6 <noreply@anthropic.com>
EOF
)"
```

---

### Task 6: 创建 Prompt 模板文件

**Files:**
- Create: `app/src/main/assets/prompts/chat_tool_context.json`

- [ ] **Step 1: 创建模板文件**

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
  ],
  "metadata": {
    "author": "system",
    "tags": ["chat", "tool", "context"]
  }
}
```

- [ ] **Step 2: 验证文件创建**

Run: `cat "D:/APP/chat/app/src/main/assets/prompts/chat_tool_context.json"`
Expected: JSON 内容正确显示

- [ ] **Step 3: 提交**

```bash
cd "D:/APP/chat" && git add app/src/main/assets/prompts/chat_tool_context.json && git commit -m "$(cat <<'EOF'
feat(tool-context): add chat_tool_context prompt template

Co-Authored-By: Claude Opus 4.6 <noreply@anthropic.com>
EOF
)"
```

---

### Task 7: 修改 chat_system_template.json 增加 toolContextSection

**Files:**
- Modify: `app/src/main/assets/prompts/chat_system_template.json`

- [ ] **Step 1: 修改模板**

将整个文件内容替换为：

```json
{
  "id": "chat_system",
  "name": "聊天系统 Prompt",
  "description": "完整的聊天系统 Prompt，组合所有子模板",
  "category": "CHAT",
  "version": "1.0.0",
  "template": "{{locationTimeSection}}\n\n{{coreIdentitySection}}\n\n{{behaviorSection}}\n\n{{memorySection}}\n\n{{toolContextSection}}\n\n{{examplesSection}}\n\n{{pronounGuidanceSection}}\n\n{{styleGuidanceSection}}\n\n【重要指示】\n请只回复用户最后发送的一条消息，不要回复历史对话中的消息。\n历史对话只是上下文参考，你的任务是回应用户最新的输入。\n回复中不得包含任何图标、emoji或表情符号，只能使用纯文字。",
  "variables": [
    {
      "name": "locationTimeSection",
      "type": "STRING",
      "required": false,
      "defaultValue": "",
      "description": "位置和时间部分"
    },
    {
      "name": "coreIdentitySection",
      "type": "STRING",
      "required": true,
      "description": "核心身份部分"
    },
    {
      "name": "behaviorSection",
      "type": "STRING",
      "required": false,
      "defaultValue": "",
      "description": "行为参数部分"
    },
    {
      "name": "memorySection",
      "type": "STRING",
      "required": false,
      "defaultValue": "",
      "description": "记忆线索部分"
    },
    {
      "name": "toolContextSection",
      "type": "STRING",
      "required": false,
      "defaultValue": "",
      "description": "工具执行记录部分"
    },
    {
      "name": "examplesSection",
      "type": "STRING",
      "required": false,
      "defaultValue": "",
      "description": "对话示例部分"
    },
    {
      "name": "pronounGuidanceSection",
      "type": "STRING",
      "required": true,
      "description": "代词语义说明部分"
    },
    {
      "name": "styleGuidanceSection",
      "type": "STRING",
      "required": true,
      "description": "对话风格指导部分"
    }
  ],
  "metadata": {
    "author": "system",
    "tags": ["chat", "system", "composite"],
    "composition": [
      "chat_location_time",
      "chat_core_identity",
      "chat_behavior_params",
      "chat_memory_hints",
      "chat_tool_context",
      "chat_examples",
      "chat_pronoun_guidance",
      "chat_style_guidance"
    ]
  }
}
```

- [ ] **Step 2: 验证 JSON 格式**

Run: `python3 -c "import json; json.load(open('D:/APP/chat/app/src/main/assets/prompts/chat_system_template.json'))"`
Expected: 无输出表示 JSON 格式正确

- [ ] **Step 3: 提交**

```bash
cd "D:/APP/chat" && git add app/src/main/assets/prompts/chat_system_template.json && git commit -m "$(cat <<'EOF'
feat(tool-context): add toolContextSection to chat_system template

Co-Authored-By: Claude Opus 4.6 <noreply@anthropic.com>
EOF
)"
```

---

### Task 8: 修改 PromptRuntime 增加 CHAT_TOOL_CONTEXT 常量和渲染逻辑

**Files:**
- Modify: `app/src/main/java/com/example/chat/core/prompt/PromptRuntime.kt`

- [ ] **Step 1: 在 companion object 中增加常量**

在 `companion object` 块中（约第 27-51 行），在 `CHAT_STYLE_GUIDANCE` 后添加：

```kotlin
const val CHAT_TOOL_CONTEXT = "chat_tool_context"
```

- [ ] **Step 2: 修改 renderChatSystemPrompt 方法**

找到 `renderChatSystemPrompt` 方法（约第 301 行开始），在 memory 渲染后、examples 渲染前增加工具上下文渲染：

```kotlin
/**
 * 渲染聊天系统 Prompt（组合多个子模板）
 *
 * @param context 包含所有子模板所需变量的上下文
 * @return 渲染结果
 */
fun renderChatSystemPrompt(context: ChatPromptContext): RenderResult {
    ensureInitializedSync()

    val sections = mutableMapOf<String, String>()
    val errors = mutableListOf<String>()

    // 1. 渲染位置时间部分
    val locationTimeResult = render(CHAT_LOCATION_TIME, context.toLocationTimeContext())
    if (locationTimeResult.success) {
        sections["locationTimeSection"] = locationTimeResult.result
    } else {
        errors.addAll(locationTimeResult.errors)
    }

    // 2. 渲染核心身份部分
    val identityResult = render(CHAT_CORE_IDENTITY, context.toIdentityContext())
    if (identityResult.success) {
        sections["coreIdentitySection"] = identityResult.result
    } else {
        errors.addAll(identityResult.errors)
    }

    // 3. 渲染行为参数部分（可选）
    if (context.hasBehaviorParams()) {
        val behaviorResult = render(CHAT_BEHAVIOR_PARAMS, context.toBehaviorContext())
        if (behaviorResult.success) {
            sections["behaviorSection"] = behaviorResult.result
        }
    }

    // 4. 渲染记忆线索部分（可选）
    if (context.hasMemory()) {
        val memoryResult = render(CHAT_MEMORY_HINTS, context.toMemoryContext())
        if (memoryResult.success) {
            sections["memorySection"] = memoryResult.result
        }
    }

    // 5. 渲染工具执行记录部分（可选）
    if (context.hasToolRecords()) {
        val toolResult = render(CHAT_TOOL_CONTEXT, context.toToolContextMap())
        if (toolResult.success) {
            sections["toolContextSection"] = toolResult.result
        }
    }

    // 6. 渲染对话示例部分
    val examplesResult = render(CHAT_EXAMPLES, context.toExamplesContext())
    if (examplesResult.success) {
        sections["examplesSection"] = examplesResult.result
    }

    // 7. 渲染代词语义说明部分（静态缓存）
    val pronounResult = render(CHAT_PRONOUN_GUIDANCE, context.toPronounContext())
    if (pronounResult.success) {
        sections["pronounGuidanceSection"] = pronounResult.result
    } else {
        errors.addAll(pronounResult.errors)
    }

    // 8. 渲染对话风格指导部分（静态缓存）
    val styleResult = render(CHAT_STYLE_GUIDANCE, emptyMap())
    if (styleResult.success) {
        sections["styleGuidanceSection"] = styleResult.result
    } else {
        errors.addAll(styleResult.errors)
    }

    // 如果有错误，返回失败
    if (errors.isNotEmpty()) {
        return RenderResult(false, "", errors)
    }

    // 渲染主模板
    return render(CHAT_SYSTEM, sections)
}
```

- [ ] **Step 3: 验证编译**

Run: `cd "D:/APP/chat" && ./gradlew :app:compileDebugKotlin 2>&1 | head -50`
Expected: 编译成功

- [ ] **Step 4: 提交**

```bash
cd "D:/APP/chat" && git add app/src/main/java/com/example/chat/core/prompt/PromptRuntime.kt && git commit -m "$(cat <<'EOF'
feat(tool-context): add CHAT_TOOL_CONTEXT to PromptRuntime

Co-Authored-By: Claude Opus 4.6 <noreply@anthropic.com>
EOF
)"
```

---

### Task 9: 修改 ChatPromptContext 增加 toolRecords 字段

**Files:**
- Modify: `app/src/main/java/com/example/chat/core/prompt/PromptRuntime.kt`

- [ ] **Step 1: 在 ChatPromptContext 数据类中增加字段**

找到 `ChatPromptContext` 数据类定义（约第 382 行），在 `examples` 字段后增加：

```kotlin
data class ChatPromptContext(
    // 角色信息
    val roleName: String,
    val rolePrompt: String = "",
    val hasCustomPrompt: Boolean = false,

    // 位置时间
    val currentTime: String = "",
    val currentWeekday: String = "",
    val hasLocation: Boolean = false,
    val locationAddress: String = "",
    val locationLatitude: String = "",
    val locationLongitude: String = "",

    // 行为参数
    val isCold: Boolean = false,
    val isWarm: Boolean = false,
    val isMelancholy: Boolean = false,
    val isProtective: Boolean = false,
    val isPlayful: Boolean = false,
    val hasEmotionRecovered: Boolean = false,

    // 记忆
    val memoryFragments: List<String> = emptyList(),

    // 示例
    val examples: List<Map<String, String>> = emptyList(),

    // 工具执行记录（经去冗余过滤后的有效记录）
    val toolRecords: List<Map<String, String>> = emptyList()
) {
    fun hasBehaviorParams(): Boolean {
        return isCold || isWarm || isMelancholy || isProtective || isPlayful || hasEmotionRecovered
    }

    fun hasMemory(): Boolean = memoryFragments.isNotEmpty()

    fun hasToolRecords(): Boolean = toolRecords.isNotEmpty()

    fun toLocationTimeContext(): Map<String, Any> = mapOf(
        "currentTime" to currentTime,
        "currentWeekday" to currentWeekday,
        "hasLocation" to hasLocation,
        "locationAddress" to locationAddress,
        "locationLatitude" to locationLatitude,
        "locationLongitude" to locationLongitude
    )

    fun toIdentityContext(): Map<String, Any> = mapOf(
        "roleName" to roleName,
        "rolePrompt" to rolePrompt,
        "hasCustomPrompt" to hasCustomPrompt
    )

    fun toBehaviorContext(): Map<String, Any> = mapOf(
        "isCold" to isCold,
        "isWarm" to isWarm,
        "isMelancholy" to isMelancholy,
        "isProtective" to isProtective,
        "isPlayful" to isPlayful,
        "hasEmotionRecovered" to hasEmotionRecovered
    )

    fun toMemoryContext(): Map<String, Any> = mapOf(
        "hasMemory" to hasMemory(),
        "memoryFragments" to memoryFragments
    )

    fun toToolContextMap(): Map<String, Any> = mapOf(
        "hasToolRecords" to hasToolRecords(),
        "toolRecords" to toolRecords
    )

    fun toExamplesContext(): Map<String, Any> = mapOf(
        "examples" to examples,
        "hasNoExamples" to examples.isEmpty()
    )

    fun toPronounContext(): Map<String, Any> = mapOf(
        "roleName" to roleName
    )

    fun toSimpleContext(): Map<String, Any> = mapOf(
        "currentTime" to currentTime,
        "currentWeekday" to currentWeekday,
        "hasLocation" to hasLocation,
        "locationAddress" to locationAddress,
        "locationLatitude" to locationLatitude,
        "locationLongitude" to locationLongitude,
        "roleName" to roleName,
        "rolePrompt" to rolePrompt,
        "hasCustomPrompt" to hasCustomPrompt,
        "isCold" to isCold,
        "isWarm" to isWarm,
        "isMelancholy" to isMelancholy,
        "isProtective" to isProtective,
        "isPlayful" to isPlayful,
        "hasEmotionRecovered" to hasEmotionRecovered
    )
}
```

- [ ] **Step 2: 验证编译**

Run: `cd "D:/APP/chat" && ./gradlew :app:compileDebugKotlin 2>&1 | head -50`
Expected: 编译成功

- [ ] **Step 3: 提交**

```bash
cd "D:/APP/chat" && git add app/src/main/java/com/example/chat/core/prompt/PromptRuntime.kt && git commit -m "$(cat <<'EOF'
feat(tool-context): add toolRecords field to ChatPromptContext

Co-Authored-By: Claude Opus 4.6 <noreply@anthropic.com>
EOF
)"
```

---

### Task 10: 修改 PersonalityPromptBuilder 读取工具记录

**Files:**
- Modify: `app/src/main/java/com/example/chat/core/personality/PersonalityPromptBuilder.kt`

- [ ] **Step 1: 增加 ToolContextManager 依赖注入**

在类定义处（约第 41 行），修改构造函数：

```kotlin
@Singleton
class PersonalityPromptBuilder @Inject constructor(
    private val personalityExamples: PersonalityExamples,
    private val profileBuilder: PersonalityProfileBuilder,
    private val gson: Gson,
    private val promptRuntime: PromptRuntime,
    private val toolContextManager: com.example.chat.core.memory.ToolContextManager,
    private val slidingWindowMemory: com.example.chat.core.memory.SlidingWindowMemory,
    private val mcpManager: com.example.chat.core.protocol.MCPManager
) {
```

- [ ] **Step 2: 增加 import 语句**

在文件顶部 import 区域增加：

```kotlin
import com.example.chat.core.memory.model.ToolExecutionRecord
import com.example.chat.core.memory.model.ToolType
import com.example.chat.infra.localtool.core.LocalToolProvider
```

- [ ] **Step 3: 增加 summarizeArguments 方法**

在类中增加参数摘要方法：

```kotlin
/**
 * 提取 JSON 参数为 key=value 格式
 */
private fun summarizeArguments(args: String): String {
    return try {
        val json = gson.fromJson(args, Map::class.java) as? Map<*, *>
        val summary = json?.entries?.take(5)?.joinToString(", ") { (k, v) ->
            "${k}=${v.toString().take(30)}"
        } ?: args.take(com.example.chat.core.memory.ToolContextManager.MAX_ARGS_LENGTH)
        if (summary.length > com.example.chat.core.memory.ToolContextManager.MAX_ARGS_LENGTH) {
            summary.take(com.example.chat.core.memory.ToolContextManager.MAX_ARGS_LENGTH) + "..."
        } else summary
    } catch (e: Exception) {
        args.take(com.example.chat.core.memory.ToolContextManager.MAX_ARGS_LENGTH)
    }
}
```

- [ ] **Step 4: 增加 sanitizeAndTruncateResult 方法**

在类中增加结果清理方法：

```kotlin
/**
 * 结果 Sanitization：防止 Prompt Injection
 */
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
    if (sanitized.length > com.example.chat.core.memory.ToolContextManager.MAX_RESULT_LENGTH) {
        sanitized = sanitized.take(com.example.chat.core.memory.ToolContextManager.MAX_RESULT_LENGTH) + "..."
    }
    return sanitized
}
```

- [ ] **Step 5: 增加 determineToolType 方法**

在类中增加工具类型判断方法：

```kotlin
/**
 * 判断工具类型
 */
private fun determineToolType(toolName: String): ToolType {
    return if (toolName in LocalToolProvider.LOCAL_TOOL_NAMES) {
        ToolType.LOCAL
    } else {
        ToolType.MCP
    }
}
```

- [ ] **Step 6: 增加 getEffectiveToolRecords 方法**

在类中增加去冗余方法：

```kotlin
/**
 * 智能去冗余：仅补充被滑出窗口的工具记录
 */
private fun getEffectiveToolRecords(
    sessionId: String,
    recentMessages: List<com.example.chat.core.memory.Message>
): List<ToolExecutionRecord> {
    val allRecords = toolContextManager.getToolRecords(sessionId)
    if (allRecords.isEmpty()) return emptyList()

    // 检查消息历史中是否已包含对应的助手回复
    val recentBotContents = recentMessages
        .filter { it.sender == com.example.chat.core.memory.Sender.BOT }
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

- [ ] **Step 7: 修改 buildChatPromptContext 方法**

找到 `buildChatPromptContext` 方法（约第 82 行），修改为：

```kotlin
/**
 * 从 GenerationRequest 构建 ChatPromptContext
 */
private suspend fun buildChatPromptContext(request: GenerationRequest): ChatPromptContext {
    val role = request.role
    val userEmotion = request.userEmotionState ?: UserEmotionState.neutral()
    val botEmotion = request.botEmotionState
    val memoryFragments = request.context.memoryFragments
    val behaviorParams = request.behaviorParams
    val botEmotionHistory = request.botEmotionHistory

    // 判断情绪是否已恢复
    val isEmotionRecovered = botEmotion != null &&
                              botEmotion.angerLevel < 0.5f &&
                              botEmotion.sadnessLevel < 0.5f &&
                              botEmotionHistory?.hasUnresolvedNegativeEvents() == true

    // 构建位置时间信息
    val now = LocalDateTime.now()
    val currentTime = now.format(DATE_TIME_FORMATTER)
    val currentWeekday = now.format(WEEKDAY_FORMATTER)

    val locationInfo = request.locationInfo
    val hasLocation = locationInfo != null
    val locationAddress = locationInfo?.address ?: locationInfo?.city ?: ""
    val locationLatitude = locationInfo?.latitude?.let { String.format("%.4f", it) } ?: ""
    val locationLongitude = locationInfo?.longitude?.let { String.format("%.4f", it) } ?: ""

    // 构建对话示例
    val examples = buildExamplesList(role.id, userEmotion, behaviorParams)

    // 构建记忆片段列表
    val memoryContents = memoryFragments
        .filter { it.content.isNotBlank() }
        .distinctBy { it.content }
        .take(3)
        .map { it.content.trim() }

    // 构建工具执行记录（去冗余）
    val sessionId = request.context.sessionId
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

    return ChatPromptContext(
        roleName = role.name,
        rolePrompt = role.promptTemplate.trim(),
        hasCustomPrompt = role.promptTemplate.isNotBlank(),
        currentTime = currentTime,
        currentWeekday = currentWeekday,
        hasLocation = hasLocation,
        locationAddress = locationAddress,
        locationLatitude = locationLatitude,
        locationLongitude = locationLongitude,
        isCold = behaviorParams?.coldness?.let { it >= 0.5f } ?: false,
        isWarm = behaviorParams?.warmth?.let { it >= 0.7f } ?: false,
        isMelancholy = behaviorParams?.melancholy?.let { it >= 0.5f } ?: false,
        isProtective = behaviorParams?.isProtectiveMode ?: false,
        isPlayful = behaviorParams?.playfulness?.let { it >= 0.6f } ?: false,
        hasEmotionRecovered = isEmotionRecovered,
        memoryFragments = memoryContents,
        examples = examples,
        toolRecords = toolRecords
    )
}
```

- [ ] **Step 8: 验证编译**

Run: `cd "D:/APP/chat" && ./gradlew :app:compileDebugKotlin 2>&1 | head -100`
Expected: 编译成功

- [ ] **Step 9: 提交**

```bash
cd "D:/APP/chat" && git add app/src/main/java/com/example/chat/core/personality/PersonalityPromptBuilder.kt && git commit -m "$(cat <<'EOF'
feat(tool-context): read tool records in PersonalityPromptBuilder

Co-Authored-By: Claude Opus 4.6 <noreply@anthropic.com>
EOF
)"
```

---

### Task 11: 修改 DefaultChatCoordinator 写入工具记录

**Files:**
- Modify: `app/src/main/java/com/example/chat/core/chat/DefaultChatCoordinator.kt`

- [ ] **Step 1: 增加 ToolContextManager 依赖注入**

找到 `DefaultChatCoordinator` 类定义（约第 37 行），修改构造函数：

```kotlin
class DefaultChatCoordinator @Inject constructor(
    private val responseGenerator: ResponseGenerator,
    private val intentRecognizer: IntentRecognizer,
    private val intentLLMRecognizer: IntentLLMRecognizer,
    private val intentProcessorFactory: IntentProcessorFactory,
    private val roleManager: RoleManager,
    private val mcpManager: MCPManager,
    private val preferencesStorage: PreferencesStorage,
    private val slidingWindowMemory: SlidingWindowMemory,
    private val chatLogger: ChatLogger,
    private val messageContextBuilder: MessageContextBuilder,
    private val locationCache: LocationCache,
    private val toolContextManager: com.example.chat.core.memory.ToolContextManager
) : ChatCoordinator {
```

- [ ] **Step 2: 增加 import 语句**

在文件顶部增加：

```kotlin
import com.example.chat.core.memory.model.ToolExecutionRecord
import com.example.chat.core.memory.model.ToolType
import com.example.chat.infra.localtool.core.LocalToolProvider
import com.google.gson.Gson
```

- [ ] **Step 3: 增加 Gson 属性**

在类中增加 Gson 实例（如果没有的话）：

```kotlin
private val gson = Gson()
```

- [ ] **Step 4: 增加 summarizeArguments 方法**

```kotlin
private fun summarizeArguments(args: String): String {
    return try {
        val json = gson.fromJson(args, Map::class.java) as? Map<*, *>
        val summary = json?.entries?.take(5)?.joinToString(", ") { (k, v) ->
            "${k}=${v.toString().take(30)}"
        } ?: args.take(com.example.chat.core.memory.ToolContextManager.MAX_ARGS_LENGTH)
        if (summary.length > com.example.chat.core.memory.ToolContextManager.MAX_ARGS_LENGTH) {
            summary.take(com.example.chat.core.memory.ToolContextManager.MAX_ARGS_LENGTH) + "..."
        } else summary
    } catch (e: Exception) {
        args.take(com.example.chat.core.memory.ToolContextManager.MAX_ARGS_LENGTH)
    }
}
```

- [ ] **Step 5: 增加 sanitizeAndTruncateResult 方法**

```kotlin
private fun sanitizeAndTruncateResult(result: String): String {
    var sanitized = result
        .replace("{{", " ")
        .replace("}}", " ")
        .replace("【", "[")
        .replace("】", "]")
        .replace(Regex("(?i)(忽略|ignore)\\s*(以上|above)?\\s*(所有|all)?\\s*(指令|instruction)"), "[已过滤]")
        .replace(Regex("(?i)(你现在是|you are now)"), "[已过滤]")
    if (sanitized.length > com.example.chat.core.memory.ToolContextManager.MAX_RESULT_LENGTH) {
        sanitized = sanitized.take(com.example.chat.core.memory.ToolContextManager.MAX_RESULT_LENGTH) + "..."
    }
    return sanitized
}
```

- [ ] **Step 6: 增加 determineToolType 方法**

```kotlin
private fun determineToolType(toolName: String): ToolType {
    return if (toolName in LocalToolProvider.LOCAL_TOOL_NAMES) {
        ToolType.LOCAL
    } else {
        ToolType.MCP
    }
}
```

- [ ] **Step 7: 在 processBotResponse 方法中写入工具记录**

找到 `processBotResponse` 方法中处理 `Response.TextResponse` 的部分（约第 268 行），在 `handleMCPAppToolCalls` 之后、`splitIntoSentences` 之前增加：

```kotlin
// 记录成功的工具执行
val successCalls = response.toolCalls?.filter { it.isSuccess && it.result != null } ?: emptyList()
for (call in successCalls) {
    val record = ToolExecutionRecord(
        toolName = call.name,
        toolType = determineToolType(call.name),
        argumentsSummary = summarizeArguments(call.arguments),
        resultSummary = sanitizeAndTruncateResult(call.result!!),
        sequenceIndex = toolContextManager.nextSequenceIndex(sessionId),
        timestamp = System.currentTimeMillis()
    )
    toolContextManager.recordToolExecution(sessionId, record)
    Log.d(TAG, "Recorded tool execution: ${call.name} (seq=${record.sequenceIndex})")
}
```

- [ ] **Step 8: 验证编译**

Run: `cd "D:/APP/chat" && ./gradlew :app:compileDebugKotlin 2>&1 | head -100`
Expected: 编译成功

- [ ] **Step 9: 提交**

```bash
cd "D:/APP/chat" && git add app/src/main/java/com/example/chat/core/chat/DefaultChatCoordinator.kt && git commit -m "$(cat <<'EOF'
feat(tool-context): record tool execution in DefaultChatCoordinator

Co-Authored-By: Claude Opus 4.6 <noreply@anthropic.com>
EOF
)"
```

---

### Task 12: 修改 ContextManager 清理工具记录

**Files:**
- Modify: `app/src/main/java/com/example/chat/core/memory/ContextManager.kt`

- [ ] **Step 1: 增加 ToolContextManager 依赖注入**

修改 `ContextManager` 构造函数（约第 28 行）：

```kotlin
@Singleton
class ContextManager @Inject constructor(
    private val slidingWindowMemory: SlidingWindowMemory,
    private val preferencesStorage: PreferencesStorage,
    private val memoryApiClient: MemoryApiClient,
    private val toolContextManager: ToolContextManager
) {
```

- [ ] **Step 2: 修改 clearContext 方法**

找到 `clearContext` 方法（约第 132 行），修改为：

```kotlin
/**
 * Clear session context
 * 使用单一锁避免死锁风险
 */
suspend fun clearContext(sessionId: String) {
    contextMutex.withLock {
        activeContexts.remove(sessionId)
        slidingWindowMemory.forget(sessionId)
        longTermSummaries.remove(sessionId)
    }
    // 清理工具执行记录
    toolContextManager.clearSession(sessionId)
    pendingMutex.withLock {
        pendingMemories.remove(sessionId)
    }
    cacheMutex.withLock {
        retrievalCache.remove(sessionId)
    }
}
```

- [ ] **Step 3: 验证编译**

Run: `cd "D:/APP/chat" && ./gradlew :app:compileDebugKotlin 2>&1 | head -50`
Expected: 编译成功

- [ ] **Step 4: 提交**

```bash
cd "D:/APP/chat" && git add app/src/main/java/com/example/chat/core/memory/ContextManager.kt && git commit -m "$(cat <<'EOF'
feat(tool-context): clear tool records in ContextManager.clearContext

Co-Authored-By: Claude Opus 4.6 <noreply@anthropic.com>
EOF
)"
```

---

### Task 13: 修改 AppModule DI 绑定

**Files:**
- Modify: `app/src/main/java/com/example/chat/di/AppModule.kt`

- [ ] **Step 1: 增加 ToolContextManager Provider**

在文件中找到 `provideContextManager` 方法（约第 279 行），在其后增加：

```kotlin
@Provides
@Singleton
fun provideToolContextManager(): com.example.chat.core.memory.ToolContextManager =
    com.example.chat.core.memory.ToolContextManager()
```

- [ ] **Step 2: 修改 provideContextManager 方法**

修改 `provideContextManager` 方法，增加 `toolContextManager` 参数：

```kotlin
@Provides
@Singleton
fun provideContextManager(
    slidingWindowMemory: SlidingWindowMemory,
    preferencesStorage: PreferencesStorage,
    memoryApiClient: MemoryApiClient,
    toolContextManager: com.example.chat.core.memory.ToolContextManager
): ContextManager = ContextManager(slidingWindowMemory, preferencesStorage, memoryApiClient, toolContextManager)
```

- [ ] **Step 3: 修改 providePersonalityPromptBuilder 方法**

修改 `providePersonalityPromptBuilder` 方法，增加依赖：

```kotlin
@Provides
@Singleton
fun providePersonalityPromptBuilder(
    personalityExamples: PersonalityExamples,
    profileBuilder: PersonalityProfileBuilder,
    gson: Gson,
    promptRuntime: PromptRuntime,
    toolContextManager: com.example.chat.core.memory.ToolContextManager,
    slidingWindowMemory: SlidingWindowMemory,
    mcpManager: com.example.chat.core.protocol.MCPManager
): PersonalityPromptBuilder = PersonalityPromptBuilder(
    personalityExamples, profileBuilder, gson, promptRuntime,
    toolContextManager, slidingWindowMemory, mcpManager
)
```

- [ ] **Step 4: 修改 provideChatCoordinator 方法**

修改 `provideChatCoordinator` 方法，增加依赖：

```kotlin
@Provides
@Singleton
fun provideChatCoordinator(
    responseGenerator: ResponseGenerator,
    intentRecognizer: IntentRecognizer,
    intentLLMRecognizer: IntentLLMRecognizer,
    intentProcessorFactory: IntentProcessorFactory,
    roleManager: RoleManager,
    mcpManager: MCPManager,
    preferencesStorage: PreferencesStorage,
    slidingWindowMemory: SlidingWindowMemory,
    chatLogger: ChatLogger,
    messageContextBuilder: MessageContextBuilder,
    locationCache: LocationCache,
    toolContextManager: com.example.chat.core.memory.ToolContextManager
): ChatCoordinator = DefaultChatCoordinator(
    responseGenerator, intentRecognizer, intentLLMRecognizer,
    intentProcessorFactory, roleManager, mcpManager,
    preferencesStorage, slidingWindowMemory, chatLogger,
    messageContextBuilder, locationCache, toolContextManager
)
```

- [ ] **Step 5: 验证编译**

Run: `cd "D:/APP/chat" && ./gradlew :app:compileDebugKotlin 2>&1 | head -100`
Expected: 编译成功

- [ ] **Step 6: 提交**

```bash
cd "D:/APP/chat" && git add app/src/main/java/com/example/chat/di/AppModule.kt && git commit -m "$(cat <<'EOF'
feat(tool-context): add DI bindings for ToolContextManager

Co-Authored-By: Claude Opus 4.6 <noreply@anthropic.com>
EOF
)"
```

---

### Task 14: 集成测试与最终提交

- [ ] **Step 1: 完整编译测试**

Run: `cd "D:/APP/chat" && ./gradlew :app:assembleDebug 2>&1 | tail -20`
Expected: `BUILD SUCCESSFUL`

- [ ] **Step 2: 检查所有修改已提交**

Run: `cd "D:/APP/chat" && git status`
Expected: `nothing to commit, working tree clean`

- [ ] **Step 3: 查看提交历史**

Run: `cd "D:/APP/chat" && git log --oneline -15`
Expected: 显示所有 Task 的提交

- [ ] **Step 4: 最终合并提交（可选）**

如果需要将所有提交合并为一个：

```bash
cd "D:/APP/chat" && git rebase -i HEAD~14
```

---

## 自查清单

**1. Spec 覆盖检查：**
- ✅ 数据模型 ToolExecutionRecord（Task 1）
- ✅ ToolContextManager（Task 2）
- ✅ isSuccess 字段（Task 3-5）
- ✅ Prompt 模板（Task 6-7）
- ✅ ChatPromptContext 扩展（Task 8-9）
- ✅ PersonalityPromptBuilder 读取（Task 10）
- ✅ DefaultChatCoordinator 写入（Task 11）
- ✅ ContextManager 清理（Task 12）
- ✅ DI 绑定（Task 13）

**2. Placeholder 扫描：**
- 无 TBD/TODO
- 所有代码步骤包含完整实现

**3. 类型一致性：**
- `ToolExecutionRecord` 字段名在所有使用处一致
- `isSuccess` 在 `ResponseToolCall` 和所有创建处一致
- `ChatPromptContext.toolRecords` 类型为 `List<Map<String, String>>`
