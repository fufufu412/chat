# ScheduleTool MCP App 集成方案

> **状态**：设计稿（未实现）
> **作者**：AI 编码助手
> **分支**：`task/schedule-mcp-app-design-1782800000`
> **目标**：让本地工具 `ScheduleTool.kt` 在被模型调用后，在聊天界面内渲染一个**交互式 HTML 提醒管理面板**，复用现有 MCP App 渲染管线。

---

## 1. 背景与可行性

### 1.1 现有事实

| 模块 | 现状 | 路径 |
| --- | --- | --- |
| MCP App 渲染管线 | ✅ 生产可用（WebView 池、CSP、Lru+SWR 缓存、动态高度、全屏、悬浮窗、metrics） | `core/protocol/mcpapps/` |
| Host ↔ Iframe 桥 | ✅ `@JavascriptInterface("MCPAppsHost")` + `runtime.js` SDK，支持 `ui/initialize`、`tools/call`、`ui/notifications/tool-result` 等 JSON-RPC 方法 | `MCPAppsBridge.kt` / `assets/mcp-apps/runtime.js` |
| 外部 MCP 工具 UI 资源 | ✅ 通过 `MCPTool.meta.ui.resourceUri` 触发 `McpAppInterceptor` → `ToolArtifactBus` → `ChatViewModel.onMcpAppReady` → `MCPAppMessageViewHolder` → WebView | `core/agent/tool/artifact/` + `ui/chat/adapter/` |
| 本地工具调度 | ✅ `LocalToolCenter.callByMethodNameSuspend` → `ToolInvoker.invokeSuspend`（反射） | `infra/cli/core/` |
| 本地工具结构化结果 | ✅ `ToolStructuredResult` 接口（`userMessage` / `structured` / `extra` 三通道），已被 `FileTool` / `LocationTool` / `SkillGeneratorTool` 使用 | `core/agent/tool/ToolStructuredResult.kt` |
| ScheduleTool 当前实现 | ❌ 返回**裸 `Map<String, Any>`**，全部数据被 LLM 当文本消费；无 UI 卡片、无 MCP 桥接 | `infra/cli/tools/ScheduleTool.kt` |

### 1.2 可行性结论

**完全可行**。所需基础设施（HTML 加载、CSP、JS 桥、消息路由、缓存、WebView 池、ViewHolder）100% 已就绪。**唯一缺口是「本地工具 ↔ MCPManager 管线」的桥接**——ScheduleTool 当前走反射路径，根本不会进入 `McpAppInterceptor`。

---

## 2. 目标与约束

### 2.1 目标

1. 模型调用 `ScheduleTool.*` 任一方法后，聊天消息流中渲染一个**交互式 HTML 面板**，而非纯文本。
2. 面板至少支持：**列表展示提醒**（`getAllReminders`）、**新建提醒**（`createOneTimeReminder` / `createDailyReminder` / `createIntervalReminder`）、**取消提醒**（`cancelReminder`）。
3. 面板与原生工具**共用同一个 ruleId 命名空间**——WebView 内删除一条规则，本地数据库同步移除。
4. **可观测**：LLM 仍能拿到结构化反馈（`ruleId` 等），便于后续推理。

### 2.2 约束

- **不引入新的 WebView 渲染路径**——必须复用 `MCPAppMessageViewHolder`。
- **不修改 `MCPManager` 公共签名**——所有新逻辑作为内部插件实现。
- **不修改 `ScheduleTool` 业务逻辑**——仅在返回值上挂 `ToolStructuredResult` 装饰。
- **最小代码量**：本地工具桥接能力后续会被其他工具复用（`MemoryTool`、`AppTool` 等），应设计为通用机制。
- **遵循 `LocalTool` 编写规范**：suspend 函数 + `Dispatchers.IO`，不阻塞主线程。

---

## 3. 架构选型

### 3.1 候选方案

