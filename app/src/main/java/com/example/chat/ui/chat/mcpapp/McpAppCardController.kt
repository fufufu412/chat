package com.example.chat.ui.chat.mcpapp

import android.app.Activity
import android.util.Log
import android.view.View
import android.webkit.WebView
import android.widget.Toast
import com.example.chat.R
import com.example.chat.core.protocol.MCPManager
import com.example.chat.core.protocol.mcpapps.MCPAppsRenderer
import com.example.chat.ui.chat.ChatUiMessage
import com.example.chat.ui.chat.mcpapp.host.McpAppRestorer
import com.example.chat.ui.chat.mcpapp.host.WebViewHost
import com.example.chat.ui.chat.mcpapp.state.ExpiredReason
import com.example.chat.ui.chat.mcpapp.state.McpAppCardPrefs
import com.example.chat.ui.chat.mcpapp.state.McpCardIntent
import com.example.chat.ui.chat.mcpapp.state.McpCardState
import com.example.chat.ui.chat.mcpapp.view.McpAppActionBarView
import com.example.chat.ui.chat.mcpapp.view.McpAppBodyView
import com.example.chat.ui.chat.mcpapp.view.McpAppHeaderView
import com.example.chat.ui.chat.mcpapp.view.McpAppOverlayView

/**
 * MCP App 卡片完整状态机控制器（Step 4b）
 *
 * 设计：MVI 风格 — state 是唯一真理源，intent 是输入，render 是副作用。
 *
 * ## 状态转移表
 *
 * ```
 * Bind(message):
 *   - 若 uiUri/serverId/renderer 缺失 → Error
 *   - 若 prefs.isClosed → Closed
 *   - 若 SplitViewEngine.isSplitView → SplitView
 *   - 若 isTtlExpired → Expired(TtlExpired)
 *   - 若 cacheExpired → Expired(CacheExpired)
 *   - 若 isSameMessage + WebView in container → keep (handle fast path)
 *   - 否则 → Embedded + 加载 WebView
 *
 * ClickFullscreen:
 *   - Embedded / Closed / Expired → 打开全屏 dialog
 *   - 其它 → no-op
 *
 * ClickSplit:
 *   - Embedded → SplitView (after addSplitPane success)
 *
 * ClickClose:
 *   - Embedded / SplitView / Expired / Closed → Closed
 *
 * ClickRetry:
 *   - Error → Embedded + 重新加载
 *
 * ClickCollapse:
 *   - Embedded / SplitView → toggle isCollapsed
 * ```
 *
 * ## 职责边界
 *
 * - Controller: 状态机转移逻辑 + 渲染调度（决定调哪些子 view 方法）
 * - ViewHolder: 提供 callback 让 controller 执行 ViewHolder 专属能力
 *   （拼装 dialog、销毁 WebView、启动还原、Toast）
 * - 子 view: 视图操作（已抽离）
 *
 * 不持有 ViewHolder 引用，避免循环依赖。
 */
