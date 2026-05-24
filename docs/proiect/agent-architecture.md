# Agent 架构文档

## 一、系统概览

本系统采用 **编排器-子代理 (Orchestrator-SubAgent)** 的分层架构，结合 **渐进式披露 (Progressive Disclosure)** 设计。编排器仅接收能力摘要进行任务分配，子代理获取完整工具参数和 Skill 指南执行具体操作。

```
用户请求
    ↓
OrchestratorAgent（主编排器）
    │  仅可见：各 Skill 的 capabilitySummary
    │
    ├─→ SpawnAgent(skillId)    → SubAgent 加载对应 Skill + 精确工具集
    ├─→ SpawnParallel          → 多个 SubAgent 并行执行
    └─→ Finish                 → 返回最终答案
```

### 核心设计理念

| 理念 | 说明 |
|------|------|
| **渐进式披露** | 编排器看摘要，子代理看详情，减少 Token 消耗 |
| **Skill 驱动** | 每个 Skill 声明 `toolNames` 白名单，实现精确工具注入 |
| **动态 MCP Skill** | 每个 MCP 服务器自动生成独立 Skill，按服务器粒度路由 |
| **上下文富化** | 编排器自动注入时间/位置等上下文到子代理 prompt |
| **动态终止** | 基于置信度 + 原地踏步检测的智能终止策略 |

---

## 二、目录结构

```
core/agent/
├── BaseAgent.kt                     # Agent 抽象基类
├── model/                           # 数据模型
│   ├── AgentModels.kt               # 核心数据结构（Input/Output/Action/Step）
│   ├── AgentConfig.kt               # 全局配置
│   ├── AgentCallback.kt             # 回调接口
│   ├── ToolScope.kt                 # 工具池枚举（仅 ToolRegistry 内部使用）
│   ├── SubAgentTask.kt              # 子代理任务定义
│   ├── SubAgentResult.kt            # 子代理执行结果
│   └── TerminationPolicy.kt         # 动态终止策略
├── orchestrator/                    # 编排器系统
│   ├── OrchestratorAgent.kt         # 主编排器（TAO 循环 + 上下文富化）
│   ├── OrchestratorPlanner.kt       # 编排规划器（带重试）
│   ├── OrchestratorPromptBuilder.kt # 编排提示词构建（渐进式披露）
│   └── OrchestratorOutputParser.kt  # 编排输出解析
├── sub/                             # 子代理系统
│   ├── SubAgent.kt                  # 子代理核心（TAO 循环）
│   ├── SubAgentSpawner.kt           # 子代理生成器
│   ├── SubAgentPlanner.kt           # 子代理规划器
│   ├── SubAgentPromptBuilder.kt     # 子代理提示词构建（工具过滤 + Skill 注入）
│   └── SubAgentOutputParser.kt      # 子代理输出解析
├── parser/                          # 解析工具
│   └── MarkdownActionParser.kt      # Markdown 格式解析器（含代码围栏剥离）
├── tool/                            # 工具执行
│   ├── ToolRegistry.kt              # 工具注册表
│   ├── ToolExecutor.kt              # 工具执行器（读写分离互斥）
│   ├── ToolExecuteResult.kt         # 工具执行结果
│   └── ToolCircuitBreaker.kt        # 工具级熔断器（会话隔离）
├── infra/                           # Agent 公共基础设施
│   ├── AgentLLMCaller.kt            # LLM 调用器
│   ├── AgentReviewer.kt             # 执行审查器
│   ├── AgentSummarizer.kt           # 结果润色器
│   └── ContextCompressor.kt         # 执行历史压缩器
└── skill/                           # Skill 系统
    ├── Skill.kt                     # Skill 接口
    ├── SkillMetadata.kt             # Skill 元数据（domain / toolNames / capabilitySummary）
    ├── SkillRegistry.kt             # Skill 注册表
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
| `SpawnAgent` | `prompt`, `maxSteps`, `skillId?` | 编排器委派单个子代理执行任务 |
| `SpawnParallel` | `agents: List<SpawnAgent>` | 编排器并行委派多个子代理 |
| `ToolCall` | `tool`, `args` | 子代理内部的具体工具调用 |
| `Finish` | `answer` | 返回最终答案 |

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
| `device_control_agent.md` | `device_control_agent` | local | 设备操控（屏幕感知+交互） |
| `app_manage_agent.md` | `app_manage_agent` | local | 应用管理 |
| `reminder_agent.md` | `reminder_agent` | local | 提醒与定时任务 |
| `info_query_agent.md` | `info_query_agent` | local | 信息获取 |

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

## 六、通信协议

### 6.1 Markdown 格式（主协议）

**编排器输出格式：**
```markdown
## Thought
分析用户需求，用户想设置明天早上8点的闹钟。
confidence: 0.1

## Action
type: spawn_agent
skill_id: reminder_agent
prompt: 设置一个明天早上8点的一次性提醒
max_steps: 5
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
type: finish
answer: 已成功设置明天早上8点的提醒。
```

### 6.2 代码围栏容错

`MarkdownActionParser.isMarkdownFormat()` 会先调用 `stripCodeFences()` 剥离 `` ```markdown ... ``` `` 包裹，再检测 `## Thought` / `## Action` 标记，避免 LLM 输出被代码围栏包裹时解析失败。

### 6.3 解析优先级

```
剥离代码围栏 → Markdown 格式检测 → Markdown 解析
                                     ↓ 失败
                                  JSON 解析（嵌套/扁平）
                                     ↓ 失败
                                  自然文本 Fallback → Finish
```

### 6.4 关键字段白名单

MarkdownActionParser 仅识别以下 key：
```
type, prompt, max_steps, tool, args, answer, skill_id, confidence
```

---

## 七、工具执行

