# Agent / Chat / UI 代码审查报告

**审查范围**：
- `app/src/main/java/com/example/chat/core/agent/`
- `app/src/main/java/com/example/chat/core/chat/`
- `app/src/main/java/com/example/chat/ui/chat/`

**审查日期**：2026-06-23

**核心文件**：
- `core/agent/planner/PlannerRunner.kt`
- `core/agent/tool/ToolDispatcher.kt`
- `core/agent/tool/ToolExecutor.kt`
- `core/agent/tool/ToolRegistry.kt`
- `core/agent/skill/AgentSkillLoader.kt`
- `core/agent/skill/SkillRegistry.kt`
- `core/agent/skill/SkillInjector.kt`
- `core/agent/humanassist/HumanAssistManager.kt`
- `core/agent/humanassist/FailureDetector.kt`
- `core/agent/infra/ContextCompressor.kt`
- `core/agent/infra/AgentStopSignal.kt`
- `core/agent/model/config/AgentConfig.kt`
- `core/agent/model/config/TerminationPolicy.kt`
- `core/chat/AgentChatCoordinator.kt`
- `core/chat/ChatOrchestrator.kt`
- `core/chat/BotResponseProcessor.kt`
- `ui/chat/ChatViewModel.kt`
- `ui/chat/ChatActivity.kt`
- `ui/chat/widget/TaskStateManager.kt`
- `ui/chat/widget/ErrorBannerView.kt`
- `ui/chat/banner/ErrorBannerController.kt`

---

## 1. 执行摘要

与 Hermes / Claude Code 等成熟产品的最大差距在于：
- 缺少真正的 **SubAgent 抽象** 和上下文隔离
- 缺少可中断、可恢复的 **Human-in-the-loop** 机制
- 缺少运行时的 **上下文窗口保护** 和 **自动摘要**

建议优先完成 P0 修复项，先把单循环跑稳；再逐步向 Orchestrator + SubAgent 架构演进。

---

## 2. Agent 工作流缺陷

### 2.1 PlannerRunner 是事实上的“上帝类”

**文件**：`core/agent/planner/PlannerRunner.kt`（517 行）

当前 `PlannerRunner` 同时承担了：
- System prompt 组装分支
- LLM 调用
- Tool 分发与结果回写
- `finish / ask_user / load_skill / delegate_tasks` 四个元工具的实现
- 子任务 DAG 执行
- Token 统计

**问题**：违反单一职责原则（SRP），单测困难，后续演进为 Orchestrator+SubAgent 时改造成本高。

**建议**：拆分为 `PlannerRunner`（循环调度）+ `MetaToolHandler`（元工具）+ `ToolResultHandler`（结果回写）。

---

### 2.2 单层循环 ≠ Hermes / Claude Code 的 Orchestrator + SubAgent

当前 `PlannerRunner` 是**单循环 ReAct**。`delegate_tasks` 的实现（`PlannerRunner.kt:316-389`）只是对 `PlannerRunner.run()` 的嵌套调用：

```kotlin
// PlannerRunner.kt:382
val output = run(subInput, config, messageId, subScope, snapshot = null)
```

子任务与父任务共享同一 `ToolRegistry / SkillRegistry / ToolDispatcher` 实例，并非独立 SubAgent。

**后果**：
- 主循环上下文随工具调用线性膨胀
- 子任务无法独立选择工具集、独立失败重试
- 无法形成真正的两层编排

---

### 2.3 `ask_user` 没有真正等待用户回复

**文件**：`core/agent/planner/PlannerRunner.kt:192-196`

```kotlin
BuiltinToolNames.ASK_USER -> {
    val question = parseAskUserQuestion(dispatchResult.argumentsJson)
    finishedAnswer = question
    appendToolResponse(state, toolCall, "（已向用户提问，等待回复）")
    toolExecutionCallback?.onToolResult(BuiltinToolNames.ASK_USER, question, ...)
}
```

它只是把问题作为最终答案返回并结束本轮，**没有调用 `HumanAssistManager.askUser()` 挂起等待用户输入**，更没有把用户回复重新注入循环继续推理。

