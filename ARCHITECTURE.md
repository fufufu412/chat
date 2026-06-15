# Agent 系统架构

> 本文档描述 `core/agent/` 模块的完整架构、模块职责、依赖关系与端到端数据流。
> 配套资源：`app/src/main/assets/skills/`（Skill 文件）、`app/src/main/assets/prompts/`（Prompt 模板）。

---

## 1. 系统总览

Agent 系统采用 **「编排-执行-审阅」三层架构**，以多 Agent 协同为基础，支持工具调用、Skill 路由、人工协助、动态终止。

```
┌──────────────────────────────────────────────────────────────┐
│  OrchestratorAgent  (主编排器，Hilt 单例)                      │
│  ┌─────────────┐   ┌──────────────┐   ┌──────────────┐        │
│  │   Planner   │──>│   Executor   │──>│   Reviewer   │        │
│  │ (批量规划)  │   │ (DAG 分层)   │   │ (终止/重规划) │        │
│  └─────────────┘   └──────────────┘   └──────────────┘        │
│         │                │                   │               │
│         v                v                   v               │
│  ┌──────────────────────────────────────────────────────┐     │
│  │   SubAgent  /  SubAgentStatefulExecutor             │     │
│  │   (ReAct 多轮循环 / 状态机模式)                       │     │
│  │   ┌──────────────────────────────────────────────┐   │     │
│  │   │   ToolExecutor  (熔断 + 风险评估 + Local/MCP) │   │     │
│  │   └──────────────────────────────────────────────┘   │     │
│  └──────────────────────────────────────────────────────┘     │
└──────────────────────────────────────────────────────────────┘
```

### 核心设计目标

- **可插拔协议**：支持 Tool Calling（V2）与 Markdown（V1）双协议，可按 Skill 切换
- **声明式 Skill**：通过 SKILL.md 元数据自动注册，无需硬编码工具列表
- **DAG 并行**：子代理级和工具级两级 DAG，自动拓扑分层与并发控制
- **状态可恢复**：子代理状态机 + 检查点，支持中断后恢复
- **可控终止**：基于置信度 + 任务进展 + 动作多样性的复合终止策略
- **人工兜底**：连续失败自动转人工协助

---

## 2. 目录结构

```
agent/
├── orchestrator/        # 主编排器（状态机核心）
├── sub/                 # 子代理（执行单元）
├── gateway/             # 请求网关（请求-响应处理）
├── protocol/            # 协议层（Tool Call / Markdown）
│   ├── toolcall/        # V2 Tool Call 协议及元工具
│   │   ├── executor/    # OrchestratorTool 实现
│   │   ├── planner/     # Planner 专用工具
│   │   └── subagent/    # SubAgentTool 实现
│   └── markdown/        # V1 Markdown 协议
├── tool/                # 工具执行层（Local + MCP）
├── skill/               # Skill 加载与管理
├── humanassist/         # 人工协助（Overlay 弹窗）
├── infra/               # 通用基础设施（审阅/压缩/停止信号）
├── parser/              # 解析工具（Markdown / JSON 修复 / YAML）
└── model/               # 领域模型（数据类与配置）
```

---

## 3. 模块详解

### 3.1 编排器 `orchestrator/`

> **核心状态机**：Planner 批量规划 → DAG 分层执行 → Reviewer 审阅与终止。

| 文件 | 职责 |
|------|------|
| `OrchestratorAgent.kt` | 主编排器（Hilt 单例）；总流程编排，串联 Planner/Executor/Reviewer；快速路径直接返回 |
| `OrchestratorPlanner.kt` | 规划器；`planBatch()` 一次生成完整 ExecutionPlan（最多 3 次解码重试） |
| `OrchestratorExecutor.kt` | 执行器；将 `AgentAction` 转为 `AgentRequest` → 网关处理；处理 `NEEDS_MORE_STEPS` 和失败场景 |
| `OrchestratorPromptBuilder.kt` | Prompt 构建器；系统 Prompt（能力域摘要 + 协议格式）+ 多轮对话 user Prompt |
| `OrchestratorOutputParser.kt` | LLM 输出解析器；Markdown 优先 + JSON 回退；占位描述识别 |
| `OrchestratorReviewer.kt` | 编排器审阅器；终止检测 + Finish 拦截（子代理刚失败不允许直接结束） |
| `StepDAGScheduler.kt` | 步骤 DAG 调度器；Kahn 拓扑分层；Finish 强制最后一层 |
| `ContinuationManager.kt` | 续接管理 + Prompt 增强；`{{step1.output.city}}` 占位符替换 + 失败续接上下文 |
| `TerminationChecker.kt` | 动态终止检测；封装 `TerminationDetector` |
| `DynamicIslandNotifier.kt` | 灵动岛 UI 通知；规划/动作生命周期回调 |

