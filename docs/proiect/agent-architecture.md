# Agent 架构文档

## 一、系统概览

本系统采用 **编排器-子代理 (Orchestrator-SubAgent)** 的分层架构，结合 **渐进式披露 (Progressive Disclosure)** 设计。编排器仅接收能力摘要进行任务分配，子代理获取完整工具参数和 Skill 指南执行具体操作。

```
用户请求
    ↓
OrchestratorAgent（主编排器）
    │  仅可见：各 Skill 的 capabilitySummary
    │
    ├─→ SpawnAgent(skillId)         → SubAgent 加载对应 Skill + 精确工具集
    ├─→ SpawnParallel               → 多个 SubAgent 并行执行
    ├─→ DAG SpawnParallel           → 带依赖的 DAG 拓扑排序分层并行
    ├─→ AskUser                     → 人工协助（安全策略管控）
    └─→ Finish                      → 返回最终答案
```

### 消息处理路径（统一 Agent 路径）

所有用户消息均通过统一的 Agent 路径处理，不存在独立的意图识别层：

```
用户消息
    ↓
ReActChatCoordinator.processUserMessage()
    ├─ MessagePreprocessor.preprocess()    ← 情感分析 + KG 记忆（可选）
    ├─ OrchestratorAgent.run()             ← 统一 Agent 路径
    └─ AgentSummarizer.summarize()         ← 角色风格润色
```

`MessagePreprocessor` 承接原有的情感/KG 预处理逻辑（从旧 `ChatIntentProcessor` 迁移），不做意图识别，仅负责：
- 情感分析（`EmotionAnalyzer`）
- 知识图谱记忆写入（`ContextManager.rememberWithKG()`）

图片生成、设备操控、提醒等能力均通过 Skill 驱动，编排器根据用户请求自动路由到对应 Skill。

### 核心设计理念

| 理念 | 说明 |
|------|------|
| **渐进式披露** | 编排器看摘要，子代理看详情，减少 Token 消耗 |
| **Skill 驱动** | 每个 Skill 声明 `toolNames` 白名单，实现精确工具注入 |
| **动态 MCP Skill** | 每个 MCP 服务器自动生成独立 Skill，按服务器粒度路由 |
| **上下文富化** | 编排器自动注入时间/位置等上下文到子代理 prompt |
| **动态终止** | 基于置信度 + 原地踏步检测的智能终止策略 |
| **DAG 并行** | 支持带依赖关系的子代理 DAG 拓扑排序分层并行执行 |
| **人工协助** | 内置安全策略管控的 AskUser 机制，子代理卡死时自动请求人工介入 |
| **全局停止** | 音量键触发的全局取消信号，含冷却期防误触 |
| **协议网关** | Gateway 统一入口：协议自动检测 → Schema 验证 → Handler 路由 → 响应格式化 |
| **策略模式协议** | Markdown V1（文本解析）+ ToolCall V2（function calling），默认 V2，不支持 tool call 时自动降级 V1 |
| **工具风险管控** | ToolRiskAssessor 三级风险评估（LOW/HIGH/CRITICAL），敏感页面自动阻断写操作 |
| **JSON 参数修复** | ArgsJsonParser 自动修复 LLM 输出的常见 JSON 格式错误（等号写法、单引号、尾部逗号等） |

---

## 二、目录结构

```
core/agent/
├── model/                           # 数据模型
│   ├── action/                      # 动作与规划结果
│   │   ├── AgentAction.kt           # 动作密封类（SpawnAgent/SpawnParallel/ToolCall/Finish/AskUser）
│   │   ├── PlanResult.kt            # 规划结果（action: AgentAction 非空 + thought + tokens + confidence）
│   │   ├── DecodeResult.kt          # 协议解码结果（action + thought + confidence）
│   │   ├── ActionConversions.kt     # AgentAction ↔ RequestAction 双向转换扩展
│   │   └── ReActStep.kt             # ReAct 单步记录
│   ├── AgentInput.kt                # 编排器输入（userMessage/role/images/location/emotion/KG）
│   ├── AgentOutput.kt               # 编排器输出（answer/toolCalls/steps/tokens）
│   ├── AgentConfig.kt               # 全局配置（globalMaxSteps/subAgentMaxSteps/terminationPolicy）
│   ├── AgentCallback.kt             # 回调接口（onThought/onActionStart/onObservation/onFinish）
│   ├── BaseAgent.kt                 # Agent 抽象基类（id/name/description/生命周期/日志）
│   ├── config/                      # 配置子模型
│   │   ├── ProtocolVersion.kt       # Markdown 格式版本定义（v1/v2 字段白名单 + 版本检测）
│   │   └── TerminationPolicy.kt     # 动态终止策略（maxSteps/confidenceThreshold/weights）
│   ├── ToolScope.kt                 # 工具池枚举（仅 ToolRegistry 内部使用）
│   ├── SubAgentTask.kt              # 子代理任务定义
│   └── SubAgentResult.kt            # 子代理执行结果
├── orchestrator/                    # 编排器系统
│   ├── OrchestratorAgent.kt         # 主编排器（TAO 循环 + Gateway 分发 + 上下文富化 + 续接）
│   ├── OrchestratorPlanner.kt       # 规划器（通过 protocol.decodeToResult() 统一解码，带重试）
│   ├── OrchestratorPromptBuilder.kt # Prompt 构建（通过 protocol 策略方法注入格式指令 + 渐进式披露）
│   ├── OrchestratorOutputParser.kt  # Markdown 输出解析（Markdown 优先 + JSON 回退，含 DAG）
│   ├── ContinuationManager.kt       # 子代理续接管理（缓存 + Prompt 增强 + 续接压缩 + 失败模式检测）
│   ├── TerminationChecker.kt       # 动态终止检测（复合置信度 + 原地踏步 + 最大步数）
│   └── DynamicIslandNotifier.kt     # 灵动岛 UI 通知（动作开始/完成通知）
├── gateway/                         # 协议网关系统
│   ├── AgentGateway.kt              # 网关入口（协议检测 → 验证 → 路由 → 格式化）
│   ├── ActionRouter.kt              # 动作路由器（按 RequestAction 分发到 Handler）
│   ├── RequestValidator.kt          # 请求 Schema 验证器（字段完整性 + DAG 环检测）
│   ├── GatewayObserver.kt           # 可观测性接口（LogGatewayObserver 默认实现）
│   ├── ResponseFormatter.kt         # 响应格式化器（委托协议 encodeResponse）
│   └── handler/                     # 动作处理器
│       ├── HandlerResult.kt         # Handler 统一返回类型（AgentResponse + rawSubAgentResults）
│       ├── SpawnAgentHandler.kt     # SpawnAgent 处理（创建单个子代理）
│       ├── SpawnParallelHandler.kt  # SpawnParallel 处理（纯并行/DAG 模式分发）
│       ├── DAGExecutor.kt           # DAG 拓扑执行引擎（Kahn 算法）
│       ├── FinishHandler.kt         # Finish 处理（包装 answer 为 AgentResponse）
│       └── AskUserHandler.kt        # AskUser 处理（转发到 HumanAssistManager）
├── protocol/                        # 可插拔协议系统（策略模式）
│   ├── AgentProtocol.kt             # 协议接口（decode/decodeToResult/promptContribution/formatOutputSection/toolDefinitions/encodeResponse）
│   ├── AgentRequest.kt              # 统一请求体（protocolVersion/thought/confidence/RequestAction）
│   ├── AgentResponse.kt             # 统一响应体（success/results/error + AgentResultEntry/ResultStatus）
│   ├── ProtocolRegistry.kt          # 协议注册表（多版本共存 + current() + autoDetect）
│   ├── markdown/                    # Markdown V1 协议（降级协议，不支持 tool call 的模型使用）
│   │   └── MarkdownV1Protocol.kt    # V1 实现（封装 OrchestratorOutputParser，promptContribution 返回 Markdown 格式说明）
│   └── toolcall/                    # ToolCall V2 协议（默认协议，支持 function calling 的模型使用）
│       ├── OrchestratorTool.kt      # 编排器工具接口（definition + decode）
│       ├── SpawnAgentTool.kt        # spawn_agent 工具（OpenAI function calling 定义 + JSON 解码）
│       ├── SpawnParallelTool.kt     # spawn_parallel 工具（含 DAG id/depends_on 参数）
│       ├── FinishTool.kt            # finish 工具
│       ├── AskUserTool.kt           # ask_user 工具（含安全限制描述）
│       └── ToolCallV2Protocol.kt    # V2 实现（decodeToResult 解码 tool_calls + promptContribution 返回格式说明+技能列表）
├── sub/                             # 子代理系统
│   ├── SubAgent.kt                  # 子代理核心（TAO 循环 + 内置审查 + 失败检测）
│   ├── SubAgentSpawner.kt           # 子代理生成器（单任务 + 并行）
│   ├── SubAgentPlanner.kt           # 子代理规划器（PlanResult.action 非空，fallback 到 Finish）
│   ├── SubAgentPromptBuilder.kt     # 子代理提示词构建（工具过滤 + Skill 注入）
│   └── SubAgentOutputParser.kt      # 子代理输出解析（仅 tool_call + finish）
├── parser/                          # 解析工具
│   ├── MarkdownActionParser.kt      # Markdown 格式解析器（含代码围栏剥离 + DAG 子段解析）
│   ├── ArgsJsonParser.kt            # JSON 参数修复解析器（自动修复 LLM 输出的常见 JSON 格式错误）
│   └── ProtocolVersionDetector.kt   # 协议版本检测与校验工具（从 Action 段 key-value 检测版本）
├── tool/                            # 工具执行
│   ├── ToolRegistry.kt              # 工具注册表
│   ├── ToolExecutor.kt              # 工具执行器（读写分离互斥）
│   ├── ToolExecuteResult.kt         # 工具执行结果
│   ├── ToolCircuitBreaker.kt        # 工具级熔断器（会话隔离）
│   └── ToolRiskAssessor.kt         # 工具风险评估器（三级风险 + 自动阻断）
├── humanassist/                     # 人工协助系统
│   ├── HumanAssistManager.kt        # 人工协助管理器（安全策略 + SharedFlow 通信）
│   ├── HumanAssistModels.kt         # 人工协助数据模型（AskUserReason/Request/Response）
│   └── FailureDetector.kt           # 失败模式检测器（循环/Token 溢出）
├── infra/                           # Agent 公共基础设施
│   ├── AgentLLMCaller.kt            # LLM 调用器（支持 tools 参数 + toolCalls 返回 + 图片输入）
│   ├── AgentStopSignal.kt           # 全局停止信号（音量键触发，SharedFlow 广播，冷却期防误触）
│   ├── AgentReviewer.kt             # 执行审查器（规则驱动）
│   ├── AgentSummarizer.kt           # 结果润色器
│   └── ContextCompressor.kt         # 执行历史压缩器（三级分层 + 字符预算）
└── skill/                           # Skill 系统
    ├── Skill.kt                     # Skill 接口（旧版，保留兼容）
    ├── SkillMetadata.kt             # Skill 元数据（domain / toolNames / capabilitySummary / triggerKeywords）
    ├── SkillRegistry.kt             # Skill 注册表（旧版，保留兼容）
    ├── AgentSkillLoader.kt          # Skill 加载器（静态 + 动态注册）
    └── McpSkillGenerator.kt         # MCP Skill 动态生成器
```

---

## 三、核心流程

### 3.1 完整请求处理流程

```
用户请求 (AgentInput)
    ↓
OrchestratorAgent.run()
    ↓
    McpSkillGenerator.refreshMcpSkills()  ← 刷新 MCP 动态 Skill
    ↓
┌─────────── TAO 循环（最多 25 步）───────────────────────┐
│                                                          │
│  ① OrchestratorPlanner.plan()                           │
│     ├─ 构建系统提示词                                    │
│     │   ├─ 注入 Skill 能力域摘要（capabilitySummary）     │
│     │   │   ├─ local 域：从 assets/skills/ 静态文件加载   │
│     │   │   └─ mcp 域：从 McpSkillGenerator 动态生成      │
│     │   ├─ 注入 orchestrator_agent.md 编排策略            │
│     │   └─ 不注入具体工具参数（渐进式披露）                │
│     ├─ 构建用户提示词（对话历史 + 执行记录）               │
│     ├─ 调用 LLM（失败时最多重试 2 次，间隔 1s）          │
│     └─ 解析输出 → PlanResult(thought, action, confidence)│
│                                                          │
│  ② 动态终止检测（TerminationDetector）                   │
│     ├─ 复合置信度评估（LLM自报×0.4 + 任务进展×0.35       │
│     │   + 动作多样性×0.25）达标（≥0.92）→ 提前终止        │
│     ├─ 原地踏步（连续 2 步相同动作）→ 强制终止             │
│     └─ 达到最大步数 → 终止                                │
│                                                          │
│  ③ 根据 action 类型执行：                                │
│     ├─ Finish → AgentSummarizer 润色 → 返回 AgentOutput  │
│     ├─ SpawnAgent(skillId) → enrichPromptWithContext()    │
│     │   → injectContinuationContext()（续接检测）          │
│     │   → 注入时间/位置上下文 → 创建 SubAgentTask         │
│     └─ SpawnParallel → 并行创建多个 SubAgentTask          │
│                                                          │
│  ④ 将子代理结果作为 observation 累积到 scratchpad         │
│     + 记录 StepOutcome 供复合置信度评估                    │
│     （ContextCompressor 分层压缩：摘要/精简/完整三级）     │
│                                                          │
└─────────── 继续循环或返回结果 ───────────────────────────┘
```