`HumanAssistManager` 虽然实现完整（`core/agent/humanassist/HumanAssistManager.kt`），但**未接入 Planner 循环**。

---

### 2.4 FailureDetector / TerminationDetector / ContextCompressor 均未接入主循环

| 组件 | 状态 | 问题 |
|------|------|------|
| `FailureDetector` | 已实现，未调用 | 工具循环 / UI 状态循环无法触发人工协助或 fallback |
| `TerminationDetector` | 已实现，未调用 | `AgentConfig.maxReplanCount` 在 `PlannerRunner` 中完全未使用 |
| `ContextCompressor` | 已实现，未调用 | `PlannerLoopState.messages` 一直无界增长 |

这三个关键“意外情况”组件都是**孤岛代码**。

---

### 2.5 `snapshot == null` 的降级路径导致行为不一致

**文件**：`core/agent/planner/PlannerRunner.kt:110-118`

```kotlin
val systemPrompt = if (snapshot != null) {
    systemPromptAssembler.assemble(snapshot, skills)
} else {
    promptBuilder.build(...)
}
```

`delegate_tasks` 的子任务传 `snapshot = null`（`PlannerRunner.kt:382`），导致子任务丢失人格、情绪、记忆、位置、环境信息，退化为极简 ReAct，与主循环输出风格割裂。

**建议**：子任务至少应继承父 snapshot 的只读副本，或构造一个最小化的 snapshot。

---

### 2.6 消息历史无界增长，上下文窗口无保护

`PlannerLoopState.messages` 是可变 `MutableList`，每次工具调用都追加原始 `tool_response` 文本。

长任务场景下：
- 截屏 UI 树结果可能数千 token
- 文件读取结果可能数万字符
- 没有截断、摘要或 Token 预算检查

`AgentConfig.contextTokenBudget` 定义了 3000 token，但当前**没有在任何地方使用**。

**建议**：每次 LLM 调用前估算 message tokens，触发 `ContextCompressor` 或 LLM 摘要。

---

### 2.7 工具结果直接以原始文本进入 message history

**文件**：`core/agent/planner/PlannerRunner.kt:436-442`

```kotlin
private fun appendToolResponse(state: PlannerLoopState, toolCall: ToolCall, text: String) {
    state.messages.add(APIMessage(
        role = "tool",
        content = text,
        toolCallId = toolCall.id
    ))
}
```

没有任何结构化、截断或摘要：
- UI 树原始 XML 会污染上下文
- 图片分析结果可能极长
- 错误信息中的堆栈可能进入 LLM 上下文

**建议**：按工具类型配置截断长度，关键工具（如 `getUITree`、`readFile`）先摘要再写入。

---

### 2.8 `executeSingleDelegated` 永远返回 `success = true`

**文件**：`core/agent/planner/PlannerRunner.kt:383-388`

```kotlin
return DelegateTasksScheduler.TaskOutcome(
    id = task.id,
    summary = output.finalAnswer,
    success = true,              // ← 永远是 true
    tokensUsed = output.totalTokensUsed
)
```

即使子任务触发 maxSteps fallback、LLM 无响应、或最终答案是错误提示，也被标记为成功，影响主循环决策。

**建议**：根据 `output.finalAnswer` 是否包含错误前缀、`toolCalls` 成功率等计算 `success`。

---

### 2.9 同一工具多次并发调用时 UI 结果匹配错误

**文件**：`ui/chat/ChatViewModel.kt:586-594`

```kotlin
val updatedCalls = state.currentToolCalls.map { call ->
    if (call.name == toolName && call.isLoading) {
        call.copy(...)
    } else call
}
```

按 `toolName` 而非 `toolCallId` 匹配。如果同一工具被并行调用两次，`onToolResult` 会更新第一个 loading 项，导致结果张冠李戴。

**建议**：`ToolCallInfo` 增加 `toolCallId`，并按 ID 匹配。

---

## 3. 与 Hermes 等成熟产品的差距