### 3.2 子代理 `sub/`

> **两种执行模式**：
> - **LEGACY**（`SubAgent.kt`）：轻量 ReAct 循环，无检查点
> - **STATE_MACHINE**（`SubAgentStatefulExecutor.kt`）：完整状态机，支持检查点恢复与预算弹性扩展

| 文件 | 职责 |
|------|------|
| `SubAgent.kt` | LEGACY 模式；Tool Call 多轮对话循环；简单 Skill 跳过 DAG 策略 |
| `SubAgentStatefulExecutor.kt` | 状态机模式；`CREATED→PLANNING→EXECUTING→REVIEWING` 循环 |
| `SubAgentSpawner.kt` | 子代理生成器（Hilt 单例）；按 Skill 配置选择 LEGACY/STATE_MACHINE |
| `SubAgentPromptBuilder.kt` | 子代理 Prompt 构建；按 Skill 加载指令 + 工具白名单过滤 |
| `SubAgentReviewer.kt` | 批次审阅器；全部失败→Replan，连续失败超阈值→Replan |
| `SubAgentExecutionUtils.kt` | 共享纯工具方法；`parseArgs` / `describeAction` / `buildDAGResultSummary` |
| `ToolDAGExecutor.kt` | 工具级 DAG 执行器（与 `gateway/handler/DAGExecutor` 不同）；Kahn 拓扑 + 逐层执行 |
| `model/SubAgentAction.kt` | 动作密封类：`ExecuteDAG` / `ExecuteSingle` / `Finish` / `AskUser` + DAG 节点类型 |
| `statemachine/` | 状态机组件（详见 3.2.1） |

#### 3.2.1 状态机组件 `sub/statemachine/`

| 文件 | 职责 |
|------|------|
| `SubAgentState.kt` | 状态枚举（CREATED/PLANNING/EXECUTING/REVIEWING/CHECKPOINTED/RECOVERING/WAITING_USER/FAILED/TERMINATED）+ 事件 + Checkpoint 数据类 |
| `SubAgentStateMachine.kt` | 状态机引擎；转换表验证 + `computeTargetState` + 上下文更新 |
| `BudgetController.kt` | 预算/超时/迭代次数控制；80%/95% 预警 |
| `TokenCalibrator.kt` | Token 估算校准器；利用 LLM 真实用量修正估算系数（滑动窗口） |
| `CheckpointManager.kt` | 检查点管理；`ConcurrentHashMap` 存储 + 过期清理 + 每任务上限 5 个 |
| `MessageHistoryManager.kt` | 消息历史管理；Token 预算智能压缩（80% 触发 / 60% 目标）；快照去重；O(1) toolCallId 索引 |

### 3.3 网关 `gateway/`

> **请求-响应处理中心**：协议检测 → Schema 校验 → Handler 路由 → 响应格式化。

| 文件 | 职责 |
|------|------|
| `AgentGateway.kt` | 网关主入口；`process()` 从原始 LLM 输出，`processRequest()` 从已解析请求 |
| `ActionRouter.kt` | 按 `RequestAction` 类型分发到对应 Handler |
| `GatewayObserver.kt` | 可观测性接口 + `LogGatewayObserver` 默认实现 |
| `RequestValidator.kt` | Schema 验证；字段完整性 + DAG 环检测（Kahn 算法） |
| `ResponseFormatter.kt` | 委托协议 `encodeResponse()` 格式化为 observation 文本 |
| `handler/` | 动作处理器（详见 3.3.1） |

#### 3.3.1 处理器 `gateway/handler/`