| 方案 | 描述 | 优点 | 缺点 |
| --- | --- | --- | --- |
| **A. 进程内 Local MCP Server** | 注册一个 `LocalMCPServer` 暴露本地工具，把 `fetchUIResource` 改为支持 `assets://` 协议 | 复用 MCPManager 全管线，对 ChatViewModel 零侵入；统一 `ui://` 语义 | 需在 MCPManager 引入「本地 vs 远程」分支 |
| B. 扩展 `ToolArtifact` 新增 `ReminderArtifact` + 新 `ReminderInterceptor` | 在 artifact 通道塞 UI 描述 | 改动局部 | 只能做**只读卡片**，无法交互；需新增 ViewHolder |
| C. 双通道：本地工具保留 Map 返回，同时下发一条 `MCP_APP` ChatUiMessage | 在 `ToolExecutor.executeLocal` 检测 `ToolStructuredResult.extra` 含 `ui://` 字段时，额外发一条 MCP_APP 消息 | 无需改 MCPManager | 消息流割裂：用户看到一次工具结果 + 一次 UI 卡片 |

### 3.2 推荐：方案 A（进程内 Local MCP Server）

理由：
- **统一抽象**：未来所有本地工具只需在 `LocalMCPServer` 注册一份元数据（`name`、`inputSchema`、`outputSchema`、`meta.ui.resourceUri`），即可复用 MCP App 体验。
- **零侵入**：`ChatViewModel` 不需要知道工具是「远程 MCP」还是「本地反射」，全部走 `MCPManager.invokeTool(serverId="local", toolName, args)`。
- **复用所有基础设施**：`MCPAppMessageViewHolder`、动态高度、全屏、悬浮窗、缓存全部生效。
- **架构一致性**：与官方 MCP Apps 协议同构，未来若官方 SDK 升级，本地侧同步受益。

---

## 4. 组件分解

```
core/protocol/local/
├── LocalMCPServer.kt          ── 进程内 MCP Server 外观（单例）
│   ├─ serverId = "local"
│   ├─ name = "本地工具"
│   └─ 暴露 listTools / invokeTool / readResource
│
├── LocalToolRegistry.kt       ── 工具元数据注册表（注解 + 手写混合）
│   ├─ toolName, description, inputSchema, outputSchema, uiResourceUri
│   └─ 从 @Tool / @ToolMethod 反射生成，或手写覆盖（结构化结果用）
│
└── LocalUIResourceProvider.kt ── 把 assets:// URI 翻译为 UIResource
    └─ context.assets.open("mcp-apps/xxx.html") → UIResource(text=html)

infra/cli/tools/
└── ScheduleTool.kt            ── 返回值改为 ScheduleToolResult : ToolStructuredResult
                                extra["uiResourceUri"] = "ui://local/schedule-app"

assets/mcp-apps/
└── schedule-app.html          ── 新增：交互式提醒面板
```

### 4.1 `LocalMCPServer` 设计要点

```kotlin
class LocalMCPServer private constructor(private val context: Context) {
    val serverId = "local"
    val name = "本地工具"
    val tools: List<MCPTool>           // 从 LocalToolRegistry 聚合
    val capabilities: ServerCapabilities = ServerCapabilities(tools, resources)

    suspend fun invokeTool(toolName: String, args: Map<String, Any?>): InvokeResult {
        // 转发到 LocalToolCenter.callByMethodNameSuspend
        // 拿到 ToolResult.Success(value=ToolStructuredResult)
        // 把 userMessage → content[].text
        // 把 structured → structuredContent
        // 把 extra → content[]._meta（MCP 2025-11-25 扩展字段）
    }

    suspend fun readResource(uri: String): UIResource? {
        // 解析 "ui://local/xxx" → LocalUIResourceProvider.load("mcp-apps/xxx.html")
        // 返回 UIResource(uri, mimeType="text/html;profile=mcp-app", text=html)
    }
}
```

**与 MCPManager 的衔接**：
- `MCPManager` 新增 `registerLocalServer(LocalMCPServer)`。
- `fetchUIResource(serverId, uri, instanceId)` 增加分支：`serverId == "local"` → 直接调 `LocalMCPServer.readResource(uri)`，跳过 HTTP / SSE。
- `MCPAppMessageViewHolder` 和 `MCPAppsRenderer` 无需改动——它们只认 `ui://` URI 和 HTML 内容。

### 4.2 `LocalToolRegistry` 设计要点

工具元数据来源：
- **优先**：从 `infra/cli/tools/*` 反射 `@ToolMethod` 生成 `MCPTool`（自动产出 `inputSchema`、自动从 `description` 推导 `outputSchema`）。
- **覆盖**：对于需要 UI 资源的工具（如 ScheduleTool），提供手写 `MCPTool(meta = ToolMeta(ui = UIReference("ui://local/schedule-app")))` 注册项。