class McpAppCardController(
    initialState: McpCardState,
    private val prefs: McpAppCardPrefs,
    private val actions: McpAppActionBarView,
    private val body: McpAppBodyView,
    private val overlays: McpAppOverlayView,
    private val header: McpAppHeaderView,
    private val restorer: McpAppRestorer,
    private val mcpManager: MCPManager?,
    private val mcpAppsRenderer: MCPAppsRenderer?,
    /** 回调：ViewHolder 拼装并显示全屏 dialog */
    private val showFullscreenDialog: (serverId: String, uiUri: String, messageId: String, appName: String) -> Unit,
    /** 回调：ViewHolder 调用 SplitViewEngine.addSplitPane */
    private val addSplitPane: (webView: WebView, messageId: String, appName: String) -> Boolean,
    /** 回调：ViewHolder 调用 SplitViewEngine.restoreFromSplit */
    private val restoreFromSplit: (messageId: String) -> Unit,
    /** 回调：ViewHolder 加载 WebView */
    private val loadWebView: (serverId: String, uiUri: String, instanceId: String) -> Unit,
    /** 回调：ViewHolder 重新加载（重置 + 加载） */
    private val reloadWebView: (serverId: String, uiUri: String, instanceId: String) -> Unit,
    /** 回调：检查 WebView 是否在容器中 */
    private val isWebViewInContainer: () -> Boolean,
    /** 回调：从容器获取 WebView（可能为 null） */
    private val getWebViewFromContainer: () -> WebView?,
    /** 回调：检查 WebView 是否已加载完成 */
    private val isWebViewLoaded: (instanceId: String) -> Boolean,
    /** 回调：销毁当前 WebView */
    private val destroyWebView: () -> Unit,
    /** 回调：获取当前 WebView 引用 */
    private val getCurrentWebView: () -> WebView?,
    /** 回调：获取 host（WebView 当前所在容器） */
    private val hostProvider: () -> WebViewHost,
    /** 回调：显示 Toast */
    private val showToast: (String) -> Unit,
    /** 回调：通知 Activity 重新加载 UI 资源 */
    private val onReload: ((String, String, String) -> Unit)?,
    /** 回调：通知 Activity 续期 TTL */
    private val onTtlRenew: ((String) -> Unit)?
) {

    /**
     * 当前状态（controller 单一真理源）
     * ViewHolder 任何 view 操作前都应读取 state
     */
    var state: McpCardState = initialState
        private set

    private val tag = "McpAppCardController"

    // ====== Public intent 入口 ======

    /**
     * 处理 bind() — 来自 RecyclerView 的 onBindViewHolder
     */
    fun bind(message: ChatUiMessage) {
        Log.d(tag, "bind: state=${state::class.simpleName}, messageId=${message.id}")
        state = computeNewStateOnBind(state, message)
        render(message)
    }

    /**
     * 用户点击全屏按钮
     */
    fun onFullscreenClick() {
        when (val s = state) {
            is McpCardState.Embedded,
            is McpCardState.Closed,
            is McpCardState.Expired -> {
                showFullscreenDialog(s.serverId ?: return, s.uiUri ?: return, s.messageId, s.appName)
            }
            else -> { /* Fullscreen / SplitView / Loading / Error 状态下不响应 */ }
        }
    }

    /**
     * 用户点击分屏按钮
     */
    fun onSplitClick() {
        val s = state
        if (s !is McpCardState.Embedded) return
        val wv = getWebViewFromContainer() ?: getCurrentWebView() ?: return
        val success = addSplitPane(wv, s.messageId, s.appName)
        if (success) {
            state = s.copy(host = WebViewHost.Detached, isCollapsed = true)
            renderWebViewHostChange()
        } else {
            showToast("分屏最多支持4个窗口")
        }
    }

    /**
     * 用户点击关闭按钮
     */
    fun onCloseClick() {
        val s = state
        when (s) {
            is McpCardState.Embedded -> {
                // 如果在分屏中，先还原
                if (s.host is WebViewHost.SplitIn) {
                    restoreFromSplit(s.messageId)
                }
                destroyWebView()
                prefs.setClosed(s.messageId, true)
                val newState = McpCardState.Closed(
                    messageId = s.messageId,
                    serverId = s.serverId ?: return,
                    uiUri = s.uiUri ?: return,
                    appName = s.appName
                )
                state = newState
                renderCurrentMessage()  // 用最近一次 bind 的 message 渲染 Closed
            }
            is McpCardState.SplitView -> {
                restoreFromSplit(s.messageId)
                destroyWebView()
                prefs.setClosed(s.messageId, true)
                state = McpCardState.Closed(
                    messageId = s.messageId,
                    serverId = s.serverId ?: return,
                    uiUri = s.uiUri ?: return,
                    appName = s.appName
                )
                renderCurrentMessage()
            }
            is McpCardState.Expired -> {
                destroyWebView()
                prefs.setClosed(s.messageId, true)
                state = McpCardState.Closed(
                    messageId = s.messageId,
                    serverId = s.serverId ?: return,
                    uiUri = s.uiUri ?: return,
                    appName = s.appName
                )
                renderCurrentMessage()
            }
            is McpCardState.Closed -> {
                // 已关闭时 btnClose 已是刷新图标，由 renderExpiredReconnect 处理
            }
            else -> { /* Loading / Fullscreen / Error 不响应 */ }
        }
    }

    /**
     * 用户点击重试按钮
     */
    fun onRetryClick() {
        val s = state
        val serverId = s.serverId ?: return
        val uiUri = s.uiUri ?: return
        val messageId = s.messageId
        // 销毁当前 WebView 并重新加载
        mcpAppsRenderer?.destroyWebViewByInstance(messageId)
        overlays.hideExpired(animate = false)
        reloadWebView(serverId, uiUri, messageId)
        // state 保持 Error（直到加载完成由 onWebViewLoaded 转移）
    }

    /**
     * 用户点击折叠/展开按钮
     */
    fun onCollapseClick() {
        val s = state
        if (s is McpCardState.Embedded) {
            state = s.copy(isCollapsed = !s.isCollapsed)
            body.setContentVisible(!s.isCollapsed)
            header.setCollapsed(s.isCollapsed)
        }
    }

    /**
     * 已关闭蒙版上"重新连接"按钮（btnClose 图标变为 refresh）
     */
    fun onReconnectAfterClose() {
        val s = state
        if (s !is McpCardState.Closed) return
        prefs.setClosed(s.messageId, false)
        val serverId = s.serverId ?: return
        val uiUri = s.uiUri ?: return
        // 清除缓存失效状态
        mcpManager?.uiCache?.let { cache ->
            val cacheKey = cache.generateKey(serverId, uiUri, s.messageId)
            cache.clearExpiredState(cacheKey)
        }
        onTtlRenew?.invoke(s.messageId)
        onReload?.invoke(serverId, uiUri, s.messageId)
        // state 转为 Loading
        state = McpCardState.Loading(s.messageId, serverId, uiUri, s.appName)
        renderCurrentMessage()
    }

    /**
     * 已过期蒙版上"重新加载"按钮
     */
    fun onReloadAfterExpired() {
        val s = state
        if (s !is McpCardState.Expired) return
        val serverId = s.serverId ?: return
        val uiUri = s.uiUri ?: return
        mcpManager?.uiCache?.let { cache ->
            val cacheKey = cache.generateKey(serverId, uiUri, s.messageId)
            cache.clearExpiredState(cacheKey)
        }
        onTtlRenew?.invoke(s.messageId)
        onReload?.invoke(serverId, uiUri, s.messageId)
        reloadWebView(serverId, uiUri, s.messageId)
        // state 保持 Expired（直到 onWebViewLoaded 转移）
    }

    /**
     * 来自 Adapter 的 Payload 更新（cache expired）
     */
    fun onCacheExpired(message: ChatUiMessage) {
        val s = state
        if (s is McpCardState.Embedded) {
            state = McpCardState.Expired(
                messageId = s.messageId,
                serverId = s.serverId ?: return,
                uiUri = s.uiUri ?: return,
                appName = s.appName,
                reason = ExpiredReason.CacheExpired(
                    cacheKey = mcpManager?.uiCache?.generateKey(s.serverId, s.uiUri, s.messageId) ?: ""
                )
            )
            render(message)
        }
    }

    /**
     * 来自 Adapter 的 Payload 更新（ttl expired）
     */
    fun onTtlExpired(message: ChatUiMessage) {
        val s = state
        if (s is McpCardState.Embedded) {
            state = McpCardState.Expired(
                messageId = s.messageId,
                serverId = s.serverId ?: return,
                uiUri = s.uiUri ?: return,
                appName = s.appName,
                reason = ExpiredReason.TtlExpired
            )
            render(message)
        }
    }

    /**
     * WebView 加载完成（onPageFinished 回调）
     */
    fun onWebViewLoaded(message: ChatUiMessage) {
        val s = state
        if (s is McpCardState.Loading) {
            val serverId = s.serverId
            val uiUri = s.uiUri
            state = McpCardState.Embedded(
                messageId = s.messageId,
                serverId = serverId,
                uiUri = uiUri,
                appName = s.appName,
                host = hostProvider()
            )
            render(message)
        }
    }

    // ====== Bind 状态计算（核心：6 个 if 分支合并到此处） ======

    private fun computeNewStateOnBind(current: McpCardState, message: ChatUiMessage): McpCardState {
        val uiUri = message.mcpAppUri
        val serverId = message.mcpAppServerId
        val appName = message.mcpAppToolName
            ?: message.content.takeIf { it.isNotBlank() }
            ?: "Interactive App"
        val messageId = message.id

        // 1. 配置错误
        if (uiUri.isNullOrBlank() || serverId.isNullOrBlank() || mcpAppsRenderer == null) {
            return McpCardState.Error(
                messageId = messageId,
                message = "无效的 MCP App 配置: uiUri=${uiUri ?: "null"}, serverId=${serverId ?: "null"}"
            )
        }

        // 2. 快速路径：同消息 + WebView 在容器中 → 保持 Embedded
        if (current.messageId == messageId && isWebViewInContainer()) {
            val loaded = isWebViewLoaded(messageId)
            return McpCardState.Embedded(
                messageId = messageId,
                serverId = serverId,
                uiUri = uiUri,
                appName = appName,
                host = hostProvider(),
                isCollapsed = (current as? McpCardState.Embedded)?.isCollapsed ?: false
            ).also {
                Log.d(tag, "bind: same message, WebView in container, loaded=$loaded, messageId=$messageId")
            }
        }

        // 3. 已关闭
        if (prefs.isClosed(messageId)) {
            return McpCardState.Closed(
                messageId = messageId,
                serverId = serverId,
                uiUri = uiUri,
                appName = appName
            )
        }

        // 4. 分屏中
        if (mcpAppsRenderer != null && isCurrentlyInSplitView(messageId)) {
            return McpCardState.SplitView(
                messageId = messageId,
                serverId = serverId,
                uiUri = uiUri,
                appName = appName
            )
        }

        // 5. TTL 过期
        val ttlExpiresAt = if (message.mcpAppTtlExpiresAt > 0) {
            message.mcpAppTtlExpiresAt
        } else {
            message.timestamp + DEFAULT_TTL_MS
        }
        if (System.currentTimeMillis() > ttlExpiresAt) {
            return McpCardState.Expired(
                messageId = messageId,
                serverId = serverId,
                uiUri = uiUri,
                appName = appName,
                reason = ExpiredReason.TtlExpired
            )
        }

        // 6. 缓存过期
        val cacheKey = mcpManager?.uiCache?.generateKey(serverId, uiUri, messageId)
        if (cacheKey != null && mcpManager.uiCache.isExpired(cacheKey)) {
            return McpCardState.Expired(
                messageId = messageId,
                serverId = serverId,
                uiUri = uiUri,
                appName = appName,
                reason = ExpiredReason.CacheExpired(cacheKey)
            )
        }

        // 7. 正常加载
        return McpCardState.Embedded(
            messageId = messageId,
            serverId = serverId,
            uiUri = uiUri,
            appName = appName,
            host = hostProvider()
        )
    }

    /**
     * 检查消息是否处于分屏状态（由 ViewHolder 注入的具体检测逻辑）
     */
    private fun isCurrentlyInSplitView(messageId: String): Boolean {
        // 通过 SplitViewEngine 检测（由 ViewHolder 注入）
        return currentMessageSplitView
    }

    // 当前消息是否在分屏中（ViewHolder 注入）
    private var currentMessageSplitView: Boolean = false

    // ====== Render（state → 子 view 操作） ======

    /**
     * 主 render 函数：根据 state 调用子 view 方法
     */
    private fun render(message: ChatUiMessage) {
        val s = state
        when (s) {
            is McpCardState.Loading -> renderLoading(s, message)
            is McpCardState.Embedded -> renderEmbedded(s, message)
            is McpCardState.Fullscreen -> renderFullscreen(s, message)
            is McpCardState.SplitView -> renderSplitView(s, message)
            is McpCardState.Expired -> renderExpired(s, message)
            is McpCardState.Closed -> renderClosed(s, message)
            is McpCardState.Error -> renderError(s, message)
        }
    }

    /**
     * 用最近 bind 的 message 重新 render（用于 state 变化后）
     */
    private fun renderCurrentMessage() {
        // 委托给 ViewHolder：通过 lastMessage 重新 render
        lastMessage?.let { render(it) }
    }

    /** 最近一次 bind 的 message（用于 click 后 render） */
    private var lastMessage: ChatUiMessage? = null

    private fun renderLoading(s: McpCardState.Loading, message: ChatUiMessage) {
        header.setVisible(true)
        header.setTitle(s.appName)
        header.setCollapsed(false)
        body.setContentVisible(true)
        body.showSkeleton()
        body.cancelSkeletonTimeout()
        body.scheduleSkeletonTimeout {
            // 30s 超时：强制显示 WebView
            Log.w(tag, "Skeleton timeout, forcing WebView visible")
        }
        overlays.hideAll()
        actions.setCloseIconAsClose()
    }

    private fun renderEmbedded(s: McpCardState.Embedded, message: ChatUiMessage) {
        lastMessage = message
        header.setVisible(true)
        header.setTitle(s.appName)
        header.setCollapsed(s.isCollapsed)
        body.setContentVisible(!s.isCollapsed)
        overlays.hideAll()
        actions.setCloseIconAsClose()

        // WebView 加载
        val loaded = isWebViewLoaded(s.messageId)
        val wvInContainer = isWebViewInContainer()
        when {
            wvInContainer && loaded -> {
                // 快速路径：WebView 已加载，直接显示
                body.hideSkeleton()
            }
            wvInContainer && !loaded -> {
                // 还在加载中，保持骨架屏
                body.cancelSkeletonTimeout()
                body.scheduleSkeletonTimeout {
                    Log.w(tag, "Skeleton timeout")
                }
            }
            else -> {
                // 加载 WebView
                body.showSkeleton()
                body.scheduleSkeletonTimeout {
                    Log.w(tag, "Skeleton timeout, forcing visible")
                }
                loadWebView(s.serverId, s.uiUri, s.messageId)
            }
        }

        // 折叠按钮 wiring
        header.setOnCollapseClick { newCollapsed ->
            state = s.copy(isCollapsed = newCollapsed)
            body.setContentVisible(!newCollapsed)
        }
    }

    private fun renderFullscreen(s: McpCardState.Fullscreen, message: ChatUiMessage) {
        // 嵌入式卡片中显示分屏化蒙版（WebView 在全屏 dialog 中）
        overlays.showSplit(alpha = 1f) {
            // 还原回调 — ViewHolder 自行实现 onWebViewRestored
        }
    }

    private fun renderSplitView(s: McpCardState.SplitView, message: ChatUiMessage) {
        lastMessage = message
        header.setVisible(true)
        header.setTitle(s.appName)
        overlays.showSplit(alpha = 1f) {
            restoreFromSplit(s.messageId)
        }
        body.setContentVisible(true)
    }

    private fun renderExpired(s: McpCardState.Expired, message: ChatUiMessage) {
        lastMessage = message
        header.setVisible(true)
        header.setTitle(s.appName)
        body.setContentVisible(true)
        overlays.showExpired()
        // btnClose 图标变为 refresh
        actions.setCloseIconAsRefresh()
        actions.setOnCloseClick { onReloadAfterExpired() }
    }

    private fun renderClosed(s: McpCardState.Closed, message: ChatUiMessage) {
        lastMessage = message
        header.setVisible(true)
        header.setTitle(s.appName)
        body.setContentVisible(true)
        overlays.showClosed()
        // btnClose 图标变为 refresh（用于重新连接）
        actions.setCloseIconAsRefresh()
        actions.setOnCloseClick { onReconnectAfterClose() }
    }

    private fun renderError(s: McpCardState.Error, message: ChatUiMessage) {
        lastMessage = message
        header.setVisible(true)
        body.setContentVisible(true)
        overlays.showError(s.message)
        overlays.setOnRetryClick { onRetryClick() }
    }

    /**
     * WebView host 变化时的渲染（如 onSplitClick 成功后）
     */
    private fun renderWebViewHostChange() {
        // 隐藏 WebView 容器，显示分屏化蒙版
        body.setWebViewVisible(false)
        body.hideSkeleton()
        overlays.showSplit(alpha = 0f) {}
        // 折叠卡片
        body.setContentVisible(false)
        header.setCollapsed(true)
    }

    companion object {
        private const val DEFAULT_TTL_MS = 30 * 60 * 1000L  // 30 分钟

        /**
         * 工厂方法：从 ViewHolder 创建 controller
         * 把 ViewHolder 的方法包装为 lambda 注入 controller
         */
        fun create(
            viewHolder: ViewHolderHost,
            initialState: McpCardState
        ): McpAppCardController {
            return McpAppCardController(
                initialState = initialState,
                prefs = viewHolder.prefs,
                actions = viewHolder.actions,
                body = viewHolder.body,
                overlays = viewHolder.overlays,
                header = viewHolder.header,
                restorer = viewHolder.restorer,
                mcpManager = viewHolder.mcpManager,
                mcpAppsRenderer = viewHolder.mcpAppsRenderer,
                showFullscreenDialog = { serverId, uiUri, messageId, appName ->
                    viewHolder.wireFullscreenDialog(serverId, uiUri, messageId, appName)
                },
                addSplitPane = { webView, messageId, appName ->
                    viewHolder.wireAddSplitPane(webView, messageId, appName)
                },
                restoreFromSplit = { messageId ->
                    viewHolder.wireRestoreFromSplit(messageId)
                },
                loadWebView = { serverId, uiUri, instanceId ->
                    viewHolder.wireLoadWebView(serverId, uiUri, instanceId)
                },
                reloadWebView = { serverId, uiUri, instanceId ->
                    viewHolder.wireReloadWebView(serverId, uiUri, instanceId)
                },
                isWebViewInContainer = { viewHolder.wireIsWebViewInContainer() },
                getWebViewFromContainer = { viewHolder.wireGetWebViewFromContainer() },
                isWebViewLoaded = { instanceId -> viewHolder.wireIsWebViewLoaded(instanceId) },
                destroyWebView = { viewHolder.wireDestroyWebView() },
                getCurrentWebView = { viewHolder.wireGetCurrentWebView() },
                hostProvider = { viewHolder.wireHostProvider() },
                showToast = { message -> viewHolder.wireShowToast(message) },
                onReload = viewHolder.wireOnReload(),
                onTtlRenew = viewHolder.wireOnTtlRenew()
            ).also {
                it.currentMessageSplitView = viewHolder.wireIsCurrentInSplitView()
            }
        }
    }
}

