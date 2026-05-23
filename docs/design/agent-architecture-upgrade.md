# Agent 架构升级设计文档

> **状态**: Draft
> **日期**: 2026-05-23
> **分支**: task/add-ui-tree-accessibility-1748016000

---

## 1. 问题陈述

当前 `core/agent/executor/` 中的 `LocalToolAgent`、`ToolExecutorAgent`、`McpToolAgent` 更像是 handler/dispatcher，而不是真正的子智能体。它们只负责单次工具调用的执行，没有独立的推理循环。

入口 `ReActAgent` 在分析后"委托"给某个 executor，但 executor 只执行一步就返回，所有推理都在主 agent 循环中完成。这导致：

1. **子 agent 无自主性** — 不能多步推理，不能自主选择和组合工具
2. **主 agent 上下文膨胀** — 所有工具调用细节都在主 agent 的 scratchpad 中
3. **无法并行** — 无法同时派发多个独立任务
4. **无法协同** — 子 agent 间无法串行依赖或并行汇聚

---

## 2. 目标架构

采用 Claude Code 风格的 **Orchestrator + SubAgent** 架构：

- **OrchestratorAgent**（主编排器）：TAO 循环，看到"能力域描述"而非具体工具，通过 `spawn_agent` 委派任务
- **SubAgent**（子 agent）：独立 ReAct 循环，看到具体工具定义，自主多步执行，完成后返回结果摘要
- **两层限制**：子 agent 不能再 spawn 子 agent

---

## 3. 核心概念模型

### AgentAction

```kotlin
sealed class AgentAction {
    // 主 agent 专用：委派单个子 agent
    data class SpawnAgent(
        val prompt: String,
        val toolScope: ToolScope,
        val maxSteps: Int = 10
    ) : AgentAction()

    // 主 agent 专用：并行委派多个子 agent
    data class SpawnParallel(
        val agents: List<SpawnAgent>
    ) : AgentAction()

    // 子 agent 专用：直接调用工具
    data class ToolCall(
        val tool: String,
        val args: Map<String, Any?>
    ) : AgentAction()

    // 主/子 agent 共用：结束
    data class Finish(
        val answer: String
    ) : AgentAction()
}
```

### ToolScope

```kotlin
enum class ToolScope {
    LOCAL,  // 本地设备工具（LocalToolCenter）
    MCP,    // 外部 MCP 服务
    ALL     // 全部工具
}
```

### 子 agent 任务与结果

```kotlin
data class SubAgentTask(
    val prompt: String,
    val toolScope: ToolScope,
    val maxSteps: Int = 10,
    val timeoutMs: Long = 180_000
)

data class SubAgentResult(
    val summary: String,
    val toolCalls: List<ResponseToolCall>,
    val steps: List<ReActStep>,
    val tokensUsed: Int,
    val success: Boolean,
    val agentIndex: Int? = null  // 并行时标识
)
```

---

## 4. 组件架构

```
┌─────────────────────────────────────────────────────────┐
│                    OrchestratorAgent                     │
│         （主编排器，原 ReActAgent 重构）                  │
│                                                         │
│  ┌──────────┐ ┌──────────┐ ┌────────────┐ ┌──────────┐ │
│  │ Planner  │ │ Reviewer │ │Summarizer  │ │SubAgent  │ │
│  │          │ │          │ │            │ │ Spawner  │ │
│  └──────────┘ └──────────┘ └────────────┘ └────┬─────┘ │
└────────────────────────────────────────────────┼────────┘
                                                 │ 创建
                                                 ▼
┌─────────────────────────────────────────────────────────┐
│                      SubAgent                            │
│           （独立 ReAct 循环的子 agent）                   │
│                                                         │
│  ┌──────────┐ ┌──────────┐ ┌────────────────┐          │
│  │SubPlanner│ │SubReviewer│ │ ToolExecutor   │          │
│  │          │ │(规则驱动) │ │ (工具直接执行) │          │
│  └──────────┘ └──────────┘ └───────┬────────┘          │
└────────────────────────────────────┼────────────────────┘
                                     │ 调用
                          ┌──────────┴──────────┐
                          ▼                      ▼
                   LocalToolCenter          MCPManager
                   （不变）                 （不变）
```

### 各组件职责