| 文件 | 职责 |
|------|------|
| `SpawnAgentHandler.kt` | 单子代理创建；拦截自委派；设备操控类 Skill 自动增加 maxSteps |
| `SpawnParallelHandler.kt` | 并行/DAG 调度；根据 config 选择 `DAGExecutor` 或 `DataflowDAGExecutor` |
| `FinishHandler.kt` | 将 answer 包装为 `AgentResponse`，无执行逻辑 |
| `AskUserHandler.kt` | 转发到 `HumanAssistManager.askUser()` |
| `DAGExecutor.kt` | BSP 风格 DAG；Kahn 拓扑分层 + 逐层 join + 占位符解析 + 失败环强制执行 |
| `DataflowDAGExecutor.kt` | Tomasulo 风格 DAG；协程 `Deferred` 依赖图，节点就绪即发射，`Semaphore` 并发控制 |
| `DotPathResolver.kt` | 点路径解析（`a.b.c` / `a[0].b`），供 DAG 占位符和 ContinuationManager 使用 |
| `HandlerResult.kt` | Handler 统一返回类型（`AgentResponse` + `rawSubAgentResults`） |
| `NodeOutput.kt` | DAG 节点输出（`summary` / `output` / `metadata`），借鉴 Dify VariablePool 模式 |
| `OutputExtractor.kt` | 从子代理 summary 提取结构化 JSON（优先 ` ```json ` 代码块，回退正则匹配 `{...}`） |

### 3.4 协议层 `protocol/`

> **可插拔协议**（策略模式）：`AgentProtocol` 定义接口，实现类按版本/格式区分。

| 文件 | 职责 |
|------|------|
| `AgentProtocol.kt` | 协议接口（`decode` / `decodeToolCalls` / `encodeResponse` / `toolDefinitions` / `promptContribution`） |
| `AgentRequest.kt` | 协议无关的统一请求体 + `RequestAction` 密封类 + `AgentSpec` |
| `AgentResponse.kt` | 统一响应体 + `AgentResultEntry` + `ResultStatus` 枚举 |
| `ProtocolRegistry.kt` | 协议注册表（线程安全）；多版本共存 + autoDetect 优先 |

#### 3.4.1 协议实现

| 文件 | 职责 |
|------|------|
| `markdown/MarkdownV1Protocol.kt` | V1 Markdown 协议；委托 `OrchestratorOutputParser` 解析 |
| `toolcall/ToolCallV2Protocol.kt` | V2 Tool Call 协议；注册 `SpawnAgent` / `SpawnParallel` / `Finish` / `AskUser` 四个工具 |
| `toolcall/PlannerToolCallProtocol.kt` | Planner 专用协议；`submit_execution_plan`（批量）+ `fast_finish`（简单聊天） |

#### 3.4.2 元工具基础设施 `protocol/toolcall/`

> 统一元工具的定义、解码与 Schema 生成。

| 文件 | 职责 |
|------|------|
| `MetaTool.kt` | 协议级元工具统一接口（`name` / `definition` / `decode`） |
| `OrchestratorTool.kt` | 编排器工具接口，继承 `MetaTool<RequestAction>` |
| `ToolSchema.kt` | JSON Schema DSL 构建器（`tool` / `string` / `integer` / `number` / `bool` / `enum` / `array` / `obj`） |
| `SchemaFragments.kt` | 跨工具共享 Schema 片段（`orchestratorFinishParams` / `subAgentFinishParams` / `askUserParams` / `agentItem`） |
| `ActionDecoder.kt` | 共享解码逻辑（`decodeSpawnAgent` / `decodeSpawnParallel` / `decodeFinish` / `decodeAskUser` / `decodeByActionType`） |
| `JsonExt.kt` | `JsonObject` 便捷扩展（`getString` / `getInt` / `getFloat` / `getStringList` / `getJsonArray`） |

#### 3.4.3 元工具实现

| 子包 | 文件 | 职责 |
|------|------|------|
| `executor/` | `SpawnAgentTool.kt` | `spawn_agent` 委派单个子代理 |
| `executor/` | `SpawnParallelTool.kt` | `spawn_parallel` 并行委派多个子代理（支持 DAG） |
| `executor/` | `FinishTool.kt` | `finish` 任务完成 |
| `executor/` | `AskUserTool.kt` | `ask_user` 向用户提问 |
| `executor/` | `SubmitPlanToExecutorTool.kt` | `submit_plan_to_executor` Planner→Executor 单步提交 |
| `planner/` | `SubmitExecutionPlanTool.kt` | `submit_execution_plan` 批量多步规划 |
| `planner/` | `FastFinishTool.kt` | `fast_finish` 简单聊天快速完成 |
| `subagent/` | `SubAgentTool.kt` | 子代理工具接口，继承 `MetaTool<SubAgentAction>` |
| `subagent/` | `ExecuteToolsTool.kt` | `execute_tools` DAG 批量工具调用（含畸形 JSON 修复） |
| `subagent/` | `SubAgentFinishTool.kt` | 子代理 `finish` |
| `subagent/` | `SubAgentAskUserTool.kt` | 子代理 `ask_user` |

### 3.5 工具执行层 `tool/`

> **执行单元**：熔断 + 风险评估 + Local/MCP 分发 + 设备互斥。

| 文件 | 职责 |
|------|------|
| `ToolExecutor.kt` | 工具执行器（Hilt 单例）；熔断 → 风险评估 → Local/MCP 分发 → 设备写操作互斥 → emoji 过滤 |
| `ToolRegistry.kt` | 工具注册表；全量工具定义（Local + MCP）+ 本地状态上下文（无障碍服务状态） |
| `ToolCircuitBreaker.kt` | 熔断器 shim，委托 `AgentCircuitBreaker` |
| `ToolExecuteResult.kt` | 工具执行结果（`text` / `serverId` / `invokeResult` / `isError` / `isEmpty`） |
| `ToolRiskAssessor.kt` | 上下文感知风险评估；CRITICAL 关键词阻断 / HIGH 关键词警告 / Unicode 归一化防绕过 |
| `ToolSessionContext.kt` | 协程上下文元素，传递 sessionId 给 `HumanAssistTool` 等 |

### 3.6 Skill 系统 `skill/`

> **声明式能力注册**：SKILL.md 元数据自动解析，支持 MCP 动态生成。

| 文件 | 职责 |
|------|------|
| `SkillMetadata.kt` | Skill 元数据 + `SkillEntry`（含 `effectiveAllowedTools` 含 `BASE_TOOLS`） |
| `AgentSkillLoader.kt` | 从 `assets/skills/` 加载 SKILL.md（Hilt 单例）；动态注册/注销；Frontmatter 解析；脚本提取 |
| `McpSkillGenerator.kt` | 为每个 MCP 服务器动态生成 `SkillEntry`；每次编排前刷新 |

### 3.7 人工协助 `humanassist/`

> **失败兜底**：连续失败自动转人工，Overlay 弹窗 + 挂起等待。

| 文件 | 职责 |
|------|------|
| `FailureDetector.kt` | 失败检测器：连续失败 3 次 / 重复动作 3 次 / UI 状态循环 / Token 溢出 |
| `HumanAssistManager.kt` | 人工协助管理器（全局单例）；`SharedFlow` 通知 Overlay；挂起等待用户响应；含频率限制、敏感词过滤、输入净化 |
| `HumanAssistModels.kt` | `AskUserReason` 枚举 + `HumanAssistRequest` / `Response` 数据类 |

### 3.8 基础设施 `infra/`

| 文件 | 职责 |
|------|------|
| `AgentReviewer.kt` | 每步审阅器（规则驱动）；错误结果→Retry/Replan，空结果→Replan，授权/超时→Replan |
| `AgentStopSignal.kt` | 硬件按键停止信号（全局单例）；`SharedFlow` 通知 ChatViewModel；1.5 秒冷却期 |
| `ContextCompressor.kt` | 上下文分层压缩；最近 3 步完整保留，中间步骤精简，最早单行摘要；字符预算超限强制压缩 |
| `ObservationUtils.kt` | 统一 observation 错误判断；集中管理「错误:」/「失败」/「STUCK」等匹配 |

### 3.9 解析工具 `parser/`

| 文件 | 职责 |
|------|------|
| `MarkdownActionParser.kt` | Markdown 解析；`## Thought` / `## Action` 段提取 + key-value + 子段（YAML/`###`） |
| `ArgsJsonParser.kt` | JSON 参数解析 + 自动修复（等号 / 单引号 / 无引号 key / 尾部逗号 / 坐标浮点） |
| `JsonRepairer.kt` | 统一 JSON 修复与容错；引号修复 + 语法修复 + 畸形数组修复 + 逐对象提取 |
| `ProtocolVersionDetector.kt` | 协议版本检测与校验（从 kvMap 检测 + 字段兼容性校验） |
| `FrontmatterParser.kt` | YAML Frontmatter 解析器，用于 SKILL.md 元数据提取 |