/**
 * ViewHolder 暴露给 controller 的能力接口
 * 解决 controller 不能直接持有 ViewHolder 引用的问题
 */
interface ViewHolderHost {
    val prefs: McpAppCardPrefs
    val actions: McpAppActionBarView
    val body: McpAppBodyView
    val overlays: McpAppOverlayView
    val header: McpAppHeaderView
    val restorer: McpAppRestorer
    val mcpManager: MCPManager? get() = null
    val mcpAppsRenderer: MCPAppsRenderer? get() = null

    fun wireFullscreenDialog(serverId: String, uiUri: String, messageId: String, appName: String)
    fun wireAddSplitPane(webView: WebView, messageId: String, appName: String): Boolean
    fun wireRestoreFromSplit(messageId: String)
    fun wireLoadWebView(serverId: String, uiUri: String, instanceId: String)
    fun wireReloadWebView(serverId: String, uiUri: String, instanceId: String)
    fun wireIsWebViewInContainer(): Boolean
    fun wireGetWebViewFromContainer(): WebView?
    fun wireIsWebViewLoaded(instanceId: String): Boolean
    fun wireDestroyWebView()
    fun wireGetCurrentWebView(): WebView?
    fun wireHostProvider(): WebViewHost
    fun wireShowToast(message: String)
    fun wireOnReload(): ((String, String, String) -> Unit)?
    fun wireOnTtlRenew(): ((String) -> Unit)?
    fun wireIsCurrentInSplitView(): Boolean
}
