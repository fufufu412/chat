# Agent 上下文组装机制说明

> 基于 `com.example.chat.core.agent` 包的源码分析，版本：2026-06-26

---

## 目录

1. [整体架构概览](#1-整体架构概览)
2. [上下文组装流程](#2-上下文组装流程)
3. [System Prompt 十层组装（冻结层）](#3-system-prompt-十层组装冻结层)
4. [Ephemeral 层注入（临时层）](#4-ephemeral-层注入临时层)
5. [工具调用记录与历史消息构建](#5-工具调用记录与历史消息构建)
6. [上下文压缩机制](#6-上下文压缩机制)
7. [缓存机制与 TTL 分析](#7-缓存机制与-ttl-分析)
8. [Observation 净化与富化](#8-observation-净化与富化)
9. [工具定义构建](#9-工具定义构建)
10. [配置体系](#10-配置体系)
11. [问题与改进建议](#11-问题与改进建议)

---

## 1. 整体架构概览

Agent 采用 **Hermes 风格 ReAct 单循环架构**，上下文组装遵循"冻结快照 + 临时注入"的双层设计：

```
┌─────────────────────────────────────────────────────────┐
│                    LLM API Messages                      │
├─────────────────────────────────────────────────────────┤
│ [system]  System Prompt（冻结层，整轮不变）                │
│           ├─ Layer 1-3: 角色 + 性格散文 + 说话方式        │
│           ├─ Layer 4:   心情快照                         │
│           ├─ Layer 5:   关系画像 + 用户偏好               │
│           ├─ Layer 6:   长期记忆                         │
│           ├─ Layer 7:   Skill 索引                       │
│           ├─ Layer 8:   工作方式（可热更模板）             │
│           └─ Layer 9:   时间/位置/设备状态                │
├─────────────────────────────────────────────────────────┤
│ [user]    历史对话（最近 20 条，滑动窗口）                │
├─────────────────────────────────────────────────────────┤
│ [user]    Ephemeral 层 + 用户消息                        │
│           ├─ 危机模式提示                                │
│           ├─ 用户即时情感                                │
│           ├─ 情绪趋势告警                                │
│           ├─ 知识图谱检索                                │
│           ├─ 对话焦点                                    │
│           ├─ 多模态附件                                  │
│           └─ 用户消息本体                                │
├─────────────────────────────────────────────────────────┤
│ [assistant] ← LLM 返回（含 tool_calls）                  │
│ [tool]      ← 工具执行结果                               │
│ ... ReAct 循环 ...                                      │
├─────────────────────────────────────────────────────────┤
│ [压缩后] head + 摘要 + tail（超预算时触发）               │
└─────────────────────────────────────────────────────────┘
```

**关键设计原则**：
- System prompt 整轮不变 → 保证 LLM 侧 prompt caching 命中
- Ephemeral 信号进 user message → 不破坏 system prompt 缓存
- 工具对完整性 → assistant(tool_calls) 和 tool(toolCallId) 必须成对出现

---

## 2. 上下文组装流程

### 2.1 单轮对话入口（`ReactRunner.run`）

```
ReactRunner.run(input, config, snapshot)
  │
  ├─ 1. 恢复跨重启状态
  │    ├─ jsonlEventStorage.loadLastSummary() → 恢复 lastContextSummary
  │    └─ jsonlEventStorage.loadAPIMessages() → 重建消息历史
  │
  ├─ 2. 获取全量工具名 + 可见 Skill 列表
  │
  ├─ 3. 分层构建工具白名单（ToolDefinitionBuilder.build）
  │
  ├─ 4. 构建 system prompt（基于 fingerprint 缓存）
  │    └─ getOrAssembleSystemPrompt(sessionId, snapshot, skills)
  │
  ├─ 5. 构建 user message（ephemeral 层注入）
  │    └─ ephemeralLayerInjector.inject(userMessage, snapshot)
  │
  ├─ 6. 组装初始 messages
  │    ├─ [system] systemPrompt
  │    ├─ [user/assistant] 历史对话（最近 20 条）
  │    └─ [user] ephemeral + 用户消息
  │
  └─ 7. 进入 ReAct 主循环
       └─ while (iteration < maxSteps)
            ├─ maybeCompress(state) ← 上下文窗口保护
            ├─ llmCaller.callWithMessages(messages, tools)
            ├─ 处理 tool_calls（并行执行）
            ├─ processToolResult() → 富化 + 净化 + 记录
            ├─ builtinToolHandler.handle() → finish/ask_user/delegate/load_skill
            ├─ Skill body 延迟注入
            ├─ 终止检测
            └─ 失败检测 → 循环护栏
```

### 2.2 ContextSnapshot 数据流

`ContextSnapshot` 是整个上下文组装的核心数据类，由 `AgentChatCoordinator` 在消息预处理完成后构造，作为 `ReactRunner.run()` 的唯一上下文入口。

```
AgentChatCoordinator
  │
  ├─ MessagePreprocessor.preprocess()
  │
  └─ ContextSnapshot(
       │  // 稳定层 → 进 system prompt
       ├─ role: BotRole
       ├─ personalityConfig: RolePersonalityConfig?
       ├─ dynamicProfile: PersonalityProfile?
       ├─ botEmotionState: BotEmotionState?
       ├─ botEmotionHistory: BotEmotionHistory?
       ├─ behaviorParams: BehaviorParams?
       ├─ memoryFragments: List<MemoryFragment>
       ├─ agentMemoryContent: String
       ├─ locationInfo: LocationInfo?
       │
       │  // Ephemeral 层 → 注入 user message
       ├─ userEmotionState: UserEmotionState?
       ├─ userEmotionHistory: UserEmotionHistory?
       ├─ crisisDetected: Boolean
       ├─ kgEnhancedContext: String?
       ├─ conversationFocus: ConversationFocus?
       │
       │  // 多模态 → Ephemeral 层提示
       ├─ imageFilePaths: List<String>
       ├─ attachedFiles: List<AttachedFileInfo>
       └─ quotedImageBase64: String?
     )
```

---

## 3. System Prompt 十层组装（冻结层）

由 `SystemPromptAssembler.assemble()` 方法按序组装，整轮对话内**不变**。

### Layer 1-3: 角色身份 + 性格散文 + 说话方式

| 属性 | 来源 | 说明 |
|------|------|------|
| 角色名 | `role.name` | "你叫 xxx" |
| 角色描述 | `role.description` | 自由文本 |
| 背景故事 | `role.personality.background.history` 或 `role.promptTemplate`（兼容老数据） | 连贯散文 |
| 性格散文 | `role.personality.traits` + `values` + `interests` + `quirks` | 由 `PersonaProseRenderer` 渲染为连贯句式 |
| 说话方式 | `role.personality.speakingStyle` + `config.toneKeywords` + `fillers` + `emojiUsage` | 组合描述 |
| 情绪边界 | `config.canExpressAnger/Sadness/Vulnerability` | 约束情绪表达范围 |

**缓存机制**：`PersonaProseRenderer` 使用 `ConcurrentHashMap<String, String>` 缓存渲染结果，key = `"${role.id}_${config?.hashCode() ?: 0}"`，最大 32 条，超限清空重建。

### Layer 4: 当前心情快照（冻结）

| 属性 | 来源 | 说明 |
|------|------|------|
| 心情参数 | `BehaviorExecutionEngine.buildBehaviorPrompt()` | 由 botEmotionState + behaviorParams 生成 |
| Bot 情绪状态 | `snapshot.botEmotionState` | anger/sadness/joy/anxiety/loneliness 五维 |
| 行为参数 | `snapshot.behaviorParams` | warmth/coldness/playfulness/melancholy/protectiveMode |

**关键设计**：Bot 情绪用快照值，同轮内即使工具调用让心情更新也不重建 prompt。

### Layer 5: 关系画像 + 用户偏好

| 属性 | 来源 | 说明 |
|------|------|------|
| 关系描述 | `dynamicProfile.currentRelationship` | "你们的关系"段落 |
| 用户偏好 | `dynamicProfile.userPreferences` | "你了解的用户"段落 |
| 互动特质 | `dynamicProfile.learnedTraits`（最多 3 条） | "从互动中学到的" |

### Layer 6: 长期记忆

| 属性 | 来源 | 说明 |
|------|------|------|
| 记忆碎片 | `snapshot.memoryFragments`（最多 5 条，去重） | "相关记忆"列表 |
| Agent 记忆 | `snapshot.agentMemoryContent` | "你的长期记忆"段落 |

### Layer 7: Skill 索引

```xml
<available_skills>
  skill_id: name - description
  ...
</available_skills>
```

含能力调用规则：必须先 `load_skill(skill_id=<id>)` 才能调用 skill 专属工具。

### Layer 8: 工作方式（可热更模板）

由 `PromptRuntime.render(AGENT_WORK_METHOD)` 渲染，模板加载失败时使用 `FALLBACK_WORK_METHOD` 硬编码兜底。可通过 Nacos 热更，无需发版。

### Layer 9: 时间 / 位置 / 设备状态

由 `PromptRuntime.render(AGENT_CURRENT_ENVIRONMENT)` 渲染，注入模板变量：
- `currentTime` / `currentWeekday`
- `hasLocation` / `locationAddress`
- `a11yEnabled`（无障碍服务是否启用 → 决定 UI 操控路径）

---

## 4. Ephemeral 层注入（临时层）

由 `EphemeralLayerInjector.inject()` 把临时信号注入到 user message 内容前，**不进 system prompt 缓存**。

### 注入顺序（7 层，优先级从高到低）

| 序号 | 信号 | 触发条件 | 格式 |
|------|------|---------|------|
| 1 | 危机模式提示 | `snapshot.crisisDetected` 或 `behaviorParams.isProtectiveMode` | `[当前处于保护/危机模式：...]` |
| 2 | 用户即时情感 | `userEmotionState.intensity >= 0.5` | `[用户当前情绪：xxx（NN%）]` |
| 3 | 情绪趋势异常 | `trend.isAbnormal` 或 `consecutiveNegativeCount >= 3` | `[用户情绪趋势：连续 N 次负面...]` |
| 4 | 知识图谱增强 | `kgEnhancedContext` 非空 | `## 相关背景\n...` |
| 5 | 对话焦点 | `conversationFocus.previousBotMessage` 非空 | `[上一轮你说了：...]\n[对方回你：...]` |
| 6 | 多模态附件 | 图片/文件存在 | 图片路径列表 / 文件信息列表 |
| 7 | 用户消息本体 | 始终 | 原始 userMessage |

**设计要点**：
- 危机提示放最前（利用 LLM recency bias）
- 用户消息本体放最后（避免被前面信号干扰）
- 不新增 system 消息 → 不破坏严格的 user/assistant 交替规则

---

## 5. 工具调用记录与历史消息构建

### 5.1 ToolCallRecord（工具调用不可变记录）

每个 `ToolCallRecord` 对应一次 `assistant.tool_calls[i] + tool_result`：

| 字段 | 类型 | 说明 |
|------|------|------|
| `sequence` | Int | 会话内全局顺序号（从 1 开始） |
| `toolCallId` | String | 与 LLM 协议层 tool_call.id 一致 |
| `toolName` | String | 工具名 |
| `toolArgs` | Map<String, Any?> | 已解析参数 |
| `skillId` | String? | 归属 skill |
| `thought` | String | LLM 调用前的思考文本 |
| `observation` | String | 工具执行结果（已净化） |
| `success` | Boolean | 是否成功 |
| `tokensUsed` | Int | 该轮 token 消耗 |
| `durationMs` | Long | 工具执行耗时 |
| `startedAt` | Long | 开始时间戳 |
| `partialOutputs` | Map<String, Any?> | 结构化产出片段 |
| `artifact` | ToolArtifact? | 工具产物 |

### 5.2 历史对话构建

`ReactContextManager.buildHistoryMessages()` 从 `SlidingWindowMemory` 提取最近 N 条对话：

- **限制**：默认 `HISTORY_INJECT_LIMIT = 20` 条
- **过滤**：排除 `Sender.TYPING`、已撤回消息、空内容消息
- **规整**：强制 user → assistant 严格交替，且以 user 开头

### 5.3 ReactLoopState（循环可变状态）

| 字段 | 类型 | 说明 |
|------|------|------|
| `messages` | MutableList<APIMessage> | 完整消息历史（含 system/user/assistant/tool） |
| `toolCallHistory` | MutableList<ToolCallRecord> | 所有工具调用的结构化记录 |
| `currentSkillId` | String? | 当前激活的 skill（FIFO：同一时刻只有一个） |
| `activeSkillTools` | MutableSet<String> | 当前 skill 声明的工具名 |
| `skillScripts` | MutableMap<String, List<String>> | skillId → 脚本列表 |
| `totalTokensUsed` | Int | 累计 LLM token 消耗 |
| `maxPromptTokens` | Int | 累计 prompt token 峰值 |
| `iterationCount` | Int | 当前迭代轮次 |
| `consecutiveFailureCount` | Int | 连续失败数 |
| `lastContextSummary` | String? | 最近压缩摘要 |
| `stateSignatures` | MutableList<StateSignature> | UI 状态签名序列（失败检测用） |

---

## 6. 上下文压缩机制

### 6.1 触发条件

`ReactContextManager.maybeCompress()` 在每次 ReAct 迭代开始时检查：

```
当前 prompt tokens > thresholdTokens 时触发压缩

其中：
  usable = contextWindow - outputReserveTokens - systemPromptReserveTokens
  thresholdTokens = usable × compressionThresholdRatio（默认 0.50）
```

即：**当 prompt tokens 占模型可用上下文的 50% 时触发**。

### 6.2 四阶段压缩算法（`ContextCompressor.compressByBudget`）

```
输入：records（完整工具调用历史）、contextWindow、thresholdTokens、tailBudgetTokens、protectLastN、protectFirstN

┌──────────────────────────────────────────┐
│ 阶段 1: 清除旧工具结果                      │
│   - 中间 record 的长 observation（>200字符）│
│     替换为占位文本                           │
│   - 保护区豁免：protectLastN 尾部 +          │
│     protectFirstN 头部                      │
│   - URL 豁免：含链接的 observation 不替换     │
│   - 协议化豁免：<output> 标签不替换           │
└──────────────────────────────────────────┘
                    ↓
┌──────────────────────────────────────────┐
│ 阶段 2: 确定边界                            │
│   - head: 前 protectFirstN 条（默认 3）     │
│   - tail: 从末尾向前按 token 预算累计        │
│     （至少保留 protectLastN 条，默认 20）    │
│   - middle: head 和 tail 之间的记录         │
└──────────────────────────────────────────┘
                    ↓
┌──────────────────────────────────────────┐
│ 阶段 3: 结构化摘要                          │
│   - 中间记录 >= 4 条 → LLM 生成结构化摘要    │
│     （目标/约束/进度/决策/下一步/关键上下文） │
│   - 中间记录 < 4 条 → 低成本兜底摘要         │
│     （按行压缩：S1:toolName()[obs前80字]）   │
│   - 有 previousSummary → 更新而非重写       │
└──────────────────────────────────────────┘
                    ↓
┌──────────────────────────────────────────┐
│ 阶段 4: 组装                                │
│   - head + compactionNotice + 摘要 + tail  │
│   - 清理 dangling tool pairs               │
│   - 占位 tool 结果：                        │
│     "[工具结果不可用：原 observation 在上下文  │
│      清理时被移除。如需该工具的实际输出，      │
│      请重新调用或告知我。]"                   │
└──────────────────────────────────────────┘
```

### 6.3 消息重建（`rebuildMessages`）

压缩后重建 messages：

```
1. 头部保留：system + 首次 user
2. 首次压缩通知：compactionNotice（仅首次）
3. 摘要消息：避免连续同角色（system → assistant 或 assistant → system）
4. 尾部消息：仅保留 recentRecords 对应的 tool + assistant(tool_calls)
5. 替换 observation：用压缩后的 observation 替换 tail 中 tool 消息内容
6. 清理 dangling：sanitizeToolPairs()
```

### 6.4 预算参数默认值

| 参数 | 默认值 | 说明 |
|------|--------|------|
| `compressionThresholdRatio` | 0.50 | 50% 可用上下文时触发 |
| `compressionTargetRatio` | 0.20 | 压缩到阈值的 20% |
| `protectLastN` | 20 | 最少保留最近 20 条 |
| `protectFirstN` | 3 | 始终保留前 3 条 |
| `outputReserveTokens` | 8000 | 输出 token 预留 |
| `systemPromptReserveTokens` | 2000 | 系统提示 token 预留 |
| `observation.defaultMaxChars` | 6000 | 普通工具结果字符上限 |
| `observation.heavyMaxChars` | 2000 | 重型工具结果字符上限 |
| `observation.headRatio` | 0.66 | 截断时头部保留比例 |

---

## 7. 缓存机制与 TTL 分析

### 7.1 System Prompt 缓存

**实现**：`ReactRunner` 内 `systemPromptCache`（LRU LinkedHashMap）

| 属性 | 值 |
|------|------|
| 最大容量 | 100 条（按 session） |
| 淘汰策略 | LRU（accessOrder=true） |
| 缓存键 | sessionId |
| 失效判断 | fingerprint 对比 |

**Fingerprint 计算**（`ContextSnapshot.systemPromptFingerprint()`）：

```
fingerprint = role.id /
  sha16(personalityConfig) /
  botEmotion五维量化(0.1步长) /
  behaviorParams五维+protectiveMode /
  sha16(memoryFragments) /
  sha16(agentMemoryContent) /
  sha16(dynamicProfile) /
  botEmotionHistory未解决负面事件数+摘要长度
```

**TTL 分析**：

| 场景 | 缓存有效期 | 说明 |
|------|-----------|------|
| 同轮对话 | 整轮有效 | System prompt 整轮不变 |
| 情绪变化 | 到下一轮 | Bot 情绪五维量化到 0.1 步长，微小波动不破坏缓存 |
| 性格/记忆更新 | 到下一轮 | SHA-256 内容哈希，内容变化则失效 |
| 跨 session | 永不过期（直到 LRU 淘汰） | 无 TTL，纯 LRU |

⚠️ **问题**：此缓存**没有 TTL**，仅在 LRU 淘汰或 fingerprint 变化时失效。如果角色的记忆/性格在运行中被更新但 fingerprint 碰巧不变（SHA-256 碰撞概率极低但理论上存在），缓存不会失效。不过由于使用了 SHA-256 前 16 字符，实际上碰撞风险可忽略。

### 7.2 PersonaProseRenderer 渲染缓存

| 属性 | 值 |
|------|------|
| 最大容量 | 32 条 |
| 缓存键 | `"${role.id}_${config?.hashCode() ?: 0}"` |
| 淘汰策略 | 超 32 条时全部清空（简单 LRU） |
| TTL | **无** |

⚠️ **问题**：`hashCode()` 作为缓存键在 data class 上是稳定的，但如果 `RolePersonalityConfig` 的字段被修改，hashCode 会变化导致缓存正确失效。清空策略比较粗暴——一个新角色会导致所有缓存重建。

### 7.3 ToolCallHistory（工具调用历史）

| 属性 | 值 |
|------|------|
| 存储 | `ReactLoopState.toolCallHistory`（内存 MutableList） |
| 生命周期 | 单次 `ReactRunner.run()` 调用内 |
| 跨重启持久化 | 通过 `jsonlEventStorage` 持久化，重启时恢复 |
| TTL | **无显式 TTL**，随 run() 结束而销毁 |

⚠️ **问题**：`toolCallHistory` 在 ReAct 循环中**只增不减**，即使上下文压缩后中间记录已被摘要替代，`toolCallHistory` 中仍保留全部记录。这可能导致：
- 内存占用持续增长（长任务场景）
- 压缩算法每次都处理全量历史，效率随轮次下降

### 7.4 JSONL 事件存储

| 属性 | 值 |
|------|------|
| 用途 | 跨重启恢复 lastContextSummary 和 APIMessage 历史 |
| 写入时机 | 摘要生成时、assistant 消息时、tool 响应时 |
| TTL | **无显式 TTL** |
| 清理 | 无自动清理机制 |

⚠️ **问题**：JSONL 文件会持续增长，没有自动清理旧 session 数据的机制。长时间运行后可能导致磁盘空间问题。

### 7.5 System Prompt 的 LLM 侧缓存

**设计意图**：System prompt 整轮不变，保证 LLM API 的 prompt caching 命中（如 Anthropic 的 prompt caching、OpenAI 的 cached tokens），减少重复计算和费用。

**影响缓存命中的因素**：
- System prompt 文本变化（fingerprint 变化 → 重建）
- 历史消息注入位置变化（不同的历史内容长度可能影响断点对齐）

---

## 8. Observation 净化与富化

### 8.1 富化流程（`ObservationEnricher.enrich`）

```
原始 ToolExecuteResult
  │
  ├─ 错误 → 不富化（LLM 必须看到原始错误）
  ├─ 已协议化 → 信任跳过
  ├─ 多模态 → 跳过
  ├─ RAW 模式 → 跳过
  ├─ AUTO 模式 + 短文本(< limit) → 不协议化
  └─ AUTO/STRUCTURED 模式 + 长文本(>= limit)
       ├─ 落盘到 filesDir/scripts-output/
       ├─ 生成 summary（头部优先截断）
       └─ 返回协议化标签：
          <output status="ok" truncate="true/false"
                  total="NNB" path="files://..."
                  format="json/txt">
            summary...
          </output>
```

### 8.2 净化流程（`ObservationSanitizer.sanitize`）

```
输入文本
  │
  ├─ isError → sanitizeErrorText()（移除绝对路径、截断堆栈）
  ├─ stripInternalLabels()
  ├─ 已是 <output> 标签 → 信任不切
  ├─ readFile → 永不截断（防死循环）
  ├─ per-tool outputLimits
  ├─ length <= maxChars → 不截断
  └─ length > maxChars → 头尾截断
       <observation truncated />
       原长度 N 字符，已截断（保留头 X + 尾 Y 字符）。
       ---HEAD---
       ...头部内容...
       ---TAIL---
       ...尾部内容...
```

### 8.3 单轮字符预算（`TurnBudgetGuard`）

当一轮内多个 tool result 的总字符数超过 `effectiveTurnBudgetChars` 时，按文本长度倒序强制协议化：

```
budget = contextWindow × 4 × turnBudgetRatio（默认 0.20）
```

---

## 9. 工具定义构建

### 9.1 三层工具注入（`ToolDefinitionBuilder`）

| Tier | 来源 | 说明 |
|------|------|------|
| Tier 1 | `toolRegistry.getBaseToolDefinitions()` | always-inject 基础工具 |
| Tier 2 | `toolRegistry.getToolDefinitionsByNames(state.activeSkillTools)` | skill-scoped 工具（仅 load_skill 激活后注入） |
| Tier 3 | `BuiltinToolDefinitions.all` | 元工具：finish / ask_user / delegate_tasks / load_skill |

### 9.2 Skill FIFO 驱逐

同一时刻只有一个 skill 的完整 body 在上下文中：
- `load_skill(A)` → 注入 A 的 tools + body
- `load_skill(B)` → 驱逐 A 的 tools，注入 B 的 tools + body
- `load_skill(A)` again → 不重复注入 body

### 9.3 动态 Enum 增强

当 skill 被激活时，`executeScript` 的 ToolDefinition 被动态替换，注入 `skillId` 和 `script` 的 enum 约束，防止 LLM 幻觉出不存在脚本名。

---

## 10. 配置体系

### 10.1 配置来源优先级

```
用户偏好（PreferencesStorage） > agent_config.json > 硬编码 Defaults
```

### 10.2 关键配置项

| 配置项 | 默认值 | 用户可覆盖 |
|--------|--------|-----------|
| `react.maxSteps` | 25 | 否 |
| `react.minSteps` | 2 | 是 |
| `react.stalledStepLimit` | 2 | 是 |
| `tool.defaultTimeoutMs` | 60,000 | 是 |
| `tool.longTimeoutMs` | 120,000 | 是 |
| `compressionThresholdRatio` | 0.50 | 是 |
| `compressionTargetRatio` | 0.20 | 是 |
| `protectLastN` | 20 | 是 |
| `observation.defaultMaxChars` | 6,000 | 是 |
| `observation.heavyMaxChars` | 2,000 | 是 |
| `parallel.enabled` | false | 是 |
| `parallel.maxConcurrency` | 4 | 是 |
| `delegation.maxDepth` | 1 | 是 |
| `delegation.maxChildren` | 4 | 否 |
| `tools.turnBudgetRatio` | 0.20 | 否 |
| `reflector.maxSkillBodyChars` | 4,000 | 是 |

---

## 11. 问题与改进建议

### 11.1 ToolCallRecord 缓存无 TTL

**现状**：`ReactLoopState.toolCallHistory` 在 ReAct 循环中只增不减，压缩后旧记录仍在。

**影响**：
- 长任务（25 轮迭代 × 多工具调用）时内存持续增长
- `ContextCompressor.compressByBudget()` 每次处理全量历史

**建议**：
- 压缩完成后裁剪 `toolCallHistory`，仅保留 `recentRecords` 对应的记录
- 或引入 `condensedRecords` 概念，已被摘要的记录替换为轻量版（只保留 sequence/toolName/toolCallId/success）

### 11.2 JSONL 事件存储无自动清理

**现状**：`jsonlEventStorage` 写入后无清理机制。

**影响**：长时间运行后磁盘空间问题。

**建议**：
- 增加 session 级 TTL（如 24 小时后自动清理）
- 或在 session 结束时标记，定期清理已结束的 session 数据
- 参考数据库的 WAL checkpoint 机制

### 11.3 System Prompt 缓存无 TTL

**现状**：`systemPromptCache` 纯 LRU，无 TTL。

**影响**：低频 session 的缓存可能长期占据内存。

**建议**：
- 添加基于时间的淘汰（如 30 分钟无访问则淘汰）
- 或在 session 结束时主动清理

### 11.4 PersonaProseRenderer 缓存策略粗暴

**现状**：超 32 条时全部清空。

**影响**：一个新角色会导致所有角色缓存重建。

**建议**：改为真正的 LRU（LinkedHashMap accessOrder=true）。

### 11.5 工具调用历史与消息历史双重存储

**现状**：`ReactLoopState.messages` 和 `toolCallHistory` 存在信息重叠——messages 中的 tool 消息包含了 toolCallHistory 中的 observation。

**影响**：同一数据存两份，压缩时需要同步处理两处。

**建议**：考虑以 `toolCallHistory` 为单一数据源，`messages` 仅在调用 LLM 前按需重建。

### 11.6 跨重启恢复的完整性

**现状**：重启后从 JSONL 恢复 APIMessage 和 summary，但 `toolCallHistory` 不恢复。

**影响**：压缩算法在重启后首次运行时无历史记录可压缩，可能导致比预期更多的 token 消耗。

**建议**：从 JSONL 恢复时重建 `toolCallHistory`（至少恢复 recentRecords 部分）。

---

## 附录：关键文件索引

| 文件 | 职责 |
|------|------|
| `react/ReactRunner.kt` | ReAct 单循环主引擎 |
| `react/ReactContextManager.kt` | 上下文压缩与消息重建 |
| `react/ReactLoopState.kt` | 循环可变状态 |
| `react/ContextSnapshot.kt` | 上下文快照数据类 |
| `react/ToolDefinitionBuilder.kt` | 工具列表构建 |
| `react/BuiltinToolHandler.kt` | 内建工具处理 |
| `react/LoopGuardrail.kt` | 循环护栏 |
| `react/ObservationSanitizer.kt` | Observation 净化 |
| `prompt/SystemPromptAssembler.kt` | System Prompt 十层组装 |
| `prompt/EphemeralLayerInjector.kt` | Ephemeral 层注入 |
| `prompt/PersonaProseRenderer.kt` | 角色散文渲染 |
| `context/ContextBudgetCalculator.kt` | 上下文预算计算 |
| `context/ToolCallRecord.kt` | 工具调用不可变记录 |
| `infra/ContextCompressor.kt` | 四阶段上下文压缩 |
| `infra/ObservationEnricher.kt` | 工具结果落盘+协议化 |
| `config/AgentConfigLoader.kt` | 配置加载 |
| `tool/TurnBudgetGuard.kt` | 单轮字符预算兜底 |
| `tool/ToolCircuitBreaker.kt` | 工具熔断器 |
| `tool/ToolArgsFingerprint.kt` | 工具参数指纹 |
| `skill/SkillInjector.kt` | Skill body 延迟注入 |