这样**默认行为不变**：未注册 UI 资源的本地工具继续以文本返回；注册的则升级为 MCP App。

### 4.3 `ScheduleTool` 改动（最小化）

```kotlin
@Tool(name = "ScheduleTool", category = "定时提醒")
class ScheduleTool(private val context: Context) {

    // 业务方法签名不变
    suspend fun createOneTimeReminder(...): ScheduleToolResult = withContext(Dispatchers.IO) {
        val ruleId = TaskRuleManager.create(...)
        ScheduleToolResult(
            userMessage = "已创建提醒「${title}」，将在 ${formatTime(triggerTime)} 触发",
            structured = mapOf("ruleId" to ruleId, "title" to title, "triggerTime" to triggerTime),
            extra = mapOf("uiResourceUri" to "ui://local/schedule-app", "action" to "created")
        )
    }
    // 其他方法类似
}

data class ScheduleToolResult(
    override val userMessage: String,
    override val structured: Map<String, Any?> = emptyMap(),
    override val extra: Map<String, Any?> = emptyMap()
) : ToolStructuredResult
```

**注意**：所有 5 个方法都返回 `ScheduleToolResult`，`extra["uiResourceUri"]` 都指向同一个面板——这样无论用户调用哪个方法，模型都能下发一个 MCP App 卡片让用户在面板里看到完整列表。

---

## 5. 数据流

### 5.1 模型调用 `ScheduleTool.createDailyReminder`

```
┌─────────────────────────────────────────────────────────────────┐
│ 1. LLM 返回 tool_call                                          │
│    { name: "createDailyReminder", args: { title, times, ... }} │
└──────────────────────────┬──────────────────────────────────────┘
                           ▼
┌─────────────────────────────────────────────────────────────────┐
│ 2. AgentChatCoordinator → ToolExecutor.executeLocal             │
│    invoke LocalToolCenter.callByMethodNameSuspend              │
└──────────────────────────┬──────────────────────────────────────┘
                           ▼
┌─────────────────────────────────────────────────────────────────┐
│ 3. ScheduleTool 返回 ScheduleToolResult                         │
│    userMessage="已创建...", structured={ruleId,...},            │
│    extra={ uiResourceUri="ui://local/schedule-app" }            │
└──────────────────────────┬──────────────────────────────────────┘
                           ▼
┌─────────────────────────────────────────────────────────────────┐
│ 4. ToolExecutor 拆分 userMessage / structured / extra           │
│    → 写入 stepOutput (LLM 观察)                                 │
│    → AgentChatCoordinator.onToolExtra(toolName, extra)          │
└──────────────────────────┬──────────────────────────────────────┘
                           ▼
┌─────────────────────────────────────────────────────────────────┐
│ 5. 新增 LocalUiResourceInterceptor (新增):                      │
│    if extra["uiResourceUri"] is set →                           │
│      push McpAppArtifact(toolName, serverId="local",            │
│                           serverName="本地工具", uiUri) 到 Bus  │
└──────────────────────────┬──────────────────────────────────────┘
                           ▼
┌─────────────────────────────────────────────────────────────────┐
│ 6. ChatViewModel 订阅 ToolArtifactBus                           │
│    → onMcpAppReady(uri, serverId="local", serverName)           │
│    → 拼装 ChatUiMessage(type=MCP_APP, mcpAppUri=...)           │
│    → 通过现有 MCPAppMessageViewHolder 渲染 WebView              │
└──────────────────────────┬──────────────────────────────────────┘
                           ▼
┌─────────────────────────────────────────────────────────────────┐
│ 7. MCPAppsRenderer.renderUIResource                             │
│    → fetchUIResource("local", "ui://local/schedule-app")       │
│    → LocalMCPServer.readResource → assets 加载 HTML             │
│    → Jsoup 注入 CSP + runtime.js + per-instance origin          │
│    → webView.loadDataWithBaseURL(...)                          │
└──────────────────────────┬──────────────────────────────────────┘
                           ▼
┌─────────────────────────────────────────────────────────────────┐
│ 8. 页面加载完成 → runtime.js SDK ui/initialize                 │
│    Host → ui/notifications/tool-input  (回传本次入参)          │
│    Host → ui/notifications/tool-result (回传本次结果)          │
│    SDK → window.MCPApps.callTool("getAllReminders", {})         │
│    → WebView 内列表刷新                                        │
└─────────────────────────────────────────────────────────────────┘
```