| 组件 | 职责 | 变化 |
|------|------|------|
| **OrchestratorAgent** | 主编排器，TAO 循环，决定 spawn_agent 或 finish | 由 ReActAgent 重构 |
| **OrchestratorPlanner** | 主 agent prompt 构建、LLM 调用、输出解析 | 由 ReActPlanner 重构 |
| **SubAgentSpawner** | 创建 SubAgent，注入工具集，启动运行，收集结果 | **新增** |
| **SubAgent** | 独立 ReAct 循环，自主选择工具、多步执行 | **新增** |
| **SubAgentPlanner** | 子 agent prompt 构建、LLM 调用、工具调用解析 | **新增** |
| **ToolExecutor** | 直接执行单个工具调用 | **新增**，替代 ToolExecutorAgent |
| **ToolRegistry** | 管理工具定义，按 ToolScope 过滤 | 由 AgentRegistry 重构 |
| **ReActReviewer** | 审查每步结果（主/子共用） | 保留 |
| **ReActSummarizer** | 最终回复润色（仅主 agent） | 保留 |

---

## 5. 执行流程

### 典型流程（串行依赖）

```
用户: "帮我打开微信搜索附近的奶茶店"
│
▼
OrchestratorAgent Step 1:
  thought: "需要多步设备操作"
  action: spawn_agent(prompt="打开微信，搜索'附近奶茶店'", scope=LOCAL, steps=10)
  │
  ├── SubAgent Step 1: captureScreen → 分析屏幕
  ├── SubAgent Step 2: launchApp(微信) → 成功
  ├── SubAgent Step 3: captureScreen → 找到搜索框
  ├── SubAgent Step 4: tap(540, 88)
  ├── SubAgent Step 5: inputText("附近奶茶店")
  └── SubAgent Step 6: finish → "已搜索，显示8家奶茶店"
  │
  observation: "已打开微信并搜索'附近奶茶店'，显示8家结果"
│
OrchestratorAgent Step 2:
  thought: "任务完成"
  action: finish("已帮你在微信搜索了附近的奶茶店，共找到8家")
```

### 并行执行流程

```
用户: "对比北京和上海的天气"
│
OrchestratorAgent Step 1:
  thought: "两个查询互不依赖，可以并行"
  action: spawn_parallel([
    {prompt="查询北京天气", scope=LOCAL, steps=5},
    {prompt="查询上海天气", scope=LOCAL, steps=5}
  ])
  │
  ├── SubAgent A: getWeather("北京") → "晴 32°C"
  └── SubAgent B: getWeather("上海") → "阴 26°C"
  │
  observation: "[子agent 1] 北京: 晴 32°C  [子agent 2] 上海: 阴 26°C"
│
OrchestratorAgent Step 2:
  action: finish("北京晴天32°C，上海阴天26°C，北京比上海热6度")
```

### 多子 agent 协同（串行依赖 + 上下文传递）

```
用户: "查天气，然后在日历创建明天跑步提醒，备注写天气"
│
OrchestratorAgent Step 1:
  action: spawn_agent(prompt="查询明天本地天气", scope=LOCAL)
  observation: "明天晴，25°C，适合户外运动"
│
OrchestratorAgent Step 2:
  action: spawn_agent(
    prompt="创建日历提醒：明天7:00跑步。备注：天气晴25°C适合户外",  ← A的结果注入
    scope=LOCAL
  )
  observation: "已创建明天7:00跑步提醒"
│
OrchestratorAgent Step 3:
  action: finish("已查询天气并创建跑步提醒")
```

**核心机制**：主 agent 把前一个子 agent 的 observation 自然纳入 scratchpad，Planner 生成下一个子 agent 的 prompt 时引用结果，实现串行依赖的上下文传递。

---

## 6. 超时与错误处理

| 场景 | 策略 |
|------|------|
| 子 agent 总超时（默认 3 分钟） | `withTimeoutOrNull` 包裹，返回部分结果 + 超时说明 |
| 子 agent 达到 maxSteps | 汇总已完成步骤，返回部分结果 |
| 子 agent 单步工具超时 | 沿用 Reviewer 逻辑（Retry → Replan） |
| 子 agent 内部异常 | catch 后返回错误描述给主 agent |
| 并行中某个子 agent 超时/失败 | 不等待，返回已完成结果 + 失败标记 |
| 主 agent 收到失败结果 | 主 agent 可 spawn 新子 agent 重试或 finish 报告失败 |

---

## 7. Prompt 设计

### 主 agent（OrchestratorAgent）System Prompt

