# Agent 系统架构说明

## 1. 概述

本系统是一个基于 **Orchestrator-SubAgent** 两层架构的 AI Agent 系统，运行在 Android 平台上。核心设计理念是：

- **编排器（OrchestratorAgent）** 作为大脑，负责任务理解、规划与委派
- **子代理（SubAgent）** 作为手脚，负责具体工具调用与任务执行
- **DAG 并行执行引擎** 在编排器层和子代理层均支持带依赖关系的并行任务
- **可插拔协议层** 支持 Markdown 文本协议（V1）和 Tool Calling 协议（V2）两种模式

### 核心设计模式

| 模式 | 应用位置 | 说明 |
|------|----------|------|
| ReAct 循环 | OrchestratorAgent, SubAgent | Think → Act → Observe 迭代推理 |
| 策略路由 | ActionRouter | 根据 AgentAction 类型分发到专用 Handler |
| DAG 并行执行 | DAGExecutor, ToolDAGExecutor | Kahn 拓扑排序 + 逐层并行 |
| 可插拔协议 | AgentProtocol | Markdown V1 / ToolCall V2 策略切换 |
| 熔断保护 | ToolCircuitBreaker | 连续失败自动熔断，防止级联故障 |
| 上下文压缩 | ContextCompressor | 对话过长时自动摘要裁剪 |
| Prompt 模板引擎 | PromptTemplate | Mustache-like 模板渲染 |
| 每步审查 | AgentReviewer, SubAgentReviewer | 规则驱动的结果质量评估 |
| 人工辅助 | HumanAssistManager + FailureDetector | 连续失败时触发人工介入 |

---

## 2. 系统架构图

```
┌─────────────────────────────────────────────────────────────────┐
│                      外部调用层                                   │
│  ResponseGenerator / ChatViewModel → 调用 OrchestratorAgent.run │
└──────────────────────────┬──────────────────────────────────────┘
                           │
                           ▼
┌──────────────────────────────────────────────────────────────────┐
│                    Protocol 协议层                                │
│  ┌──────────────┐  ┌──────────────┐  ┌────────────────────┐      │
│  │ MarkdownV1   │  │ ToolCallV2  │  │ ProtocolRegistry    │      │
│  │ Protocol      │  │ Protocol    │  │ (注册 + 自动检测)    │      │
│  └──────────────┘  └──────────────┘  └────────────────────┘      │
│  统一接口: decode() / decodeToolCalls() / encodeResponse()        │
│         / promptContribution() / formatOutputSection()           │
└──────────────────────────┬──────────────────────────────────────┘
                           │
                           ▼
┌──────────────────────────────────────────────────────────────────┐
│                    Gateway 网关层                                 │
│  AgentGateway                                                     │
│    ├─ RequestValidator   (请求验证 + DAG 环检测)                   │
│    ├─ ActionRouter       (动作路由)                                │
│    │   ├─ SpawnAgentHandler  (自委派拦截 + ContinuationManager)   │
│    │   ├─ SpawnParallelHandler → DAGExecutor                     │
│    │   ├─ FinishHandler                                        │
│    │   └─ AskUserHandler                                       │
│    ├─ DAGExecutor        (SubAgent 级 DAG 并行执行)                │
│    ├─ ResponseFormatter  (响应格式化)                              │
│    └─ GatewayObserver    (监控日志)                                │
└──────────────────────────┬──────────────────────────────────────┘
                           │
                           ▼
┌──────────────────────────────────────────────────────────────────┐
│                  Orchestrator 编排层                               │
│  OrchestratorAgent : BaseAgent                                    │
│    ├─ OrchestratorPlanner     (LLM 调用 + 协议解码 → PlanResult)  │
│    │   └─ 重试机制: MAX_RETRIES=2, RETRY_DELAY_MS=1000           │
│    ├─ OrchestratorPromptBuilder (系统提示词构建)                   │
│    │   ├─ buildCapabilityDescriptions() 能力域摘要（渐进式披露）   │
│    │   ├─ buildEmotionSection() 情感/行为上下文                   │
│    │   └─ buildKGSection() 知识图谱增强上下文                     │
│    ├─ OrchestratorOutputParser (Markdown V1 输出解析)              │
│    ├─ TerminationChecker      (动态终止检测)                       │
│    │   └─ TerminationDetector (复合置信度 + 原地踏步检测)          │
│    ├─ ContinuationManager     (跨会话续接 + Prompt 增强)           │
│    └─ DynamicIslandNotifier   (灵动岛 UI 通知)                     │
└──────────────────────────┬──────────────────────────────────────┘
                           │ spawn_agent / spawn_parallel
                           ▼
┌──────────────────────────────────────────────────────────────────┐
│                   SubAgent 子代理层                                │
│  SubAgent (tool_call 多轮对话模式)                                 │
│    ├─ SubAgentSpawner        (创建/启动/并行启动子代理)             │
│    ├─ SubAgentPromptBuilder  (系统提示词 + Skill 注入 + 工具过滤)  │
│    ├─ SubAgentReviewer       (DAG 批次审阅：全部失败→Replan 等)    │
│    ├─ ToolDAGExecutor        (工具级 DAG 并行执行)                  │
│    │   └─ Kahn 拓扑排序 + 逐层并行 + 占位符解析                     │
│    │                                                              │
│    ├─ SubAgentAction (子代理动作密封类)                            │
│    │   ├─ ExecuteDAG    (多工具批量执行)                            │
│    │   ├─ ExecuteSingle (单工具直接执行)                            │
│    │   └─ Finish        (任务完成)                                 │
│    │                                                              │
│    └─ 元工具协议 (LLM function calling)                          │
│        ├─ ExecuteToolsTool  (批量工具调用 + 依赖声明)               │
│        └─ SubAgentFinishTool (任务完成标记)                        │
└──────────────────────────┬──────────────────────────────────────┘
                           │
                           ▼
┌──────────────────────────────────────────────────────────────────┐
│                  Infrastructure 基础设施层                        │
│  ┌────────────────┐  ┌──────────────────┐  ┌─────────────────┐  │
│  │ AgentLLMCaller  │  │ ContextCompressor│  │ AgentStopSignal  │  │
│  │ (LLM 调用封装) │  │ (上下文压缩)     │  │ (停止信号管理)   │  │
│  └────────────────┘  └──────────────────┘  └─────────────────┘  │
│  ┌────────────────┐  ┌──────────────────┐  ┌─────────────────┐  │
│  │ AgentReviewer   │  │ AgentSummarizer   │  │ AgentLogger      │  │
│  │ (每步审查)      │  │ (LLM 摘要生成)   │  │ (执行日志)       │  │
│  └────────────────┘  └──────────────────┘  └─────────────────┘  │
│  ┌────────────────┐  ┌──────────────────┐                         │
│  │ HumanAssist     │  │ FailureDetector   │                        │
│  │ Manager(人工辅助)│  │ (连续失败检测)   │                         │
│  └────────────────┘  └──────────────────┘                         │
└──────────────────────────────────────────────────────────────────┘
                           │
                           ▼
┌──────────────────────────────────────────────────────────────────┐
│                     Tool 工具层                                   │
│  ┌────────────────┐  ┌──────────────────┐  ┌─────────────────┐  │
│  │ ToolExecutor    │  │ ToolRegistry      │  │ ToolCircuit      │  │
│  │ (工具执行引擎) │  │ (工具注册中心)    │  │ Breaker (熔断)   │  │
│  └────────────────┘  └──────────────────┘  └─────────────────┘  │
│  ┌────────────────┐  ┌──────────────────┐                         │
│  │ ToolRisk        │  │ MCPManager        │                        │
│  │ Assessor (风评) │  │ (远程 MCP 工具)  │                         │
│  └────────────────┘  └──────────────────┘                         │
└──────────────────────────────────────────────────────────────────┘
```

---

## 3. 核心执行流程

### 3.1 OrchestratorAgent 主循环（TAO 循环）

OrchestratorAgent 是 `@Singleton` 组件，继承 `BaseAgent`，实现 TAO（Think-Act-Observe）循环：

```kotlin
@Singleton
class OrchestratorAgent @Inject constructor(
    @ApplicationContext private val context: Context,
    private val planner: OrchestratorPlanner,
    private val spawner: SubAgentSpawner,
    private val contextCompressor: ContextCompressor,
    private val agentSkillLoader: AgentSkillLoader,
    private val mcpSkillGenerator: McpSkillGenerator,
    private val gson: Gson
) : BaseAgent()
```

**完整执行流程：**

