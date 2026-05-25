# Agent 通信协议 Gateway 架构设计

## 概述

将编排器与子代理之间的 Markdown 文本协议升级为 **Gateway + 可插拔 Protocol** 架构，解决当前协议无版本标识、无法平滑演进、解析器与模板紧耦合的核心问题。

## 问题诊断

| 问题 | 影响 |
|------|------|
| 无版本标识 | 改协议必须同时改 prompt 模板和解析器，无法区分旧格式和解析错误 |
| 单版本无握手 | 运行中会话被迫接受新协议，无平滑过渡 |
| 字段扩展靠打补丁 | `id`/`depends_on` 后加的，没有正式扩展机制 |
| OrchestratorAgent 职责过重 | 解析、分发、DAG 执行、续接全堆在一个文件 |

## 架构总览

```
┌─────────────────────────────────────────────────┐
│                  OrchestratorAgent               │
│  (TAO 循环，每步调用 Planner 获取 LLM 输出)       │
└──────────────────────┬──────────────────────────┘
                       │ LLM 原始输出
                       ▼
┌─────────────────────────────────────────────────┐
│              AgentProtocol (可插拔)               │
│  ┌─────────────────┐  ┌──────────────────────┐  │
│  │ MarkdownV1Proto │  │  ToolCallV2Proto     │  │
│  │ (兼容旧格式)    │  │  (LLM function call) │  │
│  └─────────────────┘  └──────────────────────┘  │
│         decode(output) → AgentRequest            │
└──────────────────────┬──────────────────────────┘
                       │ AgentRequest (统一数据结构)
                       ▼
┌─────────────────────────────────────────────────┐
│              AgentGateway (网关)                  │
│  ├─ RequestValidator  (Schema 验证)              │
│  ├─ ActionRouter      (按 type 路由)             │
│  │    ├─ SpawnAgentHandler                       │
│  │    ├─ SpawnParallelHandler (含 DAG)           │
│  │    ├─ FinishHandler                           │
│  │    └─ AskUserHandler                          │
│  └─ ResponseFormatter (格式化结果)               │
└──────────────────────┬──────────────────────────┘
                       │ AgentResponse (统一返回)
                       ▼
              OrchestratorAgent 继续下一步
```

## 包结构

```
core/agent/
├── protocol/                    # 协议层
│   ├── AgentProtocol.kt        # 协议接口
│   ├── AgentRequest.kt         # 统一请求体
│   ├── AgentResponse.kt        # 统一响应体
│   ├── ProtocolRegistry.kt     # 协议注册表
│   ├── markdown/               # V1 Markdown 协议
│   │   └── MarkdownV1Protocol.kt
│   └── toolcall/               # V2 ToolCall 协议（Phase 2）
│       └── ToolCallV2Protocol.kt
├── gateway/                     # 网关层
│   ├── AgentGateway.kt         # 网关入口
│   ├── RequestValidator.kt     # 请求验证
│   ├── ActionRouter.kt         # 动作路由
│   ├── ResponseFormatter.kt    # 响应格式化
│   └── handler/                # 独立处理器
│       ├── SpawnAgentHandler.kt
│       ├── SpawnParallelHandler.kt
│       ├── DAGExecutor.kt      # 从 OrchestratorAgent 提取
│       ├── FinishHandler.kt
│       └── AskUserHandler.kt
├── orchestrator/               # 精简为纯 TAO 循环
├── sub/                        # 不变
├── parser/                     # Phase 1 保留为 MarkdownV1Protocol 内部实现
│   └── MarkdownActionParser.kt
└── ...
```

## Protocol 层设计

### AgentRequest（统一请求体）

```kotlin
data class AgentRequest(
    val protocolVersion: String,          // "markdown-v1" / "toolcall-v2"
    val thought: String?,                 // 思考过程
    val confidence: Float?,               // 0.0-1.0
    val action: RequestAction             // 具体动作
)

sealed class RequestAction {
    data class SpawnAgent(
        val skillId: String,
        val prompt: String,
        val maxSteps: Int = 10
    ) : RequestAction()

    data class SpawnParallel(
        val agents: List<AgentSpec>
    ) : RequestAction()

    data class Finish(
        val answer: String
    ) : RequestAction()

    data class AskUser(
        val question: String,
        val options: List<String>? = null,
        val context: String? = null
    ) : RequestAction()
}

data class AgentSpec(
    val id: String? = null,               // DAG 标识
    val skillId: String,
    val prompt: String,
    val maxSteps: Int = 10,
    val dependsOn: List<String> = emptyList()
)
```

