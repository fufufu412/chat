# MCP Apps UI 缓存方案设计

**日期**: 2026-05-14
**状态**: 待实现
**作者**: Claude

---

## 1. 问题背景

### 1.1 当前问题

MCP App UI 在退出聊天界面后会消失，再次进入需要重新请求服务器获取 UI 并渲染。

**数据流**:
```
ChatMessageAdapter.bind()
    → MCPAppsRenderer.createEmbeddedWebView()
    → MCPAppsRenderer.loadUIResource()
    → MCPManager.fetchUIResource()
    → 每次创建新连接，发送 initialize → initialized → resources/read
```

**痛点**:
- 每次进入聊天界面都要重新请求服务器
- 无状态 MCP 服务器需要完整的初始化握手
- WebView 销毁后 HTML 内容丢失
- RecyclerView 滑动时重复创建/销毁 WebView

### 1.2 目标

- 缓存 MCP App UI 资源，避免重复网络请求
- 提供缓存失效后的蒙版提示和重新加载功能
- 防止并发穿透（Cache Stampede）
- 控制内存使用，避免无限增长
- 正确处理 Android 生命周期

---

## 2. 架构设计

### 2.1 整体架构

```
┌─────────────────────────────────────────────────────────────────────┐
│                     ViewModel / Fragment                             │
│  (持有 viewModelScope，处理协程)                                      │
├─────────────────────────────────────────────────────────────────────┤
│  onReload(serverId, uiUri) {                                        │
│      viewModelScope.launch {                                        │
│          val resource = mcpManager.refreshUIResource(...)           │
│          adapter.notifyItemChanged(position, resource)              │
│      }                                                              │
│  }                                                                  │
└─────────────────────────────────────────────────────────────────────┘
                              │
                              │ callback
                              ▼
┌─────────────────────────────────────────────────────────────────────┐
│                  MCPAppMessageViewHolder                             │
│  (不持有 scope，只负责 UI 绑定)                                        │
├─────────────────────────────────────────────────────────────────────┤
│  bind(message, resource) {                                          │
│      if (sameData) return  // 防止重复                               │
│      destroyWebView()       // 完整销毁                              │
│      renderer.renderUIResource(container, resource)  // 只渲染      │
│  }                                                                  │
│                                                                     │
│  onReload callback → 交给上层处理                                    │
└─────────────────────────────────────────────────────────────────────┘
                              │
                              │ renderUIResource(resource)
                              ▼
┌─────────────────────────────────────────────────────────────────────┐
│                     MCPAppsRenderer                                  │
│  (只负责 WebView 创建和渲染，不负责网络)                                │
├─────────────────────────────────────────────────────────────────────┤
│  renderUIResource(container, resource) → WebView                    │
│  createEmbeddedWebView(container, serverId, uiUri) → WebView        │
│  cleanup()                                                          │
└─────────────────────────────────────────────────────────────────────┘
                              │
                              │ getOrLoad(key)
                              ▼
┌─────────────────────────────────────────────────────────────────────┐
│                     MCPAppsUICache (@Singleton)                      │
├─────────────────────────────────────────────────────────────────────┤
│  cache: LruCache<String, CacheEntry>      // LRU 自动淘汰           │
│  loadingMap: ConcurrentHashMap<String, Deferred<UIResource?>>       │
│  expiredKeys: MutableStateFlow<Set<String>>                         │
│                                                                     │
│  - getOrLoad(key, loader): UIResource?                              │
│  - refresh(key, loader): UIResource?  // 强制刷新，取消竞态           │
│  - isExpired(key): Boolean                                          │
│  - markExpired(key)                                                 │
│  - clearExpiredState(key)                                           │
└─────────────────────────────────────────────────────────────────────┘
                              │
                              │ fetchFromServer()
                              ▼
┌─────────────────────────────────────────────────────────────────────┐
│                     MCPManager                                        │
├─────────────────────────────────────────────────────────────────────┤
│  fetchUIResource(serverId, uri) → UIResource?                       │
│  refreshUIResource(serverId, uri) → UIResource?                     │
│  fetchFromServer(serverId, uri) → UIResource?  // 实际网络请求        │
└─────────────────────────────────────────────────────────────────────┘
```

### 2.2 职责拆分