```
用户消息 → OrchestratorAgent.run(input, config, toolExecutionCallback, agentCallback)
  │
  ├─ [初始化]
  │   ├─ ensureProtocolsRegistered()      // 幂等注册 MarkdownV1 + ToolCallV2 协议
  │   │   ├─ MarkdownV1Protocol(parser, orchestrator_markdown_output.md 内容)
  │   │   └─ ToolCallV2Protocol(availableSkillIds, gson, orchestrator_toolcall_format.md 内容)
  │   ├─ mcpSkillGenerator.refreshMcpSkills()  // 扫描 MCP 服务器，动态生成 Skill
  │   ├─ currentProtocol = ProtocolRegistry.current()  // 获取最新协议
  │   ├─ 创建 scratchpad: MutableList<ReActStep>
  │   ├─ 创建 terminationChecker: TerminationChecker(policy)
  │   ├─ 创建 continuationManager: ContinuationManager()
  │   └─ 创建 notifier: DynamicIslandNotifier(gson)
  │
  ├─ for (stepIndex in 1..maxSteps) {
  │    │
  │    ├─ [0] 上下文压缩：
  │    │   compressedContext = contextCompressor.compress(scratchpad, config.contextCharBudget)
  │    │   // charBudget 默认 12000，超过时触发分层压缩
  │    │
  │    ├─ [1] Plan：OrchestratorPlanner.plan(input, config, compressedContext, stepIndex, protocol)
  │    │   │   内部流程详见 3.1.1
  │    │   │   → PlanResult(action, thought, tokensUsed, confidence)
  │    │   │
  │    │   → agentCallback?.onThought(stepIndex, planResult.thought)
  │    │
  │    ├─ [2] 动态终止检测：
  │    │   terminationChecker.recordAction(action)
  │    │   terminateReason = terminationChecker.checkTermination(stepIndex, confidence)
  │    │   │
  │    │   if (terminateReason != null && action !is Finish) {
  │    │     → 将 thought 包装为 Finish → return AgentOutput
  │    │   }
  │    │
  │    ├─ [3] Finish 处理：action is Finish → return AgentOutput
  │    │
  │    ├─ [4] Execute：action → toRequestAction → AgentRequest → Gateway
  │    │   │
  │    │   ├─ 构建 AgentRequest(protocolVersion, thought, confidence, requestAction)
  │    │   ├─ 构建 enrichPrompt lambda（仅 SpawnAgent 时调用 ContinuationManager）
  │    │   │
  │    │   ├─ gateway.processRequest(request, sessionId, maxStepsPerAgent, timeoutMs, ...)
  │    │   │   内部流程详见 3.1.2
  │    │   │
  │    │   └─ Prompt 增强 lambda:
  │    │       isSpawnAgent → continuationManager.enrichPrompt(prompt, action, input)
  │    │       否则 → prompt 原样返回
  │    │
  │    ├─ [5] 处理 GatewayResult
  │    │   ├─ Success:
  │    │   │   ├─ 累加 totalTokens 和 allToolCalls
  │    │   │   ├─ continuationManager.updateCache(action, rawSubAgentResults)
  │    │   │   ├─ terminationChecker.recordOutcome(hasObservation=true, isSuccess=response.success)
  │    │   │   └─ observation = gatewayResult.formattedObservation
  │    │   ├─ ValidationError → observation = "请求验证失败: ${errors.joinToString("; ")}"
  │    │   └─ ParseError → observation = "协议解析失败: ${message}"
  │    │
  │    ├─ notifier.onActionResult(action, observation, gatewayResult, toolExecutionCallback)
  │    ├─ agentCallback?.onObservation(stepIndex, observation)
  │    │
  │    └─ 追加 ReActStep(stepIndex, thought, action, observation, durationMs) 到 scratchpad
  │  }
  │
  ├─ 超过最大步数 → return AgentOutput(finalAnswer=lastThought)
  │
  └─ catch (CancellationException) → return AgentOutput("任务已取消")
```

#### 3.1.1 OrchestratorPlanner 内部流程

```kotlin
@Singleton
class OrchestratorPlanner @Inject constructor(
    private val promptBuilder: OrchestratorPromptBuilder,
    private val llmCaller: AgentLLMCaller
)
```

```
OrchestratorPlanner.plan(input, config, compressedContext, stepIndex, protocol)
  │
  ├─ [1] 构建系统 Prompt:
  │   systemPrompt = promptBuilder.buildSystemPrompt(
  │     role, maxSteps, protocol, locationInfo, emotionContext,
  │     behaviorDescription, kgEnhancedContext
  │   )
  │   // 组装顺序：模板基础 → 情感/行为上下文 → KG 上下文 → orchestrator_agent.md → 协议格式
  │
  ├─ [2] 构建用户 Prompt:
  │   userPrompt = promptBuilder.buildUserPrompt(
  │     userMessage, conversationHistory, compressedContext, stepIndex
  │   )
  │   // 包含：对话历史(最近6条) + 分层压缩的执行记录 + 用户消息 + 步数提示
  │
  ├─ [3] 获取工具定义: tools = protocol.toolDefinitions()
  │   // Markdown V1 → null, ToolCall V2 → [spawn_agent, spawn_parallel, finish, ask_user]
  │
  ├─ [4] 带重试的 LLM 调用 (MAX_RETRIES=2, RETRY_DELAY_MS=1000ms):
  │   imageBase64List = if (stepIndex == 1) input.imageBase64List else emptyList()
  │   for (attempt in 0..2) {
  │     llmResult = llmCaller.call(systemPrompt, userPrompt, tools, imageBase64List)
  │     if (llmResult != null) break
  │     delay(1000ms)
  │   }
  │   // 首步携带用户图片，后续步不携带
  │   // 全部失败 → fallback PlanResult(action=Finish("抱歉，处理时遇到问题"))
  │
  ├─ [5] 协议统一解码:
  │   decoded = protocol.decodeToResult(llmResult.toolCalls, llmResult.content)
  │   // Markdown V1: parser.parse(content) → AgentAction
  │   // ToolCall V2: decodeToolCalls(toolCalls, thought) → AgentAction
  │
  └─ [6] 解码失败 → fallback PlanResult(action=Finish(content.take(500)))
```

#### 3.1.2 Gateway 内部流程

```
AgentGateway.processRequest(request, sessionId, maxStepsPerAgent, timeoutMs, ...)
  │
  ├─ [1] Schema 验证: validator.validate(request)
  │   │   详见 3.1.3
  │   └─ !isValid → return GatewayResult.ValidationError(errors)
  │
  ├─ [2] 路由到 Handler 执行: router.route(request, ...)
  │   │   详见 3.1.4
  │   └─ 记录耗时 durationMs
  │
  ├─ [3] 格式化响应: responseFormatter.format(handlerResult.response, protocol)
  │   // 使用 protocol.encodeResponse() 编码
  │
  └─ return GatewayResult.Success(request, response, formatted, rawSubAgentResults)
```

**Gateway 两个入口方法：**

| 方法 | 场景 | 流程 |
|------|------|------|
| `process(llmOutput, ...)` | 直接接收 LLM 原始输出 | 协议自动检测 → 验证 → 路由 → 格式化 |
| `processRequest(request, ...)` | 接收已解析的 AgentRequest | 跳过协议检测 → 验证 → 路由 → 格式化 |

**Gateway Fallback 机制：**

当所有协议都无法解析 LLM 输出时，`fallbackParse()` 检查：
- 输出长度 > 10 且不含 `## Thought` / `## Action` 标记 → 视为直接回答，包装为 `RequestAction.Finish`
- 否则 → 返回 `GatewayResult.ParseError`

#### 3.1.3 RequestValidator 验证规则

```kotlin
class RequestValidator {
    fun validate(request: AgentRequest): ValidationResult
}
```

| 动作类型 | 验证规则 |
|----------|----------|
| SpawnAgent | `skillId` 非空, `prompt` 非空, `maxSteps` ∈ [1, 50] |
| SpawnParallel | `agents` 非空, 每个 agent 的 `skillId`/`prompt` 非空, `maxSteps` ∈ [1, 50], DAG 依赖完整性, DAG 环检测 |
| Finish | `answer` 非空 |
| AskUser | `question` 非空 |

**DAG 环检测**：使用 Kahn 算法，若处理后节点数 < 总节点数则存在环。环不是硬错误（DAGExecutor 有强制执行兜底），但记录为警告。

#### 3.1.4 ActionRouter 路由分发

```kotlin
class ActionRouter(
    private val spawnAgentHandler: SpawnAgentHandler,
    private val spawnParallelHandler: SpawnParallelHandler,
    private val finishHandler: FinishHandler,
    private val askUserHandler: AskUserHandler
)
```

| RequestAction 类型 | Handler | 说明 |
|--------------------|---------|------|
| SpawnAgent | SpawnAgentHandler | 自委派拦截 → enrichPrompt → SubAgentSpawner.spawn() |
| SpawnParallel | SpawnParallelHandler | → DAGExecutor.execute() |
| Finish | FinishHandler | 直接构建 AgentResponse |
| AskUser | AskUserHandler | 构建需要用户输入的 AgentResponse |

**SpawnAgentHandler 自委派拦截：**

```kotlin
private val BLOCKED_SKILL_IDS = setOf(
    "orchestrator_agent",
    "orchestrator_markdown_output",
    "orchestrator_toolcall_format",
    "subagent_plan_format"
)
```

如果 `action.skillId` 在 `BLOCKED_SKILL_IDS` 中，返回错误提示，防止编排器委派给自身。

### 3.2 SubAgent 内部执行流程

```
SubAgentSpawner.spawn(task) → 创建 SubAgent 实例
  │
  ├─ 构建初始消息 [system, user]
  │   ├─ system: SubAgentPromptBuilder.buildSystemPrompt()
  │   │   → 渲染 subagent_system_template.json
  │   │   → 注入 taskPrompt / timeContext / skillSections / toolDescriptions
  │   │   → Skill 加载策略：
  │   │      1. 指定 skillId → 加载对应 Skill
  │   │      2. 未指定 → 按 triggerKeywords 匹配 + priority 排序取最高
  │   │   → 工具过滤：仅保留 Skill 声明的 toolNames 对应的工具
  │   │
  │   └─ user: "请开始执行任务。根据任务目标，调用合适的工具。"
  │
  ├─ for (iteration in 1..maxIterations) {
  │    │
  │    ├─ [1] LLM 调用：AgentLLMCaller.callWithMessages(messages, toolDefs)
  │    │   toolDefs = Skill 过滤后的真实工具 + 元工具(execute_tools, finish)
  │    │
  │    ├─ [2] DECODE：decodeToolCalls(llmResult.toolCalls, content, realToolNames)
  │    │   ├─ 无 tool_calls → Finish(textContent)
  │    │   ├─ 元工具(execute_tools/finish) → 对应 SubAgentAction
  │    │   ├─ 单个真实工具 → ExecuteSingle(tool, args)
  │    │   └─ 多个真实工具 → ExecuteDAG(nodes)（无依赖并行 DAG）
  │    │
  │    ├─ [3] EXECUTE：
  │    │   ├─ Finish → return SubAgentResult(summary, success=true)
  │    │   │
  │    │   ├─ ExecuteSingle → ToolExecutor.execute(tool, args, sessionId)
  │    │   │   ├─ 追加 assistant(tool_call) 消息到 messages
  │    │   │   ├─ 执行工具，记录 ResponseToolCall
  │    │   │   ├─ 追加 tool(result) 消息到 messages
  │    │   │   └─ 记录 DAGIterationRecord
  │    │   │
  │    │   └─ ExecuteDAG → ToolDAGExecutor.execute(nodes, sessionId)
  │    │       ├─ Kahn 拓扑排序得到分层
  │    │       ├─ 逐层并行执行
  │    │       │   ├─ 解析 args 中的占位符引用
  │    │       │   ├─ ToolExecutor.execute(tool, resolvedArgs, sessionId)
  │    │       │   └─ OutputExtractor.extract(result) → 结构化输出
  │    │       ├─ 追加 assistant(execute_tools) + tool(dagSummary) 消息
  │    │       └─ 记录 DAGIterationRecord
  │    │
  │    └─ [4] REVIEW（仅 DAG 执行后）：
  │         SubAgentReviewer.review(dagResult, history, iteration)
  │         详见 3.2.1
  │  }
  │
  └─ 超过最大迭代 → return SubAgentResult(summary=partialSummary, success=false)
```

