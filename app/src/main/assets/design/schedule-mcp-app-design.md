# ScheduleTool MCP App 说明文档

> 本文档描述 ScheduleTool 本地 MCP App 的实现架构、数据流与扩展方式。

---

## 1. 概述

ScheduleTool 在被 LLM 调用后，可在聊天界面内渲染一个**交互式 HTML 提醒管理面板**，而非纯文本输出。

实现方式是复用现有 MCP App 渲染管线——通过 `LocalMCPServer` 把本地工具桥接到 MCPManager，让本地工具与远程 MCP 工具走同一条 UI 渲染路径，对 ChatViewModel 零侵入。

### 1.1 能力清单

| 功能 | 触发方式 | 说明 |
| --- | --- | --- |
| 提醒列表 | 面板自动加载 | 显示当前角色所有提醒，含类型标签、触发信息 |
| 新建提醒 | 面板内 FAB 按钮 | 支持单次 / 每日 / 间隔三种类型，带表单校验 |
| 删除提醒 | 面板内删除按钮 | MP.dialog 二次确认后删除，列表自动刷新 |
| 查看详情 | 点击卡片 | MP.dialog 展示完整信息，可直接删除 |
| 暗色模式 | 系统主题切换 | CSS Variables 自动响应 `prefers-color-scheme` |

### 1.2 关键规则

- **只有创建类方法触发 UI 面板**：`createOneTimeReminder` / `createDailyReminder` / `createIntervalReminder` 三个方法通过 `@ToolMethod(mcpAppUri="ui://local/schedule-app")` 注解声明 UI 资源，执行完成后渲染 MCP App 卡片。Tool 层不关心 UI 渲染，仅返回业务结果。
- **查询/操作类方法不触发 UI**：`getAllReminders` / `cancelReminder` 不声明 `mcpAppUri`（默认空），仅返回文本。这是为了避免 LLM 在普通对话中误调用时每次都生成 MCP App 卡片。
- **UI 声明归注解，Tool 层解耦**：UI 是否触发由 `@ToolMethod(mcpAppUri=...)` 注解声明，KSP 编译期生成到 `GeneratedToolRegistry.mcpAppUri`，`ToolExecutor` + `McpAppInterceptor` 运行时从注册表查询。Tool 返回值不再包含 `uiResourceUri`。
- **LLM 仍可观测**：所有方法返回 `ScheduleToolResult : ToolStructuredResult`，LLM 能拿到 `userMessage` 和 `structured` 字段（如 `ruleId`），便于后续推理。`extra` 字段对 LLM 不可见。

---

## 2. 架构

### 2.1 组件总览

```
┌─────────────────────────────────────────────────────────────────┐
│                        聊天界面                                  │
│  MCPAppMessageViewHolder                                        │
│  └─ WebView ← MCPAppsRenderer                                  │
│       └─ HTMLPackager.wrapHtml(assets HTML)                    │
│            ├─ 注入 CSP / CSS 变量 / 基础样式                    │
│            ├─ 内联 data-mcp-include 组件                        │
│            └─ 注入 runtime.js SDK                               │
└────────────────────────┬────────────────────────────────────────┘
                         │ window.MCPApps.callTool()
                         ▼
┌─────────────────────────────────────────────────────────────────┐
│  MCPAppsBridge (@JavascriptInterface)                          │
│  └─ MCPManager.invokeTool(serverId="local", toolName, args)    │
│       └─ localToolHandlers["local"]                             │
│            └─ LocalMCPServer.invokeTool                         │
│                 └─ LocalToolCenter.callByMethodNameSuspend      │
│                      └─ ScheduleTool.* (反射调用)               │
└─────────────────────────────────────────────────────────────────┘
```

### 2.2 文件结构