### 3.2 子代理执行流程

```
SubAgent.run()
    ↓
┌─────────── TAO 循环（最多 N 步）──────────────────────┐
│                                                          │
│  ① SubAgentPlanner.plan()                               │
│     ├─ SubAgentPromptBuilder.buildSystemPrompt()        │
│     │   ├─ 按 skillId 加载 Skill（精确匹配）             │
│     │   ├─ 收集 Skill 声明的 toolNames                   │
│     │   ├─ 从全量工具池过滤出匹配的工具                    │
│     │   │   └─ 校验：缺失工具记 warning，全空则回退全量    │
│     │   ├─ 条件注入无障碍状态上下文                        │
│     │   └─ 注入完整 Skill 指南内容                        │
│     ├─ 调用 LLM                                         │
│     └─ 解析输出 → PlanResult                             │
│                                                          │
│  ② 执行动作：                                            │
│     ├─ ToolCall → ToolExecutor.execute(sessionId)       │
│     │   ├─ ToolCircuitBreaker 检查是否可调用（按会话）    │
│     │   ├─ 路由到 Local 或 MCP                           │
│     │   └─ 设备写操作独占锁，读操作并发                    │
│     └─ Finish → 返回 SubAgentResult                      │
│                                                          │
│  ③ 审查执行结果 → Continue / Retry / Replan              │
│                                                          │
└──────────────────────────────────────────────────────────┘
```

### 3.3 上下文富化机制

编排器在创建 SubAgentTask 时，自动将已知上下文注入到子代理的 prompt 中：

```
enrichPromptWithContext(prompt, input)
    ├─ 注入当前时间：yyyy-MM-dd HH:mm + 星期
    └─ 注入位置信息：城市、地址、经纬度（来自 AgentInput.locationInfo）

示例输出：
  原始 prompt + "\n\n## 上下文信息\n当前时间：2026-05-24 14:30 星期六\n用户当前位置：城市: 杭州"
```

这解决了跨 Skill 信息依赖问题：子代理不需要调用 `getLocation` 等工具获取编排器已知的上下文。

### 3.4 子代理续接机制

当子代理步数用尽（maxSteps）但任务未完成时，编排器可能决定再次 spawn 同 skillId 的子代理继续执行。编排器通过 `subAgentStepsCache` 缓存子代理的完整执行步骤（按 skillId），`injectContinuationContext()` 自动检测此场景并注入分层压缩后的前次执行记录。

**缓存策略**：仅在子代理**失败**时缓存步骤（`!result.success`），成功时清除缓存，防止跨任务污染。SpawnParallel 的子结果也按同样逻辑写入缓存。

**失败模式检测**：注入续接上下文前，`detectFailurePattern()` 检查前次步骤是否存在重复失败模式（同一工具连续失败 ≥2 次或连续相同动作 ≥3 步）。若检测到，不注入原始步骤，而是注入"换策略"指令，避免新子代理重复相同的错误路径。

**核心原则**：只保留工具调用（名称+参数+结果）和退出信息，**不保留 LLM thought**（对续接子代理无用）。

```
subAgentStepsCache: Map<skillId, List<ReActStep>>  ← SpawnAgent 失败时缓存，成功时清除

injectContinuationContext(prompt, skillId, stepsCache)
    ├─ 从 stepsCache 查找同 skillId 的前次执行步骤
    ├─ 找到 → detectFailurePattern() 检查重复失败
    │   ├─ 有重复失败 → 注入"换策略"指令（不注入原始步骤）
    │   └─ 无重复失败 → compressStepsForContinuation() 分层压缩
    └─ 未找到 → 返回原始 prompt（首次执行或前次成功已清除）
```

**续接压缩策略**（`compressStepsForContinuation`）：

| 步骤数 | 压缩策略 | 内容 |
|--------|----------|------|
| ≤3 步 | 全部完整 | `tool(args)` + 结果（限 1000 字符） |
| 4~6 步 | 早期精简 + 最近 2 步完整 | 精简：`tool(args摘要60字)` + 结果 200 字符 |
| >6 步 | 动作链 + 中间精简 + 最近 2 步完整 | 动作链：`launchApp()→getUITree()→tap()→...` |

**精简层与完整层输出格式**：

```
精简层（appendStepCondensed）：
  - tap(x=540, y=88)
    → 点击成功

完整层（appendStepFull）：
  - inputText(text="雪落下的声音")
    → 已输入文本"雪落下的声音"到搜索框
```

**错误步骤**：精简层中错误步骤保留更多结果（400 字符 vs 200），确保错误信息不被过度截断。

**注入到 prompt 的格式**：

```
## 前次执行记录（同一任务的续接）
上一次子代理已执行了以下操作但未完成（步数用尽），你需要基于当前屏幕状态继续，不要重复已完成的操作：

### 动作链
launchApp()→getUITree()→tap()→inputText()→keyEvent()→getUITree()

### 中间操作
- tap(x=540, y=88)
  → 点击成功
- inputText(text="雪落下的声音")
  → 已输入文本

### 最近操作
- keyEvent(key=66)
  → 已发送回车键事件，搜索结果页加载中
- getUITree()
  → [完整 UI 树结果...]

**重要**：请先调用感知工具（如 getUITree）确认当前屏幕状态，再决定下一步操作。不要假设需要从头开始。
```

典型场景：设备操控子代理在 10 步内未完成复杂 UI 操作，编排器续接时新子代理能看到完整动作链（如 `launchApp()→getUITree()→tap()→...`），结合最近步骤的详细工具调用结果，从当前屏幕状态继续而非从头开始。

---

## 四、核心数据模型

### 4.1 AgentAction（动作类型）

| 类型 | 字段 | 使用场景 |
|------|------|----------|
| `SpawnAgent` | `prompt`, `maxSteps`, `skillId?`, `agentId?`, `dependsOn?` | 编排器委派单个子代理执行任务；DAG 模式下 `agentId`/`dependsOn` 用于依赖声明 |
| `SpawnParallel` | `agents: List<SpawnAgent>` | 编排器并行委派多个子代理；支持 DAG 依赖 |
| `ToolCall` | `tool`, `args` | 子代理内部的具体工具调用 |
| `Finish` | `answer` | 返回最终答案 |
| `AskUser` | `question`, `options?`, `context?` | 编排器/子代理向用户提问获取信息 |

### 4.2 SubAgentTask（子代理任务）

```kotlin
data class SubAgentTask(
    val prompt: String,              // 完整任务描述（已含上下文）
    val maxSteps: Int = 10,          // 最大执行步数
    val timeoutMs: Long = 180_000,   // 超时时间
    val skillId: String? = null,     // 指定 Skill ID（决定可用工具）
    val sessionId: String            // 会话标识（熔断器隔离，调用方必传）
)
```

### 4.3 AgentConfig（关键配置）

| 配置项 | 默认值 | 说明 |
|--------|--------|------|
| `globalMaxSteps` | 25 | 编排器最大循环步数 |
| `subAgentMaxSteps` | 10 | 子代理最大循环步数 |
| `subAgentTimeoutMs` | 180s | 子代理执行超时 |
| `thoughtTimeoutMs` | 15s | 单步思考超时 |
| `enableFastPath` | true | 快速路径开关 |
| `fastPathConfidenceThreshold` | 0.8 | 快速路径置信度阈值 |

### 4.4 TerminationPolicy（终止策略）

| 配置项 | 默认值 | 说明 |
|--------|--------|------|
| `maxSteps` | 25 | 最大步数限制 |
| `minSteps` | 2 | 最小步数约束（防止过早终止） |
| `finishConfidenceThreshold` | 0.92 | **复合**置信度达标阈值 |
| `stalledStepLimit` | 2 | 连续相同动作的阈值（原地踏步检测） |
| `llmWeight` | 0.4 | 复合置信度中 LLM 自报分数的权重 |
| `progressWeight` | 0.35 | 复合置信度中任务进展分数的权重 |
| `diversityWeight` | 0.25 | 复合置信度中动作多样性分数的权重 |
| `diversityWindow` | 5 | 动作多样性评估的滑动窗口大小 |

---

## 五、Skill 系统（渐进式披露的核心）

### 5.1 Skill 元数据

Skill 是存放在 `assets/skills/` 下的 Markdown 文件，使用 YAML frontmatter 定义元数据：

```yaml
---
id: device_control_agent
name: 设备操控
domain: local
priority: 10
appendable: true
triggerKeywords: [屏幕, 点击, 搜索, 滑动, 打开, 启动]
capabilitySummary: 设备操控专家：通过感知→操作→验证循环完成设备交互
toolNames: [launchApp, captureScreen, getUITree, analyzeScreenshot, tap, longPress, swipe, inputText, keyEvent, startActivity, executeCommand]
---
# 正文内容（完整工作指南，仅子代理可见）...
```

### 5.2 元数据字段说明

| 字段 | 类型 | 说明 |
|------|------|------|
| `id` | String | 唯一标识，编排器通过此 ID 指定 Skill |
| `name` | String | 展示名称（灵动岛 UI 动态读取此字段显示中文标签） |
| `domain` | String | 能力域标识（`"local"` / `"mcp"` / `"system"`），仅用于编排器分组展示 |
| `priority` | Int | 排序优先级，数值越高越优先 |
| `appendable` | Boolean | 是否可通过关键词动态匹配加载 |
| `triggerKeywords` | List | 触发关键词列表 |
| `capabilitySummary` | String | 能力摘要，**编排器唯一可见的描述** |
| `toolNames` | List | 该 Skill 需要的工具名白名单，为空表示不限制 |

### 5.3 渐进式披露的信息分层

```
编排器可见（OrchestratorPromptBuilder）：
  ├─ skill.metadata.id              → 用于 spawn_agent 的 skill_id 参数
  ├─ skill.metadata.name            → 展示名
  └─ skill.metadata.capabilitySummary → 能力描述

子代理可见（SubAgentPromptBuilder）：
  ├─ skill.content                  → 完整工作指南（Markdown 正文）
  ├─ skill.metadata.toolNames       → 工具白名单
  └─ 匹配的工具完整定义（参数、描述等） → 精确注入
```

### 5.4 当前 Skill 文件

**静态 Skill（assets/skills/）：**

| 文件 | ID | domain | 作用 |
|------|----|--------|------|
| `orchestrator_agent.md` | `orchestrator_agent` | system | 编排策略指导 |
| `device_control_a11y_agent.md` | `device_control_a11y_agent` | local | 设备操控（无障碍服务 + UI 树感知） |
| `device_control_vision_agent.md` | `device_control_vision_agent` | local | 设备操控（视觉截图 + 图像分析） |
| `app_manage_agent.md` | `app_manage_agent` | local | 应用管理 |
| `reminder_agent.md` | `reminder_agent` | local | 提醒与定时任务 |
| `info_query_agent.md` | `info_query_agent` | local | 信息获取 |
| `image_generate_agent.md` | `image_generate_agent` | local | 图片生成（文生图 + 图生图） |

**动态 Skill（McpSkillGenerator 运行时生成）：**

| ID 格式 | domain | 作用 |
|---------|--------|------|
| `mcp_{serverId}` | mcp | 每个已连接的 MCP 服务器自动生成独立 Skill |

### 5.5 MCP Skill 动态生成

`McpSkillGenerator` 在每次编排前自动刷新，为每个已连接且有工具的 MCP 服务器生成 SkillEntry：

```
OrchestratorAgent.run()
    ↓
McpSkillGenerator.refreshMcpSkills()
    ├─ agentSkillLoader.clearDynamic()          ← 清除旧的动态 Skill
    ├─ 遍历 MCPManager.servers（enabled + lastConnectSuccess + 有工具）
    └─ 为每个服务器生成 SkillEntry：
        ├─ id: "mcp_{server.id}"
        ├─ name: server.name
        ├─ domain: "mcp"
        ├─ toolNames: 该服务器的工具名列表
        ├─ capabilitySummary: 自动生成的能力摘要
        └─ content: 自动生成的 MCP 执行指南
```

