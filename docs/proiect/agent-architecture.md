# Agent 架构文档

## 一、系统概览

本系统采用 **编排器-子代理 (Orchestrator-SubAgent)** 的分层 ReAct 架构。编排器负责全局规划与任务分配，子代理负责具体工具调用与执行。

```
用户请求
    ↓
OrchestratorAgent（主编排器）
    ├─→ SpawnAgent    → SubAgent 执行工具调用
    ├─→ SpawnParallel → 多个 SubAgent 并行执行
    └─→ Finish        → 返回最终答案
```

---

## 二、目录结构

```
core/agent/
├── BaseAgent.kt                 # Agent 抽象基类
├── model/                       # 数据模型
│   ├── AgentModels.kt           # 核心数据结构（Input/Output/Action/Step）
│   ├── AgentConfig.kt           # 全局配置
│   ├── AgentCallback.kt         # 回调接口
│   ├── ToolScope.kt             # 工具作用域枚举（LOCAL/MCP/ALL）
│   ├── SubAgentTask.kt          # 子代理任务定义
│   └── SubAgentResult.kt        # 子代理执行结果
├── orchestrator/                # 编排器系统
│   ├── OrchestratorAgent.kt     # 主编排器（TAO 循环）
│   ├── OrchestratorPlanner.kt   # 编排规划器
│   ├── OrchestratorPromptBuilder.kt  # 编排提示词构建
│   └── OrchestratorOutputParser.kt   # 编排输出解析
├── sub/                         # 子代理系统
│   ├── SubAgent.kt              # 子代理核心（ReAct 循环）
│   ├── SubAgentSpawner.kt       # 子代理生成器
│   ├── SubAgentPlanner.kt       # 子代理规划器
│   ├── SubAgentPromptBuilder.kt # 子代理提示词构建
│   └── SubAgentOutputParser.kt  # 子代理输出解析
├── parser/                      # 解析工具
│   └── MarkdownActionParser.kt  # Markdown 格式解析器
├── tool/                        # 工具执行
│   ├── ToolRegistry.kt          # 工具注册表
│   ├── ToolExecutor.kt          # 工具执行器
│   └── ToolExecuteResult.kt     # 工具执行结果
├── react/                       # ReAct 公共组件
│   ├── ReActLLMCaller.kt        # LLM 调用器
│   ├── ReActReviewer.kt         # 执行审查器
│   └── ReActSummarizer.kt       # 结果润色器
└── skill/                       # Skill 系统
    ├── Skill.kt                 # Skill 接口
    ├── SkillMetadata.kt         # Skill 元数据 + SkillEntry
    ├── SkillRegistry.kt         # Skill 注册表
    └── AgentSkillLoader.kt      # Skill 加载器
```

---

## 三、核心流程

### 3.1 完整请求处理流程

```
用户请求 (AgentInput)
    ↓
OrchestratorAgent.run()
    ↓
┌─────────── TAO 循环（最多 25 步）───────────┐
│                                               │
│  ① OrchestratorPlanner.plan()                │
│     ├─ 构建系统提示词（能力域摘要）            │
│     ├─ 构建用户提示词（对话历史 + 执行记录）    │
│     ├─ 调用 LLM                              │
│     └─ 解析输出 → PlanResult(thought, action) │
│                                               │
│  ② 根据 action 类型执行：                     │
│     ├─ Finish → 润色答案 → 返回 AgentOutput   │
│     ├─ SpawnAgent → 创建子代理执行             │
│     └─ SpawnParallel → 并行创建多个子代理      │
│                                               │
│  ③ 将子代理结果作为 observation 累积到记录      │
│                                               │
└─────────── 继续循环或返回结果 ─────────────────┘
```

### 3.2 子代理执行流程