```
core/protocol/local/
└── LocalMCPServer.kt          进程内 MCP Server（@Singleton Hilt 注入）
    ├─ serverId = "local"
    ├─ name = "本地工具"
    ├─ getToolDefinitions()     从 GeneratedToolRegistryBridge.mcpAppUri 读取 UI 声明
    ├─ invokeTool()             转发 LocalToolCenter + 三通道拆分
    └─ readResource()           解析 ui://local/<id> → assets 加载 HTML

core/protocol/MCPManager.kt
    ├─ registerLocalMCPServer() 注册本地 Server 到 availableTools + localToolHandlers
    └─ fetchUIResource()        serverId=="local" 时走 LocalMCPServer.readResource

core/agent/tool/ToolExecutor.kt
    └─ executeLocal()           从 GeneratedToolRegistryBridge.mcpAppUri 查询 → 设置 serverId="local"

core/agent/tool/artifact/McpAppInterceptor.kt
    └─ intercept()              检测 serverId + GeneratedToolRegistryBridge.mcpAppUri → 发布 McpAppArtifact

ui/chat/ChatViewModel.kt
    └─ handleMcpAppArtifact()   拼装 ChatUiMessage(type="MCP_APP")

infra/cli/tools/ScheduleTool.kt
    └─ 5 个方法返回 ScheduleToolResult : ToolStructuredResult

assets/mcp-apps/schedule-app.html   交互式提醒面板
assets/mcp-components/morandi-pixel.css   通用 CSS 组件库
assets/mcp-components/mcp-components.js   通用 JS 组件库 (window.MP)
```

---

## 3. 数据流

### 3.1 LLM 调用创建类方法 → 渲染 MCP App 面板

```
LLM tool_call(createDailyReminder, {title, times, prompt})
    │
    ▼
ToolExecutor.executeLocal
    │ LocalToolCenter.callByMethodNameSuspend → ScheduleTool.createDailyReminder()
    │ 返回 ScheduleToolResult(
    │   userMessage = "已创建每日提醒：...",
    │   structured = {success, ruleId, title, times},
    │   extra = emptyMap()  ← Tool 层不关心 UI
    │ )
    │
    ▼
ToolExecutor 从 GeneratedToolRegistryBridge.mcpAppUri["createDailyReminder"] 查到
    "ui://local/schedule-app" → ToolExecuteResult(serverId = "local")
    │
    ▼
McpAppInterceptor 检测 serverId != null
    → 从 GeneratedToolRegistryBridge.mcpAppUri["createDailyReminder"] 查到 uiUri
    → ToolArtifactBus.publish(McpAppArtifact)
    │
    ▼
ChatViewModel.handleMcpAppArtifact
    → ChatUiMessage(type="MCP_APP", mcpAppUri="ui://local/schedule-app",
                     mcpAppServerId="local", ttl=30min)
    │
    ▼
MCPAppMessageViewHolder → MCPAppsRenderer.renderUIResource
    → MCPManager.fetchUIResource("local", "ui://local/schedule-app")
    → LocalMCPServer.readResource → assets/mcp-apps/schedule-app.html
    │
    ▼
HTMLPackager.wrapHtml
    (1) Jsoup.parse(html)
    (2) 注入 CSP
    (3) 注入 CSS 变量
    (4) 注入基础样式
    (5) 内联 data-mcp-include 组件 (morandi-pixel.css + mcp-components.js)
    (6) 注入 runtime.js SDK (per-instance origin)
    │
    ▼
webView.loadDataWithBaseURL(origin, wrappedHtml, ...)
    │
    ▼
页面加载完成 → runtime.js ui/initialize → callTool("getAllReminders") → 列表渲染
```

### 3.2 面板内交互 → 调用本地工具

```
用户操作（删除/新建/查看详情）
    │
    ▼
JS: window.MCPApps.callTool(toolName, args)
    │
    ▼
runtime.js → postMessage({method:"tools/call", ...})
    → MCPAppsHost.postMessage(json) [JavascriptInterface]
    │
    ▼
MCPAppsBridge → MCPManager.invokeTool(serverId="local", toolName, args)
    → localToolHandlers["local"] → LocalMCPServer.invokeTool
    → LocalToolCenter → ScheduleTool.*(实际执行)
    │
    ▼
返回 InvokeResult → renderer.notifyToolResult → bridge → CustomEvent
    → runtime.js SDK → callTool Promise resolve
    │
    ▼
页面 JS 拿到结果 → 列表刷新
```