| 组件 | 职责 |
|------|------|
| MCPAppsUICache | 缓存管理、Single Flight、失效状态 |
| MCPManager | 网络请求、资源获取 |
| MCPAppsRenderer | WebView 创建和渲染（不负责网络） |
| ViewHolder | UI 绑定、callback 传递 |
| ViewModel/Fragment | 协程管理、reload 处理 |

---

## 3. MCPAppsUICache 详细设计

### 3.1 数据结构

```kotlin
@Singleton
class MCPAppsUICache @Inject constructor() {

    companion object {
        private const val MAX_CACHE_SIZE = 30  // 最多缓存 30 个页面
        private const val MAX_AGE_MS = 10 * 60 * 1000L  // 10 分钟失效
    }

    data class CacheEntry(
        val resource: UIResource,
        val timestamp: Long
    )

    // LRU 缓存，自动淘汰最久未使用的条目
    private val cache = object : LruCache<String, CacheEntry>(MAX_CACHE_SIZE) {
        override fun sizeOf(key: String, value: CacheEntry): Int = 1
    }

    // Single Flight: 防止并发穿透
    private val loadingMap = ConcurrentHashMap<String, Deferred<UIResource?>>()

    // 已失效的 key 集合（用于 UI 查询）
    private val _expiredKeys = MutableStateFlow<Set<String>>(emptySet())
    val expiredKeys: StateFlow<Set<String>> = _expiredKeys.asStateFlow()

    private val scope = CoroutineScope(Dispatchers.IO + SupervisorJob())
}
```

### 3.2 核心方法

#### 3.2.1 getOrLoad - Single Flight 模式

```kotlin
suspend fun getOrLoad(
    key: String,
    loader: suspend () -> UIResource?
): UIResource? {
    // 1. 检查缓存（带失效检查）
    synchronized(cache) {
        cache.get(key)?.let { entry ->
            if (System.currentTimeMillis() - entry.timestamp < MAX_AGE_MS) {
                return entry.resource
            }
            cache.remove(key)
            markExpired(key)
        }
    }

    // 2. Single Flight: 检查是否有正在进行的请求
    loadingMap[key]?.let { deferred ->
        return deferred.await()
    }

    // 3. 创建新的请求
    val deferred = scope.async {
        try {
            loader()?.also { resource ->
                synchronized(cache) {
                    cache.put(key, CacheEntry(resource, System.currentTimeMillis()))
                }
            }
        } finally {
            loadingMap.remove(key)
        }
    }

    loadingMap[key] = deferred
    return deferred.await()
}
```

#### 3.2.2 refresh - 强制刷新（处理竞态）

```kotlin
suspend fun refresh(
    key: String,
    loader: suspend () -> UIResource?
): UIResource? {
    // 1. 清除缓存
    synchronized(cache) {
        cache.remove(key)
    }

    // 2. 取消正在进行的请求（处理竞态）
    loadingMap.remove(key)?.cancel()

    // 3. 清除失效标记
    clearExpiredState(key)

    // 4. 创建新请求
    return getOrLoad(key, loader)
}
```

#### 3.2.3 失效状态管理

```kotlin
fun generateKey(serverId: String, uiUri: String): String = "$serverId:$uiUri"

fun isExpired(key: String): Boolean = _expiredKeys.value.contains(key)

fun markExpired(key: String) {
    _expiredKeys.value += key
}

fun clearExpiredState(key: String) {
    _expiredKeys.value -= key
}

fun clear() {
    synchronized(cache) { cache.evictAll() }
    loadingMap.clear()
    _expiredKeys.value = emptySet()
}

fun clearForServer(serverId: String) {
    synchronized(cache) {
        val keysToRemove = cache.snapshot().keys.filter { it.startsWith("$serverId:") }
        keysToRemove.forEach { cache.remove(it) }
    }
}
```

---

## 4. MCPManager 扩展

### 4.1 新增方法

```kotlin
@Inject lateinit var uiCache: MCPAppsUICache

/**
 * 获取 UI 资源（使用缓存）
 */
suspend fun fetchUIResource(serverId: String, uri: String): UIResource? {
    val key = uiCache.generateKey(serverId, uri)
    return uiCache.getOrLoad(key) {
        fetchFromServer(serverId, uri)
    }
}

/**
 * 强制刷新 UI 资源（跳过缓存）
 */
suspend fun refreshUIResource(serverId: String, uri: String): UIResource? {
    val key = uiCache.generateKey(serverId, uri)
    return uiCache.refresh(key) {
        fetchFromServer(serverId, uri)
    }
}

/**
 * 实际网络请求（私有方法）
 */
private suspend fun fetchFromServer(serverId: String, uri: String): UIResource? {
    // 原有的 initialize → initialized → resources/read 逻辑
}
```