| 维度 | 当前实现 | Hermes / Claude Code | 差距 |
|------|----------|----------------------|------|
| **架构** | 单循环 Planner-First | Orchestrator + SubAgent | 缺少真正的子 Agent 抽象 |
| **并行执行** | `delegate_tasks` 元工具，嵌套 run | 原生 `spawn_parallel` / DAG 调度 | 子任务不隔离上下文，无法独立重试 |
| **Human-in-the-loop** | `ask_user` 只返回问题 | 真正的中断-等待-恢复循环 | 无法处理需要用户确认的设备操作 |
| **上下文管理** | messages 可变列表无压缩 | 分层缓存 + 摘要 + prompt caching | `ContextCompressor` 未接入 |
| **工具结果处理** | 原始文本回写 | Observation 摘要 + 结构化 | 容易污染上下文 |
| **Replan** | `maxReplanCount` 未使用 | 自动重规划 | 遇到失败只能继续硬跑 |
| **输出协议** | 原生 function call | 结构化 JSON + Markdown 双协议 + 自动修复 | `MarkdownActionParser` 已废弃未使用 |
| **错误恢复** | 单点 fallback | 分层 retry + circuit breaker + escalation | `FailureDetector` 未接入 |

---

## 4. 意外情况处理评估

### 4.1 已做得较好的地方

1. **工具熔断**：`AgentCircuitBreaker` 支持 `sessionId:toolName` 和 `provider:modelId` 双维度熔断（`core/error/AgentCircuitBreaker.kt`）。
2. **工具超时**：`ToolExecutor` 区分默认 60s / 长时 120s（`core/agent/tool/ToolExecutor.kt:35-37`）。
3. **设备写操作互斥**：`deviceMutex` 保护 tap / swipe / input 等会修改设备状态的操作（`ToolExecutor.kt:107-111`）。
4. **LLM null 返回兜底**：`PlannerRunner.kt:145-153` 在模型无响应时返回友好提示。
5. **编排器整体超时**：`AgentChatCoordinator.kt:427` 用 `withTimeoutOrNull` 包裹 `plannerRunner.run()`。
6. **Agent 停止信号**：音量下键触发 `AgentStopSignal.requestStop()`，有 1500ms 冷却和 500ms 去抖（`core/agent/infra/AgentStopSignal.kt`）。
7. **错误分类展示层**：`ErrorClassifier` / `ErrorPresenter` / `ErrorBannerView` 结构已建立。

### 4.2 仍然薄弱的地方

1. **没有单步重试**：`ToolExecutor.safeExecute()` 捕获异常后直接返回错误，没有按 `ToolRetryPolicy` 重试。
2. **没有 Replan**：工具连续失败后，LLM 只能看到错误，系统不会自动调整计划。
3. **FailureDetector 未接入**：工具循环 / 状态循环无法触发人工协助。
4. **Cancellation 不穿透**：`ChatViewModel.stopGeneration()` 取消 Job，但 `LocalToolCenter` / `MCPManager` 内部可能继续执行。
5. **LLM 网络错误未在 Planner 层重试**：`LLMCaller` 返回 null 即 fallback，`PlannerRunner` 不做重试。
6. **Context window 溢出无保护**：可能直接触发模型 400/413 错误。
7. **MCP 服务断开无动态重连**：`McpController` 初始化连接，但运行中掉线未在 Agent 层感知。

---

## 5. 代码质量与工程实践问题

### 5.1 大类 / 大函数

| 文件 | 行数 | 问题 |
|------|------|------|
| `ui/chat/ChatViewModel.kt` | 1658 | 承担 UI 状态、媒体、TTS、MCP、Agent 回调等多重职责 |
| `ui/chat/ChatActivity.kt` | 1474 | 包含生命周期、权限、launcher、输入法、WebView 文件选择等 |
| `core/chat/AgentChatCoordinator.kt` | 661 | 消息预处理、snapshot 构建、Agent 调用、响应转换 |
| `core/agent/planner/PlannerRunner.kt` | 517 | 主循环 + 元工具 + 子任务调度 |
| `PlannerRunner.run()` | ~200 | 主循环函数过长 |

### 5.2 重复代码