#### 3.2.1 SubAgentReviewer 审阅决策树

SubAgentReviewer 采用纯规则判断，不调用 LLM：

```
SubAgentReviewer.review(dagResult, history, iteration)
  │
  ├─ 规则1: 全部节点失败
  │   → ReviewVerdict.Replan("所有工具执行失败，请调整策略重试")
  │   → 注入审阅反馈作为 user 消息: "审阅反馈: ... 请调整策略重试。"
  │
  ├─ 规则2: 连续失败 ≥ 2 轮
  │   → ReviewVerdict.Replan("连续多轮执行失败，请调整策略")
  │
  ├─ 规则3: 授权/熔断错误
  │   → ReviewVerdict.Continue(feedback="部分工具因授权/熔断不可用，请换用其他方式")
  │
  ├─ 规则4: 部分失败
  │   → ReviewVerdict.Continue(feedback="部分工具执行失败，请根据成功结果继续")
  │
  └─ 规则5: 全部成功
      → ReviewVerdict.Continue()（让 LLM 下轮决定是否 finish）
```

**Replan 效果**：审阅反馈以 `user` 消息注入到多轮对话中，LLM 在下一轮看到反馈后调整策略。

#### 3.2.2 AgentReviewer（编排器层每步审查）

AgentReviewer 在编排器循环中对每步的 observation 进行质量评估：

```kotlin
@Singleton
class AgentReviewer @Inject constructor()
```

| 规则 | 条件 | 决策 | 说明 |
|------|------|------|------|
| 错误结果 | observation 以 "错误:" 开头 | 首次 → Retry，重试后 → Replan | 同一工具最多重试 1 次 |
| 空结果 | observation 为空或 < 5 字符 | Replan | 请求换用其他方式 |
| 需要授权 | observation 包含 "需要授权" | Replan | 请求换用其他方式或直接回答 |
| 超时 | observation 包含 "超时" | Replan | 请求简化请求或换用其他方式 |
| 默认 | 其他 | Continue | 正常继续 |

**重试跟踪**：`retriedTools: MutableSet<String>` 记录当前轮次中已重试的工具，避免无限重试。每次 `Agent.run()` 开始时调用 `reset()` 清空。

### 3.3 DAG 并行执行流程（两层）

系统在两个层级实现了 DAG 并行执行，共享 Kahn 拓扑排序算法和占位符解析逻辑。

#### 3.3.1 编排器层 DAG（DAGExecutor）

```kotlin
class DAGExecutor(
    private val spawner: SubAgentSpawner,
    private val gson: Gson
)
```

**完整执行流程：**

```
DAGExecutor.execute(agents: List<AgentSpec>, sessionId, maxStepsPerAgent, timeoutMs, ...)
  │
  ├─ [1] 构建 id → index 映射
  │   agents.forEachIndexed { index, agent -> agent.id?.let { idToIndex[it] = index } }
  │
  ├─ [2] Kahn 拓扑排序
  │   ├─ 初始化 inDegree[IntArray] 和 dependents[Array<MutableList>]
  │   ├─ 遍历 agents，对每个 dependsOn 中的 depId:
  │   │   depIndex = idToIndex[depId]
  │   │   if (depIndex != null) → inDegree[index]++, dependents[depIndex].add(index)
  │   │   else → Log.w("依赖未找到，忽略")
  │   │
  │   ├─ 分层循环:
  │   │   ready = [i | inDegree[i] == 0]
  │   │   while (ready.isNotEmpty()) {
  │   │     layer = ready.toList()
  │   │     layers.add(layer)
  │   │     for (nodeIndex in layer):
  │   │       for (dep in dependents[nodeIndex]):
  │   │         inDegree[dep]--
  │   │         if (inDegree[dep] == 0) → ready.add(dep)
  │   │   }
  │   │
  │   └─ 循环依赖检测:
  │       if (visited.size < agents.size) → 将未访问节点强制加入最后一层
  │
  ├─ [3] 逐层执行
  │   for ((layerIndex, layer) in layers.withIndex()) {
  │     │
  │     ├─ 构建 SubAgentTask 列表:
  │     │   for each agentIndex in layer:
  │     │     prompt = resolvePromptPlaceholders(agent.prompt, agent.dependsOn, nodeOutputs)
  │     │     finalPrompt = enrichPrompt?.invoke(prompt) ?: prompt
  │     │     task = SubAgentTask(prompt=finalPrompt, maxSteps=min(agent.maxSteps, maxStepsPerAgent), ...)
  │     │
  │     ├─ 并行执行: layerResults = spawner.spawnParallel(tasks, parentStepIndex, callback, ...)
  │     │
  │     └─ 收集结果到 nodeOutputs:
  │         for each result:
  │           output = OutputExtractor.extract(result.summary, gson)
  │           nodeOutputs[agentId] = NodeOutput(summary, output, metadata={success, tokensUsed, stepCount})
  │   }
  │
  └─ [4] 按原始顺序返回: resultArray.map { it ?: SubAgentResult("未执行", success=false) }
```

**示例：**

```
LLM 输出 spawn_parallel:
  agents: [
    {skillId: "info_query_agent", prompt: "查新闻", id: "news"},
    {skillId: "info_query_agent", prompt: "查体育", id: "sports"},
    {skillId: "image_generate_agent", prompt: "画图", id: "image", depends_on: ["news"]}
  ]

DAGExecutor.execute():
  1. 构建 id → index 映射: {news→0, sports→1, image→2}
  2. Kahn 拓扑排序 → 分层：[[0,1], [2]]
  3. 执行第1层：news + sports 并行（通过 SubAgentSpawner.spawnParallel）
  4. 收集结果 → nodeOutputs["news"], nodeOutputs["sports"]
  5. 解析 image 的 prompt 中的占位符：{{news.result}} → 替换为 news 的 summary
  6. 执行第2层：image
  7. 按原始顺序返回结果列表
```

#### 3.3.2 子代理层 DAG（ToolDAGExecutor）

```kotlin
class ToolDAGExecutor(
    private val toolExecutor: ToolExecutor,
    private val gson: Gson
)
```

与 DAGExecutor 共享 Kahn 算法，但执行粒度不同：

| 对比项 | DAGExecutor（编排器层） | ToolDAGExecutor（子代理层） |
|--------|------------------------|---------------------------|
| 执行单元 | SubAgentSpawner.spawn() | ToolExecutor.execute() |
| 输入类型 | AgentSpec | ToolCallNode |
| 输出类型 | SubAgentResult | ToolNodeOutput |
| 并行方式 | SubAgentSpawner.spawnParallel() | coroutineScope + async + awaitAll |
| 占位符解析 | resolvePromptPlaceholders() | resolveArgsPlaceholders() |
| 超时控制 | SubAgentSpawner 内 withTimeoutOrNull | ToolDAGExecutor 内 withTimeoutOrNull |

**ToolCallNode 数据结构：**

```kotlin
data class ToolCallNode(
    val id: String,           // 节点 ID，如 "tc_0"
    val tool: String,         // 工具名，如 "getLatestNews"
    val args: Map<String, Any?>,  // 工具参数
    val dependsOn: List<String> = emptyList()  // 依赖节点 ID 列表
)
```

**ToolNodeOutput 数据结构：**

```kotlin
data class ToolNodeOutput(
    val nodeId: String,       // 对应 ToolCallNode.id
    val result: String,       // 工具执行结果文本
    val isError: Boolean,     // 是否错误
    val output: Map<String, Any?> = emptyMap(),  // OutputExtractor 提取的结构化输出
    val durationMs: Long = 0  // 执行耗时
)
```

**示例：**

```
LLM 调用 execute_tools 元工具:
  tools: [
    {id: "t1", tool: "getLatestNews", args: {}, depends_on: []},
    {id: "t2", tool: "getSportsNews", args: {}, depends_on: []},
    {id: "t3", tool: "getLocation", args: {}, depends_on: []}
  ]

ToolDAGExecutor.execute():
  1. Kahn 拓扑排序 → 分层：[[0,1,2]]（无依赖，全部并行）
  2. 并行执行所有工具 → 收集 ToolNodeOutput
  3. 构建 DAG 结果摘要返回给 LLM
```

---

## 4. 协议层详解

### 4.1 AgentProtocol 接口

```kotlin
interface AgentProtocol {
    val version: String                                        // 协议版本标识
    fun decode(llmOutput: String): AgentRequest?              // 文本输出解码（V1）
    fun decodeToolCalls(toolCalls: List<ToolCall>, thought: String?): AgentRequest?  // Tool Call 解码（V2）
    fun formatInstructions(): String                           // 输出格式说明
    fun toolDefinitions(): List<ToolDefinition>?               // 工具定义（V2）
    fun promptContribution(): String                           // Prompt 增量内容
    fun formatOutputSection(maxSteps: Int): String             // 模板 outputFormatSection
    fun decodeToResult(toolCalls: List<ToolCall>?, content: String): DecodeResult?  // 统一解码
    fun encodeResponse(response: AgentResponse): String        // 响应编码
}
```

**设计原则**：策略模式。消费者（Planner、PromptBuilder、Agent）不再需要 if/else 分支判断协议模式，统一通过 protocol 方法获取所需内容。