### AgentResponse（统一响应体）

```kotlin
data class AgentResponse(
    val success: Boolean,
    val results: List<AgentResultEntry>,
    val error: String? = null
)

data class AgentResultEntry(
    val agentId: String?,
    val skillId: String,
    val summary: String,
    val status: ResultStatus
)

enum class ResultStatus { SUCCESS, FAILED, TIMEOUT }
```

### AgentProtocol 接口

```kotlin
interface AgentProtocol {
    val version: String

    fun decode(llmOutput: String): AgentRequest?
    fun formatInstructions(): String
    fun toolDefinitions(): List<ToolDefinition>?
    fun encodeResponse(response: AgentResponse): String
}
```

### ProtocolRegistry

```kotlin
object ProtocolRegistry {
    private val protocols = mutableMapOf<String, AgentProtocol>()

    fun register(protocol: AgentProtocol)
    fun get(version: String): AgentProtocol?
    fun current(): AgentProtocol

    // 新版本优先尝试，自动检测协议版本
    fun autoDetect(llmOutput: String): Pair<AgentProtocol, AgentRequest>?
}
```

`autoDetect` 按注册顺序（新版本优先）逐个尝试 decode，返回第一个成功的。这解决了"无法区分旧格式和解析失败"的核心问题。

### MarkdownV1Protocol

封装现有 `MarkdownActionParser` + `OrchestratorOutputParser` 的逻辑，输出统一的 `AgentRequest`。`formatInstructions()` 返回当前 prompt 模板中的 Markdown 格式说明。

## Gateway 层设计

### AgentGateway

```kotlin
class AgentGateway(
    private val protocolRegistry: ProtocolRegistry,
    private val validator: RequestValidator,
    private val router: ActionRouter,
    private val responseFormatter: ResponseFormatter
) {
    suspend fun process(llmOutput: String): GatewayResult {
        // 1. 协议自动检测 + 解码
        val (protocol, request) = protocolRegistry.autoDetect(llmOutput)
            ?: return GatewayResult.ParseError("无法识别的输出格式")

        // 2. Schema 验证
        val validation = validator.validate(request)
        if (!validation.isValid)
            return GatewayResult.ValidationError(validation.errors)

        // 3. 路由到 Handler 执行
        val response = router.route(request)

        // 4. 格式化响应
        val formatted = responseFormatter.format(response, protocol)

        return GatewayResult.Success(request, response, formatted)
    }
}

sealed class GatewayResult {
    data class Success(
        val request: AgentRequest,
        val response: AgentResponse,
        val formattedObservation: String
    ) : GatewayResult()
    data class ParseError(val message: String) : GatewayResult()
    data class ValidationError(val errors: List<String>) : GatewayResult()
}
```

### RequestValidator

验证逻辑：
- `SpawnAgent`: skill_id 非空、prompt 非空、maxSteps ∈ [1,50]
- `SpawnParallel`: agents 非空、DAG 无环、depends_on 引用存在
- `Finish`: answer 非空
- `AskUser`: question 非空

DAG 验证包含环检测（拓扑排序验证）和孤立依赖检测。

### ActionRouter + Handler

```kotlin
class ActionRouter(
    private val spawnAgentHandler: SpawnAgentHandler,
    private val spawnParallelHandler: SpawnParallelHandler,
    private val finishHandler: FinishHandler,
    private val askUserHandler: AskUserHandler
) {
    suspend fun route(request: AgentRequest): AgentResponse {
        return when (request.action) {
            is RequestAction.SpawnAgent -> spawnAgentHandler.handle(request.action)
            is RequestAction.SpawnParallel -> spawnParallelHandler.handle(request.action)
            is RequestAction.Finish -> finishHandler.handle(request.action)
            is RequestAction.AskUser -> askUserHandler.handle(request.action)
        }
    }
}
```

#### Handler 职责

| Handler | 职责 | 依赖 |
|---------|------|------|
| `SpawnAgentHandler` | 创建 SubAgentTask，调用 SubAgentSpawner.spawnSingle() | SubAgentSpawner |
| `SpawnParallelHandler` | 判断纯并行/DAG，委托 spawner 或 DAGExecutor | SubAgentSpawner, DAGExecutor |
| `DAGExecutor` | Kahn 拓扑排序→分层执行→依赖结果注入→结果保序 | SubAgentSpawner |
| `FinishHandler` | 直接包装 answer 为 AgentResponse | 无 |
| `AskUserHandler` | 转发到 HumanAssistManager | HumanAssistManager |