```
SubAgent.run()
    ↓
┌─────────── ReAct 循环（最多 10 步）───────────┐
│                                                │
│  ① SubAgentPlanner.plan()                     │
│     ├─ 构建系统提示词（任务 + Skill + 工具列表）│
│     ├─ 构建用户提示词（执行记录）               │
│     ├─ 调用 LLM                               │
│     └─ 解析输出 → PlanResult                   │
│                                                │
│  ② 执行动作：                                  │
│     ├─ ToolCall → ToolExecutor.execute()       │
│     │   ├─ 路由到 Local 或 MCP                 │
│     │   └─ 互斥锁控制设备独占操作              │
│     └─ Finish → 返回 SubAgentResult            │
│                                                │
│  ③ 审查执行结果 → Continue / Retry / Replan    │
│                                                │
└────────────────────────────────────────────────┘
```

---

## 四、核心数据模型

### 4.1 AgentAction（动作类型）

| 类型 | 说明 | 使用场景 |
|------|------|----------|
| `SpawnAgent` | 派生单个子代理 | 单一任务执行 |
| `SpawnParallel` | 派生多个并行子代理 | 多任务并发（如查多城市天气） |
| `ToolCall` | 调用工具 | 子代理内部的具体工具执行 |
| `Finish` | 完成任务 | 返回最终答案 |

### 4.2 ToolScope（工具作用域）

| 作用域 | 说明 |
|--------|------|
| `LOCAL` | 本地设备工具（截屏、点击、滑动、输入等） |
| `MCP` | 外部 MCP 服务工具（天气、搜索等） |
| `ALL` | 同时使用两者 |

### 4.3 AgentConfig（关键配置）

| 配置项 | 默认值 | 说明 |
|--------|--------|------|
| `globalMaxSteps` | 25 | 编排器最大循环步数 |
| `subAgentMaxSteps` | 10 | 子代理最大循环步数 |
| `subAgentTimeoutMs` | 180s | 子代理执行超时 |
| `thoughtTimeoutMs` | 15s | 单步思考超时 |

---

## 五、通信协议

### 5.1 Markdown 格式（主协议）

**编排器输出格式：**
```markdown
## Thought
分析用户需求，决定下一步行动...

## Action
type: spawn_agent
prompt: 打开QQ音乐搜索并播放歌曲
tool_scope: local
max_steps: 10
```

**子代理输出格式：**
```markdown
## Thought
需要先获取当前屏幕状态...

## Action
type: tool_call
tool: getUITree
args: {}
```

**完成格式：**
```markdown
## Thought
任务已完成。

## Action
type: finish
answer: 已成功播放歌曲。
```

### 5.2 JSON 格式（回退兼容）

当 LLM 输出不符合 Markdown 格式时，解析器会尝试 JSON 解析作为回退。

### 5.3 解析优先级

```
Markdown 格式 → JSON 格式 → 自然文本 Fallback
```

---

## 六、Skill 系统

### 6.1 Skill 定义

Skill 是存放在 `assets/skills/` 下的 Markdown 文件，使用 YAML Frontmatter 定义元数据：

```yaml
---
id: device_control_agent
name: 设备操控指南
toolScopes: [LOCAL, ALL]
triggerKeywords: [屏幕, 点击, 搜索, 滑动]
priority: 10
appendable: true
---
# 正文内容（工作指南）...
```

### 6.2 Skill 类型

| 类型 | appendable | 加载方式 |
|------|-----------|----------|
| 基础型 | `false` | 匹配 toolScope 时始终加载 |
| 追加型 | `true` | 匹配 toolScope + 任务关键词时加载 |

### 6.3 当前 Skill 文件

| 文件 | 作用 |
|------|------|
| `orchestrator_agent.md` | 编排策略指导 |
| `local_agent.md` | 本地工具使用指南 |
| `react_agent.md` | ReAct 推理指南 |
| `mcp_agent.md` | MCP 工具使用指南 |
| `device_control_agent.md` | 设备操控指南（高优先级） |

---

## 七、工具执行