### 3.3 查询/操作类方法 → 不触发 UI

```
LLM tool_call(getAllReminders) 或 tool_call(cancelReminder, {ruleId})
    │
    ▼
ScheduleTool 返回 ScheduleToolResult(extra = emptyMap())
    │
    ▼
ToolExecutor 从 GeneratedToolRegistryBridge.mcpAppUri["getAllReminders"] 查到 null
    → ToolExecuteResult(serverId = null)
    │
    ▼
McpAppInterceptor 检测 serverId == null → 不发布 McpAppArtifact
    │
    ▼
LLM 仅收到文本 observation，无 MCP App 卡片生成
```

---

## 4. LocalMCPServer

### 4.1 职责

`LocalMCPServer` 是本地工具与 MCP App 渲染管线的桥梁。它让本地工具无需经过 HTTP/SSE transport，直接复用 MCPManager 的工具调度和 UI 资源加载能力。

### 4.2 工具元数据注册

```kotlin
private data class ToolMeta2(
    val description: String  // 不再包含 uiResourceUri，UI 声明由 @ToolMethod 注解负责
)

private val toolMetas: Map<String, ToolMeta2> = mapOf(
    "createOneTimeReminder"  to ToolMeta2("创建一次性定时提醒，到时间后向用户发送消息"),
    "createDailyReminder"    to ToolMeta2("创建每日重复提醒，在指定时间点触发"),
    "createIntervalReminder" to ToolMeta2("创建按固定时间间隔重复的提醒"),
    "getAllReminders" to ToolMeta2("获取当前所有已启用的提醒详情列表"),
    "cancelReminder"  to ToolMeta2("取消已创建的定时提醒")
)
```

`getToolDefinitions()` 把 `toolMetas` 转换为 `List<MCPTool>`，`meta.ui` 字段从 `GeneratedToolRegistryBridge.mcpAppUri` 读取——只有 `@ToolMethod(mcpAppUri="...")` 声明了 UI 资源的方法才填充。

```kotlin
fun getToolDefinitions(): List<MCPTool> = toolMetas.map { (name, meta) ->
    val appUri = GeneratedToolRegistryBridge.mcpAppUri[name]
    MCPTool(
        id = name, name = name, description = meta.description,
        inputSchema = JsonObject(), outputSchema = JsonObject(),
        meta = appUri?.let { ToolMeta(ui = UIReference(resourceUri = it)) }
    )
}
```

### 4.3 MCPManager 衔接

| MCPManager 方法 | 本地分支行为 |
| --- | --- |
| `registerLocalMCPServer(server)` | 存入 `localMCPServers` ConcurrentHashMap；自动注册 invocation handler；工具合并到 `availableTools`（id 格式 `"local:<toolName>"`） |
| `invokeTool(serverId="local", ...)` | 从 `localToolHandlers["local"]` 路由到 `LocalMCPServer.invokeTool` |
| `fetchUIResource(serverId="local", uri)` | 直接调 `LocalMCPServer.readResource(uri)`，跳过 HTTP/SSE |
| `refreshUIResource(serverId="local", uri)` | 同上（本地 assets 不会变，无需 SWR 刷新） |

### 4.4 readResource 路径解析

```
uri = "ui://local/schedule-app"
  → prefix = "ui://local/"
  → resourceId = "schedule-app"
  → assetPath = "mcp-apps/schedule-app.html"
  → context.assets.open(assetPath) → HTML 内容
  → UIResource(uri, mimeType="text/html;profile=mcp-app", text=html)
```