编排器看到的 MCP 能力（示例）：
```
### mcp — 外部MCP服务

- **Tetris** (skill_id: `mcp_abc123`)：MCP服务 Tetris（6个工具）：tetris_start、tetris_move_left、...
- **Weather** (skill_id: `mcp_def456`)：MCP服务 Weather（3个工具）：query_weather、get_forecast、...
```

### 5.6 AgentSkillLoader 双源加载

```
AgentSkillLoader
    ├─ 静态源：assets/skills/*.md（编译时确定）
    ├─ 动态源：dynamicSkills Map（运行时注册/注销）
    │   ├─ registerDynamic(entry)  ← McpSkillGenerator 调用
    │   ├─ unregisterDynamic(id)
    │   └─ clearDynamic()
    └─ loadAllSkillEntries() → 静态 + 动态（同 id 去重）
```

### 5.7 Skill 加载策略

```
SubAgentPromptBuilder.loadSkillsForTask(task):
    ① 有 skillId → 精确加载该 Skill（优先路径）
    ② 无 skillId → 从所有 appendable Skill 中按 triggerKeywords 匹配
       → 按 priority 降序排列（回退路径）
    ③ 均未匹配 → 返回空列表（子代理使用全量工具）
```

### 5.8 工具过滤机制

```
SubAgent 接收全量工具池（getAllToolDefinitions()）
    ↓
SubAgentPromptBuilder 根据加载的 Skill 过滤：
    ├─ 收集所有已加载 Skill 的 toolNames
    ├─ 如果 toolNames 非空 → 仅注入白名单内的工具
    │   ├─ 校验：缺失工具记 Log.w 警告
    │   └─ 全空回退：所有声明工具都不存在时回退到全量工具
    └─ 如果 toolNames 为空 → 注入全部工具
    ↓
条件注入无障碍状态上下文：
    ├─ 如果加载的 Skill 包含设备操控工具 → 注入 a11y 状态
    └─ 否则不注入（避免无关信息干扰）
```

---

## 六、DAG 并行执行系统

### 6.1 概述

DAG（有向无环图）并行执行是 `SpawnParallel` 的高级模式。当子代理之间存在依赖关系时，编排器通过拓扑排序将任务分层，同层并行、层间串行执行，并自动注入上游结果到下游 prompt。

### 6.2 DAG 模式判定

```
OrchestratorAgent 处理 SpawnParallel 时：
    ├─ 所有 agent 的 dependsOn 均为空 → 全并行模式
    │   └─ SubAgentSpawner.spawnParallel() 直接并发执行
    └─ 任一 agent 的 dependsOn 非空 → DAG 模式
    └─ executeDAGParallel() 拓扑排序分层执行
```

### 6.3 拓扑排序（Kahn 算法）

```
executeDAGParallel(agents):
    1. ID→索引映射：将每个 agent 的 agentId 映射到列表位置
    2. 计算入度：每个 agent 的 dependsOn 列表长度
    3. 构建依赖图：dependsOn → dependents 反向映射
    4. 初始就绪层：入度为 0 的所有节点
    5. 逐层处理：
       a. 执行当前层所有 agent（并行）
       b. 收集结果到 resultMap 和 resultArray
       c. 对每个已完成的 agent，减少其下游的入度
       d. 入度降为 0 的下游节点进入下一就绪层
    6. 环检测：若存在未访问节点 → 强制加入最后一层
```

### 6.4 依赖注入

DAG 执行时，下游 agent 的 prompt 中可使用 `{{agentId.result}}` 占位符引用上游结果：

```
结果注入（每层执行完成后）：
    ├─ 遍历当前层的所有 agent
    ├─ 将执行结果存入 resultMap[agentId]
    ├─ 对下一层 agent 的 prompt 执行替换：
    │   ├─ {{agentId.result}} → 替换为上游 agent 的 summary
    │   └─ {{agentId}} → 同 .result 后缀效果
    └─ 替换在创建 SubAgentTask 前完成
```

### 6.5 执行流程图

```
OrchestratorAgent
    ↓
SpawnParallel([
    Agent1: id=task_a, dependsOn=[]
    Agent2: id=task_b, dependsOn=[task_a]
    Agent3: id=task_c, dependsOn=[task_a]
    Agent4: id=task_d, dependsOn=[task_b, task_c]
])
    ↓
拓扑排序分层：
    Layer 0: [task_a]                    ← 无依赖，立即执行
    Layer 1: [task_b, task_c]            ← 依赖 task_a，并行执行
    Layer 2: [task_d]                    ← 依赖 task_b + task_c，最后执行
    ↓
逐层执行：
    Layer 0: task_a → result_a
        ↓ 注入 {{task_a.result}} 到 task_b/c 的 prompt
    Layer 1: task_b + task_c 并行 → result_b, result_c
        ↓ 注入 {{task_b.result}} + {{task_c.result}} 到 task_d 的 prompt
    Layer 2: task_d → result_d
    ↓
结果按原始输入顺序排列返回
```

### 6.6 结果保序

最终 `resultArray` 按 `agents` 列表的原始顺序排列，而非执行顺序。编排器看到的子代理结果顺序与声明顺序一致，不受 DAG 拓扑影响。

---

## 七、人工协助系统

### 7.1 概述

人工协助系统允许 Agent 在执行过程中向用户提问或请求确认，由 `HumanAssistManager` 统一管控，内置安全策略防止敏感信息泄露。

### 7.2 触发路径

人工协助有两个触发路径：

| 路径 | 触发方 | 场景 |
|------|--------|------|
| **主动询问** | 编排器输出 `AskUser` 动作 | 编排器需要用户补充信息才能继续 |
| **自动介入** | 子代理 `FailureDetector` 检测卡死 | 子代理陷入循环/UI 无变化/Token 溢出时自动请求人工指导 |

### 7.3 AskUserReason 枚举

| 值 | 说明 |
|----|------|
| `AGENT_ASK` | Agent 主动提问 |
| `LOOP_DETECTED` | 同一工具相同参数调用 ≥3 次 |
| `UI_UNCHANGED` | 操作后 UI 无变化（由子代理判断） |
| `TOKEN_OVERFLOW` | Token 使用量超过 100k |

### 7.4 HumanAssistManager 安全策略

```
安全管控：
    ├─ 单会话最大询问次数：3 次
    ├─ 最小询问间隔：30 秒
    ├─ 禁止关键词：密码、支付、银行卡、身份证、验证码
    │   └─ 含禁止关键词 → 返回拒绝提示，不发送给用户
    └─ 用户响应超时：120 秒 → 返回超时提示
```

### 7.5 通信机制

```
HumanAssistManager（全局单例 object）
    ├─ SharedFlow<HumanAssistRequest>   ← UI 层监听，弹出覆盖层
    ├─ askUser(reason, question, options?) → suspend 函数
    │   ├─ 安全策略检查
    │   ├─ 发射请求到 SharedFlow
    │   └─ 挂起等待 UI 层响应（SharedFlow 回传）
    └─ respond(requestId, response)     ← UI 层调用，恢复挂起
```

### 7.6 子代理失败检测与人工介入

```
SubAgent 执行循环中：
    ① 每步工具调用后 → FailureDetector.detect(steps, tokensUsed)
       ├─ 检测循环：同一工具相同参数 ≥3 次 → LOOP_DETECTED
       └─ 检测溢出：tokensUsed > 100k → TOKEN_OVERFLOW
    ② 检测到失败模式 → HumanAssistManager.askUser(reason, "检测到卡死，是否继续？")
    ③ 用户选择：
       ├─ 继续并提供建议 → 将建议注入后续 prompt
       └─ 取消 → 返回部分结果
```

---

## 八、全局停止信号

### 8.1 概述

`AgentStopSignal` 是全局单例对象，允许用户通过硬件音量键取消正在执行的 Agent 任务，提供紧急制动能力。

### 8.2 机制

```
AgentStopSignal（object）
    ├─ SharedFlow<Unit>          ← 广播停止信号
    ├─ emitStop()                ← 音量键监听器调用
    ├─ 1.5 秒冷却期              ← 防止 Agent 启动瞬间误触
    │   └─ isCooldownActive      ← Agent 启动后 1.5s 内忽略信号
    └─ reset()                   ← 新 Agent 执行开始时调用
```

### 8.3 集成方式

```
OrchestratorAgent TAO 循环中：
    每步开始前 → ensureActive()
        ├─ 收集 AgentStopSignal 的 SharedFlow
        ├─ 检查冷却期
        └─ 收到信号 → 抛出 CancellationException → 优雅退出

SubAgent 同样在循环中检查停止信号，
确保音量键可以中断任何层级的 Agent 执行。
```

---

## 九、通信协议

### 9.0 协议版本化

系统采用**检测 + fallback**的版本化策略（LLM 无法进行真正的协议握手）。

#### 版本标识

每个 `## Action` 段的第一个字段为 `protocol_version: N`，解析器据此路由到版本相关逻辑。

#### 版本注册表（ProtocolVersion.kt）

| 版本 | 描述 | 新增字段 |
|------|------|----------|
| v1 | 初始版本（Markdown/JSON 双通道） | `type`, `prompt`, `max_steps`, `tool`, `args`, `answer`, `skill_id`, `confidence` |
| v2 | DAG 并行 + 版本标识 + ask_user | `protocol_version`, `id`, `depends_on`, `question`, `options`, `context` |

#### 版本检测规则

```
解析 ## Action 段 key-value
    ├─ 有 protocol_version 字段 → 使用声明的版本号
    └─ 无 protocol_version 字段 → 降级为 v1（向后兼容）

版本兼容性校验：
    ├─ v1 输出出现 v2 特有的 type（如 ask_user）→ 记录警告，仍尝试解析
    ├─ v1 输出出现 DAG 字段（id/depends_on）→ 按 v2 兼容处理
    └─ 未知版本号（> 当前最大版本）→ 使用最新版本的字段集尝试解析
```

#### 演进规则

- **新增字段**：注册新版本到 `VERSION_CHANGELOG`，添加到 KNOWN_KEYS，更新 prompt 模板
- **修改字段语义**：升级版本号，在解析器中按版本分支处理
- **废弃字段**：保留在旧版本的 `fields` 集中，新版本不再包含

### 9.1 Markdown 格式（主协议，v2）

**编排器输出格式：**
```markdown
## Thought
分析用户需求，用户想设置明天早上8点的闹钟。
confidence: 0.1

## Action
protocol_version: 2
type: spawn_agent
skill_id: reminder_agent
prompt: 设置一个明天早上8点的一次性提醒
max_steps: 5
```

**DAG 并行输出格式：**
```markdown
## Thought
三个任务有依赖关系，需要 DAG 模式执行。
confidence: 0.1

## Action
protocol_version: 2
type: spawn_parallel

### Agent 1
id: task_a
skill_id: info_query_agent
prompt: 查询北京今日天气
max_steps: 5

### Agent 2
id: task_b
skill_id: reminder_agent
depends_on: task_a
prompt: 根据 {{task_a.result}} 设置穿衣提醒
max_steps: 5
```

**AskUser 输出格式：**
```markdown
## Thought
需要确认用户偏好的提醒方式。
confidence: 0.3

## Action
protocol_version: 2
type: ask_user
question: 您希望用哪种方式提醒？
options: 闹钟,通知,弹窗
```

**子代理输出格式：**
```markdown
## Thought
需要调用一次性提醒工具...

## Action
type: tool_call
tool: createOneTimeReminder
args: {"dateTime": "2026-05-25T08:00:00", "message": "提醒"}
```

**完成格式：**
```markdown
## Thought
任务已完成。
confidence: 0.95

## Action
protocol_version: 2
type: finish
answer: 已成功设置明天早上8点的提醒。
```

### 9.2 代码围栏容错

`MarkdownActionParser.isMarkdownFormat()` 会先调用 `stripCodeFences()` 剥离 `` ```markdown ... ``` `` 包裹，再检测 `## Thought` / `## Action` 标记，避免 LLM 输出被代码围栏包裹时解析失败。

### 9.3 解析优先级

```
剥离代码围栏 → Markdown 格式检测 → Markdown 解析
                                     ↓
                                  版本检测（protocol_version 字段）
                                     ↓
                                  版本兼容性校验
                                     ↓
                                  按版本路由解析逻辑
                                     ↓ Markdown 失败
                                  JSON 解析（嵌套/扁平）
                                     ↓ 失败
                                  自然文本 Fallback → Finish
```

### 9.4 关键字段白名单