---

## 5. MCPAppsRenderer 扩展

### 5.1 新增 renderUIResource 方法

```kotlin
/**
 * 直接渲染已获取的资源（不触发网络请求）
 */
fun renderUIResource(
    container: FrameLayout,
    serverId: String,
    resource: UIResource
): WebView {
    val webView = WebView(context)
    setupWebView(webView, serverId)

    val htmlContent = when {
        resource.text != null -> resource.text
        resource.blob != null -> {
            android.util.Base64.decode(resource.blob, android.util.Base64.DEFAULT)
                .toString(Charsets.UTF_8)
        }
        else -> ""
    }

    val wrappedHtml = MCPAppsConfig.wrapHTMLContent(htmlContent)
    webView.loadDataWithBaseURL(
        "https://mcp-apps.local/",
        wrappedHtml,
        "text/html",
        "UTF-8",
        null
    )

    container.addView(webView)
    return webView
}
```

---

## 6. ViewHolder 设计

### 6.1 蒙版 UI

**布局修改** (`item_message_mcp_app.xml`):

```xml
<FrameLayout
    android:id="@+id/webViewContainer"
    android:layout_width="match_parent"
    android:layout_height="wrap_content">

    <!-- WebView -->

    <!-- 会话结束蒙版 -->
    <FrameLayout
        android:id="@+id/sessionExpiredOverlay"
        android:layout_width="match_parent"
        android:layout_height="match_parent"
        android:background="#80FFFFFF"
        android:visibility="gone"
        android:clickable="true">

        <!-- 马赛克效果背景 -->
        <View
            android:layout_width="match_parent"
            android:layout_height="match_parent"
            android:background="@drawable/bg_mosaic_overlay" />

        <LinearLayout
            android:layout_width="wrap_content"
            android:layout_height="wrap_content"
            android:layout_gravity="center"
            android:gravity="center"
            android:orientation="vertical">

            <TextView
                android:layout_width="wrap_content"
                android:layout_height="wrap_content"
                android:text="会话已结束"
                android:textColor="#666666"
                android:textSize="14sp" />

            <Button
                android:id="@+id/btnReload"
                android:layout_width="wrap_content"
                android:layout_height="32dp"
                android:layout_marginTop="8dp"
                android:text="重新加载"
                style="@style/Widget.MaterialComponents.Button.TextButton" />
        </LinearLayout>
    </FrameLayout>
</FrameLayout>
```

### 6.2 ViewHolder 逻辑

```kotlin
class MCPAppMessageViewHolder(
    private val binding: ItemMessageMcpAppBinding,
    private val onDoubleClick: ((String) -> Unit)? = null,
    private val onReload: ((String, String) -> Unit)? = null  // callback，不持有 scope
) : RecyclerView.ViewHolder(binding.root) {

    private var webView: WebView? = null
    private var lastServerId: String? = null
    private var lastUiUri: String? = null

    fun bind(
        message: ChatUiMessage,
        showTimestamp: Boolean,
        botAvatarPath: String?,
        mcpAppsRenderer: MCPAppsRenderer?,
        uiCache: MCPAppsUICache?,
        resource: UIResource? = null  // 可选：已获取的资源
    ) {
        val serverId = message.mcpAppServerId
        val uiUri = message.mcpAppUri

        // 防止重复 bind
        if (lastServerId == serverId && lastUiUri == uiUri && webView != null) {
            return
        }

        // 不同数据，销毁旧 WebView
        destroyWebView()
        lastServerId = serverId
        lastUiUri = uiUri

        // 检查缓存是否失效
        val key = uiCache?.generateKey(serverId ?: "", uiUri ?: "")
        if (key != null && uiCache?.isExpired(key) == true) {
            showExpiredOverlay()
        } else {
            hideExpiredOverlay()
            loadWebView(serverId, uiUri, mcpAppsRenderer, resource)
        }

        // 重新加载按钮
        binding.btnReload.setOnClickListener {
            onReload?.invoke(serverId ?: "", uiUri ?: "")
        }
    }

    private fun loadWebView(
        serverId: String?,
        uiUri: String?,
        renderer: MCPAppsRenderer?,
        resource: UIResource?
    ) {
        if (serverId == null || uiUri == null || renderer == null) return

        binding.webViewContainer.removeAllViews()

        if (resource != null) {
            // 直接渲染已获取的资源
            webView = renderer.renderUIResource(binding.webViewContainer, serverId, resource)
        } else {
            // 需要从缓存/网络获取
            webView = renderer.createEmbeddedWebView(binding.webViewContainer, serverId, uiUri)
        }
    }

    private fun showExpiredOverlay() {
        binding.sessionExpiredOverlay.visibility = View.VISIBLE
    }

    private fun hideExpiredOverlay() {
        binding.sessionExpiredOverlay.visibility = View.GONE
    }

    /**
     * 完整销毁 WebView（防止内存泄漏）
     */
    private fun destroyWebView() {
        webView?.apply {
            stopLoading()
            clearHistory()
            clearCache(false)
            loadUrl("about:blank")
            removeAllViews()
            removeJavascriptInterface("MCPAppsHost")
            parent?.let { (it as ViewGroup).removeView(this) }
            destroy()
        }
        webView = null
    }

    fun unbind() {
        destroyWebView()
    }
}
```