### 5.2 WebView 内用户点「删除」按钮

```
┌─────────────────────────────────────────────────────────────────┐
│ 1. JS: window.MCPApps.callTool("cancelReminder", {ruleId})    │
└──────────────────────────┬──────────────────────────────────────┘
                           ▼
┌─────────────────────────────────────────────────────────────────┐
│ 2. runtime.js → postMessage({method:"tools/call", ...})        │
│    → MCPAppsHost.postMessage(json) [JavascriptInterface]       │
└──────────────────────────┬──────────────────────────────────────┘
                           ▼
┌─────────────────────────────────────────────────────────────────┐
│ 3. MCPAppsBridge.postMessage → 解析 JSON-RPC                  │
│    → MCPManager.invokeTool(serverId="local",                  │
│                              toolName="cancelReminder", args)  │
└──────────────────────────┬──────────────────────────────────────┘
                           ▼
┌─────────────────────────────────────────────────────────────────┐
│ 4. LocalMCPServer.invokeTool → LocalToolCenter.call...        │
│    → ScheduleTool.cancelReminder(ruleId)                       │
│    → 真正删除 TaskRuleManager 中的规则                         │
│    → 返回 ScheduleToolResult(success=true)                     │
└──────────────────────────┬──────────────────────────────────────┘
                           ▼
┌─────────────────────────────────────────────────────────────────┐
│ 5. MCPManager 构造 InvokeResult → 通过 renderer                │
│    notifyToolResult("local", invokeResult)                     │
│    → bridge.notifyToolResult → CustomEvent                     │
│    → runtime.js SDK 收到 → callTool Promise resolve           │
└──────────────────────────┬──────────────────────────────────────┘
                           ▼
┌─────────────────────────────────────────────────────────────────┐
│ 6. 页面 JS 拿到结果 → 重新调 getAllReminders → 列表刷新        │
└─────────────────────────────────────────────────────────────────┘
```

---

## 6. HTML 资源设计（`assets/mcp-apps/schedule-app.html`）

### 6.1 页面骨架