### 4.2 两种协议实现

#### MarkdownV1Protocol（`markdown-v1`）

| 项目 | 说明 |
|------|------|
| 输入格式 | LLM 以 Markdown 文本输出 `## Thought` / `## Action` 段落 |
| 解码方式 | OrchestratorOutputParser 正则解析文本 |
| 工具定义 | 不提供（`toolDefinitions()` 返回 null） |
| Prompt 注入 | `orchestrator_markdown_output.md` 的完整格式说明 |
| formatOutputSection | 将 `{{maxSteps}}` 替换为实际值的 Markdown 格式说明 |
| decodeToolCalls | 返回 null（不支持） |
| 兜底机制 | 无法解析时检查是否像直接回答 → 包装为 Finish |

**encodeResponse 逻辑：**

```
if (!success && error != null) → "执行失败: ${error}"
else:
  if (results.size > 1 && 有失败) → "[并行结果] X/Y 成功，Z 失败"
  for each entry:
    "[成功/失败/超时 子agent ${agentId ?: skillId}] ${summary}"
```

#### ToolCallV2Protocol（`toolcall-v2`）

| 项目 | 说明 |
|------|------|
| 输入格式 | LLM 通过 OpenAI function calling 返回结构化 `tool_calls` |
| 解码方式 | 查找注册的 OrchestratorTool → decode(argsJson) |
| 工具定义 | `spawn_agent` / `spawn_parallel` / `finish` / `ask_user` |
| Prompt 注入 | `orchestrator_toolcall_format.md` + 可用 skill 列表 |
| formatOutputSection | 返回空字符串（避免 Markdown 格式指令干扰 function calling） |
| decode | 返回 null（V2 不解析文本输出） |
| 安全拦截 | BLOCKED_SKILL_IDS 防止编排器自委派 |

**decodeToolCalls 逻辑：**

```
1. 取第一个 tool_call
2. 查找 tools[functionName]
3. 未找到 → Log.w("未知工具") → return null
4. tool.decode(argsJson) → 转换为 RequestAction
5. 构建 AgentRequest(protocolVersion="toolcall-v2", thought, confidence=null, action)
```

**formatInstructions 逻辑：**

```
base = toolCallFormatContent.ifEmpty { DEFAULT_FORMAT_INSTRUCTIONS }
if (availableSkillIds.isNotEmpty()):
  return "$base\n\n## 可用技能 (skill_id)\n${availableSkillIds.joinToString("\n") { "- $it" }}"
else:
  return base
```

#### V2 注册的编排器工具

| 工具名 | 参数 | 说明 |
|--------|------|------|
| `spawn_agent` | prompt, max_steps, skill_id | 创建单个子代理 |
| `spawn_parallel` | agents: [{prompt, max_steps, skill_id, id, depends_on}] | 并行创建多个子代理（支持 DAG） |
| `finish` | answer | 任务完成 |
| `ask_user` | question, options, context | 向用户提问 |

### 4.3 协议自动检测（ProtocolRegistry）

```kotlin
object ProtocolRegistry {
    private val protocols = linkedMapOf<String, AgentProtocol>()

    fun register(protocol: AgentProtocol)   // 注册协议
    fun get(version: String): AgentProtocol?  // 按版本号获取
    fun current(): AgentProtocol             // 获取最新注册的协议

    fun autoDetect(llmOutput: String): Pair<AgentProtocol, AgentRequest>? {
        // 新版本优先（reversed 遍历）
        for (protocol in protocols.values.reversed()) {
            try {
                protocol.decode(llmOutput)?.let { return protocol to it }
            } catch (e: Exception) { /* 记录异常，继续尝试 */ }
        }
        return null  // 所有协议均无法解析
    }
}
```

**检测优先级**：新版本优先（V2 → V1），返回第一个成功解码的结果。

**在 OrchestratorAgent 中的注册流程：**

```
ensureProtocolsRegistered():  // 幂等
  if (ProtocolRegistry.get("markdown-v1") == null):
    parser = OrchestratorOutputParser(gson)
    markdownFormat = agentSkillLoader.loadSkill("orchestrator_markdown_output")
    ProtocolRegistry.register(MarkdownV1Protocol(parser, markdownFormat ?: ""))
  if (ProtocolRegistry.get("toolcall-v2") == null):
    skillIds = agentSkillLoader.loadAllSkillEntries().map { it.metadata.id }
    formatContent = agentSkillLoader.loadSkill("orchestrator_toolcall_format")
    ProtocolRegistry.register(ToolCallV2Protocol(skillIds, gson, formatContent ?: ""))
```

### 4.4 协议版本演进（ProtocolVersion）

```kotlin
object ProtocolVersion {
    const val CURRENT = 2
    const val DEFAULT = 1
    const val FIELD_NAME = "protocol_version"
}
```

| 版本 | 新增字段 | 说明 |
|------|----------|------|
| V1 (DEFAULT) | type, prompt, max_steps, tool, args, answer, skill_id, confidence | 初始 Markdown/JSON 双通道 |
| V2 (CURRENT) | + protocol_version, id, depends_on, question, options, context | DAG 并行 + 版本标识 + ask_user |

**版本检测方法：**

```kotlin
fun detect(kvMap: Map<String, String>): Int {
    val raw = kvMap[FIELD_NAME] ?: return DEFAULT
    return raw.trim().toIntOrNull() ?: DEFAULT
}
```

无 `protocol_version` 字段的输出视为 V1（向后兼容）。

---

## 5. Skill 系统详解

### 5.1 Skill 元数据模型

```kotlin
data class SkillMetadata(
    val id: String,                    // 唯一标识，如 "info_query_agent"
    val name: String,                  // 显示名称
    val description: String,           // 能力描述摘要（注入编排器 prompt）
    val domain: String,                 // 域：local / remote / mcp
    val priority: Int,                  // 匹配优先级，数字越大越优先
    val appendable: Boolean,           // 是否允许未指定 skillId 时自动匹配
    val toolNames: List<String>,       // 声明需要的工具名列表
    val triggerKeywords: List<String>,  // 触发关键词列表
    val capabilitySummary: String      // 能力摘要（编排器渐进式披露用）
)
```

### 5.2 已注册 Skills

| Skill ID | 名称 | 优先级 | 域 | 工具 | 说明 |
|----------|------|--------|-----|------|------|
| `info_query_agent` | 信息查询 | 5 | local | getLatestNews, getSportsNews, getTechNews, getEntertainmentNews, getHealthNews, getBusinessNews, getLocation | 新闻资讯和设备定位 |
| `image_generate_agent` | 图片生成 | 8 | local | enhanceImagePrompt, generateImage | 提示词增强 + 图片生成 |
| `device_control_a11y_agent` | 设备操控(无障碍) | 10 | local | captureScreen, getUITree, analyzeScreenshot, a11yTap, a11yLongPress, a11ySwipe, a11yInputText, launchApp, searchApp, keyEvent, startActivity, executeCommand, globalAction, clickByText, waitForElement, scrollToFind, getCurrentPageInfo, askUser | UI 树感知 + 无障碍手势操作 |
| `device_control_vision_agent` | 设备操控(视觉) | 10 | local | captureScreen, analyzeScreenshot, tap, longPress, swipe, inputText, launchApp, searchApp, keyEvent, startActivity, executeCommand, askUser | 截图 + 视觉分析操作 |
| `app_manage_agent` | 应用管理 | 5 | local | launchApp, searchApp, openAppSettings, getInstalledApps, getAppInfo, uninstallApp, isAppInstalled, getAppPermissions | 启动、查询、安装检查、权限查看、卸载 |
| `reminder_agent` | 提醒定时 | 5 | local | createOneTimeReminder, createDailyReminder, createIntervalReminder, cancelReminder | 一次性/每日/间隔提醒 |

**设备操控 Skill 互斥**：根据无障碍服务状态，只保留匹配当前状态的那个：
- `device_control_a11y_agent`：无障碍服务已启用时可用
- `device_control_vision_agent`：无障碍服务未启用时可用

### 5.3 Skill 加载与匹配

#### 编排器侧（OrchestratorPromptBuilder）

1. **能力摘要注入（渐进式披露）**：编排器只看各 skill 的 `capabilitySummary`，不看具体工具列表和详细指南
2. **编排器自身策略**：`orchestrator_agent.md` 作为特殊 Skill 注入，定义决策流程和输出规范
3. **输出格式 Skill**：根据协议版本选择 `orchestrator_markdown_output.md` 或 `orchestrator_toolcall_format.md`

**buildCapabilityDescriptions() 逻辑：**

```
1. LOCAL 能力域：
   - 获取所有 domain="local" 的 Skill
   - 根据无障碍服务状态过滤设备操控 Skill
   - 输出格式: "- **${name}** (skill_id: `${id}`)：${capabilitySummary}"

2. MCP 能力域：
   - 获取所有 domain="mcp" 的 Skill
   - 无 MCP 服务时输出: "当前无已连接的MCP服务"
```

#### 子代理侧（SubAgentPromptBuilder）

```
Skill 加载策略：
1. 指定 skillId → 加载对应 Skill 的完整内容
2. 未指定 skillId → 按 triggerKeywords 匹配任务 prompt
   → 匹配到的 appendable Skills 按 priority 降序
   → 取最高优先级的 Skill

工具过滤策略：
1. Skill 声明 toolNames → 仅保留对应工具
2. toolNames 为空 → 保留全部工具
3. 过滤后为空 → 回退到全量工具（安全降级）
```

### 5.4 Skill 文件格式

Skill 文件为 Markdown 格式，存放在 `app/src/main/assets/skills/` 目录下。文件头部包含 YAML Front Matter 格式的元数据：

```markdown
---
id: info_query_agent
name: 信息查询Agent
description: 负责获取各类新闻资讯和设备定位信息
domain: local
priority: 5
appendable: true
tools:
  - getLatestNews
  - getSportsNews
  - getLocation
triggers:
  - 新闻
  - 资讯
  - 定位
---

## 角色与能力
...（完整 Skill 指令内容）
```

