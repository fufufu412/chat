# Agent 架构渐进式增强设计文档

> **日期**: 2026-05-31
> **目标**: 将当前 Agent 架构从原型级提升至可稳定迭代、可观测、可测试的生产级水平
> **范围**: 测试基础设施 → 可观测性 → 可靠性 → 配置外部化

---

## 1. 当前架构现状

### 1.1 架构模式

当前采用 **Planner-Executor-Reviewer (PER)** 三层架构：

```
┌─────────────────────────────────────────────────────────┐
│                  OrchestratorAgent                       │
│  ┌─────────────┐  ┌─────────────┐  ┌─────────────────┐ │
│  │   Planner   │→ │   Executor  │→ │    Reviewer     │ │
│  │ (planBatch)│  │  (execute)  │  │ (review/replan) │ │
│  └──────┬──────┘  └──────┬──────┘  └─────────────────┘ │
│         │                │                               │
│    ExecutionPlan    AgentGateway                       │
│    (多步计划)        (路由到各 Handler)                  │
└─────────────────────────────────────────────────────────┘
```

**SubAgent 层级**（ReAct 循环 + 状态机）：

```
┌─────────────────────────────────────────┐
│              SubAgent                    │
│  ┌─────────────────────────────────┐     │
│  │  State Machine (SubAgentState) │     │
│  │  CREATED → PLANNING → EXECUTING│     │
│  │     → REVIEWING → (loop/term)  │     │
│  └─────────────────────────────────┘   │
│  1. LLM call → decode tool_calls      │
│  2. Execute tool(s) via ToolExecutor  │
│  3. Review result → Continue/Replan   │
│  4. Loop or Finish                      │
└─────────────────────────────────────────┘
```

### 1.2 核心文件清单

| 层级 | 文件 | 职责 | 行数 |
|------|------|------|------|
| Orchestrator | `OrchestratorAgent.kt` | 主编排器，协调 PER 三阶段 | ~325 |
| Orchestrator | `OrchestratorPlanner.kt` | 批量生成 ExecutionPlan | ~200 |
| Orchestrator | `OrchestratorExecutor.kt` | 路由执行到 AgentGateway | ~175 |
| Orchestrator | `OrchestratorReviewer.kt` | 结果审查与终止判断 | ~85 |
| Gateway | `AgentGateway.kt` | 协议检测→验证→路由→格式化 | ~200 |
| SubAgent | `SubAgent.kt` | ReAct 循环执行（legacy） | ~300 |
| SubAgent | `SubAgentStatefulExecutor.kt` | 状态机驱动的执行器 | ~250 |
| SubAgent | `SubAgentStateMachine.kt` | 显式状态机引擎 | ~200 |
| Tool | `ToolExecutor.kt` | 本地/MCP 工具执行 | ~165 |
| Tool | `ToolCircuitBreaker.kt` | 熔断器（基础实现） | ~80 |
| Tool | `ToolRiskAssessor.kt` | 上下文感知风险评估 | ~120 |
| LLM | `DefaultLLMConnector.kt` | HTTP 调用 + 基础重试 | ~210 |
| LLM | `LLMConnector.kt` | 接口定义 | ~60 |
| LLM | `SharedHttpClient.kt` | OkHttp 单例 | ~50 |

### 1.3 关键发现

**优势：**
- 清晰的 PER 分层，职责分离良好
- 支持双协议（Markdown V1 / ToolCall V2）
- 状态机驱动的 SubAgent 执行
- 基础熔断器和风险评估

**关键差距：**

| 维度 | 现状 | 生产级要求 |
|------|------|-----------|
| 测试 | 零覆盖，仅 `ExampleUnitTest` | 核心流程 80%+ 覆盖 |
| 可观测性 | 仅 `Log.d` | 结构化日志 + 指标 + 追踪 |
| 错误恢复 | 固定2次重试，无退避 | 指数退避 + 熔断 + 降级 |
| 配置 | 大量硬编码常量 | 外部化 + 热更新 |
| LLM 回退 | 单 provider，Anthropic 占位 | 多 provider 回退链 |

---

## 2. 设计方案

### 2.1 总体架构

