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

### 6.1 蒙版 UI（优化版）

**设计原则**：
- 放弃"马赛克"，改用"半透明遮罩 + 模糊效果"，传达"内容已休眠"而非"内容损坏"
- 使用渐变动画切换状态，避免 UI 闪烁
- 胶囊按钮 + Ripple 效果，提升质感

**布局修改** (`item_message_mcp_app.xml`):

```xml
<FrameLayout
    android:id="@+id/webViewContainer"
    android:layout_width="match_parent"
    android:layout_height="wrap_content"
    android:animateLayoutChanges="true">

    <!-- WebView 容器 -->

    <!-- 会话结束蒙版 - 半透明遮罩而非马赛克 -->
    <FrameLayout
        android:id="@+id/sessionExpiredOverlay"
        android:layout_width="match_parent"
        android:layout_height="match_parent"
        android:background="#CCF5F5F5"
        android:visibility="gone"
        android:clickable="true"
        android:focusable="true">

        <!-- 模糊效果背景（可选：使用 RenderScript 或第三方库实现高斯模糊） -->
        <View
            android:layout_width="match_parent"
            android:layout_height="match_parent"
            android:background="@drawable/bg_blur_overlay" />

        <!-- 提示卡片 -->
        <androidx.cardview.widget.CardView
            android:layout_width="wrap_content"
            android:layout_height="wrap_content"
            android:layout_gravity="center"
            app:cardCornerRadius="12dp"
            app:cardElevation="2dp"
            app:cardBackgroundColor="#FFFFFF">

            <LinearLayout
                android:layout_width="wrap_content"
                android:layout_height="wrap_content"
                android:gravity="center"
                android:orientation="vertical"
                android:padding="16dp">

                <!-- 刷新图标 -->
                <ImageView
                    android:layout_width="32dp"
                    android:layout_height="32dp"
                    android:src="@drawable/ic_refresh"
                    app:tint="#5F6368" />

                <TextView
                    android:layout_width="wrap_content"
                    android:layout_height="wrap_content"
                    android:layout_marginTop="8dp"
                    android:text="会话已休眠"
                    android:textColor="#5F6368"
                    android:textSize="14sp"
                    android:fontFamily="sans-serif-medium" />

                <!-- 胶囊按钮 -->
                <Button
                    android:id="@+id/btnReload"
                    android:layout_width="wrap_content"
                    android:layout_height="36dp"
                    android:layout_marginTop="12dp"
                    android:text="↻ 重新连接"
                    android:textSize="13sp"
                    android:background="@drawable/bg_pill_button"
                    android:textColor="#1A73E8"
                    android:foreground="?attr/selectableItemBackgroundBorderless" />
            </LinearLayout>
        </androidx.cardview.widget.CardView>
    </FrameLayout>

    <!-- 加载状态 - 骨架屏而非 ProgressBar -->
    <LinearLayout
        android:id="@+id/loadingSkeleton"
        android:layout_width="match_parent"
        android:layout_height="100dp"
        android:orientation="vertical"
        android:padding="16dp"
        android:visibility="gone">

        <View
            android:layout_width="match_parent"
            android:layout_height="20dp"
            android:background="@drawable/bg_skeleton_rect" />

        <View
            android:layout_width="60%"
            android:layout_height="20dp"
            android:layout_marginTop="8dp"
            android:background="@drawable/bg_skeleton_rect" />

        <View
            android:layout_width="match_parent"
            android:layout_height="40dp"
            android:layout_marginTop="8dp"
            android:background="@drawable/bg_skeleton_rect" />
    </LinearLayout>
</FrameLayout>
```

**Drawable 文件**:

```xml
<!-- bg_blur_overlay.xml - 半透明模糊效果 -->
<shape xmlns:android="http://schemas.android.com/apk/res/android"
    android:shape="rectangle">
    <solid android:color="#E0FFFFFF" />
</shape>

<!-- bg_pill_button.xml - 胶囊按钮 -->
<shape xmlns:android="http://schemas.android.com/apk/res/android"
    android:shape="rectangle">
    <solid android:color="#E8F0FE" />
    <corners android:radius="18dp" />
</shape>

<!-- bg_skeleton_rect.xml - 骨架屏矩形 -->
<shape xmlns:android="http://schemas.android.com/apk/res/android"
    android:shape="rectangle">
    <solid android:color="#F0F0F0" />
    <corners android:radius="4dp" />
</shape>
```