主 agent 看到**能力域摘要**，而非具体工具参数：

```markdown
{{locationTimeSection}}

你是一个任务编排器。你的职责是理解用户需求，将任务分解并委派给子 agent 执行。

{{memorySection}}
{{toolContextSection}}

## 可用能力域

### local — 本地设备操作
{{localToolSummary}}
状态: {{localStatusContext}}
{{localSkill}}

### mcp — 外部MCP服务
{{mcpToolSummary}}
{{mcpSkill}}

## 你的行动方式

每步输出 JSON：

### 委派子 agent
{"thought": "...", "action": {"type": "spawn_agent", "prompt": "...", "tool_scope": "local", "max_steps": 10}}

### 并行委派
{"thought": "...", "action": {"type": "spawn_parallel", "agents": [...]}}

### 直接回答
{"thought": "...", "action": {"type": "finish", "answer": "..."}}

## 编排规则
1. 复杂任务拆分成独立子任务
2. 子 agent 无法看到对话历史，prompt 中必须包含所有必要信息
3. B 依赖 A 的结果时，先 spawn A，拿到结果后将其写入 B 的 prompt
4. 无依赖关系的任务用 spawn_parallel 并行执行
5. 简单问题直接 finish，不要过度分解
```

### 子 agent（SubAgent）System Prompt

子 agent 看到**具体工具定义**：

```markdown
你是一个任务执行 agent。通过调用工具完成分配的任务。

## 你的任务
{{taskPrompt}}

## 可用工具
{{toolDefinitions}}

## 执行规则
每步输出 JSON：

### 调用工具
{"thought": "...", "action": {"type": "tool_call", "tool": "工具名", "args": {...}}}

### 任务完成
{"thought": "...", "action": {"type": "finish", "answer": "结果摘要"}}

## 要求
1. 每步操作后观察结果，决定下一步
2. 遇到错误时尝试替代方案
3. 完成后立即 finish
4. finish 的 answer 包含关键结果数据
```

---

## 8. 回调机制

```kotlin
interface AgentCallback {
    // 主 agent 回调（保留）
    fun onThought(stepIndex: Int, thought: String)
    fun onActionStart(stepIndex: Int, action: AgentAction)
    fun onObservation(stepIndex: Int, observation: String)
    fun onFinish(output: AgentOutput)

    // 子 agent 回调（新增，有默认空实现）
    fun onSubAgentStart(stepIndex: Int, task: SubAgentTask) {}
    fun onSubAgentProgress(stepIndex: Int, subStep: Int, thought: String) {}
    fun onSubAgentToolCall(stepIndex: Int, toolName: String, args: String) {}
    fun onSubAgentResult(stepIndex: Int, result: SubAgentResult) {}

    // 并行子 agent 回调（新增）
    fun onParallelStart(stepIndex: Int, tasks: List<SubAgentTask>) {}
    fun onParallelProgress(stepIndex: Int, agentIndex: Int, subStep: Int, thought: String) {}
    fun onParallelResult(stepIndex: Int, results: List<SubAgentResult>) {}
}
```

---

## 9. 文件结构

### 新包结构

```
core/agent/
├── BaseAgent.kt                        # 保留
├── model/
│   ├── AgentModels.kt                  # 重构：AgentAction 新增 SpawnAgent/SpawnParallel
│   ├── AgentCallback.kt                # 扩展：新增子 agent 回调
│   ├── AgentConfig.kt                  # 扩展：新增子 agent 配置
│   ├── SubAgentTask.kt                 # 新增
│   └── SubAgentResult.kt              # 新增
├── orchestrator/                        # 新增（原 react/ 重构）
│   ├── OrchestratorAgent.kt
│   ├── OrchestratorPlanner.kt
│   ├── OrchestratorPromptBuilder.kt
│   └── OrchestratorOutputParser.kt
├── sub/                                 # 新增
│   ├── SubAgent.kt
│   ├── SubAgentSpawner.kt
│   ├── SubAgentPlanner.kt
│   ├── SubAgentPromptBuilder.kt
│   └── SubAgentOutputParser.kt
├── tool/                                # 新增（原 executor/ 重构）
│   ├── ToolExecutor.kt
│   ├── ToolRegistry.kt
│   └── ToolScope.kt
├── react/                               # 保留共享组件
│   ├── ReActReviewer.kt
│   ├── ReActSummarizer.kt
│   └── ReActLLMCaller.kt
├── skill/                               # 保留不变
│   ├── AgentSkillLoader.kt
│   ├── Skill.kt
│   └── SkillRegistry.kt
└── executor/                            # 删除整个包
    ├── ToolExecutorAgent.kt
    ├── LocalToolAgent.kt
    ├── McpToolAgent.kt
    └── AgentRegistry.kt
```

