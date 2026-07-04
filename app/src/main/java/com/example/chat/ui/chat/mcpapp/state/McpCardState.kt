package com.example.chat.ui.chat.mcpapp.state

import com.example.chat.ui.chat.mcpapp.host.WebViewHost

/**
 * MCP App 卡片状态机
 *
 * 设计原则：
 * - 显式表达"卡片当前处于什么状态"，避免 ViewHolder.bind() 中靠
 *   `binding.webViewContainer.childCount > 0` / `isMessageClosed()` /
 *   `SplitViewEngine.isSplitView(id)` 等隐式判断推算状态。
 * - 每个状态对应一组 UI 呈现：哪个 overlay 显示、哪些 button 可点。
 * - 状态转移通过 [McpCardIntent] 触发，不允许外部直接 setState。
 *
 * 状态图：
 *
 *   Loading ─┬─> Embedded <──┬─> Fullscreen
 *            │      │  ↑     │
 *            │      ↓  │     │
 *            │   Closed    SplitView
 *            │      ↑  │     ↑
 *            │      │  ↓     │
 *            └─── Expired ───┘ (双向)
 *            └─── Error
 *
 * 注：当前 Step 4a 仅引入 sealed class 定义和工厂方法，
 *     bind() 仍以 6 个 if 分支形式存在；Step 4b 将完整切换到
 *     `when (state) { ... }` 转移表。
 */
sealed class McpCardState {

    /**
     * 初始加载：仅显示骨架屏，WebView 尚未创建
     */
    data class Loading(
        override val messageId: String,
        override val serverId: String,
        override val uiUri: String,
        override val appName: String
    ) : McpCardState()

    /**
     * 嵌入模式：WebView 在卡片内的容器中正常显示
     */
    data class Embedded(
        override val messageId: String,
        override val serverId: String,
        override val uiUri: String,
        override val appName: String,
        val host: WebViewHost = WebViewHost.Detached,
        val isCollapsed: Boolean = false
    ) : McpCardState()

    /**
     * 全屏模式：WebView 在全屏对话框中
     */
    data class Fullscreen(
        override val messageId: String,
        override val serverId: String,
        override val uiUri: String,
        override val appName: String
    ) : McpCardState()

    /**
     * 分屏模式：WebView 在分屏面板中
     */
    data class SplitView(
        override val messageId: String,
        override val serverId: String,
        override val uiUri: String,
        override val appName: String
    ) : McpCardState()

    /**
     * TTL 过期或缓存过期
     */
    data class Expired(
        override val messageId: String,
        override val serverId: String,
        override val uiUri: String,
        override val appName: String,
        val reason: ExpiredReason
    ) : McpCardState()

    /**
     * 用户主动关闭
     */
    data class Closed(
        override val messageId: String,
        override val serverId: String,
        override val uiUri: String,
        override val appName: String
    ) : McpCardState()

    /**
     * 加载错误（网络/资源失败）
     */
    data class Error(
        override val messageId: String,
        val message: String
    ) : McpCardState() {
        override val serverId: String? get() = null
        override val uiUri: String? get() = null
        override val appName: String get() = ""
    }

    /**
     * 简化的标识字段（不依赖具体子类类型）
     * 各 data class 显式 override 暴露
     */
    abstract val messageId: String

    abstract val serverId: String?

    abstract val uiUri: String?

    abstract val appName: String
}

sealed class ExpiredReason {
    /** 30 分钟 TTL 到期 */
    data object TtlExpired : ExpiredReason()
    /** UI 缓存过期（30min Fresh / 2h Stale） */
    data class CacheExpired(val cacheKey: String) : ExpiredReason()
}

/**
 * 状态机输入（由用户交互或外部事件触发）
 */
sealed class McpCardIntent {
    /** 绑定到新消息 */
    data class Bind(
        val messageId: String,
        val serverId: String,
        val uiUri: String,
        val appName: String
    ) : McpCardIntent()
    /** 用户点击全屏按钮 */
    data object ClickFullscreen : McpCardIntent()
    /** 用户点击分屏按钮 */
    data object ClickSplit : McpCardIntent()
    /** 用户点击关闭按钮 */
    data object ClickClose : McpCardIntent()
    /** 用户点击重试按钮 */
    data object ClickRetry : McpCardIntent()
    /** 用户点击折叠/展开按钮 */
    data object ClickCollapse : McpCardIntent()
    /** 全屏退出，WebView 回到卡片 */
    data class OnFullscreenExited(val restoredWebView: android.webkit.WebView?) : McpCardIntent()
    /** 分屏还原，WebView 回到卡片 */
    data class OnSplitRestored(val restoredWebView: android.webkit.WebView?) : McpCardIntent()
    /** 缓存失效（来自 Payload 更新） */
    data object OnCacheExpired : McpCardIntent()
    /** TTL 失效（来自 Payload 更新） */
    data object OnTtlExpired : McpCardIntent()
    /** WebView 加载完成（onPageFinished 回调） */
    data class OnWebViewLoaded(val webViewId: String) : McpCardIntent()
    /** ViewHolder 被回收 */
    data object OnRecycled : McpCardIntent()
}