MarkdownActionParser 识别的完整字段集（v2）：
```
protocol_version, type, prompt, max_steps, tool, args, answer,
skill_id, confidence, id, depends_on, question, options, context
```

| 字段 | 引入版本 | 说明 |
|------|----------|------|
| `protocol_version` | v2 | 协议版本标识 |
| `type` | v1 | 动作类型（必须） |
| `prompt` | v1 | 子代理任务描述 |
| `max_steps` | v1 | 最大步数 |
| `tool` | v1 | 工具名称 |
| `args` | v1 | 工具参数（JSON） |
| `answer` | v1 | 完成时的回答 |
| `skill_id` | v1 | Skill ID |
| `confidence` | v1 | 置信度 |
| `id` | v2 | DAG 节点 ID |
| `depends_on` | v2 | DAG 依赖列表 |
| `question` | v2 | ask_user 问题 |
| `options` | v2 | ask_user 选项 |
| `context` | v2 | 执行上下文 |

---

## 十、工具执行

### 10.1 工具路由

```
ToolExecutor.execute(toolName, args, sessionId)
    ├─ 熔断检查：ToolCircuitBreaker.canCall(sessionId, toolName)
    ├─ 本地工具 → LocalToolCenter.callByMethodNameSuspend()
    └─ MCP 工具 → MCPManager 调用
```

### 10.2 工具池架构

```
ToolRegistry
    ├─ getAllToolDefinitions()         → LOCAL + MCP 全量工具（SubAgent 使用）
    ├─ getToolDefinitions(scope)      → 按 ToolScope 过滤（内部使用）
    ├─ getLocalStatusContext()        → 无障碍服务状态描述
    └─ getMcpServerGroupedSummary()   → MCP 服务分组摘要
```

`ToolScope` 枚举（`LOCAL` / `MCP` / `ALL`）仅作为 `ToolRegistry` 内部实现，不暴露给 Agent 模型层。

### 7.3 并发控制（读写分离）

设备工具按操作类型划分互斥级别：

| 类型 | 工具 | 互斥策略 |
|------|------|----------|
| **写操作** | `tap`, `longPress`, `inputText`, `swipe`, `pressBack`, `pressHome` | `deviceMutex.withLock` 串行化 |
| **读操作** | `captureScreen`, `getUITree`, `analyzeScreenshot` | **不加锁**，允许并发 |

### 7.4 超时策略

| 工具 | 超时 |
|------|------|
| `analyzeScreenshot` | 120s |
| 其他工具 | 30s |

### 7.5 工具熔断器（ToolCircuitBreaker）

会话隔离的工具级错误感知，防止对持续故障的工具反复调用：

```
Key 格式："{sessionId}:{toolName}"（不同会话的熔断状态互不干扰）

状态流转：CLOSED → OPEN → HALF_OPEN → CLOSED/OPEN

CLOSED（正常）：允许调用，连续失败 3 次 → 进入 OPEN
OPEN（熔断）：拒绝调用，冷却 30s 后 → 进入 HALF_OPEN
HALF_OPEN（试探）：允许一次试探调用
    ├─ 成功 → 回到 CLOSED
    └─ 失败 → 回到 OPEN

resetSession(sessionId)：清除指定会话的所有熔断记录
```

---

## 十一、基础设施层（infra）

### 11.1 AgentLLMCaller

公共 LLM 调用器，供 Orchestrator、SubAgent、AgentSummarizer、ContextCompressor 共享：
- 自动读取当前 provider/model/apiKey 配置
- 返回 `LLMCallResult(content, tokensUsed)`

### 11.2 AgentSummarizer

结果润色器，在编排器 Finish 时将原始答案注入角色风格：
- 调用 `OrchestratorPromptBuilder.buildSummarizePrompt()` 构建润色 prompt
- LLM 失败时回退到原始答案

### 11.3 AgentReviewer

工具执行结果审查器，规则驱动：

| 规则 | 触发条件 | 决策 |
|------|----------|------|
| 错误结果 | 工具返回 `错误:` 前缀 | Retry → Replan |
| 空结果 | 结果为空或少于 5 字符 | Replan |
| 需要授权 | 含 `需要授权`/`unauthorized`/`forbidden`/`403` | Replan |
| 超时 | 含 `超时`/`timeout`/`timed out` | Replan |

同一工具最多重试 1 次，之后转为 Replan。错误检测优先使用 `ToolExecuteResult.isError` 结构化字段，文本匹配作为兜底。

### 11.4 上下文压缩体系

系统中有两套独立的上下文压缩机制，服务于不同场景，均为纯规则压缩（无 LLM 调用）：

#### 11.4.1 ContextCompressor — TAO 循环内执行历史压缩

**用途**：编排器和子代理的 TAO 循环中，压缩 scratchpad 供 PromptBuilder 构建用户 prompt，避免执行记录过长。

**输出**：结构化的 `CompressedContext`，PromptBuilder 直接渲染三个层级（不再自行 `takeLast(3)` 截取）。

```kotlin
data class CompressedContext(
    val summaryLine: String?,            // 最早期步骤的单行摘要
    val condensedSteps: List<ReActStep>, // 中间步骤（精简 observation）
    val recentSteps: List<ReActStep>     // 最近步骤（完整保留）
)
```

**压缩规则**：

| 步数 | summaryLine | condensedSteps | recentSteps |
|------|-------------|----------------|-------------|
| ≤ 5 | null | 空 | 全部步骤 |
| 6~10 | null | 前 N-3 步（精简） | 最近 3 步 |
| > 10 | 前 N-6 步的单行摘要 | 中间 3 步（精简） | 最近 3 步 |

**字符预算触发**：即使步数未达阈值，当 thought+observation 总字符数超过 `CHAR_BUDGET`（12000）时，也会触发更高级别的压缩。典型场景：4 步但每步都有大量 UI 树 observation。

**精简规则**（condensedSteps）：
- thought 截断 100 字符
- observation 截断 500 字符（错误步骤保留 1000 字符）

**单行摘要格式**：`S1:tool()[obs前50字]→S2:spawn(device_control_agent)→S3:parallel(3)→...`（附带 observation 前 50 字符极简摘要，避免最早步骤信息完全丢失）

#### 11.4.2 续接压缩 — 子代理续接时的前次执行记录压缩

**用途**：编排器续接同 skillId 的子代理时（见 3.4），将前次子代理的完整执行步骤压缩后注入新子代理的 prompt。

**核心区别**：
- **不保留 thought**（LLM 思考过程对续接子代理无用）
- **只保留工具调用信息**：工具名、参数、执行结果
- **数据来源**：`subAgentStepsCache` 中缓存的子代理完整 `List<ReActStep>`（而非 scratchpad 中的文本 observation）

**压缩规则**（`compressStepsForContinuation`）：

| 步数 | 摘要层 | 精简层 | 完整层 |
|------|--------|--------|--------|
| ≤ 3 | — | — | 全部步骤：`tool(args)` + 结果 1000 字符 |
| 4~6 | — | 前 N-2 步：`tool(args摘要60字)` + 结果 200 字符 | 最近 2 步完整 |
| > 6 | 前 N-4 步动作链：`launchApp()→getUITree()→tap()` | 中间 2 步精简 | 最近 2 步完整 |

**错误步骤**：精简层保留 400 字符结果（vs 普通 200 字符）。

**参数格式化**（`formatArgs`）：
- 完整层：`key="value"` 格式，参数限 200 字符，字符串值限 50 字符
- 精简层：同上，但参数限 60 字符

#### 11.4.3 两套压缩的对比

| 维度 | ContextCompressor | 续接压缩 |
|------|-------------------|----------|
| 使用场景 | TAO 循环内构建 prompt | 子代理续接注入前次记录 |
| 保留 thought | 是（截断 100 字符） | **否** |
| 保留工具参数 | 否（仅在 observation 中） | **是**（结构化提取） |
| 输出格式 | `CompressedContext` 数据类 | Markdown 文本（直接拼入 prompt） |
| 数据来源 | scratchpad（编排器/子代理自身步骤） | subAgentStepsCache（前次子代理步骤） |
| 调用方 | OrchestratorPlanner / SubAgentPlanner | OrchestratorAgent.injectContinuationContext() |

---

## 十二、容错机制

### 12.1 LLM 调用重试

编排器的 LLM 调用支持自动重试：
- 最多重试 2 次，间隔 1s
- 全部失败后返回默认答案

### 12.2 动态终止检测（TerminationDetector）

采用**复合行为评估**，不单纯依赖 LLM 自报置信度：

```
compositeConfidence = 0.4 × llmConfidence + 0.35 × progressScore + 0.25 × diversityScore

llmConfidence   = LLM 在 Thought 中自报的 confidence（无则为 0）
progressScore   = 有结果步骤中成功的比例（子代理成功率）
diversityScore  = 最近 N 步中不重复动作的比例（动作多样性）
```

| 终止原因 | 条件 | 说明 |
|----------|------|------|
| `ConfidenceReached` | compositeConfidence ≥ 0.92 且 step ≥ 2 | 复合评估确认任务完成 |
| `Stalled` | 连续 2 步相同动作摘要 | 检测到原地踏步 |
| `MaxStepsReached` | 达到最大步数 | 硬性上限 |

### 12.3 其他容错

- LLM 调用超时 → 使用默认答案
- Markdown 解析失败 → JSON 回退 → 自然文本 Fallback
- 子代理超时 → 返回部分结果摘要
- 代码围栏包裹 → `stripCodeFences()` 自动剥离
- 并行子代理部分失败 → 标记成功/失败计数，不影响其他子代理
- DAG 环检测 → 强制未访问节点加入最后一层，不会阻塞执行
- DAG 依赖注入占位符未替换 → 保留原始 `{{agentId.result}}` 文本，子代理自行忽略
- 子代理失败检测 → `FailureDetector` 自动触发 `HumanAssistManager`，安全策略过滤敏感词
- 用户超时未响应 AskUser → 120 秒后返回超时提示，不阻塞编排循环

---

## 十三、回调与 UI 集成

### 13.1 AgentCallback 生命周期

```
onThought()           → UI 显示思考过程
onActionStart()       → UI 显示动作开始
onSubAgentStart()     → 子代理任务开始
onSubAgentToolCall()  → 子代理工具调用（灵动岛动画）
onSubAgentResult()    → 子代理完成
onObservation()       → UI 显示观察结果
onFinish()            → UI 显示最终结果
```

### 13.2 灵动岛集成

编排器通过 `toolExecutionCallback` 实时通知灵动岛：

```
spawn_agent 开始 → onToolStart("spawn_agent", {"prompt": "...", "skill_id": "..."})
spawn_agent 完成 → onToolResult("spawn_agent", "结果摘要", isError)
```

`ToolDisplayInfo` 根据 skillId 动态查询 `AgentSkillLoader` 获取 Skill 的 `name` 字段显示中文标签，无需硬编码映射。新增 Skill 只需在 `.md` 文件中定义 `name` 即可自动生效。

---

## 十四、交互场景示例

### 场景 1：简单闲聊

```
用户: "你好"
  → Orchestrator: Finish("你好！") [confidence: 0.95]
  → AgentSummarizer: 注入角色风格
  → 返回
```

### 场景 2：设备操作

```
用户: "打开QQ音乐搜索《雪落下的声音》并播放"
  → Orchestrator: SpawnAgent(skillId="device_control_agent", maxSteps=15)
  → enrichPromptWithContext: 注入当前时间
  → SubAgent 加载 device_control_agent Skill
  → 工具过滤：仅注入 launchApp, captureScreen, getUITree, tap, inputText, keyEvent...
  → SubAgent 执行：
     Step 1: launchApp({package: "com.tencent.qqmusic"})
     Step 2: getUITree() → 找到搜索框
     Step 3: tap({x: 540, y: 88})
     Step 4: inputText({text: "雪落下的声音"})
     Step 5: keyEvent({key: 66})
     Step 6: getUITree() → 找到播放按钮
     Step 7: tap({x: x, y: y})
     Step 8: Finish("已播放")
  → Orchestrator: Finish(汇总结果) [confidence: 0.95]
```

### 场景 3：并行查询（MCP 动态 Skill）

```
用户: "北京、上海、杭州的天气"
  → McpSkillGenerator 刷新 → 生成 mcp_weather_id Skill
  → Orchestrator: SpawnParallel([
       Agent1: (skillId="mcp_weather_id", prompt="查北京天气"),
       Agent2: (skillId="mcp_weather_id", prompt="查上海天气"),
       Agent3: (skillId="mcp_weather_id", prompt="查杭州天气")
     ])
  → 三个 SubAgent 并发执行，每个仅注入 Weather 服务的工具
  → Orchestrator: Finish(聚合结果) [confidence: 0.95]
```

### 场景 4：定时提醒（上下文富化）

