# ReActAgent 拆分设计：Planner / Reviewer / Summarizer

> 日期：2026-05-22
> 状态：设计完成，待实现

## 1. 背景与动机

当前 `ReActAgent`（366行）承担了过多职责：

- T-A-O 推理循环（plan）
- 工具派发执行（execute）
- 结果润色（summarize）
- LLM 调用（callLLM）
- 输出解析（parseReActOutput）

**问题**：
1. 缺少执行后的质量审查机制 — 工具返回错误/空结果时，直接进入下一步或结束，无法重试或调整策略
2. 单文件过大，推理/审查/润色三种关注点耦合在一起
3. 无法独立测试各阶段逻辑

**目标**：拆分为 Planner、Reviewer、Summarizer 三个职责类，ReActAgent 退化为瘦编排器。

## 2. 架构总览

### 2.1 文件结构

```
core/agent/react/
├── ReActAgent.kt              ← 瘦编排器（重构）
├── ReActPlanner.kt            ← 新增：推理规划
├── ReActReviewer.kt           ← 新增：每步审查
├── ReActSummarizer.kt         ← 新增：结果润色
├── ReActPromptBuilder.kt      ← 保持不变
├── ReActLLMCaller.kt          ← 新增：公共 LLM 调用
└── ReActOutputParser.kt       ← 新增：公共输出解析
```

### 2.2 依赖关系

```
ReActAgent（编排器）
├── ReActPlanner
│   ├── ReActPromptBuilder
│   ├── ReActLLMCaller
│   └── ReActOutputParser
├── ReActReviewer（无外部依赖）
├── ReActSummarizer
│   ├── ReActPromptBuilder
│   └── ReActLLMCaller
├── AgentRegistry（工具派发）
└── Gson（序列化）
```

### 2.3 执行流程

```
ReActAgent.run(input, config, callback)
│
├─ for stepIndex in 1..maxSteps:
│   │
│   ├─ Planner.plan(input, agents, config, scratchpad, stepIndex)
│   │   → PlanResult { thought, action, tokensUsed }
│   │
│   ├─ if action == Finish → break → Summarizer
│   │
│   ├─ executeDelegate(action)
│   │   → observation: String
│   │
│   ├─ Reviewer.review(thought, action, observation, scratchpad)
│   │   → ReviewDecision
│   │      ├─ Continue        → 记录step，继续下一轮
│   │      ├─ Retry(reason)   → 重新执行同一工具（最多1次）
│   │      └─ Replan(feedback)→ 失败+反馈写入scratchpad，下一轮Planner自动调整
│   │
│   └─ 记录 ReActStep + callback 通知
│
└─ Summarizer.summarize(rawAnswer, role, locationInfo)
    → finalAnswer: String
```

## 3. 数据模型

### 3.1 新增模型

```kotlin
// PlanResult — ReActPlanner 的输出
data class PlanResult(
    val thought: String,
    val action: AgentAction?,   // null = 无法解析，作为 Finish 处理
    val tokensUsed: Int
)

// ReviewDecision — ReActReviewer 的输出
sealed class ReviewDecision {
    object Continue : ReviewDecision()
    data class Retry(val reason: String) : ReviewDecision()
    data class Replan(val feedback: String) : ReviewDecision()
}
```

### 3.2 现有模型（不变）

- `AgentInput` — 不变
- `AgentOutput` — 不变
- `AgentConfig` — 不变
- `AgentCallback` — 不变
- `ReActStep` — 不变
- `AgentAction` (Delegate / Finish) — 不变

## 4. 各组件详细设计

### 4.1 ReActLLMCaller

**职责**：封装 LLM 调用的公共逻辑（provider/key 读取、请求构建、响应解析）。

**来源**：从现有 `ReActAgent.callLLM()` (行 258-311) 直接提取。

```kotlin
@Singleton
class ReActLLMCaller @Inject constructor(
    private val preferencesStorage: PreferencesStorage,
    private val secureStorage: SecureStorage
) {
    suspend fun call(systemPrompt: String, userPrompt: String): LLMCallResult?

    data class LLMCallResult(val content: String, val tokensUsed: Int)
}
```

**实现**：逻辑与现有 `callLLM()` 完全一致，零改动搬迁。

### 4.2 ReActOutputParser

**职责**：解析 LLM 原始输出为结构化的 thought + action。

**来源**：从现有 `ReActAgent.parseReActOutput()` + `extractJson()` (行 313-361) 直接提取。

```kotlin
@Singleton
class ReActOutputParser @Inject constructor(private val gson: Gson) {
    fun parse(content: String): ParsedReActOutput

    data class ParsedReActOutput(val thought: String, val action: AgentAction?)
}
```

**实现**：逻辑与现有完全一致，零改动搬迁。