### 3.10 领域模型 `model/`

| 文件 | 职责 |
|------|------|
| `BaseAgent.kt` | Agent 抽象基类；id / name / description + 生命周期（`initialize` / `destroy`） |
| `AgentInput.kt` | 编排器输入；`userMessage` / `conversationContext` / `role` / `sessionId` / 图片 / 附件 / 位置 |
| `AgentOutput.kt` | 编排器输出；`finalAnswer` / `toolCalls` / `steps` / token 统计 |
| `AgentCallback.kt` | 生命周期回调接口；`onThought` / `onActionStart` / `onObservation` / `onFinish` + SubAgent/Parallel 回调 |
| `action/AgentAction.kt` | 动作密封类：`SpawnAgent` / `SpawnParallel` / `ToolCall` / `Finish` / `AskUser` |
| `action/ActionConversions.kt` | `AgentAction` ↔ `RequestAction` 双向转换 |
| `action/DecodeResult.kt` | 协议解码完整结果（`action` / `thought` / `confidence`） |
| `action/ExecutionPlan.kt` | 执行计划（`steps` / `thought` / `confidence` / `isFastPath`）+ `PlannedStep` + `StepExecutionResult` |
| `action/PlanResult.kt` | ReAct 单步规划结果 |
| `action/ReActStep.kt` | ReAct 循环中的单步记录 |
| `action/ReviewDecision.kt` | 审阅器输出密封类：`Continue` / `Retry` / `Replan` |
| `config/AgentConfig.kt` | 全局配置（globalMaxSteps / subAgentMaxSteps / terminationPolicy / dagMaxConcurrency） |
| `config/ProtocolVersion.kt` | 协议版本定义与注册表 |
| `config/TerminationPolicy.kt` | 动态终止策略 + `TerminationDetector`（LLM 自报 0.4 + 任务进展 0.35 + 动作多样性 0.25） |
| `subagent/SubAgentResult.kt` | 子代理执行结果 |
| `subagent/SubAgentTask.kt` | 子代理任务定义（`prompt` / `maxSteps` / `timeoutMs` / `skillId` / `sessionId`） |