```
用户: "提醒我明天早上8点起床"
  → Orchestrator: SpawnAgent(skillId="reminder_agent", maxSteps=5)
  → enrichPromptWithContext: 注入 "当前时间：2026-05-24 14:30 星期六"
  → SubAgent 收到 prompt 含准确当前时间，正确计算明天为 2026-05-25
  → SubAgent: createOneTimeReminder({dateTime: "2026-05-25T08:00:00", message: "起床"})
  → Finish
```

### 场景 5：长任务续接（续接压缩）

```
用户: "打开QQ音乐搜索《雪落下的声音》并播放"
  → Orchestrator Step 1: SpawnAgent(skillId="device_control_agent", maxSteps=10)
  → SubAgent 执行 10 步后步数耗尽（success=false）：
     已完成：launchApp → getUITree → tap搜索框 → inputText → keyEvent回车 → ...
     未完成：找到歌曲并点击播放
  → subAgentStepsCache["device_control_agent"] = [10个完整步骤]

  → Orchestrator Step 2: SpawnAgent(skillId="device_control_agent", maxSteps=10)
  → injectContinuationContext 注入压缩后的前次记录：
     ### 动作链
     launchApp()→getUITree()→tap()→inputText()→keyEvent()→getUITree()
     ### 中间操作
     - tap(x=200, y=350)
       → 点击成功
     - getUITree()
       → [精简的 UI 树结果...]
     ### 最近操作
     - tap(x=540, y=600)
       → [完整结果: 点击了搜索结果第一项]
     - getUITree()
       → [完整 UI 树: 歌曲详情页已加载，播放按钮在...]
  → 新 SubAgent 先调用 getUITree 确认当前屏幕状态
  → 直接从歌曲详情页点击播放按钮，不重复打开 App
  → Finish
```

### 场景 6：DAG 并行依赖执行

```
用户: "查一下北京今天的天气，然后根据天气给我设置一个穿衣提醒"
  → Orchestrator: SpawnParallel([
       Agent1: id=weather, skillId="info_query_agent",
               prompt="查询北京今天天气", depends_on=[]
       Agent2: id=reminder, skillId="reminder_agent",
               prompt="根据 {{weather.result}} 设置穿衣提醒", depends_on=[weather]
     ])
  → DAG 拓扑排序：Layer 0=[weather], Layer 1=[reminder]
  → Layer 0: weather SubAgent 执行 → "北京今天晴，25°C"
     ↓ 注入 {{weather.result}} = "北京今天晴，25°C"
  → Layer 1: reminder SubAgent 收到 prompt "根据 北京今天晴，25°C 设置穿衣提醒"
     → createOneTimeReminder({dateTime: "2026-05-25T08:00", message: "今天晴25°C，穿轻薄衣物"})
  → Orchestrator: Finish(聚合结果) [confidence: 0.95]
```

### 场景 7：AskUser 人工协助

```
用户: "帮我发一条微信消息"
  → Orchestrator: AskUser(question="您要发送给谁？内容是什么？", options=["指定联系人", "发送到群聊"])
  → 用户选择 "指定联系人"，输入 "妈妈，周末回家吃饭"
  → Orchestrator 将用户回答注入 SpawnAgent prompt
  → SubAgent: launchApp(微信) → searchContact("妈妈") → sendMessage("周末回家吃饭")
  → Finish
```

### 场景 8：子代理卡死自动介入

```
SubAgent 执行设备操控时陷入循环：
  Step 5: tap(x=100, y=200) → "点击成功"
  Step 6: tap(x=100, y=200) → "点击成功" (UI 未变化)
  Step 7: tap(x=100, y=200) → "点击成功" (UI 未变化)
  → FailureDetector.detect() → LOOP_DETECTED
  → HumanAssistManager.askUser(reason=LOOP_DETECTED,
      question="检测到重复操作，是否继续？",
      options=["换个操作", "取消任务"])
  → 用户选择 "换个操作"，输入 "试试滑动屏幕"
  → SubAgent 将用户建议注入后续 prompt → 执行 swipe()
  → 继续正常执行
```

---

## 十五、关键设计原则

| 原则 | 实现 |
|------|------|
| **渐进式披露** | 编排器仅见 `capabilitySummary`，子代理获取完整 Skill 内容 + 精确工具集 |
| **Skill 驱动路由** | 编排器通过 `skillId` 指定 Skill，子代理按 `toolNames` 白名单过滤工具 |
| **动态 MCP Skill** | 每个 MCP 服务器自动生成独立 Skill，编排器可按服务器粒度路由 |
| **上下文富化** | 编排器自动注入时间/位置到子代理 prompt，解决跨 Skill 信息依赖 |
| **分层设计** | 编排层做全局规划，执行层做工具调用，职责严格分离 |
| **Markdown 优先** | 比 JSON 容错性更强，支持代码围栏剥离和多行值 |
| **动态终止** | 复合行为评估（权重可配置）+ 原地踏步检测 |
| **上下文压缩** | 双压缩体系：TAO 循环三级分层 + 子代理续接工具调用压缩 |
| **DAG 并行** | 拓扑排序分层执行，依赖注入自动替换 `{{agentId.result}}` 占位符 |
| **人工协助** | AskUser 主动询问 + FailureDetector 自动介入，安全策略管控 |
| **全局制动** | 音量键停止信号 + 冷却期防误触，可中断任意层级执行 |
| **会话隔离熔断** | 按 `sessionId:toolName` 隔离熔断状态，不同会话互不干扰 |
| **读写分离互斥** | 设备写操作串行化，读操作允许并发 |
| **UI 标签动态化** | 灵动岛从 Skill 元数据动态获取名称，无需硬编码映射 |

---

## 十六、编排器系统提示词模板

### 16.1 模板位置

`assets/prompts/agent/orchestrator_system_template.json` — Mustache 风格变量注入模板，由 `OrchestratorPromptBuilder` 加载并填充。

### 16.2 模板结构

模板定义了编排器可输出的 5 种动作格式：

| 动作 | 格式 | 关键字段 |
|------|------|----------|
| `spawn_agent` | 单个子代理委派 | `skill_id`, `prompt`, `max_steps` |
| `spawn_parallel` | 多个并行子代理 | `### Agent N` 子段，含 `id` 和 `depends_on` |
| `ask_user` | 向用户提问 | `question`, `options` |
| `finish` | 返回最终答案 | `answer` |
| `spawn_agent`（DAG 简写） | 单个带 ID 的子代理 | `id`, `depends_on`, `skill_id`, `prompt` |

### 16.3 变量注入

```
{{skills_summary}}      → 各 Skill 的 capabilitySummary 汇总
{{orchestrator_guide}}   → orchestrator_agent.md 内容
```

### 16.4 DAG 输出引导

模板明确指导 LLM 如何声明依赖关系：

```markdown
### Agent 1
id: task_a
skill_id: <skill_id>
prompt: Execute task A
max_steps: 5

### Agent 2
id: task_b
depends_on: task_a
prompt: Based on {{task_a.result}} execute task B
max_steps: 5
```

模板要求 LLM：
- 每个 agent 声明唯一 `id`
- 下游 agent 使用 `depends_on` 指定上游依赖
- prompt 中使用 `{{agentId.result}}` 引用上游结果
- 无依赖的 agent 不需声明 `id` 和 `depends_on`

### 16.5 Confidence 跟踪

模板要求 LLM 在每次 Thought 中声明 `confidence: 0.X`，用于：
- 编排器提前终止判断（compositeConfidence ≥ 0.92）
- 快速路径决策（confidence ≥ 0.8 → 直接 Finish）

---

## 十七、协议网关系统（Gateway）

### 17.1 概述

AgentGateway 是编排器动作分发的统一入口，将原有 OrchestratorAgent 内部的 action 分发逻辑提取为独立的 Gateway 层。处理流程：协议自动检测 → Schema 验证 → Handler 路由 → 响应格式化。

**设计目标**：
- **协议解耦**：编排器不关心 LLM 输出的格式（Markdown/ToolCall），Gateway 统一处理
- **前置验证**：在执行层之前拦截非法请求，避免无效操作浪费资源
- **可观测性**：GatewayObserver 提供协议级别、验证结果、Handler 耗时等诊断信息
- **Fallback 机制**：当所有协议都无法解析时，将无格式文本包装为 Finish

### 17.2 Gateway 处理流程

```
OrchestratorAgent.run()
    ↓ TAO 循环中每步执行：
    ① OrchestratorPlanner.plan(protocol) → PlanResult(action: AgentAction)
       └─ protocol.decodeToResult() 统一解码，Planner fallback 保证 action 非空
    ② 构建 AgentRequest：
       └─ action.toRequestAction() → AgentRequest（ActionConversions 统一转换）
    ③ 构建 enrichPrompt lambda（上下文富化 + 续接注入）
    ④ Gateway 分发：
       gateway.processRequest(request, sessionId, ...)
           ├─ 1. Schema 验证 → RequestValidator.validate()
           │   ├─ 字段完整性：skillId/prompt/answer/question 非空
           │   ├─ 范围校验：maxSteps ∈ [1,50]
           │   └─ DAG 环检测：Kahn 算法检测循环依赖
           ├─ 2. Handler 路由 → ActionRouter.route()
           │   ├─ SpawnAgent → SpawnAgentHandler → SubAgentSpawner.spawn()
           │   ├─ SpawnParallel → SpawnParallelHandler
           │   │   ├─ 纯并行 → SubAgentSpawner.spawnParallel()
           │   │   └─ DAG 模式 → DAGExecutor.execute()
           │   ├─ Finish → FinishHandler → 包装 answer
           │   └─ AskUser → AskUserHandler → HumanAssistManager.askUser()
           └─ 3. 响应格式化 → ResponseFormatter.format()
               └─ 委托当前协议的 encodeResponse()
    ⑤ 结果处理：
       ├─ GatewayResult.Success → formattedObservation + rawSubAgentResults
       ├─ GatewayResult.ValidationError → 观察记录为验证失败信息
       └─ GatewayResult.ParseError → 观察记录为解析失败信息
```

### 17.3 GatewayResult（网关返回类型）

```kotlin
sealed class GatewayResult {
    data class Success(
        val request: AgentRequest,          // 原始请求（含协议版本和动作）
        val response: AgentResponse,        // 统一响应（success/results/error）
        val formattedObservation: String,   // 格式化后的 observation 文本
        val rawSubAgentResults: List<SubAgentResult> = emptyList() // 原始子代理结果
    ) : GatewayResult()

    data class ParseError(val message: String) : GatewayResult()
    data class ValidationError(val errors: List<String>) : GatewayResult()
}
```

### 17.4 双入口设计

Gateway 提供两个入口方法：

| 方法 | 用途 | 协议检测 |
|------|------|----------|
| `process(llmOutput)` | 接收 LLM 原始输出文本 | 自动检测（ProtocolRegistry.autoDetect） |
| `processRequest(request)` | 接收已解析的 AgentRequest | 跳过协议检测，直接验证+路由 |

当前 OrchestratorAgent 使用 `processRequest()`，因为 Planner 已完成协议检测和解析。`process()` 方法为未来 Phase 2 预留，届时可直接从 LLM 输出文本进入 Gateway。

### 17.5 Fallback 机制

当所有协议都无法解析 LLM 输出时，`fallbackParse()` 检查文本是否符合直接回答条件：
- 文本长度 > 10 字符
- 不包含 `## Thought` 或 `## Action` 标记
→ 包装为 `RequestAction.Finish(answer=trimmed)`，避免解析失败阻塞编排循环

---

## 十八、可插拔协议系统（策略模式）

### 18.1 概述

可插拔协议系统采用**策略模式**，将 LLM 输出解析、prompt 组装、工具定义从编排器核心逻辑中解耦。每个协议版本封装全部协议行为，消费者（Planner、PromptBuilder、Agent）不再需要 if/else 分支判断协议模式。

**默认协议**：ToolCall V2（支持 function calling 的模型优先使用）
**降级协议**：Markdown V1（不支持 tool call 的模型自动降级使用）

### 18.2 AgentProtocol 接口

```kotlin
interface AgentProtocol {
    val version: String                        // "markdown-v1" / "toolcall-v2"

    // ── 解码 ──
    fun decode(llmOutput: String): AgentRequest?  // 解码文本输出（Markdown 模式使用）
    fun decodeToolCalls(toolCalls: List<ToolCall>, thought: String?): AgentRequest? // 解码结构化输出
    fun decodeToResult(toolCalls: List<ToolCall>?, content: String): DecodeResult?  // 统一解码 → DecodeResult

    // ── Prompt 组装 ──
    fun formatInstructions(): String           // 格式说明（向后兼容，V2 的 promptContribution 委托此方法）
    fun promptContribution(): String           // 协议专属的 prompt 增量（追加到 system prompt 末尾）
    fun formatOutputSection(maxSteps: Int): String  // 模板内格式段落（注入模板占位符）

    // ── 工具定义 ──
    fun toolDefinitions(): List<ToolDefinition>?  // ToolCall 模式返回工具定义，Markdown 返回 null

    // ── 响应编码 ──
    fun encodeResponse(response: AgentResponse): String // 编码响应为 observation 文本
}
```

