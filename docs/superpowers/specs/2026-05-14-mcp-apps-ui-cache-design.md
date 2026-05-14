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
        private const val MAX_CACHE_BYTES = 8 * 1024 * 1024L  // 8MB 缓存上限
        private const val MAX_AGE_MS = 10 * 60 * 1000L  // 10 分钟失效
    }

    data class CacheEntry(
        val resource: UIResource,
        val timestamp: Long
    )

    // LRU 缓存，按字节数控制内存（而非条目数）
    private val cache = object : LruCache<String, CacheEntry>(MAX_CACHE_BYTES.toInt()) {
        override fun sizeOf(key: String, value: CacheEntry): Int {
            // 按实际字节数计算，更精确的内存控制
            return value.resource.text?.toByteArray()?.size ?: 0
        }
    }

    // Single Flight: 防止并发穿透（使用 getOrPut 保证原子性）
    private val loadingMap = ConcurrentHashMap<String, Deferred<UIResource?>>()

    // 已失效的 key 集合（使用 ConcurrentHashMap.newKeySet，更轻量）
    private val expiredKeys = ConcurrentHashMap.newKeySet<String>()

    // 服务器 -> key 映射（用于按服务器清理缓存）
    private val serverKeys = ConcurrentHashMap<String, MutableSet<String>>()

    private val scope = CoroutineScope(Dispatchers.IO + SupervisorJob())
}
```

### 3.2 核心方法

#### 3.2.1 getOrLoad - Single Flight 模式（原子操作）

**关键改进**：使用 `ConcurrentHashMap.getOrPut()` 保证原子性，防止竞态穿透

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

    // 2. Single Flight: 使用 getOrPut 保证原子性
    // 防止 check -> create -> put 之间的竞态
    return loadingMap.getOrPut(key) {
        scope.async {
            try {
                loader()?.also { resource ->
                    synchronized(cache) {
                        cache.put(key, CacheEntry(resource, System.currentTimeMillis()))
                    }
                    // 记录服务器 -> key 映射
                    val serverId = key.substringBefore(":")
                    serverKeys.getOrPut(serverId) { mutableSetOf() }.add(key)
                }
            } finally {
                loadingMap.remove(key)
            }
        }
    }.await()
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

#### 3.2.3 失效状态管理（使用 ConcurrentHashMap.newKeySet）

**改进**：使用 `ConcurrentHashMap.newKeySet()` 替代 `MutableStateFlow<Set<String>>`
- 更轻量，无需复制整个 Set
- 直接支持 add/remove/contains 操作

```kotlin
fun generateKey(serverId: String, uiUri: String): String = "$serverId:$uiUri"

fun isExpired(key: String): Boolean = expiredKeys.contains(key)

fun markExpired(key: String) {
    expiredKeys.add(key)
}

fun clearExpiredState(key: String) {
    expiredKeys.remove(key)
}

fun clear() {
    synchronized(cache) { cache.evictAll() }
    loadingMap.clear()
    expiredKeys.clear()
    serverKeys.clear()
}

/**
 * 清空指定服务器的缓存（使用 serverKeys 映射，避免 snapshot 竞态）
 */