```html
<!DOCTYPE html>
<html lang="zh-CN">
<head>
  <meta charset="UTF-8">
  <title>定时提醒</title>
  <style>
    /* CSS Variables 由 CSSGenerator 注入：
       --color-bg, --color-fg, --color-primary, --font-scale, --safe-area-* */
    body { font-family: system-ui; padding: 16px; background: var(--color-bg); color: var(--color-fg); }
    .reminder-card { border: 1px solid var(--color-fg-alpha-20); border-radius: 8px;
                     padding: 12px; margin: 8px 0; }
    .reminder-card h3 { margin: 0 0 4px; font-size: calc(16px * var(--font-scale)); }
    .reminder-card .meta { font-size: calc(12px * var(--font-scale)); opacity: 0.7; }
    .reminder-card button { float: right; }
    .fab { position: fixed; bottom: 16px; right: 16px; width: 56px; height: 56px;
           border-radius: 28px; background: var(--color-primary); color: white;
           border: none; font-size: 24px; box-shadow: 0 4px 12px rgba(0,0,0,0.3); }
    .modal { position: fixed; inset: 0; background: rgba(0,0,0,0.5); display: none; }
    .modal.open { display: flex; align-items: center; justify-content: center; }
    .modal-content { background: var(--color-bg); padding: 16px; border-radius: 12px;
                     width: 90%; max-width: 480px; }
    input, select, textarea { width: 100%; padding: 8px; margin: 4px 0;
                                background: var(--color-input-bg); color: var(--color-fg);
                                border: 1px solid var(--color-fg-alpha-20); border-radius: 4px; }
  </style>
</head>
<body>
  <h1>定时提醒</h1>
  <div id="list" aria-live="polite">加载中…</div>
  <button class="fab" onclick="openCreateModal()">＋</button>

  <div id="modal" class="modal" role="dialog">
    <div class="modal-content">
      <h2>新建提醒</h2>
      <label>类型
        <select id="type" onchange="updateForm()">
          <option value="once">单次</option>
          <option value="daily">每日</option>
          <option value="interval">间隔</option>
        </select>
      </label>
      <label>标题 <input id="title" type="text" placeholder="吃药 / 起床…"></label>
      <div id="once-fields">
        <label>触发时间 <input id="triggerTime" type="datetime-local"></label>
      </div>
      <div id="daily-fields" style="display:none">
        <label>时间点 <input id="times" type="text" placeholder="08:30,18:00"></label>
      </div>
      <div id="interval-fields" style="display:none">
        <label>间隔分钟 <input id="intervalMinutes" type="number" min="1" value="30"></label>
      </div>
      <label>触发时对我说 <textarea id="prompt" placeholder="到时间会发送这条消息"></textarea></label>
      <button onclick="submitCreate()">创建</button>
      <button onclick="closeCreateModal()">取消</button>
    </div>
  </div>

  <script>
    // runtime.js 已在 host 注入，暴露 window.MCPApps / window.MCPAppsHost
    const { callTool } = window.MCPApps;

    async function refresh() {
      try {
        const result = await callTool('getAllReminders', {});
        const reminders = (result?.structuredContent?.reminders) || [];
        render(reminders);
      } catch (e) {
        document.getElementById('list').textContent = '加载失败：' + e.message;
      }
    }

    function render(reminders) {
      const html = reminders.length === 0
        ? '<p>暂无提醒，点击右下角 + 创建</p>'
        : reminders.map(r => `
            <div class="reminder-card">
              <button onclick="deleteReminder('${r.ruleId}')">删除</button>
              <h3>${escapeHtml(r.title)}</h3>
              <div class="meta">${escapeHtml(r.triggerInfo)} · ${r.isRecurring ? '重复' : '单次'}</div>
              <p>${escapeHtml(r.description || '')}</p>
            </div>
          `).join('');
      document.getElementById('list').innerHTML = html;
    }

    async function deleteReminder(ruleId) {
      if (!confirm('确定删除？')) return;
      await callTool('cancelReminder', { ruleId });
      refresh();
    }

    function openCreateModal() { document.getElementById('modal').classList.add('open'); }
    function closeCreateModal() { document.getElementById('modal').classList.remove('open'); }

    function updateForm() {
      const type = document.getElementById('type').value;
      document.getElementById('once-fields').style.display = type === 'once' ? '' : 'none';
      document.getElementById('daily-fields').style.display = type === 'daily' ? '' : 'none';
      document.getElementById('interval-fields').style.display = type === 'interval' ? '' : 'none';
    }

    async function submitCreate() {
      const type = document.getElementById('type').value;
      const title = document.getElementById('title').value.trim();
      const prompt = document.getElementById('prompt').value.trim();
      if (!title || !prompt) { alert('请填写标题和提示'); return; }

      let args;
      if (type === 'once') {
        args = { title, prompt, triggerTime: new Date(document.getElementById('triggerTime').value).toISOString() };
      } else if (type === 'daily') {
        args = { title, prompt, times: document.getElementById('times').value.split(',').map(s => s.trim()) };
      } else {
        args = { title, prompt, intervalMinutes: parseInt(document.getElementById('intervalMinutes').value, 10) };
      }
      await callTool(type === 'once' ? 'createOneTimeReminder' :
                     type === 'daily' ? 'createDailyReminder' : 'createIntervalReminder', args);
      closeCreateModal();
      refresh();
    }

    function escapeHtml(s) {
      return String(s).replace(/[&<>"']/g, c => ({'&':'&amp;','<':'&lt;','>':'&gt;','"':'&quot;',"'":'&#39;'}[c]));
    }

    // 监听 host 推回的本轮结果（如果 getAllReminders 已在 tool-result 拿到，可直接渲染）
    window.addEventListener('message', e => {
      const msg = e.data;
      if (msg?.method === 'ui/notifications/tool-result') {
        // 触发当前调用是 createXxx → 刷新列表
        refresh();
      }
    });

    refresh();
  </script>
</body>
</html>
```

### 6.2 关键约束

