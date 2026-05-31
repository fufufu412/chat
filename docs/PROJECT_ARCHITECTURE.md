# Chat 项目架构说明

## 项目概述

Chat 是一个基于 Android 平台的 AI 智能助手应用，集成了完整的 Agent 编排系统、MCP (Model Context Protocol) 协议支持、多模态交互能力（语音、图像、文件）以及丰富的本地工具执行框架。

### 技术栈

- **语言**: Kotlin + Java
- **架构模式**: MVVM + Clean Architecture
- **依赖注入**: Hilt
- **数据库**: Room
- **异步处理**: Kotlin Coroutines + Flow
- **网络请求**: OkHttp + Retrofit (自定义封装)
- **WebView**: Android WebView + MCP Apps 协议扩展

---

## 目录结构

```
com/example/chat/
├── ChatApplication.kt          # 应用入口类 (Hilt 入口点)
│
├── core/                       # 核心业务层
│   ├── agent/                  # Agent 智能体框架 (核心)
│   │   ├── orchestrator/       # 主编排器 (Planner/Executor/Reviewer)
│   │   ├── gateway/            # 网关层 (协议检测/验证/路由)
│   │   ├── protocol/           # 协议层 (Markdown V1 / ToolCall V2)
│   │   ├── model/              # 数据模型 (AgentAction/Input/Output)
│   │   ├── tool/               # 工具执行 (注册/执行/熔断/风险评估)
│   │   ├── skill/              # 技能系统 (加载/注册/MCP技能生成)
│   │   ├── sub/                # 子Agent系统 (状态机/DAG执行/预算控制)
│   │   ├── interceptor/        # 拦截器链 (Token追踪等)
│   │   ├── infra/              # 基础设施 (上下文压缩/停止信号/评审器)
│   │   └── parser/             # 解析器 (协议检测/参数解析)
│   │   └── humanassist/        # 人工辅助 (失败检测/辅助模式)
│   │
│   ├── chat/                   # 聊天编排模块
│   │   ├── ChatOrchestrator.kt # 聊天业务总编排
│   │   ├── ChatCoordinator.kt  # 协调器接口
│   │   └── ReActChatCoordinator.kt # ReAct模式实现
│   │
│   ├── emotion/                # 情绪系统模块
│   │   ├── analyzer/           # 情绪上下文分析
│   │   ├── behavior/           # 行为状态机
│   │   ├── manager/            # 情绪管理器
│   │   ├── model/              # 情绪数据模型
│   │   ├── sticker/            # 表情包选择器
│   │   └── strategy/           # 情绪响应策略
│   │
│   ├── memory/                 # 记忆系统模块
│   │   ├── ChatMemory.kt       # 聊天记忆管理
│   │   ├── ContextManager.kt   # 上下文管理器
│   │   ├── MemoryApiClient.kt  # 记忆API客户端
│   │   └── ToolContextManager.kt # 工具上下文管理
│   │
│   ├── personality/            # 人格系统模块
│   │   ├── model/              # 人格数据模型
│   │   ├── PersonalityParser.kt    # 配置解析器
│   │   ├── PersonalityPromptBuilder.kt # 提示词构建
│   │   └── RoleTemplates.kt    # 角色模板
│   │
│   ├── prompt/                 # 提示词运行时
│   │   ├── PromptRuntime.kt    # 模板引擎
│   │   ├── PromptRenderCache.kt    # 渲染缓存
│   │   ├── AgentPromptRuntime.kt   # Agent专用运行时
│   │   └── PromptVariableResolver.kt # 变量解析器
│   │
│   ├── protocol/               # 协议层 (MCP)
│   │   ├── MCPManager.kt       # MCP服务器管理
│   │   ├── MCPModels.kt        # MCP数据模型
│   │   ├── mcpapps/            # MCP Apps UI扩展
│   │   │   ├── MCPAppsRenderer.kt  # WebView渲染管理
│   │   │   ├── MCPAppsBridge.kt    # JS桥接层
│   │   │   ├── MCPAppsWebViewPool.kt # WebView预热池
│   │   │   ├── MCPAppsUICache.kt   # UI资源缓存
│   │   │   └── MCPAppsConfig.kt    # WebView安全配置
│   │
│   ├── response/               # 响应生成模块
│   │   ├── DefaultResponseGenerator.kt # 响应生成器
│   │   ├── ToolExecutionHandler.kt    # 工具执行处理
│   │   ├── AgentSummarizer.kt # Agent输出摘要器
│   │   └── ImagePromptEnhancer.kt    # 图像提示词增强
│   │
│   ├── role/                   # 角色管理模块
│   ├── session/                # 会话管理模块
│   ├── task/                   # 任务系统模块
│   ├── message/                # 消息处理模块
│   ├── media/                  # 媒体管理模块
│   └── wakeword/               # 唤醒词配置
│
├── infra/                      # 基础设施层
│   ├── llm/                    # LLM连接器
│   │   ├── LLMConnector.kt     # 连接器接口
│   │   ├── LLMProviderFactory.kt # Provider工厂
│   │   ├── providers/          # 多Provider实现
│   │   │   ├── OpenAIProvider.kt
│   │   │   ├── AnthropicProvider.kt
│   │   │   ├── DeepSeekProvider.kt
│   │   │   ├── QwenProvider.kt
│   │   │   ├── DoubaoProvider.kt
│   │   │   └── LocalProvider.kt
│   │
│   ├── cli/                    # CLI工具框架 (本地工具)
│   │   ├── tools/              # 工具实现
│   │   │   ├── DeviceTool.kt   # 设备控制
│   │   │   ├── AccessibilityTool.kt # 无障碍UI操作
│   │   │   ├── ScreenshotTool.kt
│   │   │   ├── NetworkTool.kt
│   │   │   ├── ShellTool.kt
│   │   │   ├── AppTool.kt
│   │   │   ├── ScheduleTool.kt
│   │   │   ├── VisionTool.kt
│   │   │   ├── ImageGenerateTool.kt
│   │   │   └── HumanAssistTool.kt
│   │   ├── core/               # 核心框架
│   │   │   ├── LocalToolCenter.kt  # 工具调用中心
│   │   │   ├── ToolInvoker.kt      # 工具调用器
│   │   │   └── LocalToolProvider.kt # 工具定义提供
│   │   ├── security/           # 安全验证
│   │   │   ├── SecurityValidator.kt
│   │   │   └── UITreeSecurityFilter.kt
│   │   └── anno/               # 注解
│   │
│   ├── asr/                    # 语音识别服务
│   ├── tts/                    # 语音合成服务
│   ├── realtime/               # 实时语音服务
│   ├── storage/                # 数据持久化 (Room)
│   ├── scheduler/              # 调度系统
│   ├── service/                # 后台服务
│   ├── image/                  # 图像生成服务
│   ├── location/               # 位置服务
│   ├── notification/           # 通知系统
│   ├── logging/                # 日志系统
│   ├── vad/                    # 语音活动检测
│   ├── speaker/                # 说话人识别
│   ├── wakeword/               # 唤醒词服务
│   ├── worker/                 # WorkManager任务
│   ├── utils/                  # 工具类
│   └── cache/                  # 缓存组件
│
├── di/                         # 依赖注入模块
│   └── AppModule.kt            # 主要依赖提供
│
└── ui/                         # 用户界面层
    ├── chat/                   # 聊天界面
    │   ├── ChatActivity.kt     # 主聊天Activity
    │   ├── ChatViewModel.kt    # 聊天视图模型
    │   ├── ChatUiState.kt      # UI状态模型
    │   ├── adapter/            # 消息列表适配器
    │   └── widget/             # 自定义控件
    │
    ├── splash/                 # 启动页
    ├── role/                   # 角色配置界面
    ├── settings/               # 设置界面
    ├── floating/               # 悬浮窗组件
    ├── mcp/                    # MCP管理界面
    └── ...                     # 其他功能界面
```