fun clearForServer(serverId: String) {
    serverKeys[serverId]?.let { keys ->
        keys.forEach { key ->
            synchronized(cache) { cache.remove(key) }
            expiredKeys.remove(key)
            loadingMap.remove(key)?.cancel()
        }
        keys.clear()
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

### 6.2 ViewHolder 逻辑（完整版 - 无协程版）

**核心原则**：ViewHolder 只负责 UI 绑定和事件传递，**不启动协程，不持有 scope**

**关键改进**：
1. **移除 scope 参数** - ViewHolder 不持有 CoroutineScope
2. **纯 callback 模式** - 所有异步操作通过 callback 传递给 Fragment/ViewModel
3. **失败状态恢复** - 通过 adapter payload 机制更新
4. **防抖机制** - 禁用按钮防止多次点击
5. **渐变动画** - 使用 Alpha 动画切换状态，先 cancel 再启动

```kotlin
class MCPAppMessageViewHolder(
    private val binding: ItemMessageMcpAppBinding,
    private val onDoubleClick: ((String) -> Unit)? = null,
    private val onReload: ((String, String) -> Unit)? = null  // 纯 callback，不持有 scope
) : RecyclerView.ViewHolder(binding.root) {

    private var webView: WebView? = null
    private var lastServerId: String? = null
    private var lastUiUri: String? = null
    private var currentKey: String? = null
    private var isLoading: Boolean = false  // 防抖标记

    fun bind(
        message: ChatUiMessage,
        showTimestamp: Boolean,
        botAvatarPath: String?,
        mcpAppsRenderer: MCPAppsRenderer?,
        uiCache: MCPAppsUICache?,
        resource: UIResource? = null
    ) {
        val serverId = message.mcpAppServerId
        val uiUri = message.mcpAppUri

        // 防止重复 bind（相同数据）
        if (lastServerId == serverId && lastUiUri == uiUri && webView != null) {
            return
        }

        // 不同数据，销毁旧 WebView
        destroyWebView()
        lastServerId = serverId
        lastUiUri = uiUri
        currentKey = uiCache?.generateKey(serverId ?: "", uiUri ?: "")
        isLoading = false  // 重置加载状态

        // 检查缓存是否失效
        if (currentKey != null && uiCache?.isExpired(currentKey!!) == true) {
            showExpiredOverlay(animate = true)
        } else {
            hideExpiredOverlay(animate = true)
            loadWebView(serverId, uiUri, mcpAppsRenderer, resource)
        }

        // 重新加载按钮（纯 callback，防抖）
        binding.btnReload.setOnClickListener {
            if (isLoading) return@setOnClickListener  // 防抖
            onReload?.invoke(serverId ?: "", uiUri ?: "")
        }
    }

    /**
     * 更新加载状态（由 adapter 调用）
     */
    fun setLoading(loading: Boolean) {
        isLoading = loading
        binding.btnReload.isEnabled = !loading
        if (loading) {
            showLoadingSkeleton(animate = true)
        } else {
            hideLoadingSkeleton(animate = true)
        }
    }

    /**
     * 显示失效蒙版（由 adapter 调用）
     */
    fun showExpired() {
        isLoading = false
        binding.btnReload.isEnabled = true
        showExpiredOverlay(animate = true)
    }

    /**
     * 渲染资源（由 adapter 调用）
     */
    fun renderResource(
        serverId: String,
        uiUri: String,
        renderer: MCPAppsRenderer?,
        resource: UIResource?
    ) {
        isLoading = false
        binding.btnReload.isEnabled = true
        hideExpiredOverlay(animate = true)
        hideLoadingSkeleton(animate = true)
        loadWebView(serverId, uiUri, renderer, resource)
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

    // ===== UI 状态切换（带渐变动画，先 cancel 再启动） =====

    private fun showExpiredOverlay(animate: Boolean = false) {
        binding.sessionExpiredOverlay.animate().cancel()  // 先取消之前的动画
        if (animate) {
            binding.sessionExpiredOverlay.alpha = 0f
            binding.sessionExpiredOverlay.visibility = View.VISIBLE
            binding.sessionExpiredOverlay.animate()
                .alpha(1f)
                .setDuration(200)
                .start()
        } else {
            binding.sessionExpiredOverlay.visibility = View.VISIBLE
            binding.sessionExpiredOverlay.alpha = 1f
        }
    }

    private fun hideExpiredOverlay(animate: Boolean = false) {
        binding.sessionExpiredOverlay.animate().cancel()  // 先取消之前的动画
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
        binding.loadingSkeleton.animate().cancel()  // 先取消之前的动画
        if (animate) {
            binding.loadingSkeleton.alpha = 0f
            binding.loadingSkeleton.visibility = View.VISIBLE
            binding.loadingSkeleton.animate()
                .alpha(1f)
                .setDuration(150)
                .start()
        } else {
            binding.loadingSkeleton.visibility = View.VISIBLE
            binding.loadingSkeleton.alpha = 1f
        }
    }

    private fun hideLoadingSkeleton(animate: Boolean = false) {
        binding.loadingSkeleton.animate().cancel()  // 先取消之前的动画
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

    /**
     * 完整销毁 WebView（防止内存泄漏）
     * 注意：不清除 WebView 缓存，保留 JS/图片缓存以提高性能
     */
    private fun destroyWebView() {
        webView?.apply {
            stopLoading()
            clearHistory()
            // 不调用 clearCache()，保留 WebView 内部缓存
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

## 7. ViewModel/Fragment 处理 reload（完整版）

**关键改进**：
1. **使用 messageId 而非 position** - 避免列表位置漂移导致更新错项
2. **Job 生命周期管理** - 取消旧的 reload 任务
3. **失败状态恢复** - 通过 adapter payload 更新 ViewHolder

```kotlin
// 在 Fragment 或 ViewModel 中
private val reloadJobs = ConcurrentHashMap<String, Job>()  // messageId -> Job

private fun onReload(serverId: String, uiUri: String) {
    val messageId = findMessageIdByServerIdAndUri(serverId, uiUri) ?: return
    val key = "$serverId:$uiUri"

    // 取消之前的 reload 任务（防抖）
    reloadJobs[messageId]?.cancel()

    reloadJobs[messageId] = viewModelScope.launch {
        try {
            // 通过 adapter payload 更新加载状态
            adapter.updateMessageState(messageId, MCPAppState.LOADING)

            // 强制刷新
            val resource = mcpManager.refreshUIResource(serverId, uiUri)

            if (resource != null) {
                // 成功：更新资源
                adapter.updateMessageResource(messageId, resource)
            } else {
                // 失败：恢复失效状态
                uiCache.markExpired(key)
                adapter.updateMessageState(messageId, MCPAppState.EXPIRED)
                showErrorToast("重新加载失败，请重试")
            }
        } catch (e: CancellationException) {
            // 正常取消
        } catch (e: Exception) {
            uiCache.markExpired(key)
            adapter.updateMessageState(messageId, MCPAppState.EXPIRED)
            showErrorToast("网络错误: ${e.message}")
        } finally {
            reloadJobs.remove(messageId)
        }
    }
}

/**
 * 通过 serverId + uiUri 查找 messageId（避免 position 漂移）
 */
private fun findMessageIdByServerIdAndUri(serverId: String, uiUri: String): String? {
    return messages.value.find {
        it.mcpAppServerId == serverId && it.mcpAppUri == uiUri
    }?.id
}

// Fragment 销毁时清理
override fun onDestroyView() {
    super.onDestroyView()
    reloadJobs.values.forEach { it.cancel() }
    reloadJobs.clear()
}
```

### 7.1 Adapter Payload 更新机制

```kotlin
// Adapter 中的更新方法
sealed class MCPAppState {
    object LOADING : MCPAppState()
    object EXPIRED : MCPAppState()
    object NORMAL : MCPAppState()
}

fun updateMessageState(messageId: String, state: MCPAppState) {
    val index = currentList.indexOfFirst { it.id == messageId }
    if (index >= 0) {
        notifyItemChanged(index, state)  // 使用 payload
    }
}

fun updateMessageResource(messageId: String, resource: UIResource) {
    val index = currentList.indexOfFirst { it.id == messageId }
    if (index >= 0) {
        notifyItemChanged(index, resource)  // 使用 payload
    }
}

// ViewHolder 中处理 payload
override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int, payloads: MutableList<Any>) {
    if (payloads.isEmpty()) {
        // 无 payload，完整绑定
        onBindViewHolder(holder, position)
        return
    }

    // 处理 payload 更新
    val viewHolder = holder as? MCPAppMessageViewHolder ?: return
    when (val payload = payloads.first()) {
        is MCPAppState.LOADING -> viewHolder.setLoading(true)
        is MCPAppState.EXPIRED -> viewHolder.showExpired()
        is MCPAppState.NORMAL -> viewHolder.setLoading(false)
        is UIResource -> {
            val message = getItem(position)
            viewHolder.renderResource(
                message.mcpAppServerId ?: "",
                message.mcpAppUri ?: "",
                mcpAppsRenderer,
                payload
            )
        }
    }
}
```

---

## 8. 文件变更清单

| 文件 | 变更类型 | 说明 |
|------|----------|------|
| `MCPAppsUICache.kt` | 新增 | 缓存管理器（Single Flight + LRU 按字节 + serverKeys 映射） |
| `MCPManager.kt` | 修改 | 添加 refreshUIResource()，注入 uiCache |
| `MCPAppsRenderer.kt` | 修改 | 新增 renderUIResource()，职责拆分 |
| `item_message_mcp_app.xml` | 修改 | 添加蒙版覆盖层 + 骨架屏 + btnReload |
| `bg_blur_overlay.xml` | 新增 | 半透明模糊背景 |
| `bg_pill_button.xml` | 新增 | 胶囊按钮背景 |
| `bg_skeleton_rect.xml` | 新增 | 骨架屏矩形背景 |
| `ic_refresh.xml` | 新增 | 刷新图标 |
| `ChatMessageAdapter.kt` | 修改 | Payload 更新机制 + ViewHolder 纯 callback |
| `ChatFragment.kt` | 修改 | 处理 onReload callback + Job 管理 |

---

## 9. 关键设计决策

### 9.1 为什么用 LruCache 按字节数而非条目数？

| 方案 | 问题 |
|------|------|
| `sizeOf() = 1` | 1KB 和 700KB 的页面都算 1，内存控制失真 |
| `sizeOf() = bytes` | 按实际字节数计算，8MB 上限更精确 |

### 9.2 为什么用 Single Flight + getOrPut？

| 方案 | 问题 |
|------|------|
| check → create → put | 非原子操作，高并发下可能穿透 |
| `getOrPut()` | Kotlin 原子操作，保证只有一个 Deferred 被创建 |

### 9.3 为什么 ViewHolder 不持有 CoroutineScope？

| 方案 | 问题 |
|------|------|
| ViewHolder 持有 scope | 与文档矛盾，ViewHolder 生命周期与 Fragment 不同 |
| ViewHolder 纯 callback | 职责清晰，协程由 Fragment/ViewModel 管理 |

**职责划分**：
- ViewHolder：UI 绑定、事件传递、动画
- Fragment/ViewModel：协程管理、网络请求、状态更新

### 9.4 为什么用 ConcurrentHashMap.newKeySet 而非 MutableStateFlow<Set>？

| 方案 | 问题 |
|------|------|
| `MutableStateFlow<Set<String>>` | 每次 `+= key` 复制整个 Set，200+ 条目时性能差 |
| `ConcurrentHashMap.newKeySet()` | 直接 add/remove/contains，更轻量 |

### 9.5 为什么用 messageId 而非 position？

| 方案 | 问题 |
|------|------|
| `notifyItemChanged(position)` | 列表滑动后 position 漂移，更新错项 |
| `indexOfFirst { it.id == messageId }` | 通过 messageId 查找，更可靠 |

### 9.6 为什么销毁 WebView 时不调用 clearCache()？

| 方案 | 问题 |
|------|------|
| `clearCache(false)` | 清除 JS/图片/V8 缓存，降低性能 |
| 只调用 `destroy()` | 保留 WebView 内部缓存，提高下次加载速度 |

### 9.7 为什么动画前要先 cancel？

| 方案 | 问题 |
|------|------|
| 直接 `animate()` | 多个 ViewPropertyAnimator 叠加，状态混乱 |
| 先 `animate().cancel()` | 取消之前的动画，避免冲突 |

### 9.8 为什么 WebView 只负责渲染？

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

### 10.2 RecyclerView 复用场景

5. **ViewHolder 不持有 scope** - 所有协程由 Fragment/ViewModel 管理
6. **使用 messageId 而非 position** - 避免列表位置漂移导致更新错项
7. **Adapter Payload 更新** - 局部更新而非完整重新绑定

### 10.3 并发安全

8. **Single Flight 竞态** - 使用 `getOrPut()` 保证原子性，而非 check → create → put
9. **clearForServer 竞态** - 使用 `serverKeys` 映射而非 `cache.snapshot()`
10. **expiredKeys 性能** - 使用 `ConcurrentHashMap.newKeySet()` 而非 `MutableStateFlow<Set>`

### 10.4 用户体验

11. **频繁点击防抖** - ViewHolder 内 `isLoading` 标记 + 按钮禁用
12. **UI 闪烁** - Alpha 动画渐变切换
13. **动画冲突** - 动画前先 `animate().cancel()`
14. **骨架屏替代 ProgressBar** - 更流畅的加载体验

### 10.5 WebView 优化

15. **不清除 WebView 缓存** - 保留 JS/图片缓存以提高性能
16. **职责拆分** - WebView 只负责渲染，网络请求由 MCPManager 处理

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

### 12.1 缓存与连接优化

1. **MCP 长连接池** - 避免每次 initialize → initialized
2. **磁盘缓存** - 支持应用重启后缓存仍可用
3. **多资源支持** - UI 可能包含多个资源（CSS、JS）
4. **ETAG/Version** - 更精确的缓存失效机制

### 12.2 WebView 性能优化（重要）

**问题**：WebView 在 RecyclerView 中是 Android 老大难，几十个 MCP App 消息同时存在时，内存和滑动流畅度会成为瓶颈。

**建议方案**：

| 方案 | 说明 |
|------|------|
| **WebViewPool** | 预创建 WebView 池，复用而非每次新建 |
| **ViewStub 占位** | 先显示占位，用户点击或滑动停止时才加载 WebView |
| **预热机制** | 应用启动时预热 2-3 个 WebView |
| **延迟加载** | 滑动过程中不创建 WebView，滑动停止后才加载 |

**架构演进方向**：

```
MCPAppsUICache
      ↓
ResourceRepository
      ↓
ViewModel
      ↓
adapter payload
      ↓
ViewHolder (无协程、无网络、无状态)
      ↓
WebViewPool → Renderer
```

### 12.3 UI/UX 优化

5. **高斯模糊** - 使用 RenderScript 或第三方库实现真正的模糊效果
6. **Lottie 动画** - 替代骨架屏，提供更精致的加载动画