### 6.2 ViewHolder 逻辑（完整版）

**关键改进**：
1. **Job 生命周期管理** - 防止滑动复用导致的协程泄漏
2. **失败状态恢复** - 重新加载失败后恢复蒙版状态
3. **防抖机制** - 禁用按钮防止多次点击
4. **渐变动画** - 使用 Alpha 动画切换状态

```kotlin
class MCPAppMessageViewHolder(
    private val binding: ItemMessageMcpAppBinding,
    private val onDoubleClick: ((String) -> Unit)? = null,
    private val onReload: ((String, String, Int) -> Unit)? = null,  // callback + position
    private val scope: CoroutineScope  // 生命周期与 Fragment/Activity 对齐
) : RecyclerView.ViewHolder(binding.root) {

    private var webView: WebView? = null
    private var lastServerId: String? = null
    private var lastUiUri: String? = null
    private var reloadJob: Job? = null  // 核心：追踪加载任务
    private var currentKey: String? = null

    fun bind(
        message: ChatUiMessage,
        showTimestamp: Boolean,
        botAvatarPath: String?,
        mcpAppsRenderer: MCPAppsRenderer?,
        uiCache: MCPAppsUICache?,
        mcpManager: MCPManager?,
        resource: UIResource? = null
    ) {
        val serverId = message.mcpAppServerId
        val uiUri = message.mcpAppUri

        // 核心：绑定前先取消旧任务，防止滑动复用导致错乱
        reloadJob?.cancel()
        reloadJob = null

        // 防止重复 bind（相同数据）
        if (lastServerId == serverId && lastUiUri == uiUri && webView != null) {
            return
        }

        // 不同数据，销毁旧 WebView
        destroyWebView()
        lastServerId = serverId
        lastUiUri = uiUri
        currentKey = uiCache?.generateKey(serverId ?: "", uiUri ?: "")

        // 检查缓存是否失效
        if (currentKey != null && uiCache?.isExpired(currentKey!!) == true) {
            showExpiredOverlay(animate = true)
        } else {
            hideExpiredOverlay(animate = true)
            loadWebView(serverId, uiUri, mcpAppsRenderer, resource)
        }

        // 重新加载按钮（带防抖）
        binding.btnReload.setOnClickListener {
            // 核心：防止重复点击
            if (reloadJob?.isActive == true) return@setOnClickListener
            onReloadClicked(serverId, uiUri, mcpAppsRenderer, uiCache, mcpManager)
        }
    }

    /**
     * 重新加载点击处理（完整版）
     */
    private fun onReloadClicked(
        serverId: String?,
        uiUri: String?,
        renderer: MCPAppsRenderer?,
        cache: MCPAppsUICache?,
        manager: MCPManager?
    ) {
        if (serverId == null || uiUri == null || renderer == null || cache == null || manager == null) {
            return
        }

        val key = cache.generateKey(serverId, uiUri)

        // 1. 禁用按钮，防止多次点击
        binding.btnReload.isEnabled = false

        // 2. 清除失效标记
        cache.clearExpiredState(key)

        // 3. 切换 UI（带动画）
        hideExpiredOverlay(animate = true)
        showLoadingSkeleton(animate = true)

        // 4. 销毁旧 WebView
        destroyWebView()

        // 5. 开启新协程任务
        reloadJob = scope.launch {
            try {
                // 强制刷新缓存
                val resource = manager.refreshUIResource(serverId, uiUri)

                // 核心：检查 isActive，防止 ViewHolder 被滑走复用
                if (!isActive) return@launch

                withContext(Dispatchers.Main) {
                    hideLoadingSkeleton(animate = true)
                    if (resource != null) {
                        loadWebView(serverId, uiUri, renderer, resource)
                    } else {
                        // 核心：失败时恢复蒙版状态，让用户可以重试
                        cache.markExpired(key)
                        showExpiredOverlay(animate = true)
                        showErrorToast("重新加载失败，请重试")
                    }
                }
            } catch (e: CancellationException) {
                // 正常取消，不做处理
            } catch (e: Exception) {
                if (!isActive) return@launch
                withContext(Dispatchers.Main) {
                    hideLoadingSkeleton(animate = true)
                    cache.markExpired(key)
                    showExpiredOverlay(animate = true)
                    showErrorToast("网络错误: ${e.message}")
                }
            } finally {
                withContext(Dispatchers.Main) {
                    binding.btnReload.isEnabled = true
                }
            }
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
            webView = renderer.renderUIResource(binding.webViewContainer, serverId, resource)
        } else {
            webView = renderer.createEmbeddedWebView(binding.webViewContainer, serverId, uiUri)
        }
    }

    // ===== UI 状态切换（带渐变动画） =====

    private fun showExpiredOverlay(animate: Boolean = false) {
        if (animate) {
            binding.sessionExpiredOverlay.alpha = 0f
            binding.sessionExpiredOverlay.visibility = View.VISIBLE
            binding.sessionExpiredOverlay.animate()
                .alpha(1f)
                .setDuration(200)
                .start()
        } else {
            binding.sessionExpiredOverlay.visibility = View.VISIBLE
        }
    }

    private fun hideExpiredOverlay(animate: Boolean = false) {
        if (animate && binding.sessionExpiredOverlay.visibility == View.VISIBLE) {
            binding.sessionExpiredOverlay.animate()
                .alpha(0f)
                .setDuration(200)
                .withEndAction { binding.sessionExpiredOverlay.visibility = View.GONE }
                .start()
        } else {
            binding.sessionExpiredOverlay.visibility = View.GONE
        }
    }

    private fun showLoadingSkeleton(animate: Boolean = false) {
        if (animate) {
            binding.loadingSkeleton.alpha = 0f
            binding.loadingSkeleton.visibility = View.VISIBLE
            binding.loadingSkeleton.animate()
                .alpha(1f)
                .setDuration(150)
                .start()
        } else {
            binding.loadingSkeleton.visibility = View.VISIBLE
        }
    }

    private fun hideLoadingSkeleton(animate: Boolean = false) {
        if (animate && binding.loadingSkeleton.visibility == View.VISIBLE) {
            binding.loadingSkeleton.animate()
                .alpha(0f)
                .setDuration(150)
                .withEndAction { binding.loadingSkeleton.visibility = View.GONE }
                .start()
        } else {
            binding.loadingSkeleton.visibility = View.GONE
        }
    }

    private fun showErrorToast(message: String) {
        Toast.makeText(binding.root.context, message, Toast.LENGTH_SHORT).show()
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

    /**
     * 核心：ViewHolder 被回收时，必须取消协程并销毁 WebView
     */
    fun unbind() {
        reloadJob?.cancel()
        reloadJob = null
        destroyWebView()
    }
}
```