---

## Agent 架构详解

### 1. 三层编排架构

Agent 系统采用 **Planner → Executor → Reviewer** 三层分离架构：

```
┌─────────────────────────────────────────────────────────────────┐
│                    OrchestratorAgent                             │
│                    (主编排器)                                     │
├─────────────────────────────────────────────────────────────────┤
│                                                                  │
│  ┌──────────────────┐ ┌──────────────────┐ ┌──────────────────┐│
│  │    Planner       │ │    Executor      │ │    Reviewer      ││
│  │  Orchestrator    │ │  Orchestrator    │ │  Orchestrator    ││
│  │    Planner       │ │    Executor      │ │    Reviewer      ││
│  ├──────────────────┤ ├──────────────────┤ ├──────────────────┤│
│  │ 批量生成执行计划  │ │ 按计划逐步执行   │ │ 评审执行结果     ││
│  │                  │ │                  │ │                  ││
│  │ - 上下文压缩     │ │ - 路由分发       │ │ - 记录执行结果   ││
│  │ - LLM规划调用    │ │ - 子Agent调用    │ │ - 终止条件检测   ││
│  │ - 协议解码       │ │ - 工具执行       │ │ - 失败触发Replan ││
│  │ - ExecutionPlan  │ │ - Gateway处理    │ │                  ││
│  └──────────────────┘ └──────────────────┘ └──────────────────┘│
│                                                                  │
└─────────────────────────────────────────────────────────────────┘
```

