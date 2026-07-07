# Agent 子系统架构文档

> 本文档描述 `com.example.chat.core.agent` 包的完整架构、模块职责、数据流与关键设计决策。
>
> 最后更新：2026-06-26 | 文件数：87 | 代码量：~45K 行
>
> ## 近期变更（2026-06-26）
>
> 1. **工具历史 TTL 重新设计（v3→v5）**：
>    - `ToolRetentionClassifier` 取消短/中/长分级，统一为 `TTL_DEFAULT_MS = 30min`（对齐 Claude Code 工具结果缓存）
>    - **所有工具都参与过期**（含 IRREVERSIBLE 与错误记录），过期后**整条删除** `assistant(tool_calls)` + `tool` 消息，**不留占位文本**
>    - 跨重启：从 `JsonlEventStorage.EVENT_TOOL_RESULT` 事件重建 `state.toolCallHistory`，让 TTL 驱逐跨重启生效
> 2. **finish 工具去重**：`assistant(tool_calls=[finish])` 不再持久化到 JSONL、`tool(content="ok")` 不再写入 messages；`cleanupFinishArtifacts` 在循环终止 + 启动兜底清理
> 3. **移除 conversationFocus**：`EphemeralContext.conversationFocus` 与 `ConversationFocus` 数据类已彻底删除（"上一轮你说了"类术语污染 user message 语义、干扰记忆检索）
> 4. **ToolHistoryActivity UI 升级**：单条删除 + 批量删除（多选 Toolbar 复用模式）+ 5 秒 SnackBar 撤销
> 5. **弹窗统一**：清空确认改用 `ModernDialogHelper.showConfirmDialog` 底部弹窗

---

## 目录