### 5.5 MCP Skill 动态生成

`McpSkillGenerator` 在每次 Agent 运行前自动：

1. 扫描所有已连接 MCP 服务器的工具列表
2. 为每个服务器生成对应的 Skill 元数据和描述
3. 注册到 `SkillRegistry`，使编排器能感知并委派给 MCP 工具

---

## 6. Prompt 模板系统

### 6.1 模板引擎（PromptTemplate）

支持三种语法：

| 语法 | 示例 | 说明 |
|------|------|------|
| 变量替换 | `{{variable}}` | 从上下文 Map 取值，支持嵌套点号访问 `{{user.name}}` |
| 条件块 | `{{#if variable}}...{{/if}}` | 变量存在且非空时渲染 |
| 循环块 | `{{#each list}}...{{/each}}` | 遍历列表，内部可用 `{{this}}` |
| 部分模板 | `{{>partialName}}` | 嵌入子模板，递归渲染 |

### 6.2 模板加载管线

```
PromptRuntime.render(templateId, variables)
  → PromptTemplateLoader.load(templateId)    // 从 assets/prompts/ 加载 JSON
  → PromptRenderCache.get(...)               // 检查缓存
  → PromptVariableResolver.resolve(...)      // 运行时变量注入（可插拔）
  → PromptTemplate.render(context)           // 模板引擎渲染
  → PromptRenderCache.put(...)               // 写入缓存
```

### 6.3 Agent 相关模板

| 模板 ID | 文件路径 | 说明 |
|---------|----------|------|
| `orchestrator_system` | `prompts/agent/orchestrator_system_template.json` | 编排器系统 Prompt |
| `react_system` | `prompts/agent/react_system_template.json` | ReAct 推理循环系统 Prompt |
| `react_summarize` | `prompts/agent/react_summarize_template.json` | ReAct 结果归纳润色模板 |
| `subagent_system` | `prompts/agent/subagent_system_template.json` | 子代理系统 Prompt |

#### 编排器系统 Prompt 结构

```
[角色身份 coreIdentitySection]
[时间位置 locationTimeSection]
[任务委派说明]
[记忆线索 memorySection]
[工具执行记录 toolContextSection]
[能力域描述 capabilityDescriptions] ← 各 Skill 的 capabilitySummary
[输出格式 outputFormatSection]       ← Markdown 格式 或 空（ToolCall 模式）
[情感/行为上下文 emotionSection]     ← 可选
[知识图谱上下文 kgSection]           ← 可选
[orchestrator_agent.md]              ← 编排器决策策略
[协议格式 promptContribution]        ← Markdown 格式说明 或 ToolCall 格式说明
```

#### 子代理系统 Prompt 结构（subagent_system_template.json）

```json
{
  "id": "subagent_system",
  "name": "子代理执行系统模板",
  "version": "2.0.0",
  "template": "你是一个任务执行 agent。通过调用工具完成分配的任务。\n\n## 你的任务\n{{taskPrompt}}\n\n{{timeContext}}{{statusSection}}{{skillSections}}## 可用工具\n{{toolDescriptions}}\n\n## 工具调用说明\n...",
  "variables": [
    {"name": "taskPrompt", "type": "STRING", "required": true},
    {"name": "timeContext", "type": "STRING", "required": false, "defaultValue": ""},
    {"name": "statusSection", "type": "STRING", "required": false, "defaultValue": ""},
    {"name": "skillSections", "type": "STRING", "required": false, "defaultValue": ""},
    {"name": "toolDescriptions", "type": "STRING", "required": true}
  ]
}
```

**模板变量说明：**

| 变量 | 来源 | 说明 |
|------|------|------|
| `taskPrompt` | SubAgentTask.prompt | 任务描述（可能经过 ContinuationManager 增强） |
| `timeContext` | 系统时间 | 当前日期时间 |
| `statusSection` | ToolRegistry.getLocalStatusContext() | 设备状态上下文（无障碍服务启用/未启用） |
| `skillSections` | AgentSkillLoader.loadSkill(skillId) | Skill 完整内容 |
| `toolDescriptions` | 过滤后的工具定义 | 可用工具列表及参数 |

---

## 7. 消息协议（MessageProtocol）

### 7.1 核心数据结构

```kotlin
data class APIMessage(
    val role: String,           // "system", "user", "assistant", "tool"
    val content: String,        // 消息内容
    val name: String? = null,   // 工具名称（role="tool" 时）
    val toolCalls: List<ToolCall>? = null,  // LLM 返回的工具调用列表
    val toolCallId: String? = null          // 工具调用结果对应的 ID
)
```

### 7.2 多轮对话消息流转

```
[system] → 系统提示词
[user]   → "请开始执行任务。根据任务目标，调用合适的工具。"
[assistant, tool_calls=[{id:"call_abc123", name:"getLatestNews", args:{}}]] → LLM 决定调用工具
[tool, toolCallId:"call_abc123", name:"getLatestNews"] → 工具执行结果
[assistant, tool_calls=[{id:"call_def456", name:"finish", args:{answer:"..."}}]] → LLM 决定完成任务
```

### 7.3 工具调用数据结构

```kotlin
data class ToolCall(
    val id: String,                     // 调用 ID，如 "call_abc123"
    val type: String = "function",      // 固定为 "function"
    val function: ToolCallFunction
)

data class ToolCallFunction(
    val name: String,                   // 工具名
    val arguments: String               // JSON 字符串格式的参数
)
```

### 7.4 工具定义数据结构

```kotlin
data class ToolDefinition(
    val type: String = "function",
    val function: FunctionDefinition
)

data class FunctionDefinition(
    val name: String,                   // 工具名
    val description: String,            // 工具描述
    val parameters: Map<String, Any>    // JSON Schema 格式的参数定义
)
```

---

## 8. 工具执行层

### 8.1 ToolExecutor

```kotlin
@Singleton
class ToolExecutor @Inject constructor(
    @ApplicationContext private val context: Context,
    private val mcpManager: MCPManager,
    val circuitBreaker: ToolCircuitBreaker
)
```

统一执行本地工具和 MCP 远程工具：

```
ToolExecutor.execute(toolName, args, sessionId)
  │
  ├─ [1] 熔断检查: circuitBreaker.canCall(sessionId, toolName)
  │   └─ 已熔断 → 返回 "错误: 工具 $toolName 暂时不可用（连续失败已熔断），请换用其他方式"
  │
  ├─ [2] 风险评估: ToolRiskAssessor.assess(toolName, args, pageContext)
  │   ├─ CRITICAL → 直接阻断，返回 "错误: 检测到高风险操作（${reason}），已自动阻断"
  │   └─ HIGH → 记录日志，允许执行
  │
  ├─ [3] 路由:
  │   ├─ toolName in LocalToolProvider.LOCAL_TOOL_NAMES → executeLocal(toolName, args)
  │   │   ├─ 写操作 → deviceMutex.withLock { block() }（互斥锁）
  │   │   └─ 读操作 → block()（无锁，可并发）
  │   └─ 其他 → executeMcp(toolName, args)
  │       ├─ serverId = mcpManager.getServerIdByToolName(toolName)
  │       └─ mcpManager.invokeTool(serverId, toolName, args)
  │
  ├─ [4] 设备写操作后延迟: 800ms（等待 UI 稳定）
  │   仅当 toolName in deviceWriteTools && !result.isError
  │
  ├─ [5] 结果记录到熔断器:
  │   result 以 "错误:" 开头 → circuitBreaker.recordFailure(sessionId, toolName)
  │   否则 → circuitBreaker.recordSuccess(sessionId, toolName)
  │
  └─ [6] Emoji 过滤: stripEmojis(result.text)
      // 移除 emoji 避免污染 agent 上下文和最终回复
```

### 8.2 设备工具互斥策略

| 分类 | 工具 | 策略 |
|------|------|------|
| 写操作 | tap, longPress, inputText, swipe, a11yTap, a11yLongPress, a11ySwipe, a11yInputText, pressBack, pressHome, globalAction, clickByText, scrollToFind | 互斥锁（deviceMutex），串行执行 |
| 读操作 | captureScreen, getUITree, analyzeScreenshot, waitForElement, getCurrentPageInfo | 无锁，可并发 |

### 8.3 工具超时策略

| 分类 | 工具 | 超时时间 |
|------|------|----------|
| 长超时 | analyzeScreenshot, askUser, generateImage, enhanceImagePrompt | 120,000ms (2分钟) |
| 默认 | 其他所有工具 | 30,000ms (30秒) |

### 8.4 ToolCircuitBreaker

```
状态机: CLOSED → OPEN → HALF_OPEN → CLOSED

- CLOSED: 正常调用
- OPEN: 连续失败 ≥ 阈值 → 熔断，canCall() 返回 false
- HALF_OPEN: 冷却期后放行一次探测调用
  ├─ 成功 → 回到 CLOSED
  └─ 失败 → 回到 OPEN

按 (sessionId, toolName) 二元组隔离状态
```

### 8.5 ToolRiskAssessor

```
风险评估维度:
- 工具类型: 写操作 vs 读操作
- 参数内容: 是否包含敏感操作（删除、卸载等）
- 页面上下文: 当前页面是否有敏感组件（支付、银行等）
  → 通过 UITreeAccessibilityService.getInstance()?.getPageContext() 获取

风险等级:
- CRITICAL: 自动阻断，返回错误提示
- HIGH: 记录日志，允许执行
- MEDIUM/LOW: 正常执行
```

### 8.6 ToolRegistry

```kotlin
@Singleton
class ToolRegistry @Inject constructor(
    private val mcpManager: MCPManager,
    private val toolExecutor: ToolExecutor
)
```

| 方法 | 说明 |
|------|------|
| `getAllToolDefinitions()` | 返回本地工具 + MCP 工具的全量定义 |
| `getLocalStatusContext()` | 返回无障碍服务状态上下文（启用/未启用） |

### 8.7 ToolExecuteResult