安全校验：resourceId 禁止包含 `..`、`/`、`\`，防止路径遍历。

### 4.5 invokeTool 三通道拆分

`LocalMCPServer.invokeTool` 把 `ScheduleToolResult` 拆分为 MCP 协议格式：

| ScheduleToolResult 字段 | InvokeResult 映射 |
| --- | --- |
| `userMessage` | `result.content[0].text` |
| `structured` | `result.structuredContent` |
| 非 `ToolStructuredResult` 的返回值 | `result.content[0].text = value.toString()` |

---

## 5. ScheduleTool

### 5.1 返回值结构

所有 5 个方法返回 `ScheduleToolResult`：

```kotlin
data class ScheduleToolResult(
    override val userMessage: String,       // LLM 可见：进入 Observation
    override val structured: Map<String, Any?> = emptyMap(),  // LLM 可见：结构化字段
    override val extra: Map<String, Any?> = emptyMap()        // LLM 不可见：系统元数据
) : ToolStructuredResult
```

### 5.2 结果构造

所有方法统一使用 `successResult(message, structured)`，`extra` 始终为 `emptyMap()`。UI 是否触发不再由返回值决定，而是由 `@ToolMethod(mcpAppUri=...)` 注解声明。

| 构造方法 | extra 内容 | 效果 |
| --- | --- | --- |
| `successResult(message, structured)` | `{}` | 业务结果。UI 触发取决于 `@ToolMethod` 注解 |
| `errorResult(errorMessage)` | `{}` | 错误结果，不触发 UI |

### 5.3 各方法的行为

| 方法 | @ToolMethod mcpAppUri | UI 触发 | structured 字段 |
| --- | --- | --- | --- |
| `createOneTimeReminder` | `"ui://local/schedule-app"` | ✅ | success, ruleId, title, triggerTime |
| `createDailyReminder` | `"ui://local/schedule-app"` | ✅ | success, ruleId, title, times |
| `createIntervalReminder` | `"ui://local/schedule-app"` | ✅ | success, ruleId, title, intervalMinutes |
| `getAllReminders` | `""`（默认，不声明） | ❌ | success, reminders, count |
| `cancelReminder` | `""`（默认，不声明） | ❌ | success, ruleId |

---

## 6. HTML 交互面板

### 6.1 页面结构

```
schedule-app.html
├── <style data-mcp-include="mcp-components/morandi-pixel.css">  ← 自动内联
├── <style>  ← 底纹背景 + body 重置
├── <body>
│   ├── .mp-titlebar      标题栏（⌚图标 + "定时提醒" + 数量徽章）
│   ├── #status           加载/错误状态条
│   ├── #list             提醒卡片列表
│   ├── .mp-fab           浮动操作按钮（+）
│   └── #modal            新建模态框
│       ├── 类型选择（Segmented Control：单次/每日/间隔）
│       ├── 标题输入
│       ├── 单次：日期 Stepper + 时分 Stepper + 时间预设
│       ├── 每日：ChipList + 时分 Stepper + 添加按钮
│       ├── 间隔：分钟 Stepper + 预设
│       ├── 触发提示 textarea
│       └── 取消 / 创建按钮
├── <script data-mcp-include="mcp-components/mcp-components.js">  ← 自动内联
└── <script>  ← 页面逻辑
```

### 6.2 交互流程

**列表加载**：
1. 页面初始化 → `refresh()` → `callTool('getAllReminders', {})`
2. 解析 `result.structuredContent.reminders` → 渲染 `.mp-card` 卡片列表
3. 每张卡片显示：标题、类型 badge（单次/每日/循环）、触发信息、删除按钮

**新建提醒**：
1. 点击 FAB → `openCreateModal()` → 模态框打开
2. Segmented Control 切换类型 → 对应字段显示/隐藏
3. 填写表单 → 点击创建 → `submitCreate()` → 校验 → `callTool(method, args)`
4. 成功后 `closeCreateModal()` + `refresh()`

**删除提醒**：
1. 点击卡片上的 ✕ 按钮 → `deleteReminder(ruleId)`
2. `MP.dialog` 二次确认 → `callTool('cancelReminder', {ruleId})`
3. 成功后 `refresh()`

**查看详情**：
1. 点击卡片 → `showDetail(ruleId)`
2. 从 `cachedReminders` 查找 → `MP.dialog` 展示完整信息（类型、触发、下次/上次时间、创建时间）
3. 可直接从详情对话框删除

### 6.3 编写约束

| 约束 | 说明 |
| --- | --- |
| 零外部依赖 | 禁止 CDN 引入，CSP 会拦截。所有 JS 通过 `data-mcp-include` 或直接内联 |
| CSP 由 Host 注入 | 不要在 HTML 里写 `<meta http-equiv="Content-Security-Policy">` |
| 样式走 CSS Variables | `--mp-bg`、`--mp-text` 等，自动支持暗色模式 |
| API 走 `window.MCPApps.callTool` | runtime.js 暴露的 Promise 包装 |
| 原生对话框已覆盖 | `mcp-components.js` 的 `installGlobalOverrides()` 替换了 `window.confirm` / `window.alert` |

---

## 7. 通用组件库

`data-mcp-include` 机制由 `HTMLPackager.inlineMcpIncludes` 实现——在 Jsoup 处理流程中扫描 `<style data-mcp-include="...">` 和 `<script data-mcp-include="...">` 标签，从 assets 读取文件内容并原地替换。

### 7.1 CSS 组件（morandi-pixel.css）

莫兰迪色系 + 像素风，包含暗色模式支持（`@media(prefers-color-scheme: dark)`）。

| 组件 | CSS 类 | 用途 |
| --- | --- | --- |
| Segmented Control | `.mp-segmented` / `.mp-seg-btn` | 类型切换 |
| Stepper | `.mp-stepper` / `.mp-stepper-btn` | 数字/日期步进 |
| Chip List | `.mp-chip-list` / `.mp-chip` / `.mp-chip-x` | 可删除标签列表 |
| Modal | `.mp-modal-mask` / `.mp-modal` | 模态框 |
| Field | `.mp-field` | 表单字段容器 |
| Button | `.mp-btn` / `.mp-btn-primary` / `.mp-btn-danger` | 操作按钮 |
| Titlebar | `.mp-titlebar` | 页面标题栏 |
| Status | `.mp-status` | 加载/错误状态条 |
| FAB | `.mp-fab` | 浮动操作按钮 |
| Card | `.mp-card` | 内容卡片 |
| Badge | `.mp-badge` / `.mp-badge-info` / `.mp-badge-warn` | 类型标签 |
| Icon Button | `.mp-btn-icon` | 小方块图标按钮 |
| Empty | `.mp-empty` | 空状态占位 |

### 7.2 JS 组件（mcp-components.js）

全局命名空间 `window.MP`。

| API | 签名 | 用途 |
| --- | --- | --- |
| `MP.dialog` | `(opts: {title, message, buttons}) → Promise` | 自定义对话框（替代 alert/confirm） |
| `MP.segmented` | `(selector, opts) → {getValue, setValue}` | 分段选择 |
| `MP.stepper` | `(selector, opts) → {getValue, setValue, input}` | 数字/日期步进 |
| `MP.chipList` | `(selector, opts) → {getItems, add, remove, clear, setItems}` | 可删除 chip 列表 |
| `MP.utils.pad2` | `(n) → string` | 两位补零 |
| `MP.utils.escapeHtml` | `(s) → string` | HTML 转义 |
| `MP.utils.formatDate` | `(Date) → "YYYY-MM-DD"` | 日期格式化 |
| `MP.utils.parseDate` | `(string) → Date?` | 日期解析 |
| `MP.utils.roundTo5` | `(n) → number` | 四舍五入到 5 |

### 7.3 引用方式

```html
<!-- 在 <head> 中引用 CSS -->
<style data-mcp-include="mcp-components/morandi-pixel.css"></style>