**三个策略方法的作用**：

| 方法 | Markdown V1 | ToolCall V2 | 调用方 |
|------|------------|-------------|--------|
| `promptContribution()` | 返回 Markdown 输出格式说明 | 返回 Tool Call 格式说明 + 可用技能列表 | PromptBuilder（追加到 system prompt 末尾） |
| `formatOutputSection(maxSteps)` | 返回 Markdown 格式说明（含 `{{maxSteps}}` 替换） | 返回空串（避免干扰 function calling） | PromptBuilder（注入模板 `outputFormatSection` 占位符） |
| `decodeToResult(toolCalls, content)` | 解析文本输出 → DecodeResult | 解析 tool_calls → DecodeResult | Planner（统一解码，无需 if/else） |

### 18.3 DecodeResult 与 PlanResult

```kotlin
// 协议解码的完整结果
data class DecodeResult(
    val action: AgentAction,    // 非空，解码失败时调用方 fallback 到 Finish
    val thought: String = "",
    val confidence: Float? = null
)

// 规划结果（Planner 输出）
data class PlanResult(
    val action: AgentAction,    // 非空（统一动作，不再可选）
    val thought: String,
    val tokensUsed: Int,
    val confidence: Float? = null
)
```

**关键设计**：`PlanResult.action` 为非空类型，消费方无需空判断或 `?: Finish` 兜底。解码失败时由 Planner 统一 fallback 为 `AgentAction.Finish(content)`。

### 18.4 ActionConversions（双向转换）

`AgentAction` 和 `RequestAction` 是同构的密封类，转换逻辑集中在 `ActionConversions.kt`：

```kotlin
// AgentAction → RequestAction（编排器动作 → Gateway 请求）
fun AgentAction.toRequestAction(): RequestAction?

// RequestAction → AgentAction（Gateway 响应 → ReActStep/DynamicIsland）
fun RequestAction.toAgentAction(): AgentAction
```

| AgentAction | RequestAction | 说明 |
|-------------|---------------|------|
| `SpawnAgent(prompt, maxSteps, skillId?, agentId?, dependsOn?)` | `SpawnAgent(skillId, prompt, maxSteps)` | skillId 为空时转为空串 |
| `SpawnParallel(agents: List<SpawnAgent>)` | `SpawnParallel(agents: List<AgentSpec>)` | 每个 SpawnAgent → AgentSpec |
| `Finish(answer)` | `Finish(answer)` | 直接映射 |
| `AskUser(question, options, context)` | `AskUser(question, options?, context?)` | options/context 可空适配 |
| `ToolCall(tool, args)` | `null` | 编排器不应产出 ToolCall |

### 18.5 协议注册与选择

```
ProtocolRegistry（全局单例 object）
    ├─ protocols: linkedMapOf<String, AgentProtocol>  ← 按注册顺序保存
    ├─ register(protocol)                    ← 注册协议（幂等）
    ├─ get(version): AgentProtocol?          ← 查找指定版本
    ├─ current(): AgentProtocol              ← 最新注册的协议（默认使用）
    ├─ autoDetect(llmOutput): Pair<AgentProtocol, AgentRequest>?
    │   └─ 按注册顺序逆序（新版本优先）逐个尝试 decode
    └─ clear()                               ← 清除注册（测试用）

OrchestratorAgent.run() 初始化时：
    ensureProtocolsRegistered()
        ├─ 注册 MarkdownV1Protocol
        │   ├─ parser: OrchestratorOutputParser(gson)
        │   └─ markdownFormatContent: agentSkillLoader.loadSkill("orchestrator_markdown_output")
        └─ 注册 ToolCallV2Protocol
            ├─ availableSkillIds: agentSkillLoader.loadAllSkillEntries().map { it.metadata.id }
            └─ toolCallFormatContent: agentSkillLoader.loadSkill("orchestrator_toolcall_format")
```

**协议选择策略**：默认使用 `ProtocolRegistry.current()`（最后注册的，即 ToolCallV2）。当模型不支持 function calling 时，由上层（`ReActChatCoordinator`）切换为 MarkdownV1。

### 18.6 Markdown V1 协议（MarkdownV1Protocol）

降级协议，给不支持 function calling 的模型使用：

```
MarkdownV1Protocol(parser, markdownFormatContent)
    ├─ version = "markdown-v1"
    ├─ decode(llmOutput) → parser.parse() → action.toRequestAction() → AgentRequest
    ├─ decodeToolCalls() → null（V1 不支持结构化输出）
    ├─ decodeToResult(toolCalls, content) → parser.parse(content) → DecodeResult
    ├─ formatInstructions() → ""（Phase 1 由模板提供）
    ├─ promptContribution() → markdownFormatContent（从 skill 文件加载的完整格式说明）
    ├─ formatOutputSection(maxSteps) → markdownFormatContent.replace("{{maxSteps}}", maxSteps)
    ├─ toolDefinitions() → null（V1 不提供工具定义）
    └─ encodeResponse() → 格式化 AgentResponse 为文本
```

### 18.7 ToolCall V2 协议（ToolCallV2Protocol）

默认协议，使用 OpenAI function calling 格式：

```
ToolCallV2Protocol(availableSkillIds, gson, toolCallFormatContent)
    ├─ version = "toolcall-v2"
    ├─ tools: Map<String, OrchestratorTool>  ← 注册的 4 个编排工具
    │   ├─ SpawnAgentTool(availableSkillIds)
    │   ├─ SpawnParallelTool
    │   ├─ FinishTool
    │   └─ AskUserTool
    ├─ decode(llmOutput) → null（V2 不解析文本）
    ├─ decodeToolCalls(toolCalls, thought) → 取第一个 tool_call → tool.decode(argsJson)
    ├─ decodeToResult(toolCalls, content) → decodeToolCalls() → request.action.toAgentAction() → DecodeResult
    ├─ formatInstructions()
    │   ├─ 优先使用 toolCallFormatContent（从 skill 文件加载）
    │   └─ 回退到 DEFAULT_FORMAT_INSTRUCTIONS
    │   └─ 动态追加可用 skill ID 列表
    ├─ promptContribution() → formatInstructions()（委托）
    ├─ formatOutputSection(maxSteps) → ""（空串，避免 Markdown 格式指令干扰 function calling）
    ├─ toolDefinitions() → tools.values.map { it.definition() }
    └─ encodeResponse() → 格式化 AgentResponse 为文本
```

### 18.8 OrchestratorTool 接口与工具定义

```kotlin
interface OrchestratorTool {
    val name: String                           // function.name
    fun definition(): ToolDefinition           // OpenAI 格式的工具定义
    fun decode(argsJson: String): RequestAction // 将 arguments JSON 解码为 RequestAction
}
```

| 工具 | name | 参数 | 说明 |
|------|------|------|------|
| SpawnAgentTool | `spawn_agent` | `skill_id`(必填), `prompt`(必填), `max_steps`(默认10) | skill_id 描述动态注入可用技能列表 |
| SpawnParallelTool | `spawn_parallel` | `agents`(必填, 数组) | 每个元素含 `id`, `skill_id`, `prompt`, `max_steps`, `depends_on` |
| FinishTool | `finish` | `answer`(必填) | 返回最终答案 |
| AskUserTool | `ask_user` | `question`(必填), `options`(可选), `context`(可选) | 含安全限制描述 |

### 18.9 统一请求体与响应体

**AgentRequest** — Gateway 唯一接收的数据结构：

```kotlin
data class AgentRequest(
    val protocolVersion: String,   // "markdown-v1" / "toolcall-v2"
    val thought: String?,          // LLM 思考
    val confidence: Float?,        // 置信度
    val action: RequestAction      // 统一动作类型
)

sealed class RequestAction {
    data class SpawnAgent(val skillId: String, val prompt: String, val maxSteps: Int = 10)
    data class SpawnParallel(val agents: List<AgentSpec>)
    data class Finish(val answer: String)
    data class AskUser(val question: String, val options: List<String>? = null, val context: String? = null)
}

data class AgentSpec(
    val id: String? = null, val skillId: String, val prompt: String,
    val maxSteps: Int = 10, val dependsOn: List<String> = emptyList()
)
```

**AgentResponse** — Handler 统一返回：

```kotlin
data class AgentResponse(
    val success: Boolean,
    val results: List<AgentResultEntry>,
    val error: String? = null
)

data class AgentResultEntry(
    val agentId: String?, val skillId: String, val summary: String,
    val output: Map<String, Any?> = emptyMap(),
    val metadata: Map<String, Any?> = emptyMap(),
    val status: ResultStatus
)

enum class ResultStatus { SUCCESS, FAILED, TIMEOUT }
```

### 18.10 协议版本化（ProtocolVersion.kt）

**注意**：`ProtocolVersion` 是 Markdown 输出格式的版本演进（v1/v2），与 `AgentProtocol` 的版本标识（"markdown-v1"/"toolcall-v2"）是不同维度。

| 版本 | 描述 | 字段集 |
|------|------|--------|
| v1 | Markdown/JSON 双通道 | `type`, `prompt`, `max_steps`, `tool`, `args`, `answer`, `skill_id`, `confidence` |
| v2 | DAG 并行 + 版本标识 + ask_user | v1 字段 + `protocol_version`, `id`, `depends_on`, `question`, `options`, `context` |

**版本检测规则**：
- 无 `protocol_version` 字段 → 降级为 v1
- 有 `protocol_version` 字段 → 使用声明的版本号
- 未知版本号 → 使用最新版本的字段集尝试解析

---

## 十九、策略模式统一路径

### 19.1 设计目标

策略模式重构消除了编排器中的 if/else 协议分支，所有协议差异封装在 `AgentProtocol` 实现内部。消费者统一通过 protocol 方法获取所需内容。

**重构前**：
```
OrchestratorPlanner:
    if (protocol.toolDefinitions() != null) {
        // ToolCall 模式：调 LLM 带 tools，解析 toolCalls
    } else {
        // Markdown 模式：调 LLM 无 tools，解析文本
    }

OrchestratorPromptBuilder:
    if (toolCallFormatInstructions != null) {
        // 追加 ToolCall 格式说明
    } else {
        // 追加 Markdown 格式说明
    }

OrchestratorAgent:
    if (planResult.request != null) {
        // ToolCall 模式处理
    } else {
        // Markdown 模式处理
    }
```

**重构后**：
```
OrchestratorPlanner:
    tools = protocol.toolDefinitions()
    llmResult = llmCaller.call(system, user, tools)
    decoded = protocol.decodeToResult(llmResult.toolCalls, llmResult.content)
    // 无 if/else，协议内部处理差异

OrchestratorPromptBuilder:
    outputFormatSection = protocol.formatOutputSection(maxSteps)  // 模板段落
    promptContribution = protocol.promptContribution()            // 末尾追加
    // 无 if/else

OrchestratorAgent:
    action = planResult.action  // 非空，直接使用
    requestAction = action.toRequestAction()  // ActionConversions 统一转换
    // 无 if/else
```

### 19.2 OrchestratorPlanner 统一规划

```kotlin
suspend fun plan(input, config, compressedContext, stepIndex, protocol: AgentProtocol): PlanResult {
    // 构建 prompt（protocol 提供格式内容）
    val systemPrompt = promptBuilder.buildSystemPrompt(..., protocol = protocol)
    val userPrompt = promptBuilder.buildUserPrompt(...)
    val tools = protocol.toolDefinitions()  // Markdown 返回 null，ToolCall 返回工具定义

    // 调用 LLM（带重试）
    val llmResult = llmCaller.call(systemPrompt, userPrompt, tools, imageBase64List)

    // 统一解码（协议内部处理 Markdown/ToolCall 差异）
    val decoded = protocol.decodeToResult(llmResult.toolCalls, llmResult.content)
    if (decoded != null) {
        return PlanResult(action = decoded.action, thought = decoded.thought, ...)
    }

    // 解码失败，fallback 到 Finish
    return PlanResult(action = AgentAction.Finish(llmResult.content), thought = llmResult.content, ...)
}
```

### 19.3 OrchestratorPromptBuilder 协议感知组装