```kotlin
data class ToolExecuteResult(
    val text: String,                    // 执行结果文本
    val serverId: String? = null,        // MCP 服务器 ID（仅 MCP 工具）
    val invokeResult: InvokeResult? = null,  // MCP 原始调用结果
    val isError: Boolean = false         // 是否错误
)
```

---

## 9. MCP 协议集成

### 9.1 MCPManager

管理多个 MCP 服务器连接，提供工具发现和远程调用：

```
MCPManager
  ├─ connect(serverConfig) → MCPConnection
  ├─ disconnect(serverId)
  ├─ listTools() → 所有已连接服务器的工具汇总
  ├─ callTool(serverId, toolName, arguments) → MCPToolResult
  ├─ getServerIdByToolName(toolName) → serverId?
  ├─ getEnabledToolDefinitions() → List<ToolDefinition>
  ├─ listResources(serverId) → List<MCPResource>
  └─ readResource(serverId, uri) → String
```

### 9.2 传输层实现

| 传输方式 | 实现类 | 适用场景 |
|----------|--------|----------|
| STDIO | `StdioTransport` | 本地进程通信，启动子进程 |
| SSE | `SSETransport` | 远程服务器，Server-Sent Events |
| Streamable HTTP | `StreamableHttpTransport` | 远程服务器，HTTP 流式请求 |

### 9.3 MCP Apps（WebView 桥接）

```
Agent → MCPManager → MCPAppsBridge → WebView → JS 执行
                                       ↓
                              WebView.addJavascriptInterface
                                       ↓
                              原生回调 → CompletableDeferred
                                       ↓
                              MCPAppsRenderer → 原生 UI 渲染
                                       ↓
                              MCPAppsUICache → LRU 缓存
```

---

## 10. 动态终止检测

### 10.1 TerminationPolicy 配置

```kotlin
data class TerminationPolicy(
    val maxSteps: Int = 25,              // 最大步数上限
    val minSteps: Int = 2,               // 最小步数（未达到不终止）
    val finishConfidenceThreshold: Float = 0.92f,  // 触发终止的复合置信度阈值
    val stalledStepLimit: Int = 2,       // 连续相同动作判定为原地踏步的窗口
    val llmWeight: Float = 0.4f,         // LLM 自报置信度权重
    val progressWeight: Float = 0.35f,   // 任务进展分数权重
    val diversityWeight: Float = 0.25f,  // 动作多样性分数权重
    val diversityWindow: Int = 5         // 动作多样性评估的滑动窗口
)
```

### 10.2 复合置信度计算（TerminationDetector）

```kotlin
class TerminationDetector(private val policy: TerminationPolicy) {
    private val recentActions = mutableListOf<String>()      // 动作摘要历史
    private val stepOutcomes = mutableListOf<StepOutcome>()  // 步骤结果历史

    data class StepOutcome(
        val hasObservation: Boolean,  // 是否有执行结果
        val isSuccess: Boolean        // 结果是否成功
    )
}
```

**计算逻辑：**

```
compositeConfidence =
    llmWeight × llmScore +              // LLM 在 Thought 中自报的 0-1 分数（null → 0）
    progressWeight × progressScore +     // 有结果步骤中成功的比例
    diversityWeight × diversityScore     // 最近 N 步中不重复动作的比例

其中:
  progressScore = 成功步骤数 / 有结果步骤总数
  diversityScore = distinct(最近N步动作).size / 最近N步动作总数

终止条件（任一满足，且 stepIndex >= minSteps）:
1. compositeConfidence ≥ 0.92
2. 连续 stalledStepLimit 步动作完全相同（原地踏步）
3. 达到 maxSteps 上限
```

### 10.3 终止原因

```kotlin
sealed class TerminateReason {
    data class ConfidenceReached(val confidence: Float) : TerminateReason()
    data class Stalled(val repeatedAction: String) : TerminateReason()
    object MaxStepsReached : TerminateReason()
}
```

### 10.4 TerminationChecker（门面）

```kotlin
class TerminationChecker(policy: TerminationPolicy) {
    private val detector = TerminationDetector(policy)

    fun recordAction(action: AgentAction)     // 记录动作摘要
    fun recordOutcome(hasObservation: Boolean, isSuccess: Boolean)  // 记录执行结果
    fun checkTermination(stepIndex: Int, confidence: Float?): TerminateReason?
    fun formatReason(reason: TerminateReason): String  // 格式化终止原因
}
```

---

## 11. 上下文压缩

当 scratchpad 累积的 ReAct 步骤超过 `contextCharBudget`（默认 12000 字符）时，触发上下文压缩：

```
ContextCompressor.compress(scratchpad, charBudget)
  │
  ├─ 步骤数 ≤ 阈值 → 原样返回（无需压缩）
  │   → CompressedContext(summaryLine=null, condensedSteps=[], recentSteps=allSteps)
  │
  └─ 步骤数 > 阈值 → 压缩策略：
     1. 保留最近 N 步完整内容 → recentSteps
     2. 对更早步骤调用 AgentSummarizer.summarize() 生成摘要 → summaryLine
     3. 中间步骤截断 observation → condensedSteps
     4. CompressedContext = (summaryLine, condensedSteps, recentSteps)
```

**CompressedContext 在 userPrompt 中的渲染：**

```
## 已执行的步骤

[早期摘要] ${summaryLine}         // 最早期步骤的 LLM 摘要

### Step 3                         // 中间精简步骤
Thought: ...
Action: spawn_agent(skill=...)
Observation: ${observation.truncated}

### Step 8                         // 最近完整步骤
Thought: ...
Action: spawn_agent(skill=...)
Observation: ${observation.take(8000)}  // MAX_OBSERVATION_LENGTH = 8000
```

---

## 12. 会话续接

`ContinuationManager` 实现跨编排步骤的上下文传递，解决子代理缺乏历史对话上下文的问题：

```kotlin
class ContinuationManager {
    private val resultCache = mutableMapOf<Int, List<SubAgentResult>>()

    fun updateCache(action: AgentAction, results: List<SubAgentResult>)  // 缓存子代理执行结果
    fun enrichPrompt(prompt: String, action: AgentAction, input: AgentInput): String  // Prompt 增强
}
```

**enrichPrompt 逻辑：**

```
ContinuationManager.enrichPrompt(prompt, action, input)
  │
  ├─ 非首个 SpawnAgent → 从缓存中取前序子代理结果
  │   → 注入格式: "## 前序步骤结果\n[agent_id 的结果]: summary"
  │
  └─ 首个 SpawnAgent → 注入用户原始查询上下文
```

---

## 13. 配置体系

### 13.1 AgentConfig

```kotlin
data class AgentConfig(
    val globalMaxSteps: Int = 25,              // 编排器最大步数
    val thoughtTimeoutMs: Long = 15_000,       // 思考超时
    val enableFastPath: Boolean = true,         // 快速路径（高置信度直接结束）
    val fastPathConfidenceThreshold: Float = 0.8f,  // 快速路径置信度阈值
    val subAgentMaxSteps: Int = 10,            // 子代理最大步数
    val subAgentTimeoutMs: Long = 180_000,     // 子代理超时（3分钟）
    val terminationPolicy: TerminationPolicy = TerminationPolicy(),  // 终止策略
    val contextCharBudget: Int = 12000          // 上下文字符预算
)
```

### 13.2 SubAgentTask

```kotlin
data class SubAgentTask(
    val prompt: String,                        // 任务描述
    val maxSteps: Int = 10,                    // 最大步数
    val timeoutMs: Long = 180_000,            // 超时时间
    val skillId: String? = null,               // 指定 Skill
    val sessionId: String                      // 会话 ID（用于熔断器等按会话隔离的状态）
)
```

### 13.3 SubAgentResult

```kotlin
data class SubAgentResult(
    val summary: String,                       // 结果摘要
    val output: Map<String, Any?> = emptyMap(),// 结构化输出
    val toolCalls: List<ResponseToolCall> = emptyList(), // 工具调用记录
    val steps: List<ReActStep> = emptyList(),  // 执行步骤
    val tokensUsed: Int = 0,                   // 消耗 token 数
    val success: Boolean = true,               // 是否成功
    val agentIndex: Int? = null                // 并行时的索引
)
```

### 13.4 AgentInput

```kotlin
data class AgentInput(
    val userMessage: String,                   // 用户消息
    val sessionId: String,                     // 会话 ID
    val role: BotRole,                         // 角色设定
    val conversationContext: ConversationContext,  // 对话历史
    val imageBase64List: List<String> = emptyList(),  // 用户图片
    val locationInfo: LocationInfo? = null,    // 位置信息
    val emotionContext: String? = null,        // 情感上下文
    val behaviorDescription: String? = null,   // 行为描述
    val kgEnhancedContext: String? = null      // 知识图谱增强上下文
)
```

### 13.5 AgentOutput

```kotlin
data class AgentOutput(
    val finalAnswer: String,                   // 最终回答
    val toolCalls: List<ResponseToolCall> = emptyList(),  // 所有工具调用记录
    val steps: List<ReActStep> = emptyList(),  // 执行步骤
    val totalTokensUsed: Int = 0               // 总 token 消耗
)
```

---

## 14. 回调体系

`AgentCallback` 提供全流程的状态观测能力：

```kotlin
interface AgentCallback {
    // 编排器级别
    fun onThought(stepIndex: Int, thought: String)       // 每步思考
    fun onActionStart(stepIndex: Int, action: AgentAction)  // 动作开始
    fun onObservation(stepIndex: Int, observation: String)  // 观察结果
    fun onFinish(output: AgentOutput)                     // 任务完成

    // 子代理级别（可选，默认空实现）
    fun onSubAgentStart(stepIndex: Int, task: SubAgentTask) {}
    fun onSubAgentProgress(stepIndex: Int, subStep: Int, thought: String) {}
    fun onSubAgentToolCall(stepIndex: Int, toolName: String, args: String) {}
    fun onSubAgentResult(stepIndex: Int, result: SubAgentResult) {}

    // 并行子代理级别（可选）
    fun onParallelStart(stepIndex: Int, tasks: List<SubAgentTask>) {}
    fun onParallelProgress(stepIndex: Int, agentIndex: Int, subStep: Int, thought: String) {}
    fun onParallelResult(stepIndex: Int, results: List<SubAgentResult>) {}
}
```