```
┌─────────────────────────────────────────────────────────────┐
│                    Agent Architecture Enhancement            │
├─────────────────────────────────────────────────────────────┤
│  Phase 1: 测试基础设施                                         │
│    ├─ MockLLMConnector → 可编程 LLM 响应                      │
│    ├─ MockToolRegistry → 模拟工具执行                       │
│    └─ Core Tests → PER 流程、ReAct 循环测试                   │
├─────────────────────────────────────────────────────────────┤
│  Phase 2: 可观测性                                             │
│    ├─ AgentMetrics → 延迟/成功率/token 指标                   │
│    ├─ AgentLogger → 结构化日志接口                            │
│    └─ InMemoryMetrics → 内存指标收集器                        │
├─────────────────────────────────────────────────────────────┤
│  Phase 3: 可靠性增强                                           │
│    ├─ RetryPolicy → 指数退避 + 抖动                           │
│    ├─ FallbackLLMConnector → Provider 回退链                  │
│    └─ EnhancedCircuitBreaker → 基于失败率的动态阈值           │
├─────────────────────────────────────────────────────────────┤
│  Phase 4: 配置外部化                                           │
│    ├─ AgentConfigProvider → 配置加载接口                      │
│    ├─ SharedPreferencesConfig → 本地持久化实现              │
│    └─ RuntimeConfigUpdate → 热更新支持                       │
└─────────────────────────────────────────────────────────────┘
```

### 2.2 Phase 1: 测试基础设施

#### 2.2.1 MockLLMConnector

**位置**: `app/src/test/java/com/example/chat/core/agent/testutil/MockLLMConnector.kt`

**职责**: 模拟 LLM 调用，支持预设响应序列

```kotlin
class MockLLMConnector : LLMConnector {
    private val responses = mutableListOf<ChatCompletionResponse>()
    private var callIndex = 0

    fun enqueueResponse(response: ChatCompletionResponse) { ... }
    fun enqueueToolCall(toolName: String, args: Map<String, Any>) { ... }
    fun enqueueFinish(answer: String) { ... }
    fun verifyCallCount(expected: Int): Boolean { ... }
}
```

#### 2.2.2 MockToolRegistry

**位置**: `app/src/test/java/com/example/chat/core/agent/testutil/MockToolRegistry.kt`

**职责**: 模拟工具注册表，支持预设工具行为

```kotlin
class MockToolRegistry : ToolRegistry {
    private val tools = mutableMapOf<String, MockTool>()

    fun registerMockTool(name: String, result: String) { ... }
    fun registerFailingTool(name: String, error: String) { ... }
    fun verifyToolCalled(name: String, times: Int = 1): Boolean { ... }
}
```

#### 2.2.3 核心测试用例

**位置**: `app/src/test/java/com/example/chat/core/agent/OrchestratorAgentTest.kt`

测试场景：
1. **简单对话** → Planner 直接 Finish，不走 Executor
2. **单步工具调用** → Planner SpawnAgent → SubAgent 执行工具 → Finish
3. **多步计划** → Planner 生成 3 步计划 → Executor 依次执行
4. **失败重试** → 工具失败 → Reviewer 拦截 → Replan → 成功
5. **最大步数限制** → 循环检测 → 终止并返回部分结果

### 2.3 Phase 2: 可观测性

#### 2.3.1 AgentMetrics 接口

**位置**: `app/src/main/java/com/example/chat/core/agent/observability/AgentMetrics.kt`

```kotlin
interface AgentMetrics {
    fun recordPlannerLatency(durationMs: Long)
    fun recordExecutorLatency(durationMs: Long)
    fun recordTokenUsage(tokens: Int, phase: String)
    fun recordToolSuccess(toolName: String)
    fun recordToolFailure(toolName: String, error: String)
    fun recordReplan(reason: String)
    fun recordSessionTermination(reason: String, steps: Int)
}
```

#### 2.3.2 InMemoryMetrics

**位置**: `app/src/main/java/com/example/chat/core/agent/observability/InMemoryMetrics.kt`

- 内存存储，支持按时间窗口聚合
- 提供 `getSummary(): MetricsSummary` 用于调试

#### 2.3.3 AgentLogger

**位置**: `app/src/main/java/com/example/chat/core/agent/observability/AgentLogger.kt`

```kotlin
interface AgentLogger {
    fun logAgentEvent(event: AgentEvent, context: Map<String, Any> = emptyMap())
    fun logPlannerDecision(plan: ExecutionPlan, context: Map<String, Any>)
    fun logToolExecution(toolName: String, result: ToolExecuteResult, durationMs: Long)
}
```

### 2.4 Phase 3: 可靠性增强

#### 2.4.1 RetryPolicy

**位置**: `app/src/main/java/com/example/chat/core/agent/reliability/RetryPolicy.kt`

```kotlin
data class RetryPolicy(
    val maxRetries: Int = 3,
    val baseDelayMs: Long = 500,
    val maxDelayMs: Long = 8000,
    val backoffMultiplier: Double = 2.0,
    val jitterFactor: Double = 0.1
) {
    fun calculateDelay(attempt: Int): Long { ... }
}
```

#### 2.4.2 FallbackLLMConnector

**位置**: `app/src/main/java/com/example/chat/core/agent/reliability/FallbackLLMConnector.kt`