### 4.3 ReActPlanner

**职责**：构建 prompt → 调 LLM → 解析输出 → 返回 PlanResult。

```kotlin
@Singleton
class ReActPlanner @Inject constructor(
    private val promptBuilder: ReActPromptBuilder,
    private val llmCaller: ReActLLMCaller,
    private val outputParser: ReActOutputParser
) {
    suspend fun plan(
        input: AgentInput,
        agents: List<ToolExecutorAgent>,
        config: AgentConfig,
        scratchpad: List<ReActStep>,
        stepIndex: Int
    ): PlanResult
}
```

**plan() 逻辑**：
1. 调用 `promptBuilder.buildSystemPrompt(...)` 构建系统 prompt
2. 调用 `promptBuilder.buildUserPrompt(...)` 构建用户 prompt（scratchpad 中已包含 Reviewer 的审查反馈）
3. 调用 `llmCaller.call(systemPrompt, userPrompt)`
4. 调用 `outputParser.parse(content)` 解析输出
5. 返回 `PlanResult(thought, action, tokensUsed)`

**来源**：对应现有 `ReActAgent.run()` 中行 72-112 的逻辑。

### 4.4 ReActReviewer

**职责**：每步工具执行后，评估 observation 质量，决定下一步操作。

```kotlin
@Singleton
class ReActReviewer @Inject constructor() {
    // 跟踪每轮已重试的工具，避免无限重试
    private val retriedTools = mutableSetOf<String>()

    fun review(
        thought: String,
        action: AgentAction.Delegate,
        observation: String,
        scratchpad: List<ReActStep>
    ): ReviewDecision

    // 每次 ReActAgent.run() 开始时调用，重置重试记录
    fun reset()
}
```

**审查规则（第一版，规则驱动，不调 LLM）**：

| 条件 | 决策 | 说明 |
|------|------|------|
| observation 以 `"错误:"` 开头 且 该工具未重试过 | `Retry(reason)` | 网络抖动等临时错误，重试一次 |
| observation 以 `"错误:"` 开头 且 已重试过 | `Replan("工具执行失败: {observation}")` | 持续失败，让 Planner 换方案 |
| observation 为空或长度 < 5 | `Replan("工具返回空结果，请换用其他方式")` | 结果无意义 |
| observation 包含 `"需要授权"` | `Replan("工具需要用户授权，请换用其他方式或直接回答")` | 权限不足 |
| observation 包含 `"超时"` | `Replan("工具执行超时，请简化请求或换用其他方式")` | 超时 |
| 其他 | `Continue` | 正常继续 |

**reset() 时机**：ReActAgent.run() 入口处调用 `reviewer.reset()`，确保每次对话的重试记录独立。

### 4.5 ReActSummarizer

**职责**：对 ReAct 的 rawAnswer 进行角色风格润色。

**来源**：从现有 `ReActAgent.summarizeResult()` (行 228-256) 直接提取。

```kotlin
@Singleton
class ReActSummarizer @Inject constructor(
    private val promptBuilder: ReActPromptBuilder,
    private val llmCaller: ReActLLMCaller
) {
    suspend fun summarize(
        rawAnswer: String,
        role: BotRole,
        locationInfo: LocationInfo? = null
    ): String
}
```

**实现**：逻辑与现有 `summarizeResult()` 完全一致。

### 4.6 ReActAgent（重构后）

**职责**：纯编排。持有 Planner/Reviewer/Summarizer，驱动循环，管理工具派发和回调。

```kotlin
@Singleton
class ReActAgent @Inject constructor(
    @ApplicationContext private val context: Context,
    private val agentRegistry: AgentRegistry,
    private val planner: ReActPlanner,
    private val reviewer: ReActReviewer,
    private val summarizer: ReActSummarizer,
    private val gson: Gson
) : BaseAgent()
```

**保留在 ReActAgent 中的方法**：
- `run()` — 编排循环
- `executeDelegate()` — 工具派发（需要 AgentRegistry + toolExecutionCallback）

**从 ReActAgent 中移除的方法**：
- `callLLM()` → `ReActLLMCaller`
- `parseReActOutput()` + `extractJson()` → `ReActOutputParser`
- `summarizeResult()` → `ReActSummarizer`
- `LLMCallResult` 内部类 → `ReActLLMCaller.LLMCallResult`
- `ParsedReActOutput` 内部类 → `ReActOutputParser.ParsedReActOutput`

**编排循环核心逻辑**：