```
buildSystemPrompt(role, maxSteps, protocol, ...):
    ① 渲染基础模板（orchestrator_system_template.json）
       └─ outputFormatSection = protocol.formatOutputSection(maxSteps)
           ├─ Markdown 模式：返回完整 Markdown 格式说明（含 maxSteps 替换）
           └─ ToolCall 模式：返回空串
    ② 追加情感/行为上下文
    ③ 追加知识图谱上下文
    ④ 追加编排策略（orchestrator_agent.md）
    ⑤ 追加协议格式指令
       └─ protocol.promptContribution()
           ├─ Markdown 模式：返回 Markdown 输出格式说明
           └─ ToolCall 模式：返回 Tool Call 格式说明 + 可用技能列表
```

### 19.4 OrchestratorAgent 统一执行

```
OrchestratorAgent TAO 循环：
    ① planner.plan(input, config, compressedContext, stepIndex, currentProtocol)
       → PlanResult(action: AgentAction, thought, confidence)  ← action 非空

    ② val action = planResult.action  // 直接使用，无需空判断

    ③ 动态终止检测（基于 action 摘要）

    ④ 根据 action 类型执行：
       ├─ Finish → 返回最终答案
       └─ SpawnAgent/SpawnParallel/AskUser → action.toRequestAction() 转换
           → 构建 AgentRequest → Gateway 分发
           → 结果作为 observation 累积到 scratchpad
```

### 19.5 AgentLLMCaller 双模式调用

```kotlin
data class LLMCallResult(
    val content: String,           // LLM 文本输出
    val tokensUsed: Int,
    val toolCalls: List<ToolCall>? = null, // V2 协议下的结构化工具调用
    val finishReason: String? = null       // 如 "tool_calls"、"stop"
)

// 双模式调用：
suspend fun call(systemPrompt, userPrompt): LLMCallResult?  // 无 tools（SubAgent 使用）
suspend fun call(systemPrompt, userPrompt, tools: List<ToolDefinition>?, imageBase64List): LLMCallResult?  // 带 tools + 图片（OrchestratorPlanner 使用）
```

**Connector 缓存**：按 `provider|modelId|baseUrl` 缓存 LLMConnector 实例，避免重复创建。

---

## 二十、协议格式 Skill 文件

| 文件 | ID | 用途 | 加载方 |
|------|----|------|--------|
| `orchestrator_markdown_output.md` | `orchestrator_markdown_output` | Markdown V1 降级协议的输出格式说明 | MarkdownV1Protocol 构造时加载 |
| `orchestrator_toolcall_format.md` | `orchestrator_toolcall_format` | ToolCall V2 默认协议的输出格式说明 | ToolCallV2Protocol 构造时加载 |

这两个 Skill 文件不声明 `toolNames`，仅作为 prompt 内容注入。协议实现类在构造时从 `AgentSkillLoader.loadSkill()` 加载对应文件内容，通过 `promptContribution()` 和 `formatOutputSection()` 方法提供给 PromptBuilder。

---

## 二十一、文件移动记录

| 原位置 | 新位置 | 说明 |
|--------|--------|------|
| `core/agent/BaseAgent.kt` | `core/agent/model/BaseAgent.kt` | Agent 抽象基类移入 model 目录 |
| `core/agent/AgentStopSignal.kt` | `core/agent/infra/AgentStopSignal.kt` | 全局停止信号移入 infra 目录 |

移动后的文件职责不变，仅归属更合理的子目录。`AgentStopSignal` 新增 `requestStop()` 方法（返回 Boolean 表示信号是否发出），替代原有的 `emitStop()`。

---

## 二十二、设计原则更新

| 原则 | 实现 |
|------|------|
| **渐进式披露** | 编排器仅见 `capabilitySummary`，子代理获取完整 Skill 内容 + 精确工具集 |
| **Skill 驱动路由** | 编排器通过 `skillId` 指定 Skill，子代理按 `toolNames` 白名单过滤工具 |
| **动态 MCP Skill** | 每个 MCP 服务器自动生成独立 Skill，编排器可按服务器粒度路由 |
| **上下文富化** | 编排器自动注入时间/位置到子代理 prompt，解决跨 Skill 信息依赖 |
| **分层设计** | 编排层做全局规划，Gateway 层做验证+路由，执行层做工具调用，职责严格分离 |
| **双协议模式** | Markdown V1 + ToolCall V2 自动检测，Tool Call 失败时优雅降级到 Markdown |
| **可插拔协议** | AgentProtocol 接口 + ProtocolRegistry 注册表，新增协议只需实现接口并注册 |
| **Gateway 统一入口** | 协议检测 → Schema 验证 → Handler 路由 → 响应格式化，编排器不关心 LLM 输出格式 |
| **动态终止** | 复合行为评估（权重可配置）+ 原地踏步检测 |
| **上下文压缩** | 双压缩体系：TAO 循环三级分层 + 子代理续接工具调用压缩 |
| **DAG 并行** | 拓扑排序分层执行，依赖注入自动替换 `{{agentId.result}}` 占位符 |
| **人工协助** | AskUser 主动询问 + FailureDetector 自动介入，安全策略管控 |
| **全局制动** | 音量键停止信号 + 冷却期防误触，可中断任意层级执行 |
| **会话隔离熔断** | 按 `sessionId:toolName` 隔离熔断状态，不同会话互不干扰 |
| **读写分离互斥** | 设备写操作串行化，读操作允许并发 |
| **UI 标签动态化** | 灵动岛从 Skill 元数据动态获取名称，无需硬编码映射 |
| **前置验证** | RequestValidator 在 Gateway 层拦截非法请求，避免无效操作浪费资源 |
| **Fallback 机制** | 无格式文本自动包装为 Finish，防止解析失败阻塞编排循环 |
| **工具风险管控** | ToolRiskAssessor 三级风险评估，敏感页面自动阻断写操作，补充安全层缺口 |
| **JSON 参数修复** | ArgsJsonParser 自动修复 LLM 常见 JSON 格式错误，减少工具调用失败 |

---

## 二十三、编排器组件拆分

OrchestratorAgent 的 TAO 循环中，三个独立组件各司其职：

### 23.1 ContinuationManager（续接管理器）

从 OrchestratorAgent 主循环中提取，负责子代理续接和 Prompt 增强：

```
ContinuationManager
    ├─ enrichPrompt(prompt, action, input)  ← 统一入口
    │   ├─ enrichPromptWithContext()       ← 注入时间上下文
    │   └─ injectContinuationContext()     ← 注入续接记录
    ├─ updateCache(action, results)        ← 执行后更新缓存
    │   ├─ SpawnAgent 失败 → 缓存 steps
    │   ├─ SpawnAgent 成功 → 清除缓存
    │   └─ SpawnParallel → 逐个 agent 同样逻辑
    └─ 内部方法：
        ├─ compressStepsForContinuation()  ← 续接压缩（见 3.4）
        ├─ detectFailurePattern()          ← 失败模式检测
        ├─ appendStepFull / appendStepCondensed ← 完整/精简步骤格式化
        └─ formatArgs()                    ← 参数格式化（带长度限制）
```

**缓存键策略**：`cacheKey(skillId, prompt) = "$skillId:${prompt.hashCode()}"`，同一 skillId + 相同任务 prompt 才会命中续接缓存，避免不同任务间的缓存污染。

### 23.2 TerminationChecker（终止检测器）

从 OrchestratorAgent 主循环中提取，封装 TerminationDetector 的调用和结果格式化：

```
TerminationChecker(policy: TerminationPolicy)
    ├─ recordAction(action)       ← 记录动作摘要（用于原地踏步和多样性评估）
    ├─ recordOutcome(hasObs, isOk) ← 记录执行结果（用于进展分数计算）
    ├─ checkTermination(step, conf) → TerminateReason?  ← 检查是否应终止
    └─ formatReason(reason)       ← 格式化终止原因为可读文案
```

**动作摘要生成**（`buildActionSummary`）：

| 动作类型 | 摘要格式 |
|----------|----------|
| `SpawnAgent` | `spawn:{skillId}:{prompt前30字}` |
| `SpawnParallel` | `parallel:{agents数}` |
| `AskUser` | `ask_user:{question前30字}` |
| `Finish` | `finish` |
| `ToolCall` | `tool:{toolName}` |

### 23.3 DynamicIslandNotifier（灵动岛通知器）

从 OrchestratorAgent 主循环中提取，负责向灵动岛 UI 发送动作状态通知：

```
DynamicIslandNotifier(gson)
    ├─ onActionStart(action, callback)
    │   ├─ SpawnAgent → onToolStart("spawn_agent", {prompt前80字, skill_id})
    │   ├─ SpawnParallel → onToolStart("spawn_parallel", {count, prompts前40字, has_dag})
    │   └─ AskUser → onToolStart("ask_user", {question前80字})
    └─ onActionResult(action, observation, gatewayResult, callback)
        ├─ SpawnAgent → onToolResult("spawn_agent", observation前100字, isError)
        ├─ SpawnParallel → onToolResult("spawn_parallel", "N/M 完成", isError)
        └─ AskUser → onToolResult("ask_user", observation前100字, isError)
```

---

## 二十四、工具风险评估系统（ToolRiskAssessor）

### 24.1 概述

`ToolRiskAssessor` 是上下文感知的风险评估器，补充现有安全层的缺口：`UITreeSecurityFilter` 只保护读操作（getUITree 脱敏），`DangerousOp` 只覆盖少数高危方法（uninstall/launch），而设备控制写操作（tap/swipe/inputText）在敏感页面的执行完全没有防护。

### 24.2 风险等级

| 等级 | 说明 | 处置 |
|------|------|------|
| `LOW` | 正常操作，无风险 | 放行 |
| `HIGH` | 金融场景但未到最终确认步骤 | 需用户确认 |
| `CRITICAL` | 操作确认类（点击即触发资金变动）或银行/支付 App 内 | 阻断 |

### 24.3 评估流程

```
ToolRiskAssessor.assess(toolName, args, pageContext?)
    ├─ 非设备写操作 → LOW（无需评估）
    ├─ 无障碍未启用 → LOW（无法获取上下文，放行）
    ├─ 第一层：包名黑名单（UITreeSecurityFilter.isSensitiveApp）→ CRITICAL
    ├─ 第二层：CRITICAL 关键词（确认转账/立即支付/输入支付密码等）→ CRITICAL
    ├─ 第三层：上下文感知包名（UITreeSecurityFilter.isContextSensitive）→ HIGH
    ├─ 第四层：HIGH 关键词（付款/支付/转账/充值等）→ HIGH
    └─ 第五层：文本输入内容检查（金融页面输入纯数字）→ HIGH
```

### 24.4 设备写操作工具集

```
DEVICE_WRITE_TOOLS = {
    tap, longPress, swipe,
    a11yTap, a11yLongPress, a11ySwipe,
    inputText, a11yInputText,
    clickByText, scrollToFind
}
```

### 24.5 与 AskUserReason.RISK_BLOCKED 的联动

当 `ToolRiskAssessor` 评估结果为 `CRITICAL` 时，触发 `HumanAssistManager.askUser(reason=RISK_BLOCKED)`，由用户决定是否继续执行。这是 `AskUserReason` 枚举中新增的第五个值。

---

## 二十五、JSON 参数修复解析器（ArgsJsonParser）

### 25.1 概述

LLM 输出的工具参数 JSON 常见格式错误（等号写法、单引号、尾部逗号等），`ArgsJsonParser` 在解析失败后自动修复并重试，减少因参数格式问题导致的工具调用失败。

### 25.2 修复策略

```
ArgsJsonParser.parseArgs(argsJson, gson)
    ├─ 第一次：直接解析
    ├─ 第二次：repairArgsJson() 自动修复后重试
    └─ 两次均失败 → 返回 {__args_parse_error__: "参数格式错误..."}
```

### 25.3 自动修复规则

| 原始格式 | 修复后 | 说明 |
|----------|--------|------|
| `{x=540, y=88}` | `{"x": 540, "y": 88}` | 等号写法 → 冒号写法 |
| `{'key': 'value'}` | `{"key": "value"}` | 单引号 → 双引号 |
| `{x: 540, y: 88}` | `{"x": 540, "y": 88}` | 无引号 key → 加引号 |
| `{"x": 540,}` | `{"x": 540}` | 尾部逗号 → 去除 |
| `{"x": 540.0}` | `{"x": 540}` | 坐标浮点数 `.0` → 整数 |

### 25.4 与 SubAgent 的联动

SubAgent 在执行 ToolCall 时，先检查 `args` 中是否含 `ARGS_PARSE_ERROR_KEY`。若存在，跳过工具调用，返回格式正确的重试提示给 LLM，避免用错误参数真正调用工具。

---

## 二十六、协议版本检测器（ProtocolVersionDetector）

### 26.1 概述