---

## 4. 端到端数据流

```
[用户消息]
    │
    ▼
OrchestratorAgent.run(AgentInput)
    │
    ├── 1. McpSkillGenerator.refreshMcpSkills()      # 刷新 MCP 动态 Skill
    ├── 2. ensureProtocolsRegistered()               # 注册协议（MarkdownV1 / ToolCallV2 / PlannerToolCall）
    │
    ▼
[Phase 1: PLANNER]  OrchestratorPlanner.planBatch()
    │
    ├── OrchestratorPromptBuilder.buildSystemPrompt()  # 能力域摘要 + 协议格式
    ├── OrchestratorPromptBuilder.buildMessages()       # 对话历史 + 附件 + 执行记录
    ├── LLMCaller.callWithMessages(messages, tools)     # 调用 LLM，传入 submit_execution_plan / fast_finish
    ├── PlannerToolCallProtocol.decodeToPlan()          # 解码为 ExecutionPlan
    └── validatePlan()                                  # 校验 Plan 合法性
    │
    ▼
[Phase 1.5: 快速路径判断]
    │
    ├── plan.isFastPath && plan.isDirectFinish()? ──> 直接返回 AgentOutput(finalAnswer)
    │
    ▼
[Phase 2: EXECUTOR]  按 DAG 分层执行
    │
    ├── StepDAGScheduler.schedule(plan.steps)           # Kahn 拓扑分层
    │
    ├── 逐层执行:
    │   │
    │   ├── 单步骤: executor.execute() 串行
    │   │
    │   └── 多步骤: supervisorScope + async 并行
    │       │
    │       ▼
    │   OrchestratorExecutor.execute(action)
    │       │
    │       ├── AgentAction.toRequestAction()           # 转换为 RequestAction
    │       ├── ContinuationManager.enrichPrompt()      # 注入上下文 + 占位符替换
    │       ├── AgentGateway.processRequest(request)    # 网关处理
    │       │   │
    │       │   ├── RequestValidator.validate()         # Schema 校验
    │       │   ├── ActionRouter.route()                # 路由到 Handler
    │       │   │   │
    │       │   │   ├── SpawnAgentHandler ──> SubAgentSpawner.spawn()
    │       │   │   │       │
    │       │   │   │       ▼
    │       │   │   │   SubAgent / StatefulExecutor.run()
    │       │   │   │       │
    │       │   │   │       ├── SubAgentPromptBuilder.buildSystemPrompt()
    │       │   │   │       ├── [LLM 调用循环]:
    │       │   │   │       │   ├── LLMCaller.callWithMessages()
    │       │   │   │       │   ├── decodeToolCalls() ──> SubAgentAction
    │       │   │   │       │   │   │
    │       │   │   │       │   │   ├── ExecuteSingle ──> ToolExecutor.execute()
    │       │   │   │       │   │   │   ├── ToolCircuitBreaker 检查
    │       │   │   │       │   │   │   ├── ToolRiskAssessor 评估
    │       │   │   │       │   │   │   └── LocalToolCenter / MCPManager
    │       │   │   │       │   │   │
    │       │   │   │       │   │   ├── ExecuteDAG ──> ToolDAGExecutor.execute()
    │       │   │   │       │   │   ├── Finish ──> 返回 SubAgentResult
    │       │   │   │       │   │   └── AskUser ──> HumanAssistManager.askUser()
    │       │   │   │       │   │
    │       │   │   │       │   ├── SubAgentReviewer.review()
    │       │   │   │       │   ├── MessageHistoryManager 压缩检查
    │       │   │   │       │   ├── BudgetController 预算检查
    │       │   │   │       │   └── [步数扩展] hasRecentProgress? ──> +3 步
    │       │   │   │       │
    │       │   │   │       └── 返回 SubAgentResult
    │       │   │   │
    │       │   │   ├── SpawnParallelHandler ──> DAGExecutor / DataflowDAGExecutor
    │       │   │   │       └── 拓扑排序 ──> 逐层/数据流执行 SubAgentSpawner
    │       │   │   │
    │       │   │   ├── FinishHandler ──> 包装 AgentResponse
    │       │   │   └── AskUserHandler ──> HumanAssistManager.askUser()
    │       │   │
    │       │   └── ResponseFormatter.format()          # 编码为 observation
    │       │
    │       ├── ContinuationManager.updateCache()       # 更新续接缓存
    │       └── 返回 ExecutionResult
    │
    └── processTierAndHandleFailures():
        │
        ├── FailureDetector.detect()                    # 失败检测（循环/Token 溢出/UI 不变）
        │   ├── 检测到 ──> HumanAssistManager.askUser()  # 人工协助
        │   │   ├── 用户回复 ──> replan（回到 Phase 1）
        │   │   └── 用户无响应 ──> 终止
        └── 执行失败 ──> replan（最多 2 次）
    │
    ▼
[Finish 步骤] ──> selectFinalAnswer()  # 优先真实 observation，降级 Planner 盲写 answer
    │
    ▼
AgentOutput(finalAnswer, toolCalls, steps, totalTokensUsed)
    │
    ▼
[最终输出给用户]
```