### Hilt DI 变化

```kotlin
// 删除
@Singleton LocalToolAgent
@Singleton McpToolAgent
@Singleton AgentRegistry
@Singleton ReActAgent

// 新增
@Singleton ToolExecutor          // 注入 LocalToolCenter + MCPManager
@Singleton ToolRegistry          // 注入 ToolExecutor
@Singleton SubAgentSpawner       // 注入 ToolRegistry + ReActLLMCaller + ReActReviewer
@Singleton OrchestratorAgent     // 注入 OrchestratorPlanner + SubAgentSpawner + Reviewer + Summarizer
```

`SubAgent` **不是** Singleton，每次 spawn 创建新实例。

---

## 10. 迁移策略

### 外部消费者（仅 3 个文件）

| 文件 | 当前引用 | 迁移后引用 |
|------|----------|------------|
| `ReActChatCoordinator.kt` | ReActAgent | OrchestratorAgent |
| `AppModule.kt` | ReActAgent | OrchestratorAgent + 新依赖 |
| `ReActPromptRuntime.kt` | ToolExecutorAgent | ToolRegistry |

### 分阶段迁移

```
Phase 1: 基础层（无破坏性）
  1.1 新增 SubAgentTask, SubAgentResult
  1.2 扩展 AgentAction（新增 SpawnAgent, SpawnParallel）
  1.3 扩展 AgentCallback
  1.4 新增 ToolScope

Phase 2: 工具层（替代 executor/）
  2.1 新增 ToolExecutor
  2.2 新增 ToolRegistry
  2.3 验证：独立执行工具调用

Phase 3: 子 agent 层
  3.1 新增 SubAgentOutputParser
  3.2 新增 SubAgentPromptBuilder
  3.3 新增 SubAgentPlanner
  3.4 新增 SubAgent
  3.5 新增 SubAgentSpawner
  3.6 验证：独立完成工具调用任务

Phase 4: 编排层
  4.1 新增 OrchestratorOutputParser
  4.2 新增 OrchestratorPromptBuilder
  4.3 新增 OrchestratorPlanner
  4.4 新增 OrchestratorAgent
  4.5 验证：端到端 spawn + 执行

Phase 5: 接入层适配
  5.1 修改 AppModule.kt
  5.2 修改 ReActChatCoordinator.kt
  5.3 修改 ReActPromptRuntime.kt
  5.4 端到端验证

Phase 6: 清理
  6.1 删除 executor/ 整个包
  6.2 删除 AgentAction.Delegate
  6.3 清理无用 import
  6.4 新增 prompt 模板文件
```

### 向后兼容

| 项目 | 策略 |
|------|------|
| AgentOutput | 保持不变，UI 层无感 |
| AgentInput | 保持不变 |
| AgentConfig | 扩展，新字段有默认值 |
| AgentCallback | 扩展，新方法有默认空实现 |

---

## 11. 风险与缓解

| 风险 | 缓解措施 |
|------|----------|
| 子 agent 循环失控 | maxSteps 硬限制 + timeoutMs 兜底 |
| 主 agent 过度分解简单任务 | prompt 明确"简单问题直接 finish" |
| token 消耗翻倍 | 子 agent 用更短 system prompt，监控 tokensUsed |
| 并行子 agent 竞争设备资源 | ToolExecutor 内部 Mutex 保护设备操作 |

---

## 12. 文件变更汇总

| 操作 | 文件数 | 说明 |
|------|--------|------|
| 新增 | 9 | orchestrator/ 4 + sub/ 5 |
| 重构 | 4 | AgentModels, AgentCallback, AgentConfig, ReActPromptRuntime |
| 保留 | 5 | BaseAgent, ReActReviewer, ReActSummarizer, ReActLLMCaller, skill/* |
| 删除 | 4 | executor/ 整个包 |
| 模板 | 2 | orchestrator_system + subagent_system |
| 外部适配 | 3 | AppModule, ReActChatCoordinator, ReActPromptRuntime |