从 `MarkdownActionParser` 提取的独立组件，负责从 Markdown Action 段的 key-value 中检测协议版本并校验兼容性。

### 26.2 检测与校验

```
ProtocolVersionDetector
    ├─ detectVersion(kvMap) → Int
    │   └─ 委托 ProtocolVersion.detect()（有 protocol_version 字段 → 使用声明值，否则 → 默认 v1）
    └─ validateVersion(kvMap, detectedVersion) → Pair(isCompatible, diagnosticMessage)
        ├─ v1 输出出现 v2 特有的 type（如 ask_user）→ 不兼容
        ├─ v1 输出出现 DAG 字段（id/depends_on）→ 警告但兼容
        └─ 其他 → 兼容
```

---

## 二十七、Chat 层架构

### 27.1 整体分层

```
ChatViewModel（UI 层）
    ↓
ChatOrchestrator（门面层，@Singleton）
    ↓
ChatCoordinator（接口）
    ↓
ReActChatCoordinator（实现，@Singleton）
    ├─→ MessagePreprocessor（本地预处理，无 LLM）
    ├─→ OrchestratorAgent（统一 Agent 路径）
    └─→ AgentSummarizer（角色润色）
```

### 27.2 ChatOrchestrator（门面）

`ChatOrchestrator` 是 UI 层与核心逻辑层之间的门面（Facade），统一管理消息处理、会话、情绪、表情包等业务逻辑的入口。委托给 `ChatCoordinator`、`SessionManager`、`MessageManager`、`BotEmotionManager`、`StickerSelector` 等组件。

### 27.3 ReActChatCoordinator（核心实现）

所有消息通过统一 Agent 路径处理：

```
processUserMessage(text, imageUris, quotedMessage, ...)
    ① 构建消息内容（含引用）
    ② 处理多图 Base64
    ③ 处理引用图片
    ④ 创建用户消息 → 存入短期记忆
    ⑤ MessagePreprocessor.preprocess()（情感/KG，可选跳过）
    ⑥ 获取角色 → 获取对话上下文 → 构建情感/行为上下文
    ⑦ generateViaAgent()（统一 Agent 路径）
```

`generateViaAgent()` 构建 `AgentInput`，配置 `AgentConfig`，包装工具执行回调（处理 MCP App 即时渲染和图片生成即时通知），调用 `orchestratorAgent.run()`。

### 27.4 MessagePreprocessor（预处理器）

纯本地预处理（无 LLM 调用），9 个步骤：

```
preprocess(sessionId, userMessage)
    ① 解析人格特质
    ② 分析用户情感（EmotionAnalyzer，本地规则）
    ③ 记录情感历史
    ④ 更新 Bot 情绪状态
    ⑤ 危机检测
    ⑥ 计算行为参数（BehaviorStateMachine）
    ⑦ 知识图谱存储（ContextManager.rememberWithKG()）
    ⑧ 获取增强上下文
    ⑨ 获取 Bot 情感历史
```

输出 `PreprocessResult`：`userEmotionState` + `botEmotionState` + `behaviorParams` + `enhancedContext` + `crisisDetected`

---

## 二十八、Prompt 模板引擎系统

### 28.1 整体架构

```
PromptRuntime（门面，@Singleton）
    ├─→ PromptTemplateLoader（从 assets/prompts/ 加载 .json/.jsonl 模板）
    ├─→ PromptTemplateEngine（Handlebars 风格渲染引擎）
    ├─→ PromptVariableResolver（从领域对象提取变量值）
    └─→ PromptRenderCache（两级缓存：静态跨会话 + 动态会话内）
```

### 28.2 模板语法支持

| 语法 | 示例 | 说明 |
|------|------|------|
| 简单变量 | `{{roleName}}` | 直接替换 |
| 条件渲染 | `{{#if isCold}}...{{else}}...{{/if}}` | 支持嵌套 |
| 循环渲染 | `{{#each items}}...{{/each}}` | 列表迭代 |
| 默认值 | `{{varName\|defaultValue}}` | 变量为空时使用默认值 |
| 表达式 | `{{=expression}}` | 简单算术计算 |

### 28.3 模板组合（聊天系统 Prompt）

```
chat_system_template.json 组合顺序：
  ① locationTime    → 位置时间信息
  ② coreIdentity    → 角色核心身份
  ③ behavior        → 行为参数（5 种情绪模式）
  ④ memory          → 记忆线索
  ⑤ toolContext     → 工具执行记录
  ⑥ examples        → Few-shot 对话示例
  ⑦ pronounGuidance → 代词指代规则
  ⑧ styleGuidance   → 回复风格指导
```

### 28.4 缓存策略

| 缓存类型 | 作用 | 生命周期 |
|----------|------|----------|
| 静态缓存 | 跨会话复用（如风格指导、代词规则） | 应用级 |
| 动态缓存 | 会话内复用（如带行为参数的子模板） | 会话级，`startNewSession()` 时清除 |
| LRU 淘汰 | 超过 100 条目时淘汰最旧条目 | 自动 |

### 28.5 ReActPromptRuntime（ReAct 专用）

负责渲染两类模板：

| 模板 | 注入内容 | 不注入 |
|------|----------|--------|
| `react_summarize` | 角色身份 + 行为参数 + 位置时间 + 记忆线索 + reactResult | 代词/风格/示例（对 Summarizer 无用） |
| `orchestrator_system` | 角色名称（非完整人设） + 能力域摘要 + 输出格式 | 具体工具参数（渐进式披露） |

---

## 二十九、基础设施层（infra）完整架构

### 29.1 LLM 连接层

```
AgentLLMCaller（core/agent/infra，Agent 专用）
    ↓
LLMProviderFactory（infra/llm，创建连接器）
    ↓
DefaultLLMConnector（infra/llm，OpenAI 兼容 API 实现）
    ↓
SharedHttpClient（全局单例 OkHttp/Ktor 客户端）
```

**AgentLLMCaller 双模式调用**：
- 无 tools（SubAgent 使用）：`call(system, user) → LLMCallResult`
- 带 tools + 图片（OrchestratorPlanner 使用）：`call(system, user, tools, images) → LLMCallResult`

**Connector 缓存**：按 `provider|modelId|baseUrl` 缓存 LLMConnector 实例。

### 29.2 语音交互层

```
WakeWordService → VADService(SileroVAD) → ASRService(DoubaoASR) → LLMConnector → TTSProvider(DoubaoTTS)
```

| 组件 | 实现 | 说明 |
|------|------|------|
| `VADService` | `SileroVADService` | ONNX Runtime 端侧 VAD 推理 |
| `ASRService` | `DoubaoASRService` | 豆包 WebSocket 实时流式 ASR |
| `TTSProvider` | `DoubaoTTSClient` | 豆包 WebSocket 流式 TTS |
| `WakeWordService` | — | 唤醒词检测，触发语音交互 |
| `SpeakerIdentificationService` | — | 声纹识别，多人场景说话人区分 |

### 29.3 实时通信层

`RealtimeTransceiver` 管理实时语音对话的音频流双向传输（上行发送用户音频、下行接收 AI 音频），支持全双工实时对话。依赖 WebSocket 连接和 VAD 端点检测。

### 29.4 本地工具框架

```
ToolExecutor → LocalToolCenter → ToolInvoker（反射调用）→ 具体工具类
```

| 注解 | 说明 |
|------|------|
| `@LocalTool` | 标注工具类，自动注册和发现 |
| `@ToolParam` | 标注方法参数的名称和描述，用于反射调用时的参数映射 |

`ToolInvoker` 支持普通方法和 suspend 方法的统一调用，自动检测方法是否为 suspend 函数（通过 `Continuation` 参数）。

### 29.5 存储与安全层

```
SecureStorage（Android Keystore + EncryptedSharedPreferences）
    ↓
KeyStoreManager（密钥生成/加密/解密）
```

`SecureBytes` 在内存中安全持有敏感字节数据，使用后自动清零。

### 29.6 缓存层

| 缓存 | 用途 |
|------|------|
| `MemoryCache` | 通用带 TTL 内存缓存 |
| `ContactCache` | 通讯录缓存，减少 ContentProvider 查询 |
| `LocationCache` | 位置缓存，避免频繁 GPS 请求 |
| `ShortTermMemoryStorage` | Agent 短期记忆，多轮对话上下文维护 |

### 29.7 调度与通知层

| 组件 | 说明 |
|------|------|
| `AlarmScheduler` | Android AlarmManager 精确调度提醒/闹钟 |
| `NotificationHelper` | 统一通知管理（前台服务通知、提醒通知） |
| `BackgroundTaskExecutor` | 后台任务执行器（Agent 推理、图片生成等长任务） |

---

## 三十、Skill 文件完整清单

### 30.1 静态 Skill（assets/skills/）

| 文件 | ID | domain | priority | 作用 |
|------|----|--------|----------|------|
| `orchestrator_agent.md` | `orchestrator_agent` | system | 0 | 编排策略指导（何时 finish/spawn/置信度） |
| `orchestrator_toolcall_format.md` | `orchestrator_toolcall_format` | system | 0 | ToolCall V2 协议的输出格式说明 |
| `orchestrator_markdown_output.md` | `orchestrator_markdown_output` | system | 0 | Markdown V1 降级协议的输出格式说明 |
| `device_control_a11y_agent.md` | `device_control_a11y_agent` | local | 10 | 设备操控（无障碍服务 + UI 树感知） |
| `device_control_vision_agent.md` | `device_control_vision_agent` | local | 10 | 设备操控（视觉截图 + 图像分析） |
| `app_manage_agent.md` | `app_manage_agent` | local | 5 | 应用管理 |
| `reminder_agent.md` | `reminder_agent` | local | 5 | 提醒与定时任务 |
| `info_query_agent.md` | `info_query_agent` | local | 5 | 信息获取 |
| `image_generate_agent.md` | `image_generate_agent` | local | 8 | 图片生成（文生图 + 图生图） |

**设备操控 Skill 自动选择**：`OrchestratorPromptBuilder.buildCapabilityDescriptions()` 根据无障碍服务启用状态自动过滤，只保留匹配当前状态的一个设备操控 Skill（a11y 启用 → `device_control_a11y_agent`，否则 → `device_control_vision_agent`）。

### 30.2 协议格式 Skill

`orchestrator_toolcall_format.md` 和 `orchestrator_markdown_output.md` 不声明 `toolNames`，仅作为 prompt 内容注入。协议实现类在构造时从 `AgentSkillLoader.loadSkill()` 加载对应文件内容。

---

## 三十一、Prompt 模板完整清单

### 31.1 聊天模板（assets/prompts/chat/）

| 文件 | ID | 作用 |
|------|----|------|
| `chat_system_template.json` | `chat_system` | 总组合模板，8 个子模板拼装 |
| `chat_core_identity_template.json` | `chat_core_identity` | 角色核心身份设定 |
| `chat_style_guidance_template.json` | `chat_style_guidance` | 对话风格指导（7 条规则） |
| `chat_pronoun_guidance_template.json` | `chat_pronoun_guidance` | 代词指代规则 |
| `chat_location_time_template.json` | `chat_location_time` | 位置和时间注入 |
| `chat_memory_hints_template.json` | `chat_memory_hints` | 记忆线索注入 |
| `chat_examples_template.json` | `chat_examples` | Few-shot 对话示例 |
| `chat_behavior_params_template.json` | `chat_behavior_params` | 行为参数（5 种情绪模式） |
| `chat_tool_context_template.json` | `chat_tool_context` | 工具调用记录 |
| `chat_simple_template.json` | `chat_simple` | 简化版聊天 Prompt |

### 31.2 Agent 模板（assets/prompts/agent/）

| 文件 | ID | 作用 |
|------|----|------|
| `orchestrator_system_template.json` | `orchestrator_system` | 编排器系统 Prompt（v2.0.0） |
| `react_system_template.json` | `react_system` | ReAct 推理循环系统 Prompt（v2.1.0） |
| `react_summarize_template.json` | `react_summarize` | ReAct 结果归纳润色模板 |

### 31.3 分析模板（assets/prompts/analysis/）

| 文件 | 作用 |
|------|------|
| `emotion_analysis_template.json` | 情感分析（12 种情感类型） |
| `image_enhance_template.json` | 图片提示词增强（7 种照片类型） |

### 31.4 调度模板（assets/prompts/scheduler/）

| 文件 | 作用 |
|------|------|
| `scheduler_ai_daily_generate_template.json` | AI 角色日常生活日程生成 |
| `scheduler_selfie_prompt_template.json` | AI 角色自拍照提示词生成 |
| `scheduler_user_reminder_template.json` | 用户行程提醒 |
| `scheduler_ai_reminder_template.json` | AI 角色自己的行程提醒 |
