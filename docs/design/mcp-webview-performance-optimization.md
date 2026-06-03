# MCP Apps WebView 性能优化方案

> 创建时间：2026-06-03
> 状态：方案评审中
> 涉及模块：`core/protocol/mcpapps/`

---

## 一、问题背景

### 1.1 当前痛点

用户反馈：**打开新的 MCP App 实例时，有时会显示"缓存失效"**，需要重新加载内容，体验不连贯。

### 1.2 当前架构概览

MCP Apps WebView 渲染链路由 4 层缓存 + 1 个预热池组成：

```mermaid
graph TD
    A[新实例请求] --> B{UI资源缓存<br/>MCPAppsUICache<br/>10min TTL / 10MB}
    B -->|命中| C{包装HTML缓存<br/>wrappedHtmlCache<br/>10min TTL / 5MB}
    B -->|未命中/过期| D[网络获取<br/>3次往返: init + initialized + resources/read]
    D --> C
    C -->|命中| E[loadDataWithBaseURL]
    C -->|未命中/过期| F[Jsoup解析+包装<br/>注入runtime.js/CSP/viewport]
    F --> E
    E --> G[WebView渲染<br/>外部CDN资源HTTP请求]
    H[WebView预热池<br/>MCPAppsWebViewPool<br/>1-4个预创建实例] --> E
```

### 1.3 缓存层级说明

| 层级 | 组件 | 存储内容 | 容量 | TTL | 持久化 |
|------|------|----------|------|-----|--------|
| L1 | `MCPAppsUICache` | 原始 HTML 资源 | 10MB | 10分钟 | 内存 |
| L2 | `MCPAppsConfig.wrappedHtmlCache` | Jsoup 包装后 HTML | 5MB | 10分钟 | 内存 |
| L3 | `MCPAppsConfig.cachedRuntimeScript` | runtime.js 脚本 | 单条 | 进程生命周期 | 内存 |
| L4 | WebView HTTP Cache | 外部 CDN 资源 | 系统默认 | 系统控制 | 磁盘 |
| Pool | `MCPAppsWebViewPool` | 预创建的 WebView | 1-4个 | N/A | 内存 |

---

## 二、根因分析

### 2.1 "缓存失效"根因：多层缓存同步过期 + 无 Stale-While-Revalidate

**关键代码路径**（`MCPAppsUICache.getOrLoad()`）：

```kotlin
// 当前逻辑：过期后立即移除 + 标记过期
cache.get(key)?.let { entry ->
    if (System.currentTimeMillis() - entry.timestamp < MAX_AGE_MS) {
        return entry.resource  // 命中
    }
    cache.remove(key)       // ← 立即移除旧数据
    markExpired(key)        // ← 标记过期，ViewHolder 显示过期蒙版
}
// 然后发起网络请求...
```

**问题时序图**：

```mermaid
sequenceDiagram
    participant V as ViewHolder
    participant UC as UICache
    participant WC as WrappedHtmlCache
    participant S as MCP Server

    Note over V: 用户打开新实例 (距上次>10min)
    V->>UC: getOrLoad(key)
    UC->>UC: TTL 检查: 过期!
    UC->>UC: cache.remove(key) + markExpired(key)
    V->>V: isExpired(key)=true → 显示过期蒙版
    UC->>S: 网络请求 (3次往返)
    Note over S: init → initialized → resources/read
    S-->>UC: 返回 HTML 资源
    UC->>UC: cache.put(key, newEntry)
    UC->>WC: wrapHTMLContent (Jsoup解析)
    Note over WC: wrapped HTML 也可能已过期
    WC->>WC: Jsoup.parse + outerHtml
    WC-->>V: loadDataWithBaseURL
    V->>V: 渲染完成，隐藏蒙版
```

**三个子根因**：