**消费者**：`DynamicIslandNotifier` 将回调事件映射为灵动岛 UI 状态更新。

---

## 15. DAG 占位符语法

系统借鉴 Dify VariablePool 设计，在 DAG 节点间支持结构化数据传递。两层 DAG 共享相同的占位符语法和解析逻辑。

### 15.1 占位符语法

| 语法 | 示例 | 说明 |
|------|------|------|
| `{{nodeId}}` | `{{news}}` | 上游节点 summary 全文 |
| `{{nodeId.result}}` | `{{news.result}}` | 同上（向后兼容） |
| `{{nodeId.output}}` | `{{news.output}}` | 结构化输出完整 JSON |
| `{{nodeId.output.field}}` | `{{news.output.title}}` | 点路径访问具体字段 |
| `{{nodeId.output.field.sub}}` | `{{news.output.items.0.name}}` | 深层嵌套访问 |
| `{{nodeId.metadata.field}}` | `{{news.metadata.success}}` | 执行元信息字段 |

### 15.2 占位符解析算法

```kotlin
private fun resolvePromptPlaceholders(
    prompt: String,
    dependsOn: List<String>,
    nodeOutputs: Map<String, NodeOutput>
): String
```

**解析流程：**

```
1. 遍历 dependsOn 中的每个 depId
2. 获取 nodeOutputs[depId]
3. 用正则匹配 prompt 中所有 {{depId...}} 占位符
   pattern = Regex("\\{\\{${depId}(?:\\.([^}]+))?\\}\\}")
4. 如果有匹配 → 替换为 resolvePath(path, nodeOutput) 的值
5. 如果没有匹配 → 记录到 unresolvedDeps

6. 兜底：对 unresolvedDeps 中的依赖，自动将结果追加到 prompt 末尾
   格式: "\n\n## 上游节点结果\n[depId 的结果]: summary"
```

**resolvePath 逻辑：**

```kotlin
private fun resolvePath(path: String, nodeOutput: NodeOutput): String = when {
    path.isEmpty() || path == "result" → nodeOutput.summary
    path == "output" → if (output.isEmpty()) summary else gson.toJson(output)
    path.startsWith("output.") → DotPathResolver.resolveAsString(subPath, output, gson).ifEmpty { summary }
    path.startsWith("metadata.") → DotPathResolver.resolveAsString(subPath, metadata, gson)
    else → nodeOutput.summary  // 未知路径降级到 summary
}
```

### 15.3 NodeOutput 数据结构

```kotlin
data class NodeOutput(
    val summary: String,                    // 节点结果摘要
    val output: Map<String, Any?>,          // OutputExtractor 提取的结构化输出
    val metadata: Map<String, Any?>         // 执行元信息 {success, tokensUsed, stepCount}
)
```

---

## 16. 人工辅助系统

### 16.1 HumanAssistManager

当连续失败达到阈值时，触发人工介入机制：

```
HumanAssistManager
  ├─ 检测连续失败
  ├─ 触发人工辅助请求
  └─ 等待人工响应后恢复执行
```

### 16.2 FailureDetector

```kotlin
class FailureDetector
```

负责检测执行过程中的失败模式，包括：
- 连续工具调用失败
- 子代理执行超时
- 重复相同错误

当检测到持续失败时，通知 `HumanAssistManager` 触发人工介入。

---

## 17. AgentLLMCaller 详解

```kotlin
@Singleton
class AgentLLMCaller @Inject constructor(
    private val preferencesStorage: PreferencesStorage,
    private val secureStorage: SecureStorage
)
```

### 17.1 连接器缓存

```kotlin
private var cachedConnector: LLMConnector? = null
private var cachedConnectorKey: String? = null

private fun getOrCreateConnector(provider: String, modelConfig: ModelConfig): LLMConnector {
    val key = "${provider}|${modelConfig.modelId}|${modelConfig.baseUrl}"
    if (cachedConnectorKey == key && cachedConnector != null) return cachedConnector!!
    val connector = LLMProviderFactory.create(provider, modelConfig)
    cachedConnector = connector
    cachedConnectorKey = key
    return connector
}
```

同一 provider+model+baseUrl 复用连接器实例，避免重复创建。

### 17.2 调用方法

| 方法 | 说明 |
|------|------|
| `call(systemPrompt, userPrompt)` | 基础调用（无 tools） |
| `call(systemPrompt, userPrompt, tools, imageBase64List)` | 带 tools + 图片的调用 |
| `callWithMessages(messages, tools)` | 多轮消息调用（SubAgent 使用） |

### 17.3 请求构建

```kotlin
val request = ChatCompletionRequest(
    model = modelConfig.modelId,
    messages = messages,
    stream = false,
    temperature = 0.3f,      // 编排器和子代理统一使用 0.3
    maxTokens = 2000,         // 编排器和子代理统一使用 2000
    tools = tools,
    apiKey = modelConfig.apiKey ?: "",
    url = "${modelConfig.baseUrl.trimEnd('/')}/chat/completions"
)
```

### 17.4 API Key 获取优先级

```
1. secureStorage.getModelApiKey(currentProvider)  // 按提供商获取
2. secureStorage.getApiKey()                       // 全局 API Key
3. 均为空 → Log.e("No API key configured") → return null
```

---

## 18. 目录结构

```
app/src/main/java/com/example/chat/core/agent/
├── model/
│   ├── BaseAgent.kt                   # Agent 抽象基类
│   ├── AgentInput.kt                  # 统一输入模型
│   ├── AgentOutput.kt                 # 统一输出模型
│   ├── AgentCallback.kt              # 全流程回调接口
│   ├── action/
│   │   ├── AgentAction.kt            # 动作密封类（Spawn/Parallel/Tool/Finish/AskUser）
│   │   ├── ReActStep.kt             # 单步记录
│   │   ├── PlanResult.kt            # 规划结果
│   │   ├── DecodeResult.kt          # 解码结果
│   │   ├── ActionConversions.kt     # AgentAction ↔ RequestAction 转换
│   │   └── ReviewDecision.kt        # 审阅决策（Continue/Retry/Replan）
│   ├── config/
│   │   ├── AgentConfig.kt           # Agent 配置
│   │   ├── TerminationPolicy.kt     # 终止策略 + TerminationDetector
│   │   └── ProtocolVersion.kt      # 协议版本定义
│   └── subagent/
│       ├── SubAgentTask.kt          # 子代理任务
│       └── SubAgentResult.kt        # 子代理结果
├── orchestrator/
│   ├── OrchestratorAgent.kt         # 主编排器
│   ├── OrchestratorPlanner.kt       # LLM 调用 + 协议解码
│   ├── OrchestratorPromptBuilder.kt # 系统提示词构建
│   ├── OrchestratorOutputParser.kt  # Markdown 输出解析
│   ├── TerminationChecker.kt       # 终止检查门面
│   ├── ContinuationManager.kt      # 会话续接
│   └── DynamicIslandNotifier.kt     # 灵动岛通知
├── gateway/
│   ├── AgentGateway.kt              # 网关入口
│   ├── ActionRouter.kt             # 动作路由器
│   ├── RequestValidator.kt         # 请求验证 + DAG 环检测
│   ├── ResponseFormatter.kt        # 响应格式化
│   ├── GatewayObserver.kt          # 观察者接口
│   └── handler/
│       ├── HandlerResult.kt        # 执行结果密封类
│       ├── NodeOutput.kt           # DAG 节点输出
│       ├── OutputExtractor.kt      # 结构化数据提取
│       ├── DotPathResolver.kt      # 点路径解析器
│       ├── DAGExecutor.kt          # SubAgent 级 DAG 执行
│       ├── SpawnAgentHandler.kt    # 单子代理创建处理
│       ├── SpawnParallelHandler.kt # 并行子代理处理
│       ├── FinishHandler.kt        # 完成处理
│       └── AskUserHandler.kt       # 用户提问处理
├── sub/
│   ├── SubAgent.kt                 # 子代理实现
│   ├── SubAgentSpawner.kt         # 子代理工厂
│   ├── SubAgentPromptBuilder.kt   # 子代理提示词构建
│   ├── SubAgentReviewer.kt        # 子代理结果审阅
│   ├── ToolDAGExecutor.kt         # 工具级 DAG 执行
│   ├── model/
│   │   ├── SubAgentAction.kt      # 子代理动作（ExecuteDAG/Single/Finish）
│   │   ├── ToolCallNode.kt        # 工具调用节点
│   │   ├── ToolNodeOutput.kt      # 工具节点输出
│   │   ├── ToolDAGResult.kt       # 工具 DAG 结果
│   │   └── DAGIterationRecord.kt   # DAG 迭代记录
│   └── protocol/
│       ├── SubAgentTool.kt        # 元工具接口
│       ├── SubAgentFinishTool.kt  # finish 元工具
│       └── ExecuteToolsTool.kt    # execute_tools 元工具
├── protocol/
│   ├── AgentProtocol.kt           # 协议接口
│   ├── ProtocolRegistry.kt       # 协议注册表
│   ├── AgentRequest.kt           # 请求体 + RequestAction + AgentSpec
│   ├── AgentResponse.kt          # 响应体 + AgentResultEntry + ResultStatus
│   ├── markdown/
│   │   └── MarkdownV1Protocol.kt # Markdown V1 协议实现
│   └── toolcall/
│       ├── ToolCallV2Protocol.kt  # ToolCall V2 协议实现
│       ├── OrchestratorTool.kt    # 编排器工具接口
│       ├── SpawnAgentTool.kt      # spawn_agent 工具
│       ├── SpawnParallelTool.kt   # spawn_parallel 工具
│       ├── FinishTool.kt         # finish 工具
│       └── AskUserTool.kt        # ask_user 工具
├── skill/
│   ├── Skill.kt                  # Skill 数据类
│   ├── SkillMetadata.kt          # Skill 元数据
│   ├── SkillRegistry.kt         # Skill 注册中心
│   ├── AgentSkillLoader.kt       # Skill 文件加载器
│   └── McpSkillGenerator.kt     # MCP Skill 动态生成器
├── tool/
│   ├── ToolExecutor.kt            # 工具执行引擎
│   ├── ToolRegistry.kt           # 工具注册中心
│   ├── ToolCircuitBreaker.kt     # 熔断器
│   ├── ToolRiskAssessor.kt       # 风险评估器
│   └── ToolExecuteResult.kt      # 工具执行结果
├── infra/
│   ├── AgentLLMCaller.kt         # LLM 调用封装
│   ├── ContextCompressor.kt      # 上下文压缩器
│   ├── AgentSummarizer.kt        # LLM 摘要生成
│   ├── AgentStopSignal.kt        # 停止信号管理
│   ├── AgentReviewer.kt         # 每步审查器
│   └── AgentLogger.kt           # 执行日志
└── humanassist/
    ├── HumanAssistManager.kt     # 人工辅助管理
    ├── HumanAssistModels.kt     # 人工辅助数据模型
    └── FailureDetector.kt       # 失败检测器
```