---

## 5. Skill 系统

> **声明式能力注册**：通过 `app/src/main/assets/skills/{skill_id}/SKILL.md` 的 YAML Frontmatter 声明元数据。

### 5.1 SKILL.md 结构

```markdown
---
name: skill_id
description: 能力描述
domain: local | mcp
priority: 5
appendable: true | false
allowed-tools: toolA, toolB, toolC
triggerKeywords: 关键词1, 关键词2
---

# Skill 工作指南（Markdown 正文）

详细操作流程、约束、异常处理...
```

### 5.2 内置 Skill 清单

| Skill | 优先级 | 可追加 | 主要工具 |
|-------|--------|--------|----------|
| `app_manage` | 5 | ✓ | `launchApp`, `searchApp`, `getInstalledApps`, `uninstallApp` |
| `device_control_vision` | 10 | ✓ | `captureScreen`, `analyzeImage`, `tap`, `swipe`, `inputText` |
| `device_control_a11y` | 10 | ✓ | `getUITree`, `a11yTap`, `a11ySwipe`, `a11yInputText` |
| `file_manage` | 5 | ✓ | `createFile`, `readFile` |
| `image_understanding` | 9 | ✗ | `analyzeImage` |
| `location` | 5 | ✓ | `getLocation` |
| `reminder` | 5 | ✓ | `createOneTimeReminder`, `createDailyReminder`, `createIntervalReminder` |
| `news_query` | 5 | ✓ | `executeScript` |
| `image_generate` | 8 | ✗ | `enhanceImagePrompt`, `generateImage` |
| `music_search` | 5 | ✓ | `executeScript`, `executeCommand` |

### 5.3 Skill 与 Agent 的集成

```
SkillMetadata (YAML)
    │
    ▼
AgentSkillLoader (启动时加载 + 运行时刷新)
    │
    ├──> McpSkillGenerator 动态追加 MCP Skill
    │
    ▼
SkillEntry（含 effectiveAllowedTools）
    │
    ├──> OrchestratorPromptBuilder ──> 能力域摘要（注入 Planner prompt）
    │
    └──> SubAgentPromptBuilder ──> skillSections + toolDescriptions（注入子代理 prompt）
```

**关键机制**：
- `name` + `description` + `triggerKeywords` → 编排器 `capabilityDescriptions`，让 Planner 根据用户意图匹配
- SKILL.md 正文 → 注入子代理 `skillSections`（作为「工作手册」）
- `allowed-tools` → 注入子代理 `toolDescriptions`（工具白名单）

