# Chat — Planner-First Android Agent

基于 [Hermes Agent](https://hermesagent.org.cn/) 架构思想的 Android Kotlin AI Agent 应用。

## Agent 架构（Planner-First，2026-06 重构）

### 核心思想

**单 LLM 循环 + Skill 作为 prompt fragment + 工具，不再有 SubAgent 层级**。

```
User Message
   ↓
MessagePreprocessor.preprocess()   ← 情感分析 + KG + 危机检测
   ↓
buildContextSnapshot()             ← 聚合：role / personality / emotion / memory / KG / multimodal
   ↓
PlannerRunner.run(snapshot)
   ├─ SystemPromptAssembler        ← Hermes 10 层 system prompt（缓存友好，整轮不变）
   ├─ EphemeralLayerInjector       ← 当轮信号（user emotion / crisis / 焦点）注入到 user message
   └─ Loop (Hermes ReAct):
       ├─ llm.call(messages, tools)
       ├─ ToolDispatcher.dispatch(toolCall)
       │   ├─ Builtin meta-tools (finish / ask_user / delegate_tasks)
       │   └─ Real tools (local + MCP) → ToolExecutor.execute()
       ├─ Lazy SKILL.md body 注入（首次调用该 skill 工具时）
       └─ finish → 直接返回用户（不再走润色第二轮）
```

### 关键模块

| 模块 | 路径 | 职责 |
|------|------|------|
| `PlannerRunner` | `core/agent/planner/PlannerRunner.kt` | Hermes 单循环引擎 |
| `ContextSnapshot` | `core/agent/planner/ContextSnapshot.kt` | 一轮对话的完整上下文聚合 |
| `SystemPromptAssembler` | `core/agent/prompt/SystemPromptAssembler.kt` | Hermes 10 层 system prompt 组装 |
| `EphemeralLayerInjector` | `core/agent/prompt/EphemeralLayerInjector.kt` | 当轮 ephemeral 信号注入 user message |
| `PersonaProseRenderer` | `core/agent/prompt/PersonaProseRenderer.kt` | 角色 + 性格散文渲染 |
| `SkillRegistry` | `core/agent/skill/SkillRegistry.kt` | Skill 统一对外门面 |
| `SkillDefinition` | `core/agent/skill/SkillDefinition.kt` | Skill 不可变数据模型 |
| `SkillScope` | `core/agent/skill/SkillScope.kt` | 会话级 skill 可见范围 |
| `SkillInjector` | `core/agent/skill/SkillInjector.kt` | SKILL.md body lazy 注入 |
| `ToolDispatcher` | `core/agent/tool/ToolDispatcher.kt` | 工具调用统一分发 |
| `DelegateTasksScheduler` | `core/agent/tool/DelegateTasksScheduler.kt` | 并行子任务调度（Kahn 拓扑） |
| `BuiltinToolDefinitions` | `core/agent/tool/builtin/` | finish / ask_user / delegate_tasks 内建元工具 |
| `PromptCacheController` | `core/llm/PromptCacheController.kt` | Anthropic 显式 cache_control 控制 |
| `ContextSnapshot.systemPromptFingerprint()` | 同上 | 用于 prompt caching 失效判断的内容指纹 |

### Skill 系统

Skill 是 prompt fragment + tool registration 的组合，**不再是独立 agent**：

- **声明位置**：`app/src/main/assets/skills/<id>/SKILL.md`，frontmatter 含 `name / description / allowed-tools / metadata`
- **加载流程**：`AgentSkillLoader` 扫描 assets → `SkillRegistry` 适配为 `SkillDefinition` → 应用 `SkillScope` 过滤
- **注入策略**：
  - System prompt 只放 skill 摘要（`<available_skills>` 段，仅 name + description）
  - 首次调用该 skill 内的任何工具时，由 `SkillInjector` 把完整 SKILL.md body 作为 user message 追加到 history
  - 同一 skill 在本次会话内只注入一次

### 本地 MCP App 桥接（LocalMCPServer）

让本地反射工具也能复用现有 MCP App 渲染管线，在聊天界面返回交互式 HTML 面板：

- **入口**：`infra/cli/core/LocalToolCenter.callByMethodNameSuspend` 执行本地工具
- **桥接**：`core/protocol/local/LocalMCPServer.kt` 把本地工具暴露为进程内 MCP Server（`serverId = "local"`）
- **触发条件**：工具返回 `ToolStructuredResult`，且 `extra["uiResourceUri"] = "ui://local/<resource-id>"`
- **渲染**：`McpAppInterceptor` 产出 `McpAppArtifact` → `ChatViewModel` 创建 `ChatUiMessage(type = "MCP_APP")` → `MCPAppMessageViewHolder` 加载 WebView
- **资源加载**：`MCPManager.fetchUIResource("local", uri)` 短路到 `LocalMCPServer.readResource`，从 `assets/mcp-apps/<resource-id>.html` 读取
- **交互**：HTML 内通过 `window.MCPApps.callTool` 调用任意本地工具，结果经 `MCPAppsBridge` → `MCPManager.invokeTool("local", ...)` 回到 `LocalMCPServer`

当前已接入：`ScheduleTool`（定时提醒面板 `assets/mcp-apps/schedule-app.html`）。

### Prompt Caching

| Provider | 缓存方式 | 是否需要显式标记 |
|----------|----------|------------------|
| Anthropic | `cache_control: { type: ephemeral }` | 需要（`PromptCacheController.requiresExplicitMarking`） |
| DeepSeek | 磁盘自动缓存（持久数小时-数天） | 否，保证 system prompt 字节稳定即可 |
| OpenAI / OpenRouter | 自动 prefix matching | 否 |
| MiniMax / 智谱 | 自动 prefix matching | 否 |

可观测性：`LLMCallResult.cachedTokens` / `cacheHitRate` / `cacheCreatedTokens` 聚合三种 provider 风格。

### 上下文情感/记忆/人格集成

`ContextSnapshot` 聚合保留所有现有模块：
- `core/emotion/` 完整保留（BotEmotionState、BehaviorParams、BehaviorExecutionEngine）
- `core/personality/` 完整保留（PersonalityProfileBuilder、RolePersonalityConfig 等）
- `core/memory/` 完整保留（SlidingWindowMemory、AgentMemoryRepository、ToolContextManager）

整合到 system prompt 的策略：
- **冻结快照层**（system prompt 段，整轮不变，prompt caching 友好）：角色 / 性格散文 / 心情快照 / 关系画像 / 长期记忆 / 时间位置
- **Ephemeral 层**（注入到 user message 前缀，不进缓存）：用户即时情感 / 危机标志 / KG 当轮检索 / 对话焦点 / 多模态附件

## 模块结构

```
app/src/main/java/com/example/chat/
├── core/
│   ├── agent/
│   │   ├── planner/           # ★ Planner-First 新引擎
│   │   ├── prompt/            # ★ Hermes prompt assembly
│   │   ├── skill/             # Skill 系统（SkillDefinition / Registry / Scope / Injector）
│   │   ├── tool/              # ToolDispatcher / DelegateTasksScheduler / builtin meta-tools
│   │   ├── context/           # ToolCallRecord（替代旧 ReActStep 的输入类型）
│   │   ├── orchestrator/      # ⚠️ 旧 OrchestratorAgent（不再被主路径调用，待清理）
│   │   ├── sub/               # ⚠️ 旧 SubAgent（不再被调用，待清理）
│   │   ├── gateway/           # ⚠️ 旧 AgentGateway（不再被调用，待清理）
│   │   └── infra/             # tracer / FailureDetector / HumanAssist / ContextCompressor
│   ├── chat/
│   │   ├── AgentChatCoordinator.kt   # ★ 主入口，构造 ContextSnapshot 并调用 PlannerRunner
│   │   └── MessagePreprocessor.kt    # 情感分析 + KG（保留）
│   ├── emotion/               # 完整保留
│   ├── personality/           # 完整保留
│   ├── memory/                # 完整保留
│   ├── llm/                   # LLMCaller + PromptCacheController
│   └── response/              # ⚠️ RolePersonalizerResponse 不再被调用，待清理
└── ...
```

## 未完成事项（后续阶段）

本次重构覆盖了核心目标，但仍有清理与优化工作可在新引擎稳定后做：

- **阶段 D**：把 FailureDetector / ContinuationManager 完整迁移到接受 `ToolCallRecord`（已建数据类，未接通）
- **阶段 F+J**：删除旧 `core/agent/sub/`、`core/agent/gateway/`、`core/agent/orchestrator/` 中已废弃的文件，删除 `RolePersonalizerResponse` 整个润色层
- **阶段 M**：iteration budget 70%/90%/100% 渐进式提示
- **阶段 N**：Android 性能优化（Baseline Profile / DataStore 替代 SharedPreferences / TypeToken 缓存 / OkHttp 连接池）
- 旧测试需要适配：`OrchestratorPlannerToolCallRetryTest` 等针对旧 Planner 的测试应改为 PlannerRunner 单测

## Git 流程

- 主分支：`main`
- 任务分支：`task/planner-first-refactor-<timestamp>`
- 编码规范见 `.claude/CLAUDE.md`
- LocalTool 编写规范：所有耗时操作必须 `suspend` + `withContext(Dispatchers.IO)`，**禁止** `runBlocking`