### 7.1 工具路由

```
ToolExecutor.execute(toolName, args)
    ├─ 本地工具 → LocalToolCenter.callByMethodNameSuspend()
    └─ MCP 工具 → MCPManager 调用
```

### 7.2 并发控制

设备独占工具使用 `deviceMutex` 互斥锁串行化：
- `captureScreen`
- `tap`
- `swipe`
- `inputText`
- `keyEvent`
- `getUITree`

### 7.3 超时策略

| 工具 | 超时 |
|------|------|
| `analyzeScreenshot` | 120s |
| 其他工具 | 30s |

---

## 八、容错机制

### 8.1 工具执行失败

```
失败 → ReActReviewer 审查
    ├─ Retry（同一工具最多重试 1 次）
    ├─ Replan（换策略重新规划）
    └─ Continue（忽略继续）
```

### 8.2 审查规则

| 规则 | 触发条件 | 决策 |
|------|----------|------|
| 错误结果 | 工具返回错误 | Retry → Replan |
| 空结果 | 结果为空或过短 | Replan |
| 需要授权 | 工具需要额外权限 | Replan |
| 超时 | 工具执行超时 | Replan |

### 8.3 其他容错

- LLM 调用超时 → 使用默认答案
- 输出解析失败 → Fallback 到自然文本
- 子代理超时 → 返回错误结果

---

## 九、回调与 UI 集成

### 9.1 AgentCallback 生命周期

```
onThought()           → UI 显示思考过程
onActionStart()       → UI 显示动作开始
onSubAgentStart()     → 子代理任务开始
onSubAgentToolCall()  → 子代理工具调用（灵动岛动画）
onSubAgentResult()    → 子代理完成
onObservation()       → UI 显示观察结果
onFinish()            → UI 显示最终结果
```

### 9.2 灵动岛集成

编排器通过 `toolExecutionCallback` 实时通知灵动岛展示工具执行动画。

---

## 十、交互场景示例

### 场景 1：简单闲聊

```
用户: "你好"
  → Orchestrator: Finish("你好！")
  → Summarizer: 润色风格
  → 返回
```

### 场景 2：设备操作

```
用户: "打开QQ音乐搜索《雪落下的声音》并播放"
  → Orchestrator: SpawnAgent(scope=LOCAL, maxSteps=15)
  → SubAgent:
     Step 1: launchApp({package: "com.tencent.qqmusic"})
     Step 2: getUITree() → 找到搜索框
     Step 3: tap({x: 540, y: 88})
     Step 4: inputText({text: "雪落下的声音"})
     Step 5: keyEvent({key: 66})
     Step 6: getUITree() → 找到播放按钮
     Step 7: tap({x: x, y: y})
     Step 8: Finish("已播放")
  → Orchestrator: Finish(汇总结果)
```

### 场景 3：并行查询

```
用户: "北京、上海、杭州的天气"
  → Orchestrator: SpawnParallel([
       Agent1: 查北京天气 (scope=MCP),
       Agent2: 查上海天气 (scope=MCP),
       Agent3: 查杭州天气 (scope=MCP)
     ])
  → 三个 SubAgent 并发执行
  → Orchestrator: Finish(聚合结果)
```

---

## 十一、关键设计原则

| 原则 | 实现 |
|------|------|
| **分层设计** | 编排层做全局规划，执行层做工具调用，职责分离 |
| **能力域摘要** | 编排器只看能力域描述，不看具体工具参数，减少 Token 消耗 |
| **Markdown 优先** | 比 JSON 容错性更强，对 LLM 更自然 |
| **数据驱动 Skill** | 通过 YAML 元数据和关键词匹配动态加载指导文档 |
| **设备互斥** | 独占型设备工具通过 Mutex 防止并发冲突 |
| **超时保护** | 每个子代理和工具调用都有独立超时 |
| **角色润色** | 最终答案通过 Summarizer 注入角色风格 |