1. [系统概述](#1-系统概述)
2. [核心架构：Hermes 风格 ReAct 循环](#2-核心架构hermes-风格-react-循环)
3. [模块分层详解](#3-模块分层详解)
   - [3.1 ReAct 引擎层（react/）](#31-react-引擎层-react)
   - [3.2 提示词工程层（prompt/）](#32-提示词工程层-prompt)
   - [3.3 工具系统层（tool/）](#33-工具系统层-tool)
   - [3.4 技能系统层（skill/）](#34-技能系统层-skill)
   - [3.5 上下文管理层（context/）](#35-上下文管理层-context)
   - [3.6 基础设施层（infra/）](#36-基础设施层-infra)
   - [3.7 可观测性层（infra/trace/）](#37-可观测性层-infratrace)
   - [3.8 解析器层（parser/）](#38-解析器层-parser)
   - [3.9 配置层（config/）](#39-配置层-config)
   - [3.10 数据模型层（model/）](#310-数据模型层-model)
   - [3.11 人工协助层（humanassist/）](#311-人工协助层-humanassist)
   - [3.12 子代理层（subagent/）](#312-子代理层-subagent)
   - [3.13 工件管理层（tool/artifact/）](#313-工件管理层-toolartifact)
4. [关键数据流](#4-关键数据流)
   - [4.1 主循环数据流](#41-主循环数据流)
   - [4.2 工具执行数据流](#42-工具执行数据流)
   - [4.3 上下文压缩数据流](#43-上下文压缩数据流)
   - [4.4 Skill 加载数据流](#44-skill-加载数据流)
5. [关键设计决策](#5-关键设计决策)
6. [配置参考](#6-配置参考)
7. [跨重启持久化](#7-跨重启持久化)
8. [风险与注意事项](#8-风险与注意事项)

---

## 1. 系统概述

Agent 子系统是 Chat 应用的**智能对话引擎核心**，实现了基于 **Hermes 风格 ReAct（Reasoning + Acting）循环** 的 LLM Agent 架构。

### 核心职责

- 接收用户输入，组装完整上下文（角色、记忆、情感、技能、环境）
- 驱动 LLM 进行思考-行动循环，直到任务完成或终止
- 调度和执行工具调用（本地工具、MCP 工具、内建工具）
- 管理上下文窗口：Token 预算控制、摘要压缩、历史注入
- 支持动态技能加载（通过 `load_skill` 按需加载能力定义）
- 支持并行任务委派（通过 `delegate_tasks` 拓扑调度）
- 跨重启状态恢复（通过 JSONL 事件存储持久化）

### 设计哲学

| 原则 | 说明 |
|------|------|
| **单层 ReAct** | 没有 plan-then-execute 两阶段，每轮 LLM 自主决策下一步 |
| **最小修改** | 每个模块单一职责，手术式修改 |
| **缓存优先** | System prompt 静态层按 fingerprint + TTL 缓存，避免重复组装 |
| **优雅降级** | 模板渲染失败 → 硬编码 fallback，LLM 无响应 → 友好提示 |
| **防御性编程** | 所有 IO 操作捕获异常、路径遍历防护、边界检查 |

---

## 2. 核心架构：Hermes 风格 ReAct 循环

整体架构遵循 **Hermes 风格** 的单层 ReAct 模式，区别于 plan-then-execute 架构。

### 架构对比

| 维度 | Hermes 风格（本项目） | Plan-then-execute 风格 |
|------|----------------------|----------------------|
| 循环结构 | 单层 ReAct | 计划层 + 执行层 |
| 决策方式 | 每轮 LLM 自主决策 | 先提交计划再逐条执行 |
| 子任务 | `delegate_tasks` 工具显式委派 | 子代理 Orchestrator 管理 |
| 截断重试 | 单工具截断 → LLM 自动重试 | `submit_execution_plan` 截断 → 重试 |
| 复杂度 | 低（无额外分层） | 高（多层编排） |

### 10 层提示词结构

Hermes 风格的核心是 **10 层提示词组装**，分为**静态层**和**动态层**：

```
┌──────────────────────────────────────────────┐
│  Layer 1: 角色身份（你是谁）                   │  ← 静态
│  Layer 2: 背景故事（角色的经历）               │  ← 静态
│  Layer 3: 性格/价值观/兴趣/说话风格            │  ← 静态
├──────────────────────────────────────────────┤
│  Layer 4: 当前心情快照（冻结状态）              │  ← 动态
│  Layer 5: 关系画像 + 用户偏好                   │  ← 动态
│  Layer 6: 长期记忆全文                          │  ← 动态
├──────────────────────────────────────────────┤
│  Layer 7: Skill 索引（<available_skills>）     │  ← 静态
│  Layer 8: 工具感知行为指导（工作方式）           │  ← 静态
│  Layer 9: 当前环境（时间/位置/设备状态）         │  ← 静态
│  Layer 10: 工具白名单（LLM API tools 参数）     │  ← 每轮重建
└──────────────────────────────────────────────┘
```

**分离策略**：静态层（1,5,6,7）由 SystemPromptAssembler 组装并通过 fingerprint 缓存；动态层（2,3,4）每轮重建。即时信号（user emotion / crisis）走 EphemeralLayerInjector 注入到 user message。

---

## 3. 模块分层详解

### 3.1 ReAct 引擎层（react/）

**文件数：8 | 代码量：~87K 字节**

ReAct 引擎层是 Agent 的核心，包含 8 个类，分别承担 ReAct 循环的各个子职责。

#### ReactRunner（~29KB）— 主循环引擎

**核心入口**，协调整个 ReAct 循环。

- **`run()`**：单轮对话主入口，接收 `AgentInput`、`AgentConfig`、`ContextSnapshot`，返回 `AgentOutput`
- 主循环流程：
  1. 从 JSONL 恢复上次压缩摘要和消息历史（跨重启）
  2. 获取可见 Skills，构建工具白名单
  3. 组装 System Prompt（静态前缀缓存 + 动态后缀）
  4. Ephemeral 层注入到 user message
  5. 注入多轮对话历史（Token 预算优先）
  6. 进入 ReAct 循环（最多 `maxSteps` 轮）：
     - 上下文窗口保护（超预算触发压缩）
     - LLM 调用（`llmCaller.callWithMessages()`）
     - LLM 返回文本 → 当作 finish，直接返回
     - LLM 返回工具调用 → 分派并行执行
     - 每个工具结果：富化 → 净化 → 记录 → 拦截器 → UI 回调 → 失败检测
     - 内建工具（finish/ask_user/delegate_tasks/load_skill）走 BuiltinToolHandler
     - 终止检测（confidence / stalled / maxSteps）
  7. 达到最大迭代 → 返回 fallback 回复

**关键设计**：
- System prompt 缓存 LRU(100)，TTL 30 分钟，accessOrder 淘汰最旧 session
- 所有 APIMessage 持久化到 JSONL（`jsonlEventStorage`），支持跨重启恢复
- JSONL 消息恢复时跳过 system prompt（由 `getOrAssembleSystemPrompt` 重新构建）

#### ReactLoopState — 循环状态

ReAct 循环的**可变运行时状态**：

| 字段 | 说明 |
|------|------|
| `messages` | 当前对话消息列表（同一会话最多 ~200 条） |
| `toolCallHistory` | 工具调用历史记录列表 |
| `currentSkillId` / `activeSkillTools` | 当前激活的 Skill 状态 |
| `skillScripts` | Skill 自定义脚本映射 |
| `totalTokensUsed` / `maxPromptTokens` | Token 统计 |
| `iterationCount` / `consecutiveFailureCount` | 循环控制 |
| `replanCount` / `stalledReflectCount` | 重试计数 |
| `lastContextSummary` | 上次压缩摘要（跨重启保留） |
| `stateSignatures` | 状态签名列表（用于失败检测） |

FIFO Skill 激活：`activateSkill()` 维护活跃 Skill ID 栈。

#### ReactContextManager（~16KB）— 上下文管理器

负责上下文窗口保护和消息重建：

- **`maybeCompress()`**：检查当前消息 Token 是否超预算 → 触发 4 阶段压缩
- **`evictExpiredToolRecords()`**（v3→v5）：主循环每轮调用，从 `state.toolCallHistory` 中找出过期 record，整条删除 `state.messages` 中对应的 `assistant(tool_calls)` 消息与 `tool` 消息（不留占位文本）。所有工具（含 IRREVERSIBLE / 错误）都参与过期，无 `recomputable` 豁免
- **`buildHistoryMessages()`**：从滑动窗口构建最近对话历史。Token 预算优先（15% 上下文窗口），严格 user/assistant 交替，排除 tool 消息、撤回消息、空消息
- **`sanitizeToolPairs()`**：清理 dangling tool_call/tool_result。缺失 tool 响应 → 注入占位文案（明确告知 LLM 原 observation 被移除）；孤立 tool 消息 → 丢弃

#### BuiltinToolHandler（~10KB）— 内建工具处理器

处理 4 个内建 meta 工具的拦截：

| 工具 | 功能 | 处理方式 |
|------|------|----------|
| `finish` | 结束循环，返回最终回答 | 设置 `finishedAnswer`，循环终止（**不**追加 `tool(content="ok")` 消息，避免与短期记忆 finalAnswer 重复） |
| `ask_user` | 请求用户澄清 | 委托 HumanAssistManager 处理 |
| `delegate_tasks` | 并行子任务 | 委托 DelegateTaskExecutor 拓扑调度 |
| `load_skill` | 加载技能指令 | 构建 injection message，**延迟注入** |

**P0 关键设计**：
- Skill body 注入必须延迟到**所有当前轮 tool result 之后**（不插入到 assistant(tool_calls) 和 tool(toolCallId) 之间），由 `pendingSkillInjections` 列表收集后在工具循环外统一追加
- **finish 去重**：finalAnswer 已经由 `BotResponseProcessor` 写入短期记忆；`ReactRunner` 在循环终止时统一调用 `cleanupFinishArtifacts(state)` 移除 finish 对应的 `assistant(tool_calls)` 消息、tool 消息与 `toolCallHistory` record

#### LoopGuardrail（~6KB）— 循环护栏

- 失败检测：工具循环 / UI 不变 → 注入 stalled reflection 消息
- 终止消息构建：根据 `TerminateReason` 生成中文学段
- 内建工具参数解析：finish/ask_user/load_skill 的 args JSON

#### DelegateTaskExecutor（~7.5KB）— 子任务执行器

- 解析 `delegate_tasks` 参数（JSON 任务数组：id/prompt/skill_id/depends_on）
- 为每个子任务创建过滤后的 ContextSnapshot（清空父 ephemeral 层）
- 创建 SubAgent 并执行
- 使用 **Kahn 拓扑排序** 实现并行调度

#### ToolDefinitionBuilder（~2.8KB）— 工具定义构建

三层工具定义构建：
1. **基础层**：始终注入的工具（ToolRegistry 定义）
2. **Skill 层**：当前激活 Skill 的工具
3. **内建层**：finish/ask_user/delegate_tasks/load_skill

特殊处理：`executeScript` 动态增强 enum 约束（skillId + script names）。

#### ObservationSanitizer（~4.5KB）— 观察净化

按工具类型进行 Observation 后处理：

- **结构化结果**：信任 `<output>` 标签，不截断
- **长文本结果**：head + tail 保留，中间 `<observation truncated />` 标记
- **错误结果**：移除 Android 私有数据路径（`/data/user/...`），堆栈截断至 5 帧

#### ContextSnapshot（~7KB）— 上下文快照

完整上下文快照，驱动 Hermes 10 层 prompt assembly：

- **稳定层**：role, personalityConfig, dynamicProfile, botEmotion, memory, location
- **瞬时层**：userEmotion, crisis, KG, taskRelevantMemories
- SHA-256 fingerprint（ThreadLocal 缓存 MessageDigest 实例）
- 多模态附件（imageFilePaths, attachedFilePaths, quotedImageBase64）

> ✅ 历史对话由 `ReactContextManager.buildHistoryMessages` 从 `slidingWindowMemory` 加载并以 user/assistant 消息注入到 `state.messages`，LLM 能自然理解上下文。早期版本的"对话焦点"（上一轮 bot 说了 xxx）已移除，避免污染 user message 语义与干扰记忆检索。

---

### 3.2 提示词工程层（prompt/）

**文件数：3 | 代码量：~28K 字节**

#### SystemPromptAssembler（~14KB）— 系统提示词组装器

Hermes 10 层提示词组装的核心，实现**静态/动态分离**策略：

**`assembleStaticPrefix()`** — 组装静态前缀（Layer 1-3, 7-9）：
- Layer 1-3：PersonaProseRenderer 渲染的角色散文
- Layer 7：Skill 索引（`<available_skills>`，仅 name + description）
- Layer 8：工具感知行为指导（PromptRuntime 模板 `agent_work_method`，可热更新）
- Layer 9：当前环境（PromptRuntime 模板 `agent_current_environment`）

**`assembleDynamicSuffix()`** — 组装动态后缀（Layer 4-6）：
- Layer 4：BehaviorExecutionEngine 构建的心情快照（冻结点）
- Layer 5：关系画像 + 用户偏好（PersonalityProfile.currentRelationship）
- Layer 6：长期记忆全文（`agentMemoryContent`）

**`staticFingerprint()`** — 计算缓存指纹：
- 基于 role.id + personalityConfig + skills id 列表
- SHA-256 取前 8 字节转 hex（16 字符）
- fingerprint 不匹配 / TTL 超时 → 重建缓存

**模板渲染**：
- 优先用 PromptRuntime 模板引擎渲染
- 模板缺失/渲染失败 → 降级到硬编码 fallback（`FALLBACK_WORK_METHOD`）
- 环境层注入动态变量：currentTime, currentWeekday, hasLocation, locationAddress, a11yEnabled

#### PersonaProseRenderer（~8.5KB）— 角色散文渲染器

将角色身份 + 性格转化为自然语言段落：

- **你是谁**：角色身份声明
- **背景故事**：角色经历（可选）
- **性格/价值观/兴趣/怪癖**：角色个性
- **说话风格**：语言风格指导（语气、句式偏好、经典口头禅）
- **情感边界**：情感感知边界控制

32 条目 LRU 缓存（LinkedHashMap），key = role.id + personalityConfig 摘要。

#### EphemeralLayerInjector（~5.7KB）— 瞬时层注入器

将每轮变化的**瞬时信号**注入到 user message 内容前：

注入顺序：
1. 任务相关记忆（task-relevant memories）
2. 用户情感（intense 级别）
3. 情感趋势异常
4. KG 增强上下文（Knowledge Graph）
5. 多模态附件（图片路径、引用图片等）
6. 原始用户消息

> ✅ 已移除"对话焦点"注入（"上一轮你说了 xxx"、"对方回你 xxx"）。这类二阶术语污染 user message 语义边界，可能被短期/长期记忆系统误读为用户输入。历史对话由 `ReactContextManager.buildHistoryMessages` 正确注入。

同时提取系统级约束：`extractSystemConstraints()` → 危机模式 / 保护模式等，以独立 system 消息注入（Phase 2.3 设计，不混入 user message）。

---

### 3.3 工具系统层（tool/）

**文件数：16 + 8（artifact）+ 2（builtin）+ 1（dsl）= 27 | 代码量：~84K 字节**

工具系统是 Agent 最庞大的子系统，涵盖工具定义、调度、执行、风险控制、反射、熔断等多个方面。

#### ToolRegistry（~4.6KB）— 工具注册中心

中央工具定义注册表，双层架构：

- **Tier-1 始终注入**：`executeScript`、`createFile`、`readFile`（本地运行时基础工具）
- **Tier-2 Skill 专属**：按技能名称筛选
- **MCP 注入**：默认为空白名单（向后兼容，注入所有 MCP 工具）

提供 `getLocalStatusContext()` 获取无障碍服务的 UI 树状态描述。

#### ToolDispatcher（~3.8KB）— 工具分派器

统一分派入口：
1. 检查 `BlockedToolsContext`（子代理限制调用）
2. 内建工具 → 路由到 `BuiltinIntercepted`
3. 其他工具 → 路由到 `ToolExecutor.execute()`

返回 `DispatchResult` 密封类：`BuiltinIntercepted` / `ToolResult`。

#### ToolExecutor（~13KB）— 核心执行器

工具执行的**实际执行者**：

**路由规则**：
- **LOCAL 工具**：通过 `LocalToolCenter` 调用（write 操作需持有 `deviceMutex`，带超时保护）
- **MCP 工具**：通过 `MCPManager` 调用（带超时保护）

**执行前检查**（三层保护）：
1. 熔断器检查（`ToolCircuitBreaker.canCallCategorized()`）
2. 风险评估（`ToolRiskAssessor`，仅 write 操作）
3. 反射记录（`ToolReflector.recordAttempt()` 失败时）

**执行后处理**：
- emoji 去除（从结果中剥离）
- write 操作后执行设备操作延迟（避免过快连续操作）
- 统一异常捕获（所有异常 → 错误 ExecuteResult）

#### ToolParallelExecutor（~5.5KB）— 并行执行器

支持工具调用的**并发执行**：

分组策略（委托 `ToolConcurrencyPolicy`）：
- **内建工具**：始终串行
- **Termux 工具**：始终串行（Termux 回调限制）
- **Write 工具**（tap/swipe/inputText/createFile/writeFile 等）：按资源路径分组，同路径串行
- **Read 工具**：可以并发

并发执行通过 `supervisorScope + async`，信号量限制最大并发数。结果按原始顺序返回。

#### ToolConcurrencyPolicy（~5.7KB）— 并发策略

实现精细的并发策略分类，返回 `ToolGroup`（Serial / Concurrent）。

#### ToolCircuitBreaker（~2.4KB）— 熔断器

三层熔断机制（新 API）：
- Layer 1：参数指纹级别（重复相同参数）
- Layer 2：错误类别级别（相同类别持续失败）
- Layer 3：工具名称级别

旧 API 仅为工具名称级别。`recordFailureCategorized()` 返回 `TripInfo` 指示触发层。

#### ToolReflector（~8KB）— 工具反射（Reflexion 模式）

维护会话级 + 工具级调用历史，在失败时生成反射消息：

- **`recordAttempt()`**：存储 `CallTrace`（argsHash, argsSummary, category, errorSnippet）
- **`buildReflection()`**：生成 `<reflection>` XML，包含触发层信息、参数历史、改进建议
- **三层反射**：SAME_ARGS → SAME_ERROR → TOOL_LEVEL
- **`recordSuccess()`**：成功时清空该工具的历史记录

#### ToolRiskAssessor（~7.9KB）— 风险评估

**仅适用于设备 write 操作**（tap/swipe/inputText 等），上下文感知的风险评估：

检查维度：
1. **敏感应用检测**：银行/支付类应用包名 → CRITICAL
2. **页面文本关键字**：支付确认 → CRITICAL，金融关键字 → HIGH
3. **输入内容检测**：金融页面的数字输入 → HIGH
4. **Unicode 绕过防护**：零宽字符、全宽度、软连字符归一化
5. **无障碍服务状态**：未启用 → HIGH（无法验证页面上下文）

返回 `RiskLevel`（LOW / HIGH / CRITICAL）。

#### ToolErrorClassifier（~5.9KB）— 错误分类

多信号错误分类：

| 信号源 | 说明 |
|--------|------|
| `AgentError` 预分类 | 工具调用时已标记的错误类别 |
| 异常类型 | 异常类名 + 消息启发式 |
| `isError` 标志 | 结果内置的错误标志 |
| `isEmpty` 标志 | 空结果 |
| 文本前缀启发式 | 中文/英文错误前缀、timeout/permission/not-found 关键字 |

返回 `ToolErrorCategory`（TRANSIENT / PERMISSION / SCHEMA / NOT_FOUND / TIMEOUT / EMPTY / BUSINESS / UNKNOWN）。

#### TurnBudgetGuard（~5.3KB）— 轮次预算卫士

Hermes `enforce_turn_budget` 实现：

- 并行执行后检查所有结果的文本总长度
- 阈值：`contextWindow * turnBudgetRatio`
- 超限时：强制将最大的原始结果重新富化（protocolize），协议化为 `<output>` 标签格式
- 排除已 protocolized / 多模态 / 错误结果

#### ToolArgsFingerprint（~3.4KB）— 参数指纹

用于工具调用去重检测：

- SHA-1 指纹，忽略 timestamp/requestId/nonce/traceId 等随机键
- `summarize()`：生成人类可读的参数摘要

#### 其他工具组件

| 类 | 职责 |
|----|------|
| `ToolExecuteResult` | 工具执行结果（text、structured、extra 三通道） |
| `ToolStructuredResult` | 三通道返回接口 |
| `ToolSessionContext` | CoroutineContext 中的 sessionId 传递 |
| `DelegateTasksScheduler` | Kahn 算法拓扑排序调度器 |
| `BlockedToolsContext` | 子代理阻塞工具传播 |

#### 内建工具（tool/builtin/）

| 组件 | 说明 |
|------|------|
| `BuiltinToolDefinitions` | 4 个内建工具的 `ToolDefinition` 定义（finish/ask_user/delegate_tasks/load_skill） |
| `BuiltinToolNames` | 工具名称常量（FINISH / ASK_USER / DELEGATE_TASKS / LOAD_SKILL） |

#### 工具 DSL（tool/dsl/）

| 组件 | 说明 |
|------|------|
| `ToolSchema` | 构建 `ToolDefinition` 的 Kotlin DSL，支持 string/number/boolean/array 参数定义 |

---

### 3.4 技能系统层（skill/）

**文件数：7 | 代码量：~46K 字节**

Skill 系统使 Agent 具备**动态扩展能力**：新能力可以运行时生成并通过 LLM 工具加载。

#### SkillDefinition（~2.5KB）— 技能定义模型

不可变 Skill 模型（Hermes 对齐）：

| 字段 | 说明 |
|------|------|
| `id` | 唯一标识符（`[a-z][a-z0-9_]{1,39}`） |
| `name` | 显示名称 |
| `description` | 能力描述（给 LLM 看） |
| `body` | 完整指令文本 |
| `tools` | 该技能专属的工具名称列表 |
| `scripts` | 自定义脚本（name → body 映射） |
| `references` | 参考文档 |
| `domain` / `priority` | 领域分类和优先级排序 |
| `version` / `requirements` | 版本和依赖 |
| `isDynamic` | 是否运行时生成 |

工厂方法：`scanToolsFromBody()`（正则提取工具名），`fromSkillEntry()`。

#### AgentSkillLoader（~17KB）— 技能加载器

从 `assets/skills/` 目录加载所有技能（每个技能一个子目录 + `SKILL.md`）：

- 并发安全懒加载（double-check locking）
- 禁用技能过滤（`disabledSkillIds`）
- 动态技能注册（运行时生成的技能）
- 脚本提取到 `filesDir`（写入文件系统）
- 共享库同步（`assets/skills/lib/` → `filesDir`）

提供 `loadSkillResource()` 和 `listSkillResources()`，assets 优先、filesDir 回退。

#### SkillRegistry（~3.2KB）— 技能注册表

统一技能外观：

- `listActive()`：禁用过滤 → a11y/vision 互斥 → Scope 过滤 → 优先级排序
- `findById()`：按 ID 查找
- `mapToolsToSkills()`：工具名 → 技能的逆向映射

**互斥规则**：`device_control_a11y` 和 `device_control_vision` 互斥，不同时启用。

#### SkillInjector（~4.7KB）— 技能注入器

惰性 Skill body 注入：

- 格式：`<skill id="..." name="..."><instruction>...</instruction></skill>`
- 角色 = user（非 system，避免破坏 prompt cache）
- 长 body 截断：`<observation truncated />` 标记
- **P0 契约**：注入必须延迟到所有当前轮 tool result 之后

#### DynamicSkillStore（~14KB）— 动态技能存储

运行时生成技能的持久化和注册：

**创建流程**：
1. 验证 ID 格式（正则 `[a-z][a-z0-9_]{1,39}`）
2. 解析 frontmatter
3. 安装 pip 依赖（失败 = 不回写磁盘，原子性保证）
4. 写 SKILL.md + scripts 到 filesDir
5. 注册到 AgentSkillLoader

**其他功能**：更新（覆盖）、删除（拦截 assets 内置技能保护）、启动恢复（从 filesDir 重新注册）。

#### PipDependencyManager（~6.7KB）— Pip 依赖管理

动态技能的 Python 依赖安装：

- 幂等缓存（`filesDir/.pip_installed.json`）
- 注入防护：PEP 440 正则白名单 + shell 转义
- 委托 `TermuxTool` 执行 `pip install`
- 失败原子性：DynamicSkillStore 在 pip 失败时不会持久化

#### SkillScope（~1.5KB）— 技能可见范围

数据类：`ALL`（全部可见）或 `only(vararg)`（仅指定 ID）。

#### SkillMetadata / SkillEntry

- `SkillMetadata`：技能元数据（name, description, argumentHint, version, domain, priority, requirements, tools）
- `SkillEntry`：完整技能条目（metadata + content + skillDir + scripts + references + assets）

---

### 3.5 上下文管理层（context/）

**文件数：3 | 代码量：~15K 字节**

#### ToolCallRecord（~5.7KB）— 工具调用记录

不可变数据类，记录一次完整的工具调用：

| 字段组 | 字段 |
|--------|------|
| 标识 | sequence, toolCallId, toolName, toolArgs |
| 内容 | thought, observation |
| 状态 | success, durationMs, startedAt |
| 附属 | partialOutputs（stepN.output 引用）, artifact |
| 保留策略 | reversibility, recomputable, priority, expiresAtMs |

**过期语义**：
- `expiresAtMs = 0L` → 永不过期（保留为未来扩展）
- `expiresAtMs > 0` → 超过后可从上下文中清除（v5 整条删除 `assistant(tool_calls)` + `tool` 消息）

**枚举类型**：
- `ToolReversibility`：REVERSIBLE / IRREVERSIBLE（保留字段用于其他模块）
- `ToolRetentionPriority`：CRITICAL / HIGH / MEDIUM / LOW

#### ToolRetentionClassifier（~6.3KB）— 工具保留分类器

✅ **v5 重构：统一 TTL 策略**

`TTL_DEFAULT_MS = 30 * 60 * 1000L`（30 分钟），对齐 Claude Code 工具结果缓存策略。**所有工具**（含 IRREVERSIBLE / 错误）都参与 TTL 过期。

**分类规则**：
- 不可逆工具（writeFile 等）→ `recomputable = true` + `ttlMs = TTL_DEFAULT_MS`，priority=CRITICAL（压缩阶段豁免，但 TTL 仍生效）
- 其他（含只读 / 默认 / web / UI / 错误）→ `ttlMs = TTL_DEFAULT_MS`，priority=MEDIUM

**驱逐行为**（`ReactContextManager.evictExpiredToolRecords`）：
- 找出所有过期 record（`isExpired(nowMs)`，无 `recomputable` 限制）
- 从 `toolCallHistory` 移除
- 从 `state.messages` 中**整条删除**对应的 `tool` 消息 + 包含该 `toolCallId` 的 `assistant(tool_calls)` 消息
- **不留占位文本**，过期视为从未发生过

**v4 跨重启支持**：`JsonlEventStorage.loadToolCallResultsForReplay` 从 `EVENT_TOOL_RESULT` 事件重建 `state.toolCallHistory`（用 `event.ts` 作为 `startedAt`，调 `classify` 算 `expiresAtMs`），让 TTL 驱逐跨重启生效。

#### ContextBudgetCalculator（~2.6KB）— 预算计算器

纯函数预算计算：

- `thresholdTokens()`：可用窗口 × 阈值比例 - output 预留 - system prompt 预留
- `tailBudget()`：末尾保留 token（`thresholdTokens * targetRatio`）
- `summaryBudget()`：min(content × 0.2, min(window × 0.05, 12000))

---

### 3.6 基础设施层（infra/）

**文件数：6 | 代码量：~41K 字节**

#### ContextCompressor（~15KB）— 上下文压缩器

Hermes 4 阶段上下文压缩引擎：

1. **阶段 1：清理** — 清除过期 tool 结果，异常/只读/不可逆/CRITICAL 豁免。第一阶段做初次截断（从最旧开始，直到低于预算）
2. **阶段 2：边界确定** — 保护前 N 条 + 尾部按预算保留
3. **阶段 3：LLM 摘要** — `compressByLLM()` 调用 LLM 生成结构化中文摘要
4. **阶段 4：组装** — 阶段 1 截断结果 + 摘要 + 尾部保留

**压缩策略**：
- 首次压缩：head + compactionNotice + summary + tail
- 后续压缩：已有摘要的头 + 压缩通知 + 差异摘要 + tail
- 截断保护：previouslySummarized 记录 → 同工具不重复截断

**摘要模板**：中文结构化 JSON 格式（任务进展 / 已完成 / 进行中 / 等待中 / 失败 / 学习到的）。

#### ObservationEnricher（~9.9KB）— 观测富化器

将工具执行结果**富化**为协议格式：

- 长输出写入 `filesDir/scripts-output/` 文件
- 包装为 `<output status="ok" truncate="N" summary="...">...</output>` 标签
- 两个前缀：`script_`（技能脚本）和 `tool_`（其他工具）
- 多模态图片绕过（直接保留路径）
- 失败降级：返回原始结果

#### ObservationParser（~3.3KB）— 观测解析器

解析 `<output>` 协议标签：

- 严格 `matchEntire` 正则（只有全标签匹配才触发结构化解析）
- 返回 `ParsedObservation`（结构化或自由文本）

#### ObservationUtils（~6KB）— 观测工具函数

- `isErrorObservation()`：结构化 status=error 或启发式错误前缀
- `isStructuredObservation()`：是否包含协议标签
- `hasFailureSignal()`：是否包含失败信号
- `stripInternalLabels()`：移除 `<tool_call>` 包装、内部标签
- NFKC 归一化、零宽字符清除

#### ParsedObservation（~2.6KB）— 解析观测

解析后的工具观测结果，区分结构化/自由文本：

字段：isStructured, raw, renderedForLlm, status, truncate, totalBytes, summary, artifactPath, artifactFormat, structured Map, errorMessage。

#### AgentStopSignal（~3.4KB）— 停止信号

全局单例，硬件按钮（音量键）停止信号：

- 1.5s 冷却时间 + 500ms 去抖
- SharedFlow + replay=1
- 通过 `stop()` 触发、`reset()` 重置

---

### 3.7 可观测性层（infra/trace/）

**文件数：5 | 代码量：~13K 字节**

基于 Span 的追踪系统，用于监控 Agent 执行过程。

#### AgentTracer（~7KB）— 核心追踪器

创建/结束 Span、派发追踪事件、维护活跃 Span 缓存：

- `trace()`：suspend 函数，自动创建 Span 包装协程（CoroutineContext 传播）
- `startSpan()` / `endSpan()` / `endSpanById()`：手动控制

#### AgentTraceSpan（~1.7KB）— 追踪 Span

不可变数据类：traceId, spanId, parentSpanId, name, kind（INTERNAL / LLM_CALL / TOOL_CALL）, startTimeMs, endTimeMs, status（RUNNING / SUCCESS / ERROR）, attributes。

#### SpanContext（~1.2KB）— Span 上下文

CoroutineContext 元素，traceId + currentSpanId，子协程自动继承。

#### TraceEvent（~1.6KB）— 追踪事件

密封类：`SpanStarted` / `SpanEnded`，各自携带事件数据。

#### TraceEventBus（~1.2KB）— 事件总线

SharedFlow 事件总线，64 项缓冲容量，`tryEmit` 非阻塞发射（buffer 满时丢弃）。

---

### 3.8 解析器层（parser/）

**文件数：5 | 代码量：~34K 字节**

#### MarkdownActionParser（~8.8KB）— Markdown 动作解析

解析 LLM 的 Markdown 结构化输出（`## Thought` / `## Action` 格式）：

- `extractSections()`：按 `## ` 标题分割（负向前瞻排除 `###`）
- `parseKeyValues()`：提取 key:value 对（支持多行值）
- `parseSubSections()`：处理 `### Agent N` 子节和 YAML 列表
- 自动剥离代码围栏

#### JsonRepairer（~15KB）— JSON 修复器

统一 JSON 修复 + 宽松解析。解决 LLM 输出 JSON 时常出的格式问题：

修复策略：
1. 未转义的内部引号
2. 等号语法（`key=value` → `"key":"value"`）
3. 单引号替换
4. 未引用键名
5. 尾部逗号
6. 格式错误的数组（大括号深度跟踪）
7. 回退：平衡大括号提取

高层 API：`parseLenient()`、`parseLenientJsonObject()`、`parseToolArgs()`、`parseLenientJsonArray()`。

#### ArgsJsonParser（~3KB）— 参数解析器

安全的 JSON args 解析 + 自动修复。

#### FrontmatterParser（~5.3KB）— Frontmatter 解析

YAML frontmatter（`---` 分隔）解析：

- 顶层 key:value
- 嵌套块（2 空格缩进，展平为 parent.child）
- 列表 `[a, b, c]`
- 重复键检测（Log.w 警告）

#### ProtocolVersionDetector（~2KB）— 协议版本检测

检测 LLM 输出的协议版本 + 兼容性验证：

- V1 字段：type, prompt, tool, args, answer, skill_id, confidence
- V2 新增：protocol_version, id, depends_on, question, options, context
- V2-only 类型（ask_user）不能在 V1 输出中出现 → 不兼容

---

### 3.9 配置层（config/）

**文件数：1 | 代码量：~20K 字节**

#### AgentConfigLoader（~20KB）— 配置加载器

从 `assets/config/agent_config.json` 加载 Agent 行为配置：

**`effective-*` 方法**：合并用户偏好（PreferencesStorage）和配置文件默认值。

**配置数据结构**（内部 DTO 类）：

| 配置块 | 说明 |
|--------|------|
| `ReactConfig` | ReAct 循环参数（maxSteps、terminationPolicy、maxReplanCount） |
| `ToolConfig` | 工具执行参数（timeout、device 延迟） |
| `ReflectorConfig` | 反射参数（截断、冷却、LLM 摘要模型） |
| `ContextBudgetConfig` | 压缩预算（阈值比例、保护前 N、尾部预算等） |
| `ObservationConfig` | 观测参数（脚本输出目录、富化策略） |
| `FileReadConfigDto` | 文件读取限制（maxChars、maxLineLength） |
| `ParallelConfig` | 并行执行（enabled、maxConcurrency） |
| `DelegationConfig` | 子任务委派（maxSubAgentDepth、timeout） |
| `ToolsConfig` | 工具分类配置（只读/不可逆/搜索等白名单） |
| `TermuxSshConfig` | Termux SSH 连接配置 |
| `SummaryModelConfig` | 摘要用模型配置 |

---

### 3.10 数据模型层（model/）

**文件数：3 + 4（config）= 7 | 代码量：~17K 字节**

#### 核心模型

**`AgentInput`**：用户消息 + 角色 + 会话上下文（sessionId、imageFilePaths、attachedFilePaths、quotedImageBase64、locationInfo）

**`AgentOutput`**：最终回复 + 工具调用列表 + Token 统计 + isFastPath + question + startedAt

**`AgentCallback`**：回调接口（onThought, onToolCall, onToolObservation, onTokenTick, onFinish）

#### 配置模型（model/config/）

**`AgentConfig`**：ReAct 循环整体配置（terminationPolicy + maxReplanCount）

**`TerminationPolicy` + `TerminationDetector` + `TerminateReason`**：动态终止检测

复合置信度计算：
- LLM 置信度权重 0.4
- 进度权重 0.35
- 多样性权重 0.25

终止原因：`ConfidenceReached` / `Stalled`（连续相同动作 + 全部失败）/ `MaxStepsReached`

**`ProtocolVersion`**：Agent 通信协议版本注册表（V1 → V2）

**`ToolRetryPolicy`**：工具重试策略（指数退避 + 抖动）

| 参数 | 默认值 |
|------|--------|
| 最大重试 | 2 次 |
| 初始退避 | 1 秒 |
| 退避倍数 | 2x |
| 最大退避 | 15 秒 |
| 抖动因子 | 0.3 |

---

### 3.11 人工协助层（humanassist/）

**文件数：3 | 代码量：~16K 字节**

#### HumanAssistManager（~11KB）— 人工协助管理器

管理人类介入的协助请求：

- **待处理回调管理**：挂起等待用户响应
- **会话级限流**：最多 5 次询问，最小 15 秒间隔
- **敏感词过滤**：password/payment/banking 关键字 → 阻止
- **输入净化**：修整、截断、特殊字符过滤
- **SharedFlow** 与 Overlay 服务通信（replay=1）

#### FailureDetector（~4.5KB）— 失败检测器

检测两种失败模式：

1. **工具循环**（LOOP_DETECTED）：同一工具 ≥3 次相同参数且无成功
2. **UI 不变**（UI_UNCHANGED）：6 步内 ≤2 个不同状态

返回 `DetectionResult`（isCritical, reason: LOOP_DETECTED/UI_UNCHANGED, details）。

#### HumanAssistModels（~1KB）— 模型定义

- `AskUserReason` 枚举：AGENT_ASK / LOOP_DETECTED / UI_UNCHANGED / RISK_BLOCKED
- `HumanAssistRequest` / `HumanAssistResponse` 数据类

---

### 3.12 子代理层（subagent/）

**文件数：3 | 代码量：~6.5K 字节**

#### SubAgent（~4KB）— 子代理

子任务执行包装器：

- depth / maxDepth：递归深度控制
- role（LEAF / ORCHESTRATOR）：LEAF 禁止再委派
- blockedTools：阻塞工具列表传播
- timeoutMs：超时保护（`withTimeoutOrNull`）
- 深度超限 → 返回错误消息（不执行）

#### SubAgentFactory（~2.2KB）— 子代理工厂

创建 SubAgent：

- 深度计算（parent+1）
- 角色分配（depth >= maxDepth → LEAF，否则 ORCHESTRATOR）
- LEAF 默认阻塞 `delegate_tasks`
- 配置来自 `effectiveDelegationConfig`

#### SubAgentRole（~281B）

枚举：LEAF / ORCHESTRATOR

---

### 3.13 工件管理层（tool/artifact/）

**文件数：8 | 代码量：~17K 字节**

将工具执行结果转换为 UI 展示用的 Artifact。

#### ToolArtifact — 工件模型

密封类，4 种子类型：

| 类型 | 说明 |
|------|------|
| `FileArtifact` | 文件创建（toolName, filePath, fileName, fileType, fileSize, skillId） |
| `McpAppArtifact` | MCP 应用（toolName, serverId, serverName, uiUri） |
| `ImageArtifact` | 图片生成（toolName, imagePath） |
| `ScriptOutputArtifact` | 脚本输出（toolName, skillId, artifactPath, summary, format, sizeBytes） |

#### ToolInterceptor — 拦截器接口

单一方法：`intercept()` → 返回发布的 Artifact 数量。

#### 拦截器实现

| 拦截器 | 触发条件 | 发布产物 |
|--------|----------|----------|
| `FilePathInterceptor` | createFile/createSkill/updateSkill 结果 | 每个创建文件的 FileArtifact |
| `ImageGenInterceptor` | generateImage 结果 | ImageArtifact |
| `McpAppInterceptor` | MCP 结果含 `ui://` URI | McpAppArtifact |
| `ScriptOutputInterceptor` | ToolExecuteResult 含 outputArtifact | ScriptOutputArtifact |

#### ToolInterceptorChain（~2.8KB）— 拦截器链

中心分发器：按顺序运行 4 个拦截器，单拦截器失败不影响其他。

#### ToolArtifactBus（~2.2KB）— 工件事件总线

SharedFlow 事件总线（replay=0, buffer=64）：

- `publish()`：挂起发射
- `tryPublish()`：非阻塞发射
- `emittedMcpAppTools`：MCP 去重集合

#### JsonToMarkdownConverter（~10KB）— JSON→Markdown 转换

将 JSON 输出转换为用户可读的 Markdown。策略：

- 扁平/同构结构 → 表格优先
- 嵌套结构 → 递归渲染
- 深度 > 3 → 缩进列表

#### ToolArtifactStore（~5.4KB）— 工件存储

用户可见的 Artifact 管理：

- `listArtifacts()` | `deleteArtifact()` | `clearAll()`
- `ArtifactInfo` + `Stats` 数据类
- 路径遍历防护（canonical path 检查）

#### ArtifactJanitor（~5KB）— 工件清理工

应用启动时清理：

- TTL 过期清理（按偏好设置的天数）
- 每个 Skill 的 LRU 保留（最新 50 条）
- 所有 IO 异常失败安全

---

## 4. 关键数据流

### 4.1 主循环数据流

```
用户输入
  │
  ▼
EphemeralLayerInjector.inject(userMessage, snapshot)
  │  (注入记忆/情感/KG/多模态到 user message)
  ▼
ReactRunner.run(input, config, messageId, skillScope, snapshot)
  │
  ├─ 1. JSONL 恢复：lastContextSummary + APIMessage 历史
  ├─ 2. 获取可见 Skills + 构建工具列表
  ├─ 3. SystemPromptAssembler: 静态前缀缓存 + 动态后缀
  ├─ 4. 注入 constraints（危机/保护模式）
  ├─ 5. ReactContextManager.buildHistoryMessages() 注入历史
  └─ 6. 进入 ReAct 循环（最多 maxSteps 轮）
       │
       ├─ 上下文窗口检查 (maybeCompress)
       ├─ TTL 主动驱逐 (evictExpiredToolRecords) ← v5 独立路径
       ├─ LLM 调用 (llmCaller.callWithMessages)
       ├─ LLM 返回文本 ──→ finish
       ├─ LLM 返回工具调用
       │    ├─ ToolParallelExecutor.execute()
       │    │    ├─ 分组：串行组 / 并发组
       │    │    ├─ 并发组：supervisorScope + async
       │    │    └─ 结果按原始顺序返回
       │    │
       │    ├─ ToolDispatcher.dispatch()
       │    │    ├─ BlockedToolsContext 检查
       │    │    ├─ Builtin 工具 → BuiltinIntercepted
       │    │    │    ├─ finish → 设置结束标志(不追加 tool 消息)
       │    │    │    ├─ ask_user → HumanAssistManager
       │    │    │    ├─ delegate_tasks → DelegateTaskExecutor + SubAgent
       │    │    │    └─ load_skill → pendingSkillInjections
       │    │    │
       │    │    └─ 其他工具 → ToolExecutor.execute()
       │    │         ├─ CircuitBreaker 检查
       │    │         ├─ ToolRiskAssessor 评估 (write 操作)
       │    │         ├─ LOCAL 工具 → LocalToolCenter
       │    │         ├─ MCP 工具 → MCPManager
       │    │         ├─ 失败 → ToolReflector.recordAttempt()
       │    │         └─ 返回 ToolExecuteResult
       │    │
       │    ├─ TurnBudgetGuard.enforceTurnBudget()
       │    ├─ ObservationEnricher.enrich() → 协议化
       │    ├─ ObservationSanitizer.sanitize() → 净化
       │    ├─ ToolInterceptorChain → UI Artifact
       │    ├─ ToolCallRecord 创建 + RetentionClassifier
       │    └─ 消息持久化到 JSONL (finish 的 assistant 消息跳过)
       │
       ├─ Skill body 延迟注入 (pendingSkillInjections)
       ├─ 终止检测 (TerminationDetector)
       │    ├─ ConfidenceReached → finish
       │    ├─ Stalled → injectStalledReflection (≤ maxReplanCount)
       │    └─ MaxStepsReached → fallback
       │
       ├─ finishedAnswer != null → cleanupFinishArtifacts(整条删除 finish 残留) → 返回
       │
       └─ 继续循环...
```

### 4.2 工具执行数据流

```
ToolCall (from LLM)
  │
  ▼
ToolParallelExecutor.execute()
  │
  ├─ ToolConcurrencyPolicy.group(toolCalls)
  │    ├─ Builtin → Serial
  │    ├─ Termux → Serial
  │    ├─ Write (同资源路径) → Serial
  │    └─ Read → Concurrent (信号量限制)
  │
  ├─ Serial 组：顺序执行
  └─ Concurrent 组：supervisorScope + async
       │
       ▼
     ToolDispatcher.dispatch(toolName, args)
       │
       ├─ BlockedToolsContext 检查 → 拒绝
       │
       ├─ BuiltinToolNames 匹配 → BuiltinIntercepted
       │
       └─ → ToolExecutor.execute(toolName, args)
              │
              ├─ 熔断器检查 (canCallCategorized)
              │    ├─ argsHash 层
              │    ├─ errorCategory 层
              │    └─ toolName 层
              │
              ├─ 风险评估 (ToolRiskAssessor, write 操作)
              │    ├─ sensitiveApp → CRITICAL
              │    └─ pageContext + content → HIGH
              │
              ├─ LOCAL: LocalToolCenter.invoke(toolName, args, timeout)
              │    └─ write 操作: deviceMutex.lock()
              │
              ├─ MCP: MCPManager.execute(serverId, toolName, args, timeout)
              │
              ├─ 失败 → ToolReflector.recordAttempt()
              │
              ├─ 成功 → ToolReflector.recordSuccess()
              │
              └─ 返回 ToolExecuteResult
```

### 4.3 上下文压缩数据流

```
ReactContextManager.maybeCompress(state, config)        ── 触发条件:Token 超阈值
  │   与 evictExpiredToolRecords(state)               ── 每轮调用,基于 TTL(独立路径)
  │
  ├─ 配置检查 (effectiveCompressionEnabled)
  ├─ 消息数量检查 (> 2)
  ├─ Token 估算 (estimateMessagesTokens)
  │
  └─ Token > thresholdTokens → 触发压缩
       │
       ▼
     ContextCompressor.compressByBudget()
       │
       ├─ Phase 1: 清理过期记录
       │    ├─ 保留: 错误/只读/不可逆/CRITICAL(豁免规则)
       │    ├─ 修剪: 长 observation(>200 chars)替换为占位
       │    └─ 过期+可重获: 占位文本标注过期时间戳
       │
       ├─ Phase 2: 确定边界
       │    ├─ protectFirstN (头部保护)
       │    ├─ tailBudget (尾部预算)
       │    └─ 边界: recentRecords / condensedRecords
       │
       ├─ Phase 3: LLM 摘要
       │    ├─ 已有摘要 → 差异摘要
       │    ├─ 新摘要 → LLM 调用 + 结构化中文模板
       │    └─ LLM 无响应 → 兜底空摘要
       │
       └─ Phase 4: 组装
            ├─ head (system + 首次 user)
            ├─ compactionNotice (首次)
            ├─ summary
            └─ tail (recentRecords)
                 │
                 ▼
     rebuildMessages()
       ├─ head + notice + summary + tail
       ├─ 占位 tool 结果注入 (dangling)
       ├─ 孤立 tool 消息清理
       └─ toolCallHistory 裁剪 (仅保留 recentRecords)


ReactContextManager.evictExpiredToolRecords(state)     ── v5: 整条删除,不留占位
  │
  ├─ 找出过期 record(state.toolCallHistory 中 isExpired() == true 的)
  ├─ 从 state.toolCallHistory removeAll
  ├─ 从 state.messages 中 removeAll:
  │    - tool 消息(其 toolCallId 命中过期集合)
  │    - assistant(tool_calls) 消息(含任一过期 toolCallId)
  └─ 日志: evicted=N messages_removed=M
```

### 4.4 Skill 加载数据流

```
LLM 调用 load_skill(skill_id="xxx")
  │
  ▼
BuiltinToolHandler.handle(LOAD_SKILL)
  │
  ├─ AgentSkillLoader.loadSkillResource("xxx") → SkillEntry
  │    ├─ assets/skills/xxx/SKILL.md 读取
  │    └─ ConcurrentHashMap 双检锁缓存
  │
  ├─ SkillDefinition.fromSkillEntry() → SkillDefinition
  │    ├─ scanToolsFromBody() 提取工具名
  │    └─ 构建 tools/scripts 列表
  │
  ├─ ReactLoopState.activateSkill(skillDefinition)
  │    └─ FIFO 栈管理: currentSkillId / activeSkillTools
  │
  └─ SkillInjector.buildInjectionMessage()
       ├─ <skill id="xxx" name="...">
       │    <instruction>...</instruction>
       │    </skill>
       ├─ role=user (避免破坏 prompt cache)
       ├─ 长 body 截断
       └─ → pendingSkillInjections (延迟注入)
            │
            ▼
            本轮所有 tool result 追加完成后
            → state.messages.add(pendingSkillInjection)
            → 下一轮 tools 参数重新构建
```

---

## 5. 关键设计决策

### 5.1 单层 ReAct vs Plan-then-Execute

**决策**：单层 ReAct 循环，无计划阶段。

**原因**：
- 减少 LLM 调用的往返次数
- 避免 Plan 阶段的额外提示词消耗
- 简化错误处理（单工具截断 → LLM 自动重试）
- delegate_tasks 工具提供了等效的并行委派能力

### 5.2 静态/动态 System Prompt 分离

**决策**：System prompt 拆为静态前缀（Layer 1-3, 7-9）+ 动态后缀（Layer 4-6）。

**实现**：
- 静态前缀基于 fingerprint 缓存（LRU 100 + TTL 30min）
- 动态后缀每轮重建，拼接到静态前缀后
- 最终形成单条 system 消息（兼容所有 Provider）

**收益**：
- 同一 session 内 prompt caching 命中率大幅提升
- 降低 LLM 调用延迟和 token 消耗
- fingerprint 仅依赖稳定层，动态层变化不使缓存失效

### 5.3 Skill Body 延迟注入

**决策**：load_skill 的指令注入延迟到**所有当前轮 tool result 追加之后**。

**原因**：协议约束 — injection message（role=user）不能被夹在 assistant(tool_calls) 和 tool(toolCallId) 之间，否则违反 LLM 协议顺序。

**P0 程度**：如果违反此约束，LLM 可能混淆角色和消息顺序，导致工具调用解析失败。

### 5.4 跨重启持久化

**决策**：通过 JSONL 事件存储持久化关键状态。

**持久化内容**：
- 每次工具调用的 assistant 消息和 tool 响应消息
- 压缩摘要（避免重启后重复 LLM 摘要）
- tool_result 事件（toolCallId, toolName, sequence, isError, observationSummary, observation）
- ✅ **finish 工具的 assistant 消息不持久化**（避免与短期记忆 finalAnswer 重复注入；`appendAPIMessage` 中 `hasFinish` 判断跳过）

**v4 跨重启 toolCallHistory 重建**：
- `JsonlEventStorage.loadToolCallResultsForReplay(sessionId)` 按 ts 升序返回所有 `EVENT_TOOL_RESULT` 事件
- `ReactRunner.run()` 启动时调用，从事件重建 `ToolCallRecord` 列表填入 `state.toolCallHistory`（用 `event.ts` 作为 `startedAt`，调 `ToolRetentionClassifier.classify` 计算 `expiresAtMs`）
- 启动时立即调用 `cleanupFinishArtifacts` 兜底清理旧版本 finish 残留
- 启动时立即调用 `evictExpiredToolRecords` 让已过期的旧 record 不占用上下文

**恢复时机**：ReactRunner.run() 启动时自动恢复。

### 5.5 3 层熔断 vs 1 层熔断

**决策**：新 API 使用 3 层熔断（args fingerprint → error category → tool name）。

**原因**：
- 参数级别：防止相同参数反复失败
- 类别级别：防止同类型错误持续触发
- 工具级别：最终兜底保护

**旧 API**（工具级别）：保留 for 向后兼容。

### 5.6 Context 压缩策略

**决策**：4 阶段压缩 + TTL 主动驱逐。

✅ **v5 重构**：统一 TTL 策略 + 整条删除。

**两层独立的清理路径**：

1. **`maybeCompress()`** — 4 阶段压缩，Token 超阈值（默认 70%）触发
   - Phase 1 截断：长 observation 替换为占位文本
   - Phase 2 边界：保护前 N + 尾部按 token 预算
   - Phase 3 LLM 摘要（已有摘要则迭代更新）
   - Phase 4 组装：head + summary + tail

2. **`evictExpiredToolRecords()`** — TTL 主动驱逐，**主循环每轮调用**
   - 所有可重获工具统一 30 分钟 TTL
   - 过期 record **整条删除** `assistant(tool_calls)` + `tool` 消息，**不留占位文本**
   - 跨重启：从 JSONL 重建 `toolCallHistory`，让 TTL 跨重启生效

**豁免规则**（仅 `maybeCompress` 适用，TTL 驱逐无豁免）：
- 错误结果：永不截断（关键调试信息）
- 只读工具（readFile 等）：永不截断（防 read→truncate→read 死循环）
- 不可逆工具（writeFile 等）：CRITICAL 优先级
- URL 链接 / `<output>` 标签：豁免（用户后续操作入口 / 协议契约）

### 5.7 并发策略

**决策**：根据工具类型和资源路径决定并发策略。

**规则**：
- 内建工具/ Termux 工具 → 串行（技术限制）
- Write 操作（同资源路径）→ 串行（避免竞态）
- Read 操作 → 并发（信号量限制最大并发数）

### 5.8 角色散文缓存

**决策**：PersonaProseRenderer 使用 LRU(32) 缓存渲染结果。

**原因**：角色散文的渲染涉及字符串拼接和模板解析，属于中等开销操作。同一角色通常连续复用，缓存 32 个角色足以覆盖常见场景。

---

## 6. 配置参考

配置位于 `assets/config/agent_config.json`，通过 `AgentConfigLoader` 加载。

### ReactConfig

```json
{
  "react": {
    "maxSteps": 25,
    "maxReplanCount": 2
  }
}
```

### ToolConfig

```json
{
  "tool": {
    "timeoutMs": 30000,
    "deviceActionDelayMs": 500
  }
}
```

### ContextBudgetConfig

```json
{
  "contextBudget": {
    "thresholdRatio": 0.7,
    "targetRatio": 0.5,
    "protectFirstN": 3,
    "protectLastN": 10,
    "outputReserveTokens": 2048,
    "systemPromptReserveTokens": 4096
  }
}
```

### TerminationPolicy

```json
{
  "terminationPolicy": {
    "confidenceThreshold": 0.8,
    "maxSteps": 25,
    "stallThreshold": 3,
    "llmWeight": 0.4,
    "progressWeight": 0.35,
    "diversityWeight": 0.25
  }
}
```

### DelegationConfig

```json
{
  "delegation": {
    "maxSubAgentDepth": 3,
    "timeoutMs": 60000,
    "blockedToolsForLeaf": ["delegate_tasks"]
  }
}
```

完整配置结构参见 `AgentConfigLoader` 的内部 DTO 类。

---

## 7. 跨重启持久化

### JSONL 事件存储

`JsonlEventStorage` 将关键事件持久化到 JSONL 文件，支持跨重启恢复。

**事件类型**：

| 事件类型 | 存储内容 | 恢复用途 |
|----------|----------|----------|
| `EVENT_SUMMARY` | 压缩摘要 + 统计信息 | 恢复 lastContextSummary，避免重复摘要 |
| `EVENT_TOOL_RESULT` | toolCallId, toolName, isError | 恢复工具调用历史 |
| APIMessage（assistant） | 完整 assistant 消息（含 tool_calls） | 重建消息列表 |
| APIMessage（tool） | 完整 tool 响应消息 | 重建工具对 |

**消息恢复流程**：
1. 从 JSONL 加载完整 APIMessage 列表（`loadAPIMessages(skipSystem=true)`）
2. 添加到 state.messages（在 system prompt 重建之后插入）
3. 从 JSONL 加载 lastSummary（`loadLastSummary()`）

**文件路径**：`filesDir/agent_jsonl/{sessionId}.jsonl`

### 注意事项

- 持久化是尽力而为（catch Exception，Log.w 而不阻止主流程）
- 如果 JSONL 文件损坏或缺失，Agent 优雅降级（从头开始）
- 同一 sessionId 的消息持续追加到同一 JSONL 文件

---

## 8. 风险与注意事项

### 系统风险

1. **Agent 循环过长**：maxSteps 默认 25,但包含 delegate_tasks 时子任务也消耗迭代步数。超限返回友好提示
2. **System prompt 缓存膨胀**：LRU(100) + TTL(30min)双重保护防止长时间 session 积累
3. **上下文压缩 LLM 调用**：压缩本身消耗 Token,且可能失败。有 fallback 为空摘要
4. **pip 依赖注入安全**：PEP 440 正则 + shell 转义双重防护。安装失败阻止 Disk Write

### 并发安全

1. **System prompt 缓存**：synchronized 保护（LinkedHashMap 非线程安全）
2. **Tool 并行执行**：supervisorScope + 信号量，单个工具失败不影响其他
3. **AgentSkillLoader 懒加载**：double-check locking（synchronized + volatile）线程安全
4. **DeviceMutex**：write 操作串行化，避免冲突触控/输入

### 路径安全

1. **ToolArtifactStore**：`canonicalPath.startsWith(filesDir.canonicalPath)` 防止路径遍历
2. **DynamicSkillStore**：验证 id 正则 `[a-z][a-z0-9_]{1,39}` 防止路径注入
3. **PipDependencyManager**：shellEscape + PEP 440 正则白名单

### 边界条件

1. **LLM 无响应**：返回友好占位消息
2. **模板渲染失败**：硬编码 fallback 保证 system prompt 不为空
3. **图片绕过富化**：多模态结果直接保留路径
4. **深拷贝 vs 快照**：BotEmotionState 使用 snapshot，同轮内即使工具调用改变心情也不影响 prompt
5. **V1/V2 协议兼容**：V2-only 的 ask_user 出现在 V1 输出 → 不兼容警告

### 性能考虑

1. **SHA-256 fingerprint**：ThreadLocal 缓存 MessageDigest 实例
2. **PersonaProseRenderer 缓存**：LRU(32) LinkedHashMap
3. **系统提示词缓存**：LRU(100) + TTL(30min)，accessOrder 淘汰
4. **JSONL 持久化**：异步 append，不阻塞主循环

---

> 本文档遵循项目工程规范，随代码同步更新。
> 如有不一致，以代码实现为准。