<!-- 在 </body> 前引用 JS -->
<script data-mcp-include="mcp-components/mcp-components.js"></script>

<!-- 然后正常使用组件 -->
<div class="mp-segmented" id="mySeg">
    <button class="mp-seg-btn active" data-value="a">选项A</button>
    <button class="mp-seg-btn" data-value="b">选项B</button>
</div>
<script>
    var seg = MP.segmented('#mySeg');
    seg.getValue(); // "a"
</script>
```

路径规则：`data-mcp-include` 的值是相对于 `assets/` 根的路径，不是相对于 HTML 文件位置。

---

## 8. 注意事项

### 8.1 安全

- **CSP 注入**：Host 通过 Jsoup 给本地 HTML 注入 CSP，禁止 `<script src="http://...">`，CSP 默认 `default-src 'self'` + `connect-src 'none'`。
- **路径遍历防护**：`LocalMCPServer.readResource` 对 resourceId 做校验（禁止 `..` / `/` / `\`）。
- **JS 桥权限**：`window.MCPApps.callTool` 可调用任何本地工具。如需限制，在 `LocalMCPServer.invokeTool` 加权限白名单。
- **本地 HTML 不应硬编码敏感数据**：assets 包内可审计，但避免嵌入密钥/token。

### 8.2 性能

- **组件内联缓存**：`HTMLPackager` 维护 `wrappedHtmlCache`（5MB LruCache，30min TTL），`data-mcp-include` 只在首次加载时内联，后续秒开。
- **本地资源无 SWR 开销**：`LocalMCPServer.readResource` 直接从 assets 读取，不走 HTTP，无需 SWR 刷新。
- **WebView 池**：`MCPAppsWebViewPool` 复用 WebView 实例。
- **IO 线程**：`LocalMCPServer.readResource` 在 `Dispatchers.IO` 执行，不阻塞主线程。ScheduleTool 所有方法也是 `suspend` + `withContext(Dispatchers.IO)`。

### 8.3 多实例与角色隔离

- **多实例**：同一 `ui://local/schedule-app` 可被多处渲染，每个 WebView 实例有独立 `instanceId`（origin 隔离），互不影响。
- **角色隔离**：`ScheduleTool` 的 `getCurrentRoleId()` 获取当前活跃角色，`getAllReminders` 只返回当前角色的提醒。切换角色后面板内 `refresh()` 会拉取新角色的数据。