---

## 6. Prompt 模板体系

> **模块化组装 + 职责分离**：`app/src/main/assets/prompts/` 下分四类模板。

### 6.1 目录结构

```
prompts/
├── chat/          # 聊天系统 Prompt（11 个子模板 + 1 个总装）
├── orchestrator/  # 编排器策略（6 个）
├── agent/         # 子代理/编排器系统模板（3 个）
├── scheduler/     # 调度器模板（4 个）
└── analysis/      # 分析类模板（2 个）
```

### 6.2 关键模板

| 模板 | 版本 | 用途 |
|------|------|------|
| `chat/chat_system_template.json` | - | 聊天系统 Prompt 总装（composition 组装 11 个子模板） |
| `agent/orchestrator_system_template.json` | 2.0.1 | 编排器系统 Prompt（注入能力域摘要） |
| `agent/subagent_system_template.json` | 2.1.0 | 子代理系统 Prompt（注入 Skill + 工具列表） |
| `agent/agent_summarize_template.json` | 1.0.0 | 执行完成后归纳润色 |
| `orchestrator/orchestrator_planner.md` | - | 规划层策略与意图识别 |
| `orchestrator/orchestrator_executor.md` | - | 执行层调度规则 |
| `orchestrator/orchestrator_reviewer.md` | - | 审阅层决策（finish / replan / retry / ask_user） |
| `orchestrator/orchestrator_toolcall_format.md` | - | Tool Calling 格式规范（V2） |
| `orchestrator/orchestrator_markdown_output.md` | - | Markdown v2 输出格式规范（V1） |
| `analysis/emotion_analysis_template.json` | 2.0.0 | 情感分析（36 种情感类型） |
| `analysis/image_enhance_template.json` | 2.0.0 | 图片提示词增强 |

### 6.3 变量系统

- **Handlebars 风格**：`{{variable}}` 语法，支持 `{{#if}}` 条件块、`{{#each}}` 循环
- **变量类型**：STRING / BOOLEAN / LIST
- **模块化组装**：`chat_system_template.json` 通过 `composition` 声明 11 个子模板组装顺序
- **Fallback**：`chat_simple_template.json` 作为极简 fallback

### 6.4 角色人设防漂移（三重机制）

1. **`chat_depth_prompt_template`**：在对话历史**中间**插入锚定提示
2. **`chat_phi_template`**：在对话历史**之后**收尾约束
3. **`chat_personality_traits_template` v2.0**：叙述化散文代替条目列表

---

## 7. 协议层详解

### 7.1 协议对比

| 维度 | V1 Markdown | V2 Tool Call |
|------|-------------|--------------|
| 输出格式 | `## Thought` / `## Action` 段 | OpenAI function calling `tool_calls` |
| 解析复杂度 | 需 Markdown 解析器 | 直接结构化 JSON |
| 容错能力 | 强（多种 Markdown 变体） | 弱（依赖 LLM 输出合法性） |
| 参数校验 | 仅格式校验 | Schema 严格校验 |
| 适用场景 | 旧模型、容错优先 | 新模型、结构化优先 |

### 7.2 双轨制

编排器同时注册两个协议：
- **V2 Tool Call**（`ToolCallV2Protocol`）：注册 `spawn_agent` / `spawn_parallel` / `finish` / `ask_user` 四个工具
- **V1 Markdown**（`MarkdownV1Protocol`）：委托 `OrchestratorOutputParser` 解析

`ProtocolRegistry.autoDetect` 优先尝试新版本解码，失败时降级。

### 7.3 元工具设计

**核心思想**：所有协议级元工具（编排器、Planner、子代理）共享 `MetaTool<A>` 泛型接口，通过 `ActionDecoder` + `ToolSchema` DSL 消除手写 `mapOf` 和 Gson 解码。

```
MetaTool<A>  (统一接口)
  │
  ├── OrchestratorTool : MetaTool<RequestAction>
  │     └── executor/{SpawnAgentTool, SpawnParallelTool, FinishTool, AskUserTool, SubmitPlanToExecutorTool}
  │
  └── SubAgentTool : MetaTool<SubAgentAction>
        └── subagent/{ExecuteToolsTool, SubAgentFinishTool, SubAgentAskUserTool}

（不实现接口，但共享 ToolSchema / ActionDecoder）
  └── planner/{SubmitExecutionPlanTool, FastFinishTool}
```

---

## 8. 安全与可观测性