| # | 根因 | 影响 |
|---|------|------|
| R1 | **TTL 过短（10分钟）且无 stale-while-revalidate** | UI 模板资源很少变化，10分钟太短。过期后没有"先返回旧数据再后台刷新"的机制，用户直接看到骨架屏/过期蒙版 |
| R2 | **两层缓存独立过期** | `UICache` 和 `wrappedHtmlCache` 各自独立计时，同时过期时造成最坏情况延迟：网络请求 + Jsoup 解析 + 外部资源下载 |
| R3 | **无磁盘持久化缓存** | 所有缓存都是纯内存 `LruCache`。App 进程重启后所有 MCP App UI 必须重新获取 |

### 2.2 次要性能瓶颈

| # | 瓶颈 | 位置 | 说明 |
|---|------|------|------|
| P1 | `sizeOf` 重复分配 | `MCPAppsUICache:51` | 每次 LruCache 操作调用 `toByteArray()` 创建临时数组，增加 GC 压力 |
| P2 | WebView 释放时加载 about:blank | `MCPAppsWebViewPool:144` | `loadUrl("about:blank")` 触发完整页面导航流程（V8 上下文切换） |
| P3 | 预热 WebView 加载空白页 | `MCPAppsWebViewPool:80,98` | `loadData("<html><body></body></html>")` 意义有限，实际使用时会立即覆盖 |
| P4 | 外部 CDN 资源无法跨实例共享 HTTP 缓存 | `MCPAppsRenderer:708` | 每个实例使用唯一 `baseUrl`（`https://mcpapp-{hex}.internal/`），不同 origin 导致 HTTP 缓存无法复用 |
| P5 | Single Flight 异常传播 | `MCPAppsUICache:110-142` | 高并发下多个 await 者同时收到异常，无降级策略 |

---

## 三、优化方案

### 3.1 [P0] Stale-While-Revalidate 缓存策略

**目标**：缓存过期后先返回旧数据渲染，后台异步刷新，用户无感知。

**修改文件**：`MCPAppsUICache.kt`

**方案描述**：

```
当前流程:  缓存过期 → remove + markExpired → 网络请求 → 渲染
优化流程:  缓存过期 → 立即返回旧数据 → 后台异步刷新 → 缓存更新
```

**核心改动**：

1. 在 `CacheEntry` 中新增 `staleExpiresAt` 字段（过期后仍可使用的截止时间）
2. `getOrLoad()` 改为三层判断：
   - **Fresh**（`timestamp + MAX_AGE_MS > now`）：直接返回
   - **Stale**（`timestamp + MAX_AGE_MS <= now < timestamp + STALE_AGE_MS`）：返回旧数据 + 后台触发刷新
   - **Expired**（`now >= timestamp + STALE_AGE_MS`）：移除 + 同步等待网络请求
3. 后台刷新使用 `scope.launch` 异步执行，不阻塞当前渲染

**新增常量**：

```kotlin
private const val MAX_AGE_MS = 30 * 60 * 1000L      // 新鲜期: 30分钟 (从10分钟延长)
private const val STALE_AGE_MS = 120 * 60 * 1000L    // 可用期: 2小时 (过期但仍可serve)
```

**预期效果**：
- 95%+ 的实例打开命中 Stale 缓存，用户无感知加载
- 只有超过 2 小时未使用的资源才会触发同步加载

---

### 3.2 [P0] 延长 UI 资源 TTL

**目标**：减少缓存过期频率。

**修改文件**：`MCPAppsUICache.kt`、`MCPAppsConfig.kt`

**方案描述**：

- `MCPAppsUICache.MAX_AGE_MS`：10min → **30min**
- `MCPAppsConfig.WRAPPED_HTML_TTL_MS`：10min → **30min**
- 两层缓存 TTL 保持一致，且 `wrappedHtmlCache` 的过期检查与 `UICache` 联动

**联动清理**：当 `UICache` 中某个 key 过期/被驱逐时，同时清除 `wrappedHtmlCache` 中对应的条目。

**预期效果**：
- 缓存过期频率降低 3 倍
- 两层缓存联动避免"一层命中另一层未命中"的浪费

---

### 3.3 [P1] sizeOf 缓存 byteSize

**目标**：减少 GC 压力。

**修改文件**：`MCPAppsUICache.kt`

**方案描述**：