---

## 9. 扩展：为其他本地工具添加 MCP App

### 三步走

1. **在 `@ToolMethod` 注解中声明 `mcpAppUri`**：需要触发 MCP App 面板的方法添加 `mcpAppUri = "ui://local/<your-app>"`，不需要的不填（默认空）。
2. **在 `LocalMCPServer.toolMetas` 中注册工具描述**：添加工具名称和 description 条目（UI 声明由注解负责，此处不再维护 uiResourceUri）。
3. **创建 HTML 面板**：在 `assets/mcp-apps/<your-app>.html` 编写交互界面。

### 示例：为 MemoryTool 添加 MCP App

```kotlin
// 1. @ToolMethod 注解声明 mcpAppUri
@ToolMethod(title = "保存记忆", description = "保存一条记忆", mcpAppUri = "ui://local/memory-app")
suspend fun saveMemory(@ToolParam("内容") content: String): MemoryToolResult {
    // 业务逻辑...
    return MemoryToolResult(userMessage = "已保存记忆", structured = mapOf("id" to id))
    // 不需要在 extra 中放 uiResourceUri
}

@ToolMethod(title = "回忆记忆", description = "搜索记忆")  // 查询类不声明 mcpAppUri
suspend fun recallMemory(@ToolParam("关键词") keyword: String): MemoryToolResult {
    // 业务逻辑...
}

// 2. LocalMCPServer.toolMetas 注册描述（UI 声明由注解负责，此处只需 description）
"saveMemory"  to ToolMeta2("保存记忆"),
"recallMemory" to ToolMeta2("回忆记忆")

// 3. 创建 assets/mcp-apps/memory-app.html
// 使用 <style data-mcp-include="mcp-components/morandi-pixel.css">
// 使用 <script data-mcp-include="mcp-components/mcp-components.js">
// 使用 window.MCPApps.callTool("recallMemory", {}) 等
```

### 数据链路

UI 声明唯一的来源是 `@ToolMethod(mcpAppUri=...)` 注解，经过以下链路生效：