### DAGExecutor（从 OrchestratorAgent 提取）

从 `OrchestratorAgent.executeDAGParallel()` 原样提取的独立模块：
1. Kahn 算法拓扑排序得到执行层级
2. 逐层并行执行 SubAgent
3. 每层完成后将结果注入下层 prompt 的 `{{agentId.result}}` 占位符
4. 结果按原始顺序保序返回

## OrchestratorAgent 瘦身

### 改造前

```
OrchestratorAgent
  ├─ TAO 循环
  ├─ Markdown 输出解析
  ├─ Action 分发 (when action is ...)
  ├─ DAG 拓扑排序 + 分层执行
  ├─ 依赖结果注入
  ├─ 续接上下文注入
  ├─ 结果汇总
  └─ 步骤缓存管理
```

### 改造后

```
OrchestratorAgent
  ├─ TAO 循环
  ├─ gateway.process(llmOutput)  ← 一行替代解析+分发+执行
  ├─ 续接上下文管理（保留）
  └─ 步骤缓存管理（保留）
```

核心循环变为：
```kotlin
val gatewayResult = gateway.process(llmOutput)
when (gatewayResult) {
    is GatewayResult.Success -> { /* 记录步骤，检查终止 */ }
    is GatewayResult.ParseError -> { /* 注入错误到 scratchpad */ }
    is GatewayResult.ValidationError -> { /* 注入验证错误 */ }
}
```

### 不变的模块

| 模块 | 原因 |
|------|------|
| OrchestratorPlanner | LLM 调用策略，与协议无关 |
| OrchestratorPromptBuilder | 调用 protocol.formatInstructions() 注入格式说明 |
| SubAgent + SubAgentSpawner | 子代理内部执行逻辑不变 |
| ContextCompressor | 压缩策略与协议无关 |
| ToolCircuitBreaker / FailureDetector | 基础设施层 |

## 错误处理

### 分层错误处理

| 层级 | 错误类型 | 处理方式 |
|------|----------|----------|
| Protocol | 解析失败 | GatewayResult.ParseError → 注入 scratchpad 让 LLM 重试 |
| Gateway | 验证失败 | GatewayResult.ValidationError → 告知 LLM 具体字段错误 |
| Handler | 执行失败 | AgentResponse(success=false) → 格式化后注入 scratchpad |
| 子代理 | 工具错误 | 复用现有 ToolCircuitBreaker + FailureDetector |

### Fallback 策略

当所有协议都无法解析时，如果 LLM 输出看起来像直接回答（无 `##` 标记、长度 > 10），包装为 `Finish` 动作。

## 可观测性

```kotlin
interface GatewayObserver {
    fun onRequestReceived(raw: String, protocol: String)
    fun onValidationResult(result: ValidationResult)
    fun onHandlerStart(actionType: String)
    fun onHandlerComplete(actionType: String, response: AgentResponse, durationMs: Long)
    fun onError(phase: String, error: String)
}
```

默认实现使用 Android Log。

## 迁移计划

### Phase 1：Gateway 架构重构（当前 PR）

- 引入 `protocol/` 和 `gateway/` 包
- 实现 MarkdownV1Protocol（封装现有解析逻辑）
- 实现 AgentGateway + 4 个 Handler + DAGExecutor
- OrchestratorAgent 改为调用 Gateway
- 现有 `parser/` 保留为 MarkdownV1Protocol 的内部实现
- **行为完全不变（纯重构）**

### Phase 2：ToolCall 协议（后续 PR）

- 实现 ToolCallV2Protocol
  - `toolDefinitions()` 返回 spawn_agent/spawn_parallel/finish/ask_user 的 tool schema
  - `decode()` 从 LLM tool call 结果中提取参数
- AgentLLMCaller 支持传入 tools 参数
- OrchestratorPromptBuilder 按 protocol 决定是否注入格式说明
- 通过配置切换 protocol 版本

### Phase 3：子代理迁移（可选）

- 子代理也迁移到 tool call 模式
- 废弃 `parser/MarkdownActionParser.kt`

## 验证标准

### Phase 1 验证

1. **Protocol 单元测试**：MarkdownV1Protocol.decode() 对各种格式的解析正确性
2. **Gateway 单元测试**：RequestValidator 拦截非法请求（空 skillId、DAG 环、越界 maxSteps）
3. **Handler 集成测试**：各 Handler 调用下游模块的正确性
4. **端到端回归**：现有 Markdown 输出样本走完整流程，最终结果与重构前一致