---

## 7. ViewModel/Fragment 处理 reload（更新版）

```kotlin
// 在 Fragment 或 ViewModel 中
private val reloadJobs = mutableMapOf<String, Job>()  // 追踪每个 key 的 reload 任务

private fun onReload(serverId: String, uiUri: String, position: Int) {
    val key = "$serverId:$uiUri"

    // 取消之前的 reload 任务（防抖）
    reloadJobs[key]?.cancel()

    reloadJobs[key] = viewModelScope.launch {
        try {
            // 显示加载状态
            adapter.showLoadingAt(position)

            // 强制刷新
            val resource = mcpManager.refreshUIResource(serverId, uiUri)

            // 更新 UI
            adapter.hideLoadingAt(position)
            if (resource != null) {
                adapter.updateResourceAt(position, resource)
            } else {
                // 失败时恢复蒙版状态
                uiCache.markExpired(key)
                adapter.showExpiredAt(position)
            }
        } catch (e: CancellationException) {
            // 正常取消
        } finally {
            reloadJobs.remove(key)
        }
    }
}

// Fragment 销毁时清理
override fun onDestroyView() {
    super.onDestroyView()
    reloadJobs.values.forEach { it.cancel() }
    reloadJobs.clear()
}
```

---

## 8. 文件变更清单