`ChatViewModel` 里同时存在两套产物渲染路径：
- `onToolStart / onToolResult / onFileCreated / onImageGenerated / onMcpAppReady` 回调
- `observeToolArtifacts()` 订阅 `ToolArtifactBus`

文件 / MCP App / 图片通过两条路径进入 UI，容易重复渲染或状态不一致。

### 5.3 未使用的遗留代码

- `MarkdownActionParser`：完整实现，但新架构使用原生 function call，未引用
- `ReactPromptBuilder` 与 `PlannerPromptBuilder` 内容几乎一致
- `AgentConfig` 大量字段未使用：`dagMaxConcurrency`、`enableDataflowDAG`、`subAgentMaxOutputTokens`、`maxReplanCount`

### 5.4 测试缺失

`app/src/test/java/com/example/chat/core/agent/` 目录为空。关键组件（`PlannerRunner`、`DelegateTasksScheduler`、`ContextCompressor`、`SkillInjector`）均无单元测试。

### 5.5 具体代码问题

| 位置 | 问题 | 建议 |
|------|------|------|
| `ToolDispatcher.kt:75` | 每次调用 new `Gson()` | 复用单例或注入 |
| `ChatActivity.kt:501-502` | `overridePendingTransition` 重复调用 | 删除一行 |
| `SkillRegistry.kt:70` | `mapToolsToSkills()` 调用 `listActive()` 不传 `knownToolNames` | 传入完整工具名集合 |
| `AgentStopSignal.kt:35` | `isAgentRunning` 是普通 `@Volatile var` | 改为原子状态机 |
| `ContextSnapshot.kt:69-85` | `systemPromptFingerprint()` 使用 `hashCode()` | 用更稳定的字段拼接 |
| `ToolExecutor.kt:204` | `stripEmojis()` 修改工具结果 | 考虑仅对特定场景过滤 |
| `ToolRiskAssessor` | 是 `object`，无状态 / DI | 改为可注入类，便于测试 |

---

## 6. 修复优先级建议

### P0（尽快修复）

1. **接入 `ContextCompressor`**：在每次 LLM 调用前检查 message tokens，超限时压缩。
2. **修复 `ask_user` 真正 Human-in-the-loop**：调用 `HumanAssistManager.askUser()` 并恢复循环。
3. **接入 `FailureDetector`**：检测到循环 / 卡顿时触发 `ask_user` 或 fallback。
4. **修复 `currentToolCalls` 按 ID 匹配**：避免并发工具结果错位。
5. **子任务传递 snapshot**：`delegate_tasks` 应继承父 snapshot 的精简版，而非 `null`。

### P1（短期）

6. **拆分 `PlannerRunner`**：提取 `MetaToolHandler`、`ToolResultHandler`。
7. **工具结果摘要**：大 observation 进入 history 前截断 / 摘要。
8. **接入 `TerminationDetector`**：用置信度和停滞检测替代纯 `maxSteps`。
9. **移除 / 合并重复 UI 路径**：统一走 `ToolArtifactBus`。
10. **补充核心单元测试**：至少覆盖 `DelegateTasksScheduler`、`ContextCompressor`、`FailureDetector`。

### P2（中长期）

11. **真正的 SubAgent 抽象**：独立 ReAct 循环、独立工具集、独立失败策略。
12. **Replan 机制**：工具失败后由 LLM 重新规划。
13. **结构化输出 fallback**：当 function call 不可用时启用 Markdown / JSON parser。
14. **代码瘦身**：拆分 `ChatViewModel` / `ChatActivity`。

---

## 7. 结论

当前代码具备一个现代 Agent 系统的“基础设施层”，但“控制层”仍是一个单循环骨架。Hermes 等成熟产品的核心优势——**多 Agent 协作、可恢复的 Human-in-the-loop、上下文预算管理、自动重规划**——在本项目中或缺失、或未接入。

建议按 P0 → P1 → P2 的顺序推进：先把单循环的边界情况（压缩、人工回环、失败检测）补齐，再演进为真正的 Orchestrator + SubAgent 架构。