### 7.1 工具路由

```
ToolExecutor.execute(toolName, args, sessionId)
    ├─ 熔断检查：ToolCircuitBreaker.canCall(sessionId, toolName)
    ├─ 本地工具 → LocalToolCenter.callByMethodNameSuspend()
    └─ MCP 工具 → MCPManager 调用
```

### 7.2 工具池架构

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

## 八、基础设施层（infra）

### 8.1 AgentLLMCaller

公共 LLM 调用器，供 Orchestrator、SubAgent、AgentSummarizer、ContextCompressor 共享：
- 自动读取当前 provider/model/apiKey 配置
- 返回 `LLMCallResult(content, tokensUsed)`

### 8.2 AgentSummarizer

结果润色器，在编排器 Finish 时将原始答案注入角色风格：
- 调用 `OrchestratorPromptBuilder.buildSummarizePrompt()` 构建润色 prompt
- LLM 失败时回退到原始答案

### 8.3 AgentReviewer

工具执行结果审查器，规则驱动：

| 规则 | 触发条件 | 决策 |
|------|----------|------|
| 错误结果 | 工具返回 `错误:` 前缀 | Retry → Replan |
| 空结果 | 结果为空或少于 5 字符 | Replan |
| 需要授权 | 含 `需要授权`/`unauthorized`/`forbidden`/`403` | Replan |
| 超时 | 含 `超时`/`timeout`/`timed out` | Replan |

同一工具最多重试 1 次，之后转为 Replan。错误检测优先使用 `ToolExecuteResult.isError` 结构化字段，文本匹配作为兜底。

### 8.4 上下文压缩体系

系统中有两套独立的上下文压缩机制，服务于不同场景，均为纯规则压缩（无 LLM 调用）：

#### 8.4.1 ContextCompressor — TAO 循环内执行历史压缩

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

#### 8.4.2 续接压缩 — 子代理续接时的前次执行记录压缩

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

#### 8.4.3 两套压缩的对比

| 维度 | ContextCompressor | 续接压缩 |
|------|-------------------|----------|
| 使用场景 | TAO 循环内构建 prompt | 子代理续接注入前次记录 |
| 保留 thought | 是（截断 100 字符） | **否** |
| 保留工具参数 | 否（仅在 observation 中） | **是**（结构化提取） |
| 输出格式 | `CompressedContext` 数据类 | Markdown 文本（直接拼入 prompt） |
| 数据来源 | scratchpad（编排器/子代理自身步骤） | subAgentStepsCache（前次子代理步骤） |
| 调用方 | OrchestratorPlanner / SubAgentPlanner | OrchestratorAgent.injectContinuationContext() |

---

## 九、容错机制

### 9.1 LLM 调用重试

编排器的 LLM 调用支持自动重试：
- 最多重试 2 次，间隔 1s
- 全部失败后返回默认答案

### 9.2 动态终止检测（TerminationDetector）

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

### 9.3 其他容错

- LLM 调用超时 → 使用默认答案
- Markdown 解析失败 → JSON 回退 → 自然文本 Fallback
- 子代理超时 → 返回部分结果摘要
- 代码围栏包裹 → `stripCodeFences()` 自动剥离
- 并行子代理部分失败 → 标记成功/失败计数，不影响其他子代理

---

## 十、回调与 UI 集成

### 10.1 AgentCallback 生命周期

```
onThought()           → UI 显示思考过程
onActionStart()       → UI 显示动作开始
onSubAgentStart()     → 子代理任务开始
onSubAgentToolCall()  → 子代理工具调用（灵动岛动画）
onSubAgentResult()    → 子代理完成
onObservation()       → UI 显示观察结果
onFinish()            → UI 显示最终结果
```

### 10.2 灵动岛集成

编排器通过 `toolExecutionCallback` 实时通知灵动岛：

```
spawn_agent 开始 → onToolStart("spawn_agent", {"prompt": "...", "skill_id": "..."})
spawn_agent 完成 → onToolResult("spawn_agent", "结果摘要", isError)
```

`ToolDisplayInfo` 根据 skillId 动态查询 `AgentSkillLoader` 获取 Skill 的 `name` 字段显示中文标签，无需硬编码映射。新增 Skill 只需在 `.md` 文件中定义 `name` 即可自动生效。

---

## 十一、交互场景示例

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

---

## 十二、关键设计原则

| 原则 | 实现 |
|------|------|
| **渐进式披露** | 编排器仅见 `capabilitySummary`，子代理获取完整 Skill 内容 + 精确工具集 |
| **Skill 驱动路由** | 编排器通过 `skillId` 指定 Skill，子代理按 `toolNames` 白名单过滤工具 |
| **动态 MCP Skill** | 每个 MCP 服务器自动生成独立 Skill，编排器可按服务器粒度路由 |
| **上下文富化** | 编排器自动注入时间/位置到子代理 prompt，解决跨 Skill 信息依赖 |
| **分层设计** | 编排层做全局规划，执行层做工具调用，职责严格分离 |
| **Markdown 优先** | 比 JSON 容错性更强，支持代码围栏剥离和多行值 |
| **动态终止** | 复合行为评估（权重可配置，默认 LLM×0.4 + 进展×0.35 + 多样性×0.25，窗口=5）+ 原地踏步检测 |
| **上下文压缩** | 双压缩体系：TAO 循环内三级分层压缩（ContextCompressor，含字符预算触发）+ 子代理续接工具调用压缩（无 thought，含失败模式检测） |
| **会话隔离熔断** | 按 `sessionId:toolName` 隔离熔断状态，不同会话互不干扰 |
| **读写分离互斥** | 设备写操作串行化，读操作允许并发 |
| **UI 标签动态化** | 灵动岛从 Skill 元数据动态获取名称，无需硬编码映射 |