### 8.1 三层安全防护

1. **工具级**：`ToolRiskAssessor` 上下文感知风险评估
   - CRITICAL 关键词阻断（金融、支付页面）
   - HIGH 关键词警告
   - Unicode 归一化防绕过
2. **执行级**：`ToolCircuitBreaker` 熔断器
   - 连续失败自动断开
   - 委托 `AgentCircuitBreaker`（全局单例）
3. **流程级**：`FailureDetector` 失败检测
   - 连续失败 3 次 → 人工协助
   - 重复动作 3 次 → 人工协助
   - UI 状态循环 → 人工协助
   - Token 溢出 → 人工协助

### 8.2 终止策略

`TerminationDetector` 复合置信度评估：

```
总分 = LLM 自报置信度 × 0.4
     + 任务进展分 × 0.35
     + 动作多样性分 × 0.25
```

- 低于阈值 → 继续
- 连续 N 步无进展 → 触发 `OrchestratorReviewer` 决策

### 8.3 可观测性

`GatewayObserver` 接口 + `LogGatewayObserver` 默认实现：
- 请求/验证/Handler 生命周期事件
- 便于接入分布式追踪（OpenTelemetry 等）

---

## 9. 关键技术决策

| 决策 | 原因 |
|------|------|
| **DAG 而非链式** | 多独立任务自动并行，提高吞吐 |
| **两种执行模式（LEGACY + STATE_MACHINE）** | 简单 Skill 走 LEGACY（轻量），复杂 Skill 走 STATE_MACHINE（可恢复） |
| **协议双轨制** | 兼容旧模型，渐进迁移 |
| **Skill 声明式而非硬编码** | 业务方无需改代码即可新增/调整能力 |
| **Prompt 模块化组装** | 单模板变量爆炸 → 拆分为 11 个子模板，职责清晰 |
| **PHI（后历史指令）** | 对话历史后的最终约束，防止长对话中的指令漂移 |
| **MetaTool 泛型 + DSL** | 消除协议层与工具实现的耦合，重复代码减少 50%+ |
| **BaseAgent 抽象** | 为多 Agent 类型（Orchestrator/SubAgent）提供统一生命周期 |

---

## 10. 扩展指南

### 10.1 新增 Skill

1. 在 `app/src/main/assets/skills/{skill_id}/` 创建 `SKILL.md`
2. 编写 YAML Frontmatter（`name` / `description` / `allowed-tools` / `triggerKeywords`）
3. 编写 Markdown 正文（工作流程、约束、异常处理）
4. 如需 Python 脚本，放在 `scripts/` 子目录，通过 `executeScript` 调用

### 10.2 新增协议版本

1. 在 `protocol/` 下创建新子包
2. 实现 `AgentProtocol` 接口
3. 在 `OrchestratorAgent.ensureProtocolsRegistered()` 注册
4. 如需新元工具，在 `protocol/toolcall/{executor|planner|subagent}/` 添加

### 10.3 新增子代理执行模式

1. 在 `sub/` 下实现新的 Executor
2. 在 `SubAgentSpawner` 中按 Skill 配置选择模式
3. 在 `sub/statemachine/` 中复用状态机组件

### 10.4 新增动作类型

1. 在 `model/action/AgentAction.kt` 添加密封类分支
2. 在 `protocol/AgentRequest.kt` 的 `RequestAction` 添加对应分支
3. 在 `ActionConversions.kt` 添加双向转换
4. 在 `gateway/ActionRouter.kt` 添加 Handler
5. 在 `protocol/toolcall/executor/` 添加新元工具

---

## 11. 术语表

| 术语 | 含义 |
|------|------|
| **Orchestrator** | 主编排器，负责意图理解、计划生成、子代理调度 |
| **SubAgent** | 子代理，执行具体 Skill 的多轮 ReAct 循环 |
| **Skill** | 声明式能力单元，由 SKILL.md 定义 |
| **Protocol** | LLM 通信协议（Tool Call / Markdown） |
| **MetaTool** | 协议级元工具，由 LLM 调用的「虚拟工具」 |
| **DAG** | 有向无环图，描述子代理/工具间的依赖关系 |
| **ReAct** | Reason + Act，LLM 推理-行动循环 |
| **BSP** | Bulk Synchronous Parallel，步内并行 |
| **Tomasulo** | 动态调度算法，节点就绪即发射 |
| **PHI** | Post-History Instruction，对话历史后的最终约束 |
| **FastPath** | 快速路径，简单聊天直接返回不进入执行流 |