| 文件 | 变更类型 | 说明 |
|------|----------|------|
| `MCPAppsUICache.kt` | 新增 | 缓存管理器（Single Flight + LRU + 失效状态） |
| `MCPManager.kt` | 修改 | 添加 refreshUIResource()，注入 uiCache |
| `MCPAppsRenderer.kt` | 修改 | 新增 renderUIResource()，职责拆分 |
| `item_message_mcp_app.xml` | 修改 | 添加蒙版覆盖层 + 骨架屏 + btnReload |
| `bg_blur_overlay.xml` | 新增 | 半透明模糊背景 |
| `bg_pill_button.xml` | 新增 | 胶囊按钮背景 |
| `bg_skeleton_rect.xml` | 新增 | 骨架屏矩形背景 |
| `ic_refresh.xml` | 新增 | 刷新图标 |
| `ChatMessageAdapter.kt` | 修改 | ViewHolder Job 管理 + 防抖 + 渐变动画 |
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

### 10.1 内存与生命周期

1. **WebView 内存泄漏** - 必须完整销毁（stopLoading → clearHistory → destroy）
2. **竞态条件** - refresh 时必须取消旧的 Deferred
3. **bind 重复执行** - 添加 sameData 检查
4. **命名清晰** - clearExpiredState 而不是 clearExpired

### 10.2 RecyclerView 复用场景（关键）

5. **滑动复用导致协程泄漏** - ViewHolder 被滑走复用时，旧的 reloadJob 必须取消
   - 解决：bind 开始时 `reloadJob?.cancel()`
   - 解决：unbind 时 `reloadJob?.cancel()`

6. **请求期间 ViewHolder 被复用** - 网络请求回来后可能绑定到新数据
   - 解决：协程内检查 `isActive`，若已取消则 return

7. **重新加载失败后状态丢失** - 用户失去重试机会
   - 解决：失败时恢复蒙版状态 `cache.markExpired(key)` + `showExpiredOverlay()`

### 10.3 用户体验

8. **频繁点击防抖** - 防止多次触发 reload
   - 解决：点击后 `btnReload.isEnabled = false`，finally 中恢复

9. **UI 闪烁** - GONE/VISIBLE 瞬间切换导致跳动
   - 解决：使用 Alpha 动画渐变切换
   - 解决：父容器添加 `android:animateLayoutChanges="true"`

10. **ProgressBar 质感差** - 原生圆形进度条显得简陋
    - 解决：使用骨架屏 (Skeleton Loading) 替代

---

## 11. UI/UX 设计决策

### 11.1 为什么放弃马赛克？

| 方案 | 问题 |
|------|------|
| 马赛克 (Mosaic) | 给用户"内容被和谐"或"图片损坏"的负面心理暗示 |
| 半透明遮罩 + 卡片 | 传达"内容已休眠"，而非"内容坏了" |

### 11.2 为什么用骨架屏替代 ProgressBar？

| 方案 | 问题 |
|------|------|
| 原生 ProgressBar | 显得简陋，像系统级等待，缺乏 App 定制感 |
| 骨架屏 (Skeleton) | 更流畅的加载体验，占位色块让用户预知内容结构 |

### 11.3 为什么用渐变动画？

| 方案 | 问题 |
|------|------|
| GONE/VISIBLE 瞬间切换 | UI 闪烁，WebView 高度变化导致列表跳动 |
| Alpha 动画渐变 | 平滑过渡，用户体验更好 |

---

## 12. 后续优化建议

1. **MCP 长连接池** - 避免每次 initialize → initialized
2. **磁盘缓存** - 支持应用重启后缓存仍可用
3. **多资源支持** - UI 可能包含多个资源（CSS、JS）
4. **ETAG/Version** - 更精确的缓存失效机制
5. **高斯模糊** - 使用 RenderScript 或第三方库实现真正的模糊效果
6. **Lottie 动画** - 替代骨架屏，提供更精致的加载动画