#### Planner 层 - 规划器

**职责**: 批量生成执行计划，减少规划延迟

**核心文件**: `core/agent/orchestrator/OrchestratorPlanner.kt`

```kotlin
class OrchestratorPlanner(
    private val promptBuilder: OrchestratorPromptBuilder,
    private val llmCaller: AgentLLMCaller,
    private val protocol: PlannerToolCallProtocol
) {
    suspend fun planBatch(
        systemPrompt: String,
        userPrompt: String,
        tools: List<ToolDefinition>
    ): ExecutionPlan
}
```

**输出模型**: `ExecutionPlan`
```kotlin
data class ExecutionPlan(
    val thought: String?,           // 总体思考
    val confidence: Float?,         // 置信度
    val steps: List<PlannedStep>,   // 执行步骤列表
    val isDirectFinish: Boolean,    // 是否直接完成
    val finalAnswer: String?        // 直接完成的答案
)

data class PlannedStep(
    val stepIndex: Int,
    val thought: String?,
    val action: RequestAction       // SpawnAgent/Finish/AskUser等
)
```

#### Executor 层 - 执行器

**职责**: 按计划逐步执行，处理各类动作

**核心文件**: `core/agent/orchestrator/OrchestratorExecutor.kt`

**动作路由**:
- `SpawnAgent` → SpawnAgentHandler → SubAgentSpawner.spawn()
- `SpawnParallel` → SpawnParallelHandler → DAG并行执行
- `Finish` → FinishHandler → 直接返回结果
- `AskUser` → AskUserHandler → 返回用户问题

#### Reviewer 层 - 评审器

**职责**: 评审执行结果，决定是否需要重新规划

**核心文件**: `core/agent/orchestrator/OrchestratorReviewer.kt`

**终止条件检测**:
```kotlin
class TerminationChecker {
    fun check(stepCount: Int, maxSteps: Int, recentProgress: Boolean): TerminationReason {
        // MAX_ITERATIONS: 达到最大步数，但有进展时可弹性扩展 (+3步，最多2次)
        // BUDGET_EXHAUSTED: Token预算耗尽
        // TIMEOUT: 执行超时
        // STUCK: 无进展停滞
        // SUCCESS: 正常完成
    }
}
```

---

### 2. 协议层设计

Agent 支持多种输出协议，采用策略模式实现：

#### 协议接口

```kotlin
interface AgentProtocol {
    val version: String
    
    fun decode(llmOutput: String): AgentRequest?
    fun decodeToolCalls(toolCalls: List<ToolCall>, thought: String?): AgentRequest?
    fun formatInstructions(): String
    fun toolDefinitions(): List<ToolDefinition>?
    fun encodeResponse(response: AgentResponse): String
    fun promptContribution(): String
    fun formatOutputSection(maxSteps: Int): String
    fun decodeToResult(toolCalls: List<ToolCall>?, content: String): DecodeResult?
}
```

#### 协议实现

| 协议 | 版本标识 | 说明 |
|------|----------|------|
| `MarkdownV1Protocol` | `markdown-v1` | Markdown文本格式输出，支持内嵌代码块工具调用 |
| `ToolCallV2Protocol` | `toolcall-v2` | OpenAI Function Calling原生格式 |
| `PlannerToolCallProtocol` | `planner-toolcall-v2` | Planner专用批量规划协议，支持多步骤一次性输出 |

#### 协议注册表

```kotlin
object ProtocolRegistry {
    private val protocols = linkedMapOf<String, AgentProtocol>()
    
    fun register(protocol: AgentProtocol)
    fun get(version: String): AgentProtocol?
    fun current(): AgentProtocol
    fun autoDetect(llmOutput: String): Pair<AgentProtocol, AgentRequest>?
}
```

---

### 3. 子Agent系统

子Agent采用状态机驱动执行：