```kotlin
suspend fun run(input, config, toolExecutionCallback, agentCallback): AgentOutput {
    reviewer.reset()
    val steps = mutableListOf<ReActStep>()
    val allToolCalls = mutableListOf<ResponseToolCall>()
    var totalTokens = 0
    val scratchpad = mutableListOf<ReActStep>()
    val agents = agentRegistry.getAllAgents()

    for (stepIndex in 1..config.globalMaxSteps) {
        val stepStart = System.currentTimeMillis()

        // 1. Plan
        val planResult = planner.plan(input, agents, config, scratchpad, stepIndex)
        totalTokens += planResult.tokensUsed
        agentCallback?.onThought(stepIndex, planResult.thought)

        val action = planResult.action

        // 2. Finish 或无法解析
        if (action == null || action is AgentAction.Finish) {
            val answer = (action as? AgentAction.Finish)?.answer ?: planResult.thought
            val step = ReActStep(stepIndex, planResult.thought, action, null,
                System.currentTimeMillis() - stepStart)
            steps.add(step)
            val finalAnswer = summarizer.summarize(answer, input.role, input.locationInfo)
            val output = AgentOutput(finalAnswer, allToolCalls, steps, totalTokens)
            agentCallback?.onFinish(output)
            return output
        }

        // 3. Execute
        agentCallback?.onActionStart(stepIndex, action)
        val delegate = action as AgentAction.Delegate
        val timeoutMs = agentRegistry.getAgent(delegate.agent)
            ?.getTimeoutMs(delegate.tool) ?: ToolExecutorAgent.DEFAULT_TIMEOUT_MS
        val observation = withTimeoutOrNull(timeoutMs) {
            executeDelegate(delegate, allToolCalls, toolExecutionCallback)
        } ?: "错误: 工具执行超时"

        // 4. Review
        val decision = reviewer.review(planResult.thought, delegate, observation, scratchpad)

        when (decision) {
            is ReviewDecision.Continue -> {
                val step = ReActStep(stepIndex, planResult.thought, action, observation,
                    System.currentTimeMillis() - stepStart)
                steps.add(step)
                scratchpad.add(step)
                agentCallback?.onObservation(stepIndex, observation)
            }
            is ReviewDecision.Retry -> {
                val retryObservation = withTimeoutOrNull(timeoutMs) {
                    executeDelegate(delegate, allToolCalls, toolExecutionCallback)
                } ?: "错误: 工具执行超时"
                val step = ReActStep(stepIndex, planResult.thought, action, retryObservation,
                    System.currentTimeMillis() - stepStart)
                steps.add(step)
                scratchpad.add(step)
                agentCallback?.onObservation(stepIndex, retryObservation)
            }
            is ReviewDecision.Replan -> {
                val step = ReActStep(stepIndex, planResult.thought, action,
                    "${observation}\n[审查反馈] ${decision.feedback}",
                    System.currentTimeMillis() - stepStart)
                steps.add(step)
                scratchpad.add(step)
                agentCallback?.onObservation(stepIndex, observation)
            }
        }
    }

    // 超过最大步数
    val lastThought = steps.lastOrNull()?.thought ?: "抱歉，处理时间过长"
    val finalAnswer = summarizer.summarize(lastThought, input.role, input.locationInfo)
    return AgentOutput(finalAnswer, allToolCalls, steps, totalTokens)
}
```

## 5. 对外影响

### 5.1 不变的接口

- `ReActAgent.run()` 签名不变 — `ReActChatCoordinator` 无需改动
- `AgentInput` / `AgentOutput` / `AgentCallback` 不变
- `ReActPromptBuilder` 不变
- `ReActPromptRuntime` 不变

### 5.2 需要调整的位置

| 文件 | 改动 | 原因 |
|------|------|------|
| `ReActAgent.kt` | 重构 | 移除 callLLM/parse/summarize，注入 Planner/Reviewer/Summarizer |
| `AppModule.kt` | 可能无需改动 | 新增类均为 @Singleton + @Inject constructor，Hilt 自动识别 |

### 5.3 向后兼容

- `ReActAgent.run()` 的调用签名和返回类型完全不变
- `ReActChatCoordinator` 零改动
- `AgentRegistry` 零改动

## 6. 代码来源追溯

| 新文件 | 代码来源 | 改动程度 |
|--------|---------|---------|
| `ReActLLMCaller.kt` | `ReActAgent.callLLM()` 行 258-311 | 零改动搬迁 |
| `ReActOutputParser.kt` | `ReActAgent.parseReActOutput()` + `extractJson()` 行 313-361 | 零改动搬迁 |
| `ReActPlanner.kt` | `ReActAgent.run()` 行 72-112 的 prompt 构建+LLM 调用+解析 | 轻微重组 |
| `ReActSummarizer.kt` | `ReActAgent.summarizeResult()` 行 228-256 | 零改动搬迁 |
| `ReActReviewer.kt` | 全新逻辑 | 新增 |
| `ReActAgent.kt` | 保留 run() 编排 + executeDelegate() | 重构，删除已搬迁的方法 |