```kotlin
// Before
data class CacheEntry(
    val resource: UIResource,
    val timestamp: Long
)
override fun sizeOf(key: String, value: CacheEntry): Int {
    return value.resource.text?.toByteArray()?.size ?: 0  // 每次分配新数组
}

// After
data class CacheEntry(
    val resource: UIResource,
    val timestamp: Long,
    val byteSize: Int = resource.text?.toByteArray()?.size ?: 0  // 创建时计算一次
)
override fun sizeOf(key: String, value: CacheEntry): Int {
    return value.byteSize  // O(1) 直接返回
}
```

**预期效果**：
- 消除 LruCache 每次 get/put 时的临时 byte[] 分配
- 对于 50KB 的 HTML 文件，每次操作减少 ~50KB 临时内存分配

---

### 3.4 [P1] Wrapped HTML 缓存与 UI 缓存联动

**目标**：避免两层缓存状态不一致。

**修改文件**：`MCPAppsUICache.kt`、`MCPAppsConfig.kt`

**方案描述**：

1. `UICache.remove(key)` 时同时调用 `MCPAppsConfig.removeWrappedHtml(key)` 清除对应的 wrapped HTML
2. `UICache.clear()` 时同时调用 `MCPAppsConfig.clearWrappedHtmlCache()`
3. `UICache.clearForServer(serverId)` 时同时清除对应的 wrapped HTML 条目
4. `wrappedHtmlCache` 的 cacheKey 格式为 `serverId:uiUri:embed` 或 `serverId:uiUri:zoom`，需要从 UICache key (`serverId:uiUri`) 映射过去

**预期效果**：
- 缓存状态始终一致
- 避免 UI 缓存清除后 wrapped HTML 仍占内存

---

### 3.5 [P1] 统一 baseUrl 共享 HTTP 缓存

**目标**：让不同实例的 WebView 共享外部 CDN 资源的 HTTP 缓存。

**修改文件**：`MCPAppsRenderer.kt`、`MCPAppsConfig.kt`

**方案描述**：

当前每个实例使用唯一 baseUrl：
```kotlin
// Before
val baseUrl = MCPAppsConfig.originForInstance(instanceId)
// → "https://mcpapp-<hex>.internal/"（每个实例不同）
```

改为使用统一的 baseUrl：
```kotlin
// After
val baseUrl = "https://mcp-apps.local/"  // 所有实例共享
```

**localStorage 隔离替代方案**：
- 不再依赖 origin 隔离 localStorage
- 改为在 runtime.js 中使用 namespace 前缀：`__MCP_STORAGE_{instanceId}__`
- 或完全禁用 localStorage（MCP App 不应依赖持久化存储）

**风险评估**：
- 需要验证 MCP App SDK 是否依赖 localStorage 的 origin 隔离
- 如果 SDK 不依赖，此方案安全可行
- 如果 SDK 依赖，可改为"按 serverId 共享 origin"而非"按 instanceId 隔离"

**预期效果**：
- 外部 CDN 资源（React、Tailwind 等）在不同实例间共享 HTTP 缓存
- 减少重复网络下载，预计节省 200-500KB/实例

---

### 3.6 [P2] WebView Pool 释放优化

**目标**：减少 WebView 归还池时的开销。

**修改文件**：`MCPAppsWebViewPool.kt`

**方案描述**：

```kotlin
// Before
fun release(webView: WebView) {
    webView.stopLoading()
    webView.loadUrl("about:blank")  // ← 触发完整页面导航
    webView.removeJavascriptInterface("MCPAppsHost")
    ...
}

// After
fun release(webView: WebView) {
    webView.stopLoading()
    // 不加载 about:blank，只清理必要状态
    webView.removeJavascriptInterface("MCPAppsHost")
    webView.clearHistory()
    webView.clearCache(false)  // 只清内存缓存，保留磁盘缓存
    webView.evaluateJavascript("document.open();document.close();", null)  // 轻量级清空
    ...
}
```

**预期效果**：
- 归还 WebView 时减少一次完整的页面导航开销
- 降低 V8 引擎的上下文切换成本

---

### 3.7 [P2] 预热 WebView 跳过空白页加载