- **零外部依赖**：禁止 CDN 引入 Vue/React，运行时 CSP 会拦截。所有 JS 内联或相对路径。
- **CSP 由 Host 注入**：不要在 HTML 里写 `<meta http-equiv="Content-Security-Policy">`，会被 Jsoup 处理流程忽略或冲突。
- **样式走 CSS Variables**：`--color-bg`、`--color-fg`、`--font-scale`、`--safe-area-*` 由 `CSSGenerator.HostContext` 提供，与暗色模式 / 字号缩放同步。
- **API 调用全部走 `window.MCPApps.callTool`**：这是 runtime.js 暴露的 Promise 包装，失败会 reject。
- **消息监听走 `window.message` 事件**：runtime.js 已把 host 消息重新派发为标准 `MessageEvent`。

---

## 7. 实现步骤（建议拆 PR）

### PR 1：本地 MCP Server 注册基础设施（不涉及业务）

1. 新增 `core/protocol/local/LocalMCPServer.kt`
2. 新增 `core/protocol/local/LocalToolRegistry.kt`
3. 新增 `core/protocol/local/LocalUIResourceProvider.kt`
4. `MCPManager` 新增 `registerLocalServer()` 方法；扩展 `fetchUIResource` 增加 `serverId == "local"` 分支
5. 启动时（`ChatApplication.onCreate` 或 `MCPManager.init`）注册 `LocalMCPServer` 实例
6. **验证**：`MCPManager.listTools()` 返回中应出现 `"local::getAllReminders"` 等本地工具条目

### PR 2：UI 资源拦截器

1. 新增 `core/agent/tool/artifact/LocalUiResourceInterceptor.kt`，检测 `extra["uiResourceUri"]` 字段，发布 `McpAppArtifact`
2. 注册到 `ToolInterceptorChain`（在 `McpAppInterceptor` 之后，优先级相同）
3. **验证**：调用任意返回 `extra.uiResourceUri` 的本地工具，`ChatViewModel.onMcpAppReady` 被触发

### PR 3：ScheduleTool 改造

1. 新增内部 `data class ScheduleToolResult(...) : ToolStructuredResult`
2. 5 个方法返回类型改为 `ScheduleToolResult`，构造时填充 `userMessage` / `structured` / `extra`
3. **验证**：
   - 调用 `createDailyReminder` → ChatUiMessage.type == "MCP_APP"
   - ChatUiMessage.mcpAppUri == "ui://local/schedule-app"
   - WebView 渲染成功

### PR 4：HTML 面板

1. 新增 `assets/mcp-apps/schedule-app.html`
2. **验证**：
   - 页面加载完成 1 秒内显示「加载中…」
   - 列表展示当前 role 下所有提醒
   - 点击「＋」打开表单 → 提交后列表自动刷新
   - 点击「删除」→ confirm → 删除成功 → 列表刷新
   - 暗色模式 / 字号缩放 / 安全区域生效

### PR 5：可观测与清理

1. `RenderMetricsCollector` 验证渲染耗时
2. `MCPAppsUICache` 验证「local:ui://local/schedule-app」缓存命中
3. 跨 role 切换：role 变化时是否需要清缓存？（MVP 复用 instanceId 即可）
4. README 增加「MCP Apps 本地工具」章节

---

## 8. 风险与注意事项

### 8.1 安全

- **CSP 注入**：Host 通过 Jsoup 给本地 HTML 注入 CSP，**禁止本地 HTML 用 `<script src="http://...">`**——`CSPolicy` 默认 `default-src 'self' https://mcpapps-*` + `connect-src 'none' https://mcpapps-*`，所有外部资源会被拦截。
- **本地 HTML 不应嵌入敏感数据**：本地 HTML 直接来自 assets，理论上包内可审计，但仍避免硬编码密钥、token。
- **JS 桥权限**：`window.MCPApps.callTool` 可调用任何本地工具——前端 UI 只能影响当前 user 的 reminder 数据库，但**仍需在 `LocalMCPServer.invokeTool` 加权限白名单**（MVP 与现有 `SecurityValidator` 对齐即可）。

### 8.2 一致性

- **多实例问题**：同一个 `ui://local/schedule-app` 被多处渲染（用户在多 tab 各发一次提醒）→ `MCPAppsUICache` 按 `serverId:uiUri` 缓存 HTML，但每个 WebView 实例有自己的 `instanceId`（origin 隔离）。这是预期行为。
- **role 切换**：本地工具返回的 `structured` 含 ruleId，但 LLM 看到的是上次 role 的 ruleId。如果切换 role，需在前端 `refresh()` 中重新拉取。MVP 不处理历史 ruleId 跨 role 复用。