```
app/src/main/assets/
├── skills/
│   ├── orchestrator_agent.md          # 编排器核心策略
│   ├── orchestrator_markdown_output.md # Markdown 输出格式规范
│   ├── orchestrator_toolcall_format.md # ToolCall 输出格式规范
│   ├── info_query_agent.md            # 信息查询 Skill
│   ├── image_generate_agent.md        # 图片生成 Skill
│   ├── device_control_a11y_agent.md   # 设备操控(无障碍) Skill
│   ├── device_control_vision_agent.md # 设备操控(视觉) Skill
│   ├── app_manage_agent.md            # 应用管理 Skill
│   └── reminder_agent.md             # 提醒定时 Skill
└── prompts/
    └── agent/
        ├── orchestrator_system_template.json  # 编排器系统 Prompt 模板
        ├── react_system_template.json        # ReAct 推理系统 Prompt 模板
        ├── react_summarize_template.json     # ReAct 结果润色模板
        └── subagent_system_template.json     # 子代理系统 Prompt 模板
```

---

## 19. 关键设计决策

### 19.1 为什么两层 DAG？

| 层级 | DAGExecutor（编排器层） | ToolDAGExecutor（子代理层） |
|------|------------------------|---------------------------|
| 粒度 | SubAgent 级 | 工具级 |
| 执行单元 | SubAgentSpawner.spawn() | ToolExecutor.execute() |
| 适用场景 | 不同 Skill 间有依赖 | 同一 Skill 内多工具有依赖 |
| 示例 | 先查位置→再查天气→生成图片 | 同时查新闻+体育+科技 |
| 并行方式 | SubAgentSpawner.spawnParallel() | coroutineScope + async + awaitAll |

### 19.2 为什么子代理用 function calling 而非 Markdown？

1. **消除解析脆弱性**：Markdown 正则解析容易受 LLM 输出格式波动影响
2. **精确参数校验**：JSON Schema 对参数类型和必填项做严格校验
3. **原生 API 支持**：OpenAI / 兼容 API 原生支持 `tool_calls`，无需文本解析中间层
4. **多轮对话一致性**：`assistant(tool_calls)` + `tool(result)` 消息对天然适配 API 格式

### 19.3 为什么编排器保留 Markdown V1？

1. **平滑过渡**：Markdown V1 已有大量 prompt 工程，一次性迁移风险大
2. **模型兼容性**：部分 LLM 对 function calling 支持不佳，Markdown 更通用
3. **协议自动检测**：`ProtocolRegistry.autoDetect()` 自动适配 LLM 的输出格式

### 19.4 审阅器为何不使用 LLM？

当前 `SubAgentReviewer` 和 `AgentReviewer` 均采用纯规则判断：
- **延迟考量**：额外 LLM 调用增加 2-5 秒延迟，对实时交互体验影响大
- **成本控制**：每步审阅调用 LLM 会显著增加 token 消耗
- **规则足够**：当前规则（全部失败→Replan、连续失败→Replan、错误→Retry/Replan）已覆盖主要失败场景
- **finish 交给 LLM**：任务是否完成由 LLM 通过调用 `finish` 工具自主决定，审阅器不做语义判断

### 19.5 为什么编排器使用渐进式披露？

编排器只看各 Skill 的 `capabilitySummary`（能力摘要），不看具体工具列表和详细指南。具体工具参数和完整指南只在 SubAgent 的 prompt 中注入。

- **减少编排器上下文占用**：编排器不需要知道每个工具的参数细节
- **降低 prompt 长度**：避免将所有工具的完整 JSON Schema 注入编排器 prompt
- **关注决策而非执行**：编排器只决定"做什么"（委派哪个 Skill），不关心"怎么做"

### 19.6 为什么设备操控 Skill 互斥？

系统根据无障碍服务启用状态，只保留一个设备操控 Skill：
- 无障碍服务已启用 → `device_control_a11y_agent`（精确坐标操作）
- 无障碍服务未启用 → `device_control_vision_agent`（视觉分析操作）

避免两个 Skill 同时可用导致编排器选择困难，同时确保使用最适合当前设备状态的操作方式。

---

## 20. 依赖注入

所有核心组件均使用 Hilt (`@Singleton`, `@Inject`) 管理生命周期：

| 组件 | 注入方式 | 说明 |
|------|----------|------|
| OrchestratorAgent | `@Singleton` 构造注入 | 主编排器，全局唯一 |
| SubAgentSpawner | `@Singleton` 构造注入 | 子代理工厂 |
| OrchestratorPlanner | `@Singleton` 构造注入 | 规划器 |
| OrchestratorPromptBuilder | `@Singleton` 构造注入 | Prompt 构建器 |
| ToolExecutor | `@Singleton` 构造注入 | 工具执行引擎 |
| ToolRegistry | `@Singleton` 构造注入 | 工具注册中心 |
| ToolCircuitBreaker | `@Singleton` 构造注入 | 熔断器 |
| MCPManager | `@Singleton` 构造注入 | MCP 管理器 |
| AgentLLMCaller | `@Singleton` 构造注入 | LLM 调用封装 |
| SkillRegistry | `@Singleton` 构造注入 | Skill 注册中心 |
| AgentSkillLoader | `@Singleton` 构造注入 | Skill 加载器 |
| McpSkillGenerator | `@Singleton` 构造注入 | MCP Skill 生成器 |
| ContextCompressor | `@Singleton` 构造注入 | 上下文压缩器 |
| AgentReviewer | `@Singleton` 构造注入 | 每步审查器 |
| PreferencesStorage | `@Singleton` 构造注入 | 偏好存储 |
| SecureStorage | `@Singleton` 构造注入 | 安全存储 |

**注意**：`SubAgent` 实例不是单例，每次由 `SubAgentSpawner` 按需创建，任务结束后释放。`TerminationChecker`、`ContinuationManager`、`DynamicIslandNotifier` 在每次 `OrchestratorAgent.run()` 调用时新建。

---

## 21. 数据流全景

```
用户消息
  │
  ▼
OrchestratorAgent.run(AgentInput)
  │
  ├─ OrchestratorPromptBuilder.buildSystemPrompt()
  │   → ReActPromptRuntime.renderOrchestratorPrompt()
  │   → + emotionSection + kgSection + orchestratorSkill + protocol.promptContribution()
  │
  ├─ OrchestratorPromptBuilder.buildUserPrompt()
  │   → 对话历史(最近6条) + 压缩执行记录 + 用户消息 + 步数提示
  │
  ├─ OrchestratorPlanner.plan()
  │   → AgentLLMCaller.call(systemPrompt, userPrompt, tools, images)
  │   → protocol.decodeToResult(toolCalls, content)
  │   → PlanResult(action, thought, tokensUsed, confidence)
  │
  ├─ TerminationChecker.checkTermination()
  │   → TerminationDetector.shouldTerminate()
  │   → compositeConfidence = 0.4×llm + 0.35×progress + 0.25×diversity
  │
  ├─ action.toRequestAction() → AgentRequest
  │
  ├─ AgentGateway.processRequest()
  │   ├─ RequestValidator.validate()
  │   ├─ ActionRouter.route()
  │   │   ├─ SpawnAgentHandler → ContinuationManager.enrichPrompt() → SubAgentSpawner.spawn()
  │   │   │   │
  │   │   │   └─ SubAgent.run()
  │   │   │     ├─ SubAgentPromptBuilder.buildSystemPrompt()
  │   │   │     │   → PromptRuntime.render("subagent_system", variables)
  │   │   │     │   → Skill 加载 + 工具过滤
  │   │   │     │
  │   │   │     ├─ for (iteration in 1..maxSteps):
  │   │   │     │   ├─ AgentLLMCaller.callWithMessages(messages, toolDefs)
  │   │   │     │   ├─ decodeToolCalls() → SubAgentAction
  │   │   │     │   ├─ ExecuteSingle → ToolExecutor.execute()
  │   │   │     │   │   ├─ circuitBreaker.canCall()
  │   │   │     │   │   ├─ ToolRiskAssessor.assess()
  │   │   │     │   │   ├─ executeLocal() / executeMcp()
  │   │   │     │   │   └─ circuitBreaker.recordSuccess/Failure()
  │   │   │     │   ├─ ExecuteDAG → ToolDAGExecutor.execute()
  │   │   │     │   │   └─ Kahn 拓扑排序 → 逐层并行执行
  │   │   │     │   └─ SubAgentReviewer.review() → Replan/Continue
  │   │   │     │
  │   │   │     └─ return SubAgentResult
  │   │   │
  │   │   └─ SpawnParallelHandler → DAGExecutor.execute()
  │   │       └─ Kahn 拓扑排序 → 逐层并行 SubAgentSpawner.spawnParallel()
  │   │
  │   └─ ResponseFormatter.format()
  │
  ├─ ContinuationManager.updateCache()
  ├─ TerminationChecker.recordOutcome()
  │
  └─ return AgentOutput(finalAnswer, toolCalls, steps, totalTokensUsed)
```