```
@ToolMethod(mcpAppUri="ui://local/<app>") 
    → KSP 编译期 → GeneratedToolRegistry.mcpAppUri
    → GeneratedToolRegistryBridge（运行时反射加载）
    → 消费方：
        1. ToolExecutor：mcpAppUri != null → ToolExecuteResult.serverId = "local"
        2. McpAppInterceptor：mcpAppUri[toolName] → 发布 McpAppArtifact
        3. LocalMCPServer.getToolDefinitions()：mcpAppUri → MCPTool.meta.ui
```

---

## 10. 文件清单

| 路径 | 职责 |
| --- | --- |
| `core/protocol/local/LocalMCPServer.kt` | 进程内 MCP Server：工具元数据注册（UI 声明从 GeneratedToolRegistryBridge 读取）、invokeTool 转发、readResource 加载 assets HTML |
| `core/protocol/MCPManager.kt` | `registerLocalMCPServer` / `fetchUIResource` 本地分支 / `invokeTool` 本地路由 |
| `core/agent/tool/ToolExecutor.kt` | `executeLocal` 中从 `GeneratedToolRegistryBridge.mcpAppUri` 查询并设置 `serverId` |
| `core/agent/tool/ToolStructuredResult.kt` | 三通道结果接口（userMessage / structured / extra） |
| `core/agent/tool/ToolExecuteResult.kt` | 工具执行结果（含 serverId / structured / extra） |
| `core/agent/tool/artifact/McpAppInterceptor.kt` | 检测 serverId + `GeneratedToolRegistryBridge.mcpAppUri` → 发布 McpAppArtifact |
| `core/agent/tool/artifact/ToolArtifactBus.kt` | artifact 事件总线 |
| `core/agent/tool/artifact/ToolArtifact.kt` | `McpAppArtifact` 定义 |
| `core/protocol/mcpapps/config/HTMLPackager.kt` | HTML 包装 + `data-mcp-include` 组件内联 |
| `core/protocol/mcpapps/config/CSSGenerator.kt` | CSS 变量注入 |
| `core/protocol/mcpapps/config/CSPolicy.kt` | CSP 策略 |
| `core/protocol/mcpapps/config/RuntimeScriptProvider.kt` | runtime.js 加载 + per-instance origin |
| `core/protocol/mcpapps/MCPAppsRenderer.kt` | WebView 渲染生命周期 |
| `core/protocol/mcpapps/MCPAppsBridge.kt` | JS 桥入口（@JavascriptInterface） |
| `core/protocol/mcpapps/MCPAppsUICache.kt` | UI 资源缓存（Lru + SWR） |
| `core/protocol/mcpapps/MCPAppsWebViewPool.kt` | WebView 实例池 |
| `core/protocol/mcpapps/metrics/RenderMetricsCollector.kt` | 渲染耗时采集 |
| `infra/cli/tools/ScheduleTool.kt` | 定时提醒工具（返回 ScheduleToolResult，UI 由 @ToolMethod 注解声明） |
| `infra/cli/core/LocalToolCenter.kt` | 本地工具调度入口 |
| `infra/cli/core/ToolInvoker.kt` | 反射 + suspend 调用 |
| `infra/cli/core/registry/GeneratedToolRegistryBridge.kt` | KSP 生成代码的运行时桥接（含 mcpAppUri 映射） |
| `annotations/ToolMethod.kt` | @ToolMethod 注解（含 mcpAppUri 字段声明 MCP App UI 资源） |
| `ksp-processor/ToolRegistryProcessor.kt` | KSP 处理器：生成 GeneratedToolRegistry（含 mcpAppUri Map） |
| `ui/chat/ChatViewModel.kt` | `handleMcpAppArtifact` → 拼装 MCP_APP 消息 |
| `ui/chat/adapter/MCPAppMessageViewHolder.kt` | WebView 渲染 + 全屏 + 悬浮窗 + TTL |
| `assets/mcp-apps/schedule-app.html` | 交互式提醒面板 |
| `assets/mcp-apps/runtime.js` | JS SDK |
| `assets/mcp-components/morandi-pixel.css` | 通用 CSS 组件库 |
| `assets/mcp-components/mcp-components.js` | 通用 JS 组件库 (window.MP) |