---

## 7. ViewModel/Fragment 处理 reload

```kotlin
// 在 Fragment 或 ViewModel 中
private fun onReload(serverId: String, uiUri: String) {
    viewModelScope.launch {
        // 显示加载状态
        val position = findPositionByServerIdAndUri(serverId, uiUri)
        adapter.showLoadingAt(position)

        // 强制刷新
        val resource = mcpManager.refreshUIResource(serverId, uiUri)

        // 更新 UI
        adapter.hideLoadingAt(position)
        if (resource != null) {
            adapter.updateResourceAt(position, resource)
        } else {
            adapter.showErrorAt(position, "重新加载失败")
        }
    }
}
```

---

## 8. 文件变更清单

| 文件 | 变更类型 | 说明 |
|------|----------|------|
| `MCPAppsUICache.kt` | 新增 | 缓存管理器（Single Flight + LRU + 失效状态） |
| `MCPManager.kt` | 修改 | 添加 refreshUIResource()，注入 uiCache |
| `MCPAppsRenderer.kt` | 修改 | 新增 renderUIResource()，职责拆分 |
| `item_message_mcp_app.xml` | 修改 | 添加蒙版覆盖层 + btnReload |
| `bg_mosaic_overlay.xml` | 新增 | 马赛克背景 drawable |
| `ChatMessageAdapter.kt` | 修改 | ViewHolder callback + bind 重复检查 + 完整销毁 |
| `ChatFragment.kt` | 修改 | 处理 onReload callback |

---

## 9. 关键设计决策

### 9.1 为什么用 LruCache 而不是 ConcurrentHashMap？

- LruCache 自动淘汰最久未使用的条目，防止内存无限增长
- Android 提供的线程安全实现
- 30 个页面足够大多数场景

### 9.2 为什么用 Single Flight？

- 防止 Cache Stampede（缓存击穿）
- RecyclerView 可能同时渲染多个相同 UI 的消息
- 100 个并发请求 → 只执行 1 次网络请求

### 9.3 为什么 ViewHolder 不持有 CoroutineScope？

- RecyclerView ViewHolder 生命周期与 Activity/Fragment 不同
- ViewHolder 销毁后协程可能仍在运行
- 容易导致 IllegalStateException 或 NPE

### 9.4 为什么 WebView 只负责渲染？

- 职责拆分，避免重复网络请求
- refreshUIResource() + renderUIResource() 而不是 createEmbeddedWebView()
- 便于未来支持多种 UI 类型（React/Vue/Compose）

---

## 10. 风险与注意事项

1. **WebView 内存泄漏** - 必须完整销毁（stopLoading → clearHistory → destroy）
2. **竞态条件** - refresh 时必须取消旧的 Deferred
3. **bind 重复执行** - 添加 sameData 检查
4. **命名清晰** - clearExpiredState 而不是 clearExpired

---

## 11. 后续优化建议

1. **MCP 长连接池** - 避免每次 initialize → initialized
2. **磁盘缓存** - 支持应用重启后缓存仍可用
3. **多资源支持** - UI 可能包含多个资源（CSS、JS）
4. **ETAG/Version** - 更精确的缓存失效机制