### 8.3 性能

- **HTML 加载延迟**：`RuntimeScriptProvider.get(context)` 同步 IO + Jsoup 解析在主线程；当前实现已如此，新增 `LocalUIResourceProvider.load` 需同样放在 `Dispatchers.IO`，否则首次打开聊天会有 10–30ms 抖动。建议在 `MCPAppsWebViewPool` 预热阶段就触发本地资源预加载。

### 8.4 兼容性

- **现有 LLM 不感知 UI**：模型训练数据中没有 `ui://local/...` 这种 tool meta，仍可正常返回 tool_call；UI 触发由本地 intercept 完成，对模型透明。
- **旧工具迁移**：所有返回 `Map<String, Any>` 的本地工具可渐进迁移到 `ToolStructuredResult`，不影响功能。

---

## 9. 验证标准

| 项 | 标准 |
| --- | --- |
| 工具列表 | `MCPManager.listTools()` 包含 `local::ScheduleTool.*` 5 条；其中 `meta.ui.resourceUri == "ui://local/schedule-app"` |
| 工具调用 | LLM 调 `createDailyReminder` 后，1.5s 内 ChatUiMessage.type == "MCP_APP" 出现 |
| 资源加载 | `MCPAppsUICache` 命中 `local:ui://local/schedule-app`；重复打开秒开 |
| 列表渲染 | `getAllReminders` 返回 ≥ 1 条时，面板显示对应卡片 |
| 新建交互 | 表单提交 → 1s 内新规则出现在列表 |
| 删除交互 | confirm → cancel → 列表对应项移除 |
| 暗黑模式 | 切换主题后 200ms 内颜色变化 |
| 字号缩放 | 系统字号变化后 200ms 内字号变化 |
| 主线程 | 调用 ScheduleTool 期间 `Choreographer` 不报 `Skipped frames` |
| 跨角色 | 切换 role 后 `refresh()` 显示对应 role 提醒（不在的话为空列表） |

---

## 10. 不在本期范围（明确不做）

- ❌ 周期性 / 农历提醒（仅 ISO8601 + HH:mm + 间隔）
- ❌ 提醒标签、优先级、分类
- ❌ WebView 内编辑已有提醒（仅支持新建 + 删除）
- ❌ 本地工具桥接到其他 UI 资源（`MemoryTool` 等改造单独排期）
- ❌ 离线缓存刷新策略（沿用现有 SWR）

---

## 11. 附录：相关文件清单

| 路径 | 角色 |
| --- | --- |
| `core/protocol/MCPModels.kt` | `MCPTool`、`ToolMeta`、`UIReference`、`UIResource`、`InvokeResult` |
| `core/protocol/MCPManager.kt` | `fetchUIResource`（待扩展）、`registerLocalServer`（待新增） |
| `core/protocol/mcpapps/MCPAppsBridge.kt` | JS 桥入口 |
| `core/protocol/mcpapps/MCPAppsRenderer.kt` | WebView 生命周期 |
| `core/protocol/mcpapps/config/HTMLPackager.kt` | HTML 注入逻辑 |
| `core/protocol/mcpapps/config/RuntimeScriptProvider.kt` | `assets/mcp-apps/runtime.js` 加载 |
| `core/protocol/mcpapps/config/CSSGenerator.kt` | `HostContext` + CSS 变量 |
| `core/agent/tool/ToolStructuredResult.kt` | 三通道结果接口 |
| `core/agent/tool/artifact/McpAppInterceptor.kt` | 远程 MCP UI 拦截（参考实现） |
| `core/agent/tool/artifact/ToolArtifactBus.kt` | artifact 总线 |
| `infra/cli/core/LocalToolCenter.kt` | 本地工具调度入口 |
| `infra/cli/core/ToolInvoker.kt` | 反射 + suspend 调用 |
| `infra/cli/tools/ScheduleTool.kt` | 待改造目标 |
| `assets/mcp-apps/runtime.js` | JS SDK（不可改） |
| `assets/mcp-apps/error_page.html` | 错误页（参考结构） |

---

**版本**：v1.0  ·  2026-06-27  ·  设计稿，待评审后进入实现阶段