**目标**：减少预热时的无效开销。

**修改文件**：`MCPAppsWebViewPool.kt`

**方案描述**：

```kotlin
// Before (warmUp 阶段1+阶段2)
wv.loadData("<html><body></body></html>", "text/html", "UTF-8")

// After
// 只创建 WebView 并配置 settings，不加载任何内容
// WebView 的 V8 引擎在 javaScriptEnabled=true 时已初始化
// 无需额外加载空白页
val wv = createWebView(context)
// 不调用 loadData，直接入池
```

**预期效果**：
- 预热阶段减少 4 次无意义的页面渲染
- 启动时减少约 50-100ms 的预热时间

---

## 四、实施计划

### 第一阶段：核心缓存优化（预计 2-3h）

| 步骤 | 内容 | 验证标准 |
|------|------|----------|
| 1 | 实现 Stale-While-Revalidate（方案 3.1） | 缓存过期后仍返回旧数据，后台刷新 |
| 2 | 延长 TTL 到 30 分钟（方案 3.2） | 两个缓存 TTL 一致 |
| 3 | 两层缓存联动清理（方案 3.4） | 清除 UI 缓存时 wrapped HTML 同步清除 |

### 第二阶段：内存与 GC 优化（预计 1h）

| 步骤 | 内容 | 验证标准 |
|------|------|----------|
| 4 | sizeOf 缓存 byteSize（方案 3.3） | 无临时 byte[] 分配 |

### 第三阶段：WebView 池优化（预计 1h）

| 步骤 | 内容 | 验证标准 |
|------|------|----------|
| 5 | 释放时跳过 about:blank（方案 3.6） | 归还后 WebView 状态干净 |
| 6 | 预热跳过空白页加载（方案 3.7） | 预热速度提升 |

### 第四阶段：HTTP 缓存共享（预计 2h，需验证风险）

| 步骤 | 内容 | 验证标准 |
|------|------|----------|
| 7 | 统一 baseUrl + localStorage 替代（方案 3.5） | CDN 资源跨实例共享，localStorage 隔离正常 |

---

## 五、风险与回退

| 方案 | 风险 | 回退方案 |
|------|------|----------|
| Stale-While-Revalidate | 用户看到过期内容（如果后台刷新失败） | 添加 stale 最大使用时间上限（2h），超过后强制同步刷新 |
| 延长 TTL | 服务器端 UI 更新后客户端长时间不感知 | 支持服务器推送缓存失效通知（未来扩展） |
| 统一 baseUrl | MCP App SDK 可能依赖 localStorage origin 隔离 | 回退为按 serverId 共享 origin（同 server 的实例共享，不同 server 隔离） |
| 跳过 about:blank | WebView 状态残留导致下次加载异常 | 如发现残留问题，改用 `loadData("about:blank")` 替代 `loadUrl` |

---

## 六、性能指标监控

利用现有的 `RenderMetrics` 数据类，增加以下监控维度：

| 指标 | 说明 | 目标值 |
|------|------|--------|
| `cache_hit_rate` | UI 缓存命中率（含 stale 命中） | > 90% |
| `stale_serve_rate` | Stale 缓存服务率 | > 70%（优化后应显著上升） |
| `wrapped_html_hit_rate` | 包装 HTML 缓存命中率 | > 85% |
| `total_render_ms` | 总渲染耗时（创建 → 骨架屏淡出） | < 500ms |
| `network_refetch_rate` | 需要网络重新获取的比例 | < 10% |

---

## 七、文件修改清单

| 文件 | 修改内容 |
|------|----------|
| `mcpapps/MCPAppsUICache.kt` | Stale-While-Revalidate、TTL 延长、byteSize 缓存、联动清理 |
| `mcpapps/MCPAppsConfig.kt` | wrappedHtmlCache TTL 延长、联动清理接口、baseUrl 统一 |
| `mcpapps/MCPAppsWebViewPool.kt` | 释放优化、预热优化 |
| `mcpapps/MCPAppsRenderer.kt` | baseUrl 统一、联动清理调用 |