#### 状态定义

```kotlin
enum class SubAgentState {
    CREATED,        // 初始状态
    PLANNING,       // LLM调用阶段
    EXECUTING,      // 工具执行阶段
    REVIEWING,      // 结果审阅阶段
    CHECKPOINTED,   // 检查点保存
    RECOVERING,     // 恢复中
    WAITING_USER,   // 等待用户输入
    FINISHED,       // 完成
    FAILED,         // 失败
    TIMEOUT,        // 超时
    MAX_ITERATIONS, // 达到最大迭代
    BUDGET_EXHAUSTED // 预算耗尽
}
```

#### 状态机执行器

**核心文件**: `core/agent/sub/statemachine/SubAgentStatefulExecutor.kt`

**特性**:
- 检查点管理 (`CheckpointManager`)
- 预算控制 (`BudgetController`)
- 弹性扩展（有进展时+3步，最多2次）
- 消息历史管理 (`MessageHistoryManager`)

#### DAG批量执行器

**核心文件**: `core/agent/sub/ToolDAGExecutor.kt`

支持工具调用依赖拓扑：
- 无依赖节点并行执行
- 有依赖节点等待前置完成
- 依赖结果可通过 `dependsOn.output.xxx` 引用

---

### 4. 工具执行框架

#### ToolRegistry - 工具注册表

```kotlin
@Singleton
class ToolRegistry {
    fun getAllToolDefinitions(): List<ToolDefinition> {
        // 合并本地工具 + MCP工具
        return LocalToolProvider.getLocalTools() + mcpManager.getEnabledToolDefinitions()
    }
}
```

#### ToolExecutor - 工具执行器

**核心文件**: `core/agent/tool/ToolExecutor.kt`

**安全机制**:
1. **熔断器保护**: 连续失败后熔断，避免无效调用
2. **风险评估**: 高风险操作自动阻断
3. **设备操作互斥**: 写操作使用 `Mutex` 保证排他性
4. **写操作延迟**: 设备操作后等待UI稳定

```kotlin
class ToolExecutor {
    private val deviceMutex = Mutex()
    private val deviceWriteTools = setOf("tap", "longPress", "inputText", "swipe", ...)
    
    suspend fun execute(toolName: String, args: Map<String, Any?>, sessionId: String): ToolExecuteResult {
        // 1. 熔断检查
        // 2. 风险评估
        // 3. 分发执行 (本地/MCP)
        // 4. 设备写操作延迟
        // 5. 熔断器记录
        // 6. Emoji过滤
    }
}
```

#### 本地工具注册

本地工具通过 KSP (Kotlin Symbol Processing) 在编译期自动生成注册代码：

```kotlin
// 工具类示例
class DeviceTool(private val context: Context) {
    @ToolMethod
    @ToolParam("x", "点击位置X坐标")
    @ToolParam("y", "点击位置Y坐标")
    suspend fun tap(x: Int, y: Int): String { ... }
}
```

KSP 处理器生成 `GeneratedToolRegistryBridge`，`LocalToolProvider` 从中加载工具定义。

---

### 5. Prompt构建系统

#### AgentPromptRuntime - Agent专用Prompt运行时

**核心文件**: `core/prompt/AgentPromptRuntime.kt`

```kotlin
@Singleton
class AgentPromptRuntime {
    companion object {
        const val AGENT_SUMMARIZE = "agent_summarize"          // 结果归纳模板
        const val ORCHESTRATOR_SYSTEM = "orchestrator_system"  // 编排器系统模板
    }
    
    fun renderSummarizePrompt(role, reactResult, ...): String
    fun renderOrchestratorPrompt(role, capabilityDescriptions, ...): String
}
```

#### Skill加载器

**核心文件**: `core/agent/skill/AgentSkillLoader.kt`