```kotlin
class FallbackLLMConnector(
    private val primary: LLMConnector,
    private val fallback: LLMConnector,
    private val metrics: AgentMetrics
) : LLMConnector {
    // primary 失败时自动切换到 fallback
}
```

#### 2.4.3 EnhancedCircuitBreaker

增强现有 `ToolCircuitBreaker`：
- 基于失败率的动态阈值（当前是固定阈值）
- 半开状态支持探测恢复
- 更细粒度的熔断策略

### 2.5 Phase 4: 配置外部化

#### 2.5.1 AgentConfigProvider

**位置**: `app/src/main/java/com/example/chat/core/agent/config/AgentConfigProvider.kt`

```kotlin
interface AgentConfigProvider {
    fun getMaxSteps(): Int
    fun getMaxReplans(): Int
    fun getTimeoutMs(): Long
    fun getContextCharBudget(): Int
    fun subscribeToChanges(callback: () -> Unit)
}
```

#### 2.5.2 SharedPreferencesConfig

- 从 `SharedPreferences` 加载配置
- 支持运行时热更新
- 默认值与当前硬编码值保持一致

---

## 3. 数据流与依赖关系

### 3.1 新增模块依赖图

```
observability/
  ├─ AgentMetrics (interface)
  ├─ InMemoryMetrics (impl)
  └─ AgentLogger (interface)

reliability/
  ├─ RetryPolicy (data class)
  └─ FallbackLLMConnector (impl)

config/
  ├─ AgentConfigProvider (interface)
  └─ SharedPreferencesConfig (impl)

testutil/
  ├─ MockLLMConnector
  └─ MockToolRegistry
```

### 3.2 与现有代码的集成点

| 现有组件 | 集成方式 | 改动量 |
|---------|---------|--------|
| `OrchestratorAgent` | 注入 `AgentMetrics` + `AgentLogger` | 小（添加记录点） |
| `OrchestratorPlanner` | 注入 `RetryPolicy` | 小（替换重试逻辑） |
| `DefaultLLMConnector` | 可选包装 `FallbackLLMConnector` | 中（新增类） |
| `ToolCircuitBreaker` | 增强为动态阈值 | 中（修改现有逻辑） |
| `AgentConfig` | 改为从 `AgentConfigProvider` 获取 | 中（修改构造函数） |

---

## 4. 验收标准

### 4.1 Phase 1 验收

- [ ] `MockLLMConnector` 可以模拟至少 5 种不同的 LLM 响应模式
- [ ] `MockToolRegistry` 可以模拟工具成功、失败、延迟
- [ ] `OrchestratorAgentTest` 覆盖：简单对话、单步工具、多步计划、失败重试、最大步数
- [ ] 测试可以在 CI 中运行（`./gradlew test` 通过）

### 4.2 Phase 2 验收

- [ ] `AgentMetrics` 记录 planner/executor 延迟
- [ ] `AgentMetrics` 记录 token 消耗（按 phase 分类）
- [ ] `AgentMetrics` 记录工具成功率
- [ ] `AgentLogger` 输出结构化日志（JSON 格式）
- [ ] 提供 `getSummary()` 可在运行时查看指标

### 4.3 Phase 3 验收

- [ ] `RetryPolicy` 实现指数退避 + 抖动
- [ ] `FallbackLLMConnector` 在 primary 失败时自动切换
- [ ] `EnhancedCircuitBreaker` 支持基于失败率的动态阈值
- [ ] 熔断器半开状态支持探测恢复

### 4.4 Phase 4 验收

- [ ] `AgentConfigProvider` 支持从 SharedPreferences 加载
- [ ] 配置变更时触发回调
- [ ] 所有硬编码常量改为从配置获取
- [ ] 默认值与当前行为一致

---

## 5. 风险与注意事项

### 5.1 风险

| 风险 | 可能性 | 影响 | 缓解措施 |
|------|--------|------|---------|
| 测试编写耗时超预期 | 中 | Phase 1 延期 | 先覆盖核心路径，边缘 case 后续补充 |
| 配置外部化引入兼容性问题 | 低 | 现有功能异常 | 默认值保持与当前一致 |
| 可观测性代码影响性能 | 低 | 延迟增加 | 使用异步记录，避免阻塞主流程 |

### 5.2 设计原则

- **最小修改原则**：每个 Phase 独立，不破坏现有功能
- **接口优先**：新增功能通过接口注入，不修改现有类签名
- **向后兼容**：所有改动保持向后兼容
- **渐进式**：每个 Phase 完成后可独立验证

---

## 6. 后续建议

1. **Phase 5（可选）**: 引入完整的分布式追踪（OpenTelemetry）
2. **Phase 6（可选）**: 远程配置中心（Firebase Remote Config）
3. **Phase 7（可选）**: A/B 测试框架

---

*文档版本: v1.0*
*作者: Claude*
*日期: 2026-05-31*