Skill 文件格式 (assets/skills/*.md):
```yaml
---
id: device_control_agent
name: 设备操控指南
domain: local
triggerKeywords: [屏幕, 点击, 搜索]
priority: 10
appendable: true
capabilitySummary: 操控手机执行点击、滑动、输入等操作
toolNames: [captureScreen, getUITree, tap, swipe, ...]
---
# 正文内容...
```

#### 上下文压缩

**核心文件**: `core/agent/orchestrator/OrchestratorPromptBuilder.kt`

分层压缩策略：
```kotlin
data class CompressedContext(
    val summaryLine: String?,            // 最早期单行摘要
    val condensedSteps: List<ReActStep>, // 中间精简步骤
    val recentSteps: List<ReActStep>     // 最近完整步骤
)
```

---

### 6. Agent网关层

AgentGateway 作为 Agent 的统一入口：

**核心文件**: `core/agent/gateway/AgentGateway.kt`

处理流程：
```
process(llmOutput, sessionId, ...)
    ↓
1. 协议自动检测 → ProtocolRegistry.autoDetect()
    ↓
2. Schema验证 → RequestValidator.validate()
    ↓
3. Handler路由 → ActionRouter.route()
    ↓
4. 响应格式化 → ResponseFormatter.format()
    ↓
GatewayResult.Success/GatewayResult.Error
```

---

## MCP App 协议详解

### 1. 协议概述

MCP Apps 是基于 MCP (Model Context Protocol) 协议的 UI 扩展实现，允许 MCP 服务器提供交互式 HTML UI，在 Android WebView 中渲染并与原生代码双向通信。

### 2. 核心组件

```
┌──────────────────────────────────────────────────────────────────┐
│                        MCP Apps 协议栈                           │
├──────────────────────────────────────────────────────────────────┤
│  MCPAppsProtocol.kt     - JSON-RPC 消息定义                       │
│  MCPAppsBridge.kt       - WebView <-> Kotlin 桥接层              │
│  MCPAppsRenderer.kt     - WebView 生命周期管理 & UI 渲染          │
│  MCPAppsConfig.kt       - WebView 配置 & 安全策略 & Runtime 注入  │
│  MCPAppsUICache.kt      - HTML 内容 LRU 缓存                      │
│  MCPAppsWebViewPool.kt  - WebView 预热池（V8 引擎预热）           │
├──────────────────────────────────────────────────────────────────┤
│                        依赖层                                    │
│  MCPManager.kt          - MCP 服务器连接 & 工具调用               │
│  MCPModels.kt           - 数据模型定义                           │
└──────────────────────────────────────────────────────────────────┘
```

### 3. WebView通信机制

#### JavaScript -> Kotlin

通过 `addJavascriptInterface` 注入 Bridge 对象：

```kotlin
webView.addJavascriptInterface(bridge, "MCPAppsHost")
```

JavaScript调用：
```javascript
window.MCPAppsHost.postMessage(JSON.stringify({
    jsonrpc: "2.0",
    id: "req-123",
    method: "tools/call",
    params: { name: "move_left", arguments: {} }
}));
```

#### Kotlin -> JavaScript

使用 CustomEvent 避免消息循环：

```kotlin
private fun sendToWebView(webView: WebView, json: String) {
    val js = """
        (function() {
            var msg = JSON.parse($safeJsonStr);
            var event = new CustomEvent('mcp-apps-host-message', { detail: msg });
            window.dispatchEvent(event);
        })();
    """
    webView.evaluateJavascript(js, null)
}
```

### 4. 支持的方法

#### Guest -> Host (WebView -> Kotlin)

| 方法 | 说明 |
|------|------|
| `ui/initialize` | SDK初始化，返回Host能力声明 |
| `tools/call` | 调用MCP工具 |
| `ui/message` | 自定义消息 |
| `ui/open-link` | 打开外链 |
| `ui/request-display-mode` | 请求显示模式 |
| `ui/download-file` | 下载文件 |
| `ui/update-model-context` | 更新模型上下文 |
| `notifications/message` | 发送通知 |

#### Host -> Guest (Kotlin -> WebView)

| 方法 | 说明 |
|------|------|
| `ui/notifications/tool-input` | 工具开始执行通知 |
| `ui/notifications/tool-result` | 工具执行结果 |
| `ui/resource-teardown` | 资源销毁 |
| `ui/notifications/initialized` | 初始化完成 |

### 5. WebView生命周期

```
创建阶段:
  MCPAppsWebViewPool.acquire() → 获取预热WebView
  setupWebView() → 配置 + 注入Bridge
  loadUIResource() → 加载HTML内容

运行阶段:
  onPageCommitVisible → Layer1: 原生首帧绘制完成
  sandbox-resource-ready → Layer2: JS Runtime首帧就绪
  ui/notifications/initialized → SDK初始化完成
  三重条件满足 → 补发缓存的toolInput/toolResult

销毁阶段:
  destroyWebView() → 清理状态
  MCPAppsWebViewPool.release() → 归还预热池
```

### 6. 安全机制

#### WebView安全配置

```kotlin
webView.settings.apply {
    allowFileAccess = false                           // 禁止文件访问
    allowFileAccessFromFileURLs = false               // 禁止file://跨域
    allowUniversalAccessFromFileURLs = false
    allowContentAccess = false                        // 禁止ContentProvider访问
    javaScriptCanOpenWindowsAutomatically = false     // 禁止JS打开窗口
    mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
}
```

#### Content Security Policy (CSP)

```kotlin
private fun generateCSPContent(): String {
    return """
        default-src 'self' 'unsafe-inline' 'unsafe-eval' blob: data:;
        img-src 'self' data: blob: https: http:;
        connect-src 'self' https: http: wss: ws:;
        font-src 'self' data: https://fonts.googleapis.com https://fonts.gstatic.com;
        style-src 'self' 'unsafe-inline' https://fonts.googleapis.com;
        script-src 'self' 'unsafe-inline' 'unsafe-eval' blob: data: https:;
    """
}
```

#### 错误信息脱敏

```kotlin
private fun sanitizeErrorMessage(error: String?): String {
    // 移除URL（可能包含token）
    // 移除token前缀 (Bearer/key/secret)
    // 移除IP地址
    // 移除JSON敏感字段
}
```

#### localStorage隔离

通过 `instanceId` 生成唯一origin，实现不同实例间的隔离：

```kotlin
private fun toOriginHostname(instanceId: String): String {
    val hex = instanceId.toByteArray(Charsets.UTF_8).joinToString("") { "%02x".format(it) }
    return "mcpapp-$hex.internal"
}
```

### 7. 工具调用流程

```
Claude tool_use
    ↓
MCPAppsRenderer.notifyToolInput()
    └── bridge.notifyToolInput()
        └── evaluateJavascript() -> ui/notifications/tool-input
    ↓
MCPManager.invokeTool()
    └── 自动注入sessionId
    └── 发送JSON-RPC请求到MCP服务器
    └── 解析响应
    ↓
MCPAppsRenderer.notifyToolResult()
    └── 提取structuredContent
    └── bridge.notifyToolResult()
        └── evaluateJavascript() -> ui/notifications/tool-result
```

---

## 本地工具框架详解

### 1. 工具分类

| 工具类 | 文件 | 功能 |
|--------|------|------|
| `DeviceTool` | `infra/cli/tools/DeviceTool.kt` | 设备控制（点击、滑动、输入） |
| `AccessibilityTool` | `infra/cli/tools/AccessibilityTool.kt` | 无障碍服务UI操作 |
| `ScreenshotTool` | `infra/cli/tools/ScreenshotTool.kt` | 截图 |
| `NetworkTool` | `infra/cli/tools/NetworkTool.kt` | 网络请求 |
| `SystemTool` | `infra/cli/tools/SystemTool.kt` | 系统信息 |
| `AppTool` | `infra/cli/tools/AppTool.kt` | 应用管理 |
| `ShellTool` | `infra/cli/tools/ShellTool.kt` | Shell命令执行 |
| `ScheduleTool` | `infra/cli/tools/ScheduleTool.kt` | 定时任务 |
| `VisionTool` | `infra/cli/tools/VisionTool.kt` | 视觉分析 |
| `ImageGenerateTool` | `infra/cli/tools/ImageGenerateTool.kt` | 图片生成 |
| `HumanAssistTool` | `infra/cli/tools/HumanAssistTool.kt` | 人工协助 |

### 2. 工具调用机制

#### ToolInvoker - 反射调用器

**核心文件**: `infra/cli/core/ToolInvoker.kt`

```kotlin
class ToolInvoker(private val toolInstance: Any) {
    // 普通方法调用
    fun invoke(methodName: String, params: Map<String, Any?>): String
    
    // suspend函数调用
    suspend fun invokeSuspend(methodName: String, params: Map<String, Any?>): String
    
    // 自动检测方法类型（通过Continuation参数）
    private fun isSuspendFunction(method: Method): Boolean
}
```

#### LocalToolCenter - 工具调用中心

**核心文件**: `infra/cli/core/LocalToolCenter.kt`

```kotlin
@Singleton
class LocalToolCenter {
    // 按方法名调用
    fun callByMethodName(toolName: String, methodName: String, paramsJson: String): String
    
    // suspend版本
    suspend fun callByMethodNameSuspend(toolName: String, methodName: String, paramsJson: String): String
}
```

### 3. 安全机制

#### SecurityValidator - 参数安全验证

```kotlin
class SecurityValidator {
    fun validate(toolName: String, params: Map<String, Any?>): ValidationResult
    
    // 检查危险操作授权
    // 检查敏感信息过滤
}
```

#### UITreeSecurityFilter - UI树安全过滤

```kotlin
class UITreeSecurityFilter {
    fun filter(uiTree: String): String {
        // 过滤敏感应用（如银行应用）
        // 过滤敏感字段（密码、账号）
        // 过滤包名信息
    }
}
```

---

## LLM连接器详解

### 1. 多Provider支持

| Provider | 实现类 | 特性 |
|----------|--------|------|
| OpenAI | `OpenAIProvider.kt` | GPT系列模型，支持Function Calling |
| Anthropic | `AnthropicProvider.kt` | Claude系列模型，支持Tool Use |
| DeepSeek | `DeepSeekProvider.kt` | DeepSeek模型 |
| Qwen | `QwenProvider.kt` | 通义千问模型 |
| Doubao | `DoubaoProvider.kt` | 字节豆包模型 |
| Local | `LocalProvider.kt` | 本地模型（Ollama等） |

### 2. AgentLLMCaller - Agent专用LLM调用器

**核心文件**: `core/agent/infra/AgentLLMCaller.kt`

```kotlin
@Singleton
class AgentLLMCaller {
    data class LLMCallResult(
        val content: String,
        val tokensUsed: Int,
        val promptTokens: Int,
        val completionTokens: Int,
        val toolCalls: List<ToolCall>?,
        val finishReason: String?
    )
    
    suspend fun call(systemPrompt, userPrompt, tools?, maxTokens, callerTag): LLMCallResult?
    suspend fun callWithMessages(messages, tools?, maxTokens, callerTag): LLMCallResult?
}
```

**特性**:
- Provider缓存（避免重复创建连接器）
- 拦截器链（前置/后置拦截，如Token追踪）
- Thinking标签剥离
- 默认MaxTokens配置

---

## UI层设计

### 1. ChatViewModel架构

采用Controller委托模式：

```kotlin
@HiltViewModel
class ChatViewModel(
    private val orchestrator: ChatOrchestrator,    // 业务编排
    private val mcpController: McpController,      // MCP工具状态
    private val mediaController: MediaController,  // 媒体状态
    private val botEmotionManager: BotEmotionManager,  // 情绪管理
    private val ttsService: TTSService,            // TTS服务
    private val backgroundTaskExecutor: BackgroundTaskExecutor  // 后台任务
)
```

### 2. UI状态模型

```kotlin
data class ChatUiState(
    val messages: List<ChatUiMessage>,
    val isLoading: Boolean,
    val isTyping: Boolean,
    val currentRole: BotRole?,
    val sessionId: String,
    val currentToolCalls: List<ToolCallInfo>,
    val isWaitingForToolResults: Boolean,
    val botEmotionState: BotEmotionState,
    // ...
)
```

### 3. 消息ViewHolder类型

| ViewHolder | 用途 |
|------------|------|
| `UserMessageViewHolder` | 用户消息 |
| `BotMessageViewHolder` | Bot消息（Markdown渲染） |
| `VoiceMessageViewHolder` | 语音消息 |
| `ImageGenLoadingViewHolder` | 图片生成加载中 |
| `MCPAppMessageViewHolder` | MCP App WebView消息 |
| `FileMessageViewHolder` | 文件消息 |

---

## 数据层设计

### 1. Room数据库

**核心文件**: `infra/storage/ChatDatabase.kt`

版本: 23

主要实体：
| 实体 | 功能 |
|------|------|
| `MessageEntity` | 消息存储 |
| `SessionEntity` | 会话存储（含草稿） |
| `RoleEntity` | 角色配置 |
| `CalendarEventEntity` | 日历事件 |
| `TaskRuleEntity` | 定时任务规则 |
| `KnowledgeEntity` | 知识图谱实体 |
| `MessageLogEntity` | HTTP请求/响应日志 |
| `TokenUsageEntity` | Token用量统计 |

### 2. 会话管理器

```kotlin
interface SessionManager {
    val currentSessionId: StateFlow<String>
    val currentRole: StateFlow<BotRole?>
    
    suspend fun initializeSessionForRole(roleId: String): Result<String>
    suspend fun switchRole(roleId: String): Result<String>
    fun observeMessages(sessionId: String): Flow<List<ChatUiMessage>>
    
    // 草稿功能
    suspend fun saveDraft(sessionId: String, draftText: String)
    suspend fun getDraft(sessionId: String): String?
}
```

---

## 情绪系统设计

### 1. 情绪模型

```kotlin
data class BotEmotionState(
    val primaryEmotion: EmotionType,      // 主要情绪
    val intensity: Float,                  // 强度 (0-1)
    val secondaryEmotions: List<EmotionType>, // 次要情绪
    val reason: String?,                   // 原因
    val behavior: BehaviorState?           // 行为状态
)

enum class EmotionType {
    HAPPY, SAD, ANGRY, FEARFUL, SURPRISED, DISGUSTED, 
    NEUTRAL, EXCITED, CALM, ANXIOUS, CONFUSED, ...
}
```

### 2. 行为状态机

**核心文件**: `core/emotion/behavior/BehaviorStateMachine.kt`

支持行为：
- 显示表情包
- 语音语气变化
- 动画效果
- 特殊回复模式

---

## 记忆系统设计

### 1. ChatMemory - 聊天记忆管理

```kotlin
class ChatMemory {
    // 上下文管理
    fun addMessage(message: ChatMessage)
    fun getRecentContext(maxMessages: Int): List<ChatMessage>
    
    // 搜索功能
    fun search(query: String): List<MemoryFragment>
}
```

### 2. ToolContextManager - 工具上下文管理

**核心文件**: `core/memory/ToolContextManager.kt`

管理工具执行过程中的上下文信息，如：
- 当前UI状态快照
- 设备状态
- 位置信息
- 时间上下文

---

## 依赖注入配置

### AppModule

**核心文件**: `di/AppModule.kt`

提供所有核心组件的依赖：
- Core层组件（Orchestrator、Manager）
- Infra层组件（LLMConnector、Storage、Service）
- Provider实例

---

## 应用初始化流程

**ChatApplication.kt** 入口点：

```kotlin
override fun onCreate() {
    // 1. UITreeSecurityFilter初始化
    UITreeSecurityFilter.init(this)
    
    // 2. WebView池预热
    MCPAppsWebViewPool.warmUp(this)
    
    // 3. 通知渠道创建
    NotificationHelper.createNotificationChannels(this)
    
    // 4. 后台服务启动
    _serviceManager.startService()
    _serviceManager.startFitnessService()
    _serviceManager.scheduleAllTasks()
    
    // 5. 日程调度（可选）
    if (aiDailyItineraryEnabled) {
        DailyItineraryScheduler.schedule(this)
    }
    
    // 6. Shizuku权限初始化
    initShizuku()
    
    // 7. MCP生命周期监听
    ProcessLifecycleOwner.get().lifecycle.addObserver(...)
}
```

---

## 关键设计亮点

1. **三层分离架构**: Planner/Executor/Reviewer职责清晰分离，批量规划减少延迟
2. **协议抽象**: Markdown与ToolCall协议可插拔切换，支持多版本共存和自动检测
3. **状态机驱动**: SubAgent显式状态管理，支持检查点、预算控制、弹性扩展
4. **上下文智能压缩**: 分层压缩策略，Token预算精确管理
5. **工具安全保障**: 熔断器、风险评估、设备操作互斥锁、写操作延迟
6. **Skill文件化**: YAML frontmatter元数据 + Markdown正文，支持动态注册
7. **拦截器链**: LLM调用前置/后置拦截，支持Token追踪等扩展
8. **WebView安全**: CSP策略、URL拦截、错误脱敏、localStorage隔离
9. **WebView池化**: 预热池优化冷启动，多实例支持
10. **多LLM Provider**: 统一接口，支持OpenAI、Claude、DeepSeek、Qwen、Doubao等

---

## 扩展阅读

相关设计文档：
- `docs/design/agent-architecture-upgrade.md` - Agent架构升级设计
- `docs/superpowers/specs/2026-05-21-agent-orchestration-upgrade-design.md` - 编排升级详情
- `docs/superpowers/specs/2026-05-22-react-agent-skill-design.md` - Skill系统设计
- `docs/superpowers/specs/2026-05-14-mcp-apps-ui-cache-design.md` - MCP Apps UI缓存设计
- `docs/superpowers/specs/2026-05-25-agent-protocol-gateway-design.md` - 协议网关设计

---

## 联系方式

项目维护者: fufufu