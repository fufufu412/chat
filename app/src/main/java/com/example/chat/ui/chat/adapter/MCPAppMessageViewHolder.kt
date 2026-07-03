package com.example.chat.ui.chat.adapter

import android.content.Context
import android.content.SharedPreferences
import android.os.Handler
import android.view.View
import android.webkit.WebView
import android.widget.FrameLayout
import androidx.core.view.isVisible
import androidx.recyclerview.widget.RecyclerView
import com.bumptech.glide.Glide
import coil.load
import com.example.chat.R
import com.example.chat.core.protocol.MCPManager
import com.example.chat.core.protocol.mcpapps.MCPAppsRenderer
import com.example.chat.databinding.ItemMessageMcpAppBinding
import com.example.chat.ui.chat.ChatUiMessage
import com.example.chat.ui.components.MCPAppFullscreenDialog
import com.example.chat.ui.components.SplitViewEngine
import java.io.File

/**
 * MCP App 消息 ViewHolder
 */
class MCPAppMessageViewHolder(
    private val binding: ItemMessageMcpAppBinding,
    private val onDoubleClick: ((String) -> Unit)? = null
) : RecyclerView.ViewHolder(binding.root) {

    init {
        AvatarClipHelper.applyRoundedRectClip(binding.imageAvatar)
        // 使用 application context 初始化持久化层（避免持有 Activity 引用导致泄漏）
        ensureClosedStateInitialized(binding.root.context.applicationContext)
    }

    companion object {
        private const val DEFAULT_TTL_MS = 30 * 60 * 1000L  // 默认 TTL 30 分钟

        private const val PREFS_NAME = "mcp_app_closed_state"
        private const val KEY_CLOSED_IDS = "closed_message_ids"

        // 全局关闭状态跟踪：记录已关闭的 messageId
        private val closedMessageIds = mutableSetOf<String>()

        // 折叠状态跟踪：messageId → 是否折叠
        private val collapsedStates = mutableMapOf<String, Boolean>()

        // 持久化层（首次访问时懒加载）
        @Volatile
        private var closedPrefs: SharedPreferences? = null

        private fun ensureClosedStateInitialized(appContext: Context) {
            if (closedPrefs != null) return
            synchronized(closedMessageIds) {
                if (closedPrefs != null) return
                val prefs = appContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                closedPrefs = prefs
                // 从磁盘恢复（首次冷启动时填充）
                val restored = prefs.getStringSet(KEY_CLOSED_IDS, null)
                if (restored != null) {
                    closedMessageIds.addAll(restored)
                }
            }
        }

        private fun persistClosedState() {
            val prefs = closedPrefs ?: return
            // 写入新副本，避免 SharedPreferences 内部持有原 set 引用导致后续变更不生效
            prefs.edit().putStringSet(KEY_CLOSED_IDS, HashSet(closedMessageIds)).apply()
        }

        /**
         * 检查消息是否已关闭
         */
        fun isMessageClosed(messageId: String): Boolean = closedMessageIds.contains(messageId)

        /**
         * 设置消息关闭状态
         */
        fun setMessageClosed(messageId: String, closed: Boolean) {
            if (closed) {
                closedMessageIds.add(messageId)
            } else {
                closedMessageIds.remove(messageId)
            }
            persistClosedState()
        }

        /**
         * 清除所有关闭状态（会话切换时调用，防止状态过期）
         */
        fun clearAllClosedStates() {
            closedMessageIds.clear()
            closedPrefs?.edit()?.remove(KEY_CLOSED_IDS)?.apply()
        }
    }

    private var webView: WebView? = null
    private val doubleClickDetector = DoubleClickDetector()
    private var currentServerId: String? = null
    private var currentUiUri: String? = null
    private var currentMessageId: String? = null
    private var currentMessage: ChatUiMessage? = null  // 缓存当前 message 给 buildInstanceContext 用
    private var currentRenderer: MCPAppsRenderer? = null
    private var currentWebViewId: String? = null  // 用于骨架屏淡出后通知 Renderer 补发 tool 通知
    private var isBound = false  // 防止回收后脏回调修改视图状态
    private var isCreatingWebView = false  // 防止并发创建 WebView
    private var isWaitingFullscreenRestore = false  // WebView 在全屏中，等待 onWebViewRestored 还原
    private var skeletonTimeoutRunnable: Handler? = null  // 骨架框超时机制

    fun bind(
        message: ChatUiMessage,
        showTimestamp: Boolean,
        botAvatarPath: String?,
        mcpAppsRenderer: MCPAppsRenderer?,
        mcpManager: MCPManager?,
        onReload: ((String, String, String) -> Unit)?,
        onTtlRenew: ((String) -> Unit)?
    ) {
        isBound = true  // 标记已绑定，允许 crossfadeToWebView 执行

        // 快速路径：同一个消息重新 bind，WebView 已在容器中
        if (currentMessageId == message.id && webView != null && binding.webViewContainer.childCount > 0) {
            // 骨架框可见 = WebView 还在加载中，保持骨架框
            val isLoaded = binding.skeletonContainer.visibility != View.VISIBLE
            if (isLoaded) {
                android.util.Log.d("MCPAppMessageViewHolder", "bind: same message, WebView already loaded, instanceId=${message.id}")
                stopSkeletonAnimation()
                binding.skeletonContainer.visibility = View.GONE
                binding.webViewContainer.alpha = 1f
                binding.webViewContainer.visibility = View.VISIBLE
                // WebView 已加载完成，骨架屏已隐藏，通知 Renderer 可以补发
                currentRenderer?.let { renderer ->
                    currentWebViewId?.let { renderer.markSkeletonFadedOut(it) }
                }
            } else {
                android.util.Log.d("MCPAppMessageViewHolder", "bind: same message, WebView still loading, keep skeleton, instanceId=${message.id}")
                // 骨架框已经在显示了，不需要重新启动动画和超时
                // 但确保超时计时器还在运行
                scheduleSkeletonTimeout()
                binding.webViewContainer.visibility = View.VISIBLE
            }
            binding.errorContainer.visibility = View.GONE
            binding.closedOverlay.visibility = View.GONE
            binding.expiredOverlay.visibility = View.GONE
            // 重新设置全屏按钮（因为 bind 可能被重新调用）
            val uiUri = message.mcpAppUri
            val serverId = message.mcpAppServerId
            if (!uiUri.isNullOrBlank() && !serverId.isNullOrBlank() && mcpAppsRenderer != null) {
                binding.btnFullscreen.setOnClickListener {
                    isWaitingFullscreenRestore = true  // 标记 WebView 进入全屏，防止 bind 期间被偷走
                    val appName = message.mcpAppToolName ?: message.content.takeIf { it.isNotBlank() } ?: "Interactive App"
                    MCPAppFullscreenDialog.show(
                        context = binding.root.context,
                        appName = appName,
                        serverId = serverId,
                        uiUri = uiUri,
                        instanceId = message.id,
                        mcpAppsRenderer = mcpAppsRenderer,
                        originalContainer = binding.webViewContainer,
                        activity = binding.root.context.findActivity(),
                        onWebViewDetached = { wv -> onWebViewRestored(wv) },
                        onFullscreenExited = { isWaitingFullscreenRestore = false }
                    )
                }
            }
            // 同步设置分屏按钮：必须从容器中取真实 WebView 引用，避免 webView 字段与容器不一致
            if (!uiUri.isNullOrBlank() && !serverId.isNullOrBlank() && mcpAppsRenderer != null) {
                val appName = message.mcpAppToolName ?: message.content.takeIf { it.isNotBlank() } ?: "Interactive App"
                binding.btnFloat.setOnClickListener {
                    // 优先从容器中取，避免字段失效
                    val wv = (binding.webViewContainer.getChildAt(0) as? WebView) ?: webView
                        ?: return@setOnClickListener
                    val success = SplitViewEngine.getInstance().addSplitPane(
                        messageId = message.id,
                        webView = wv,
                        appName = appName,
                        viewHolder = this
                    )
                    if (success) {
                        webView = null
                        binding.webViewContainer.visibility = View.GONE
                        binding.skeletonContainer.visibility = View.GONE
                        binding.splitOverlay.visibility = View.VISIBLE
                        binding.splitOverlay.alpha = 0f
                        binding.splitOverlay.animate()
                            .alpha(1f)
                            .setDuration(200)
                            .start()
                        // 分屏后自动折叠卡片
                        collapsedStates["collapsed_${message.id}"] = true
                        binding.contentContainer.visibility = View.GONE
                        updateCollapseButtonVisual(binding.btnCollapse, true)
                    } else {
                        // 已达上限，提示用户
                        android.widget.Toast.makeText(binding.root.context, "分屏最多支持4个窗口", android.widget.Toast.LENGTH_SHORT).show()
                    }
                }
            }
            return
        }

        // 不同消息复用此 ViewHolder：先销毁旧 WebView
        if (currentMessageId != null && currentMessageId != message.id) {
            android.util.Log.d("MCPAppMessageViewHolder", "bind: different message, destroying old WebView instanceId=$currentMessageId")
            destroyWebView()
        }

        // 时间戳
        binding.textTime.isVisible = showTimestamp
        if (showTimestamp) {
            binding.textTime.text = formatTimestampStatic(message.timestamp)
        }

        // Bot 头像
        if (botAvatarPath != null) {
            val avatarFile = File(botAvatarPath)
            if (avatarFile.exists()) {
                binding.imageAvatar.load(avatarFile) {}
            }
        }

        // 应用名称：优先使用服务器名称（mcpAppToolName），否则使用 content
        val appName = message.mcpAppToolName ?: message.content.takeIf { it.isNotBlank() } ?: "Interactive App"
        binding.textAppName.text = appName
        binding.headerContainer.visibility = View.VISIBLE

        // 获取 UI URI 和 Server ID
        val uiUri = message.mcpAppUri
        val serverId = message.mcpAppServerId
        currentServerId = serverId
        currentUiUri = uiUri
        currentMessageId = message.id
        currentRenderer = mcpAppsRenderer

        android.util.Log.d("MCPAppMessageViewHolder", "bind: uiUri=$uiUri, serverId=$serverId, mcpAppsRenderer=$mcpAppsRenderer")

        if (uiUri.isNullOrBlank() || serverId.isNullOrBlank() || mcpAppsRenderer == null) {
            showError("无效的 MCP App 配置: uiUri=${uiUri ?: "null"}, serverId=${serverId ?: "null"}, renderer=${if (mcpAppsRenderer == null) "null" else "ok"}")
            return
        }

        // 检查是否已关闭
        if (isMessageClosed(message.id)) {
            // 显示已关闭蒙版
            showClosedOverlay(serverId, uiUri, message.id, mcpAppsRenderer, mcpManager, onReload, onTtlRenew)
            // 隐藏其他容器
            binding.skeletonContainer.visibility = View.GONE
            binding.webViewContainer.visibility = View.GONE
            binding.errorContainer.visibility = View.GONE
            binding.expiredOverlay.visibility = View.GONE
            // 仍然设置全屏按钮点击事件（用户可能想重新打开）
            binding.btnFullscreen.setOnClickListener {
                isWaitingFullscreenRestore = true  // 标记 WebView 进入全屏，防止 bind 期间被偷走
                val appName = message.mcpAppToolName ?: message.content.takeIf { it.isNotBlank() } ?: "Interactive App"
                MCPAppFullscreenDialog.show(
                    context = binding.root.context,
                    appName = appName,
                    serverId = serverId,
                    uiUri = uiUri,
                    instanceId = message.id,
                    mcpAppsRenderer = mcpAppsRenderer,
                    originalContainer = binding.webViewContainer,
                    activity = binding.root.context.findActivity(),
                    onWebViewDetached = { wv -> onWebViewRestored(wv) },
                    onFullscreenExited = { isWaitingFullscreenRestore = false }
                )
            }
            return
        }

        // 隐藏已关闭蒙版（如果之前显示过）
        binding.closedOverlay.visibility = View.GONE

        // 检查是否处于分屏状态
        if (SplitViewEngine.getInstance().isSplitView(message.id)) {
            // WebView 在分屏中，显示分屏化蒙版
            binding.skeletonContainer.visibility = View.GONE
            binding.webViewContainer.visibility = View.GONE
            binding.errorContainer.visibility = View.GONE
            binding.expiredOverlay.visibility = View.GONE
            binding.splitOverlay.visibility = View.VISIBLE
            binding.splitOverlay.alpha = 1f
            // 更新 ViewHolder 引用（用于还原回调）
            SplitViewEngine.getInstance().updateViewHolder(message.id, this)
            // 设置按钮事件
            binding.btnRestoreFromSplit.setOnClickListener {
                SplitViewEngine.getInstance().restoreFromSplit(message.id)
            }
            binding.btnFullscreen.setOnClickListener {
                isWaitingFullscreenRestore = true  // 标记 WebView 进入全屏，防止 bind 期间被偷走
                val appName = message.mcpAppToolName ?: message.content.takeIf { it.isNotBlank() } ?: "Interactive App"
                MCPAppFullscreenDialog.show(
                    context = binding.root.context,
                    appName = appName,
                    serverId = serverId,
                    uiUri = uiUri,
                    instanceId = message.id,
                    mcpAppsRenderer = mcpAppsRenderer,
                    originalContainer = binding.webViewContainer,
                    activity = binding.root.context.findActivity(),
                    onWebViewDetached = { wv -> onWebViewRestored(wv) },
                    onFullscreenExited = { isWaitingFullscreenRestore = false }
                )
            }
            return
        }

        // 隐藏分屏化蒙版（如果之前显示过）
        binding.splitOverlay.visibility = View.GONE

        // 全屏按钮 - 在所有情况下都设置（包括 TTL 过期）
        binding.btnFullscreen.setOnClickListener {
            isWaitingFullscreenRestore = true  // 标记 WebView 进入全屏，防止 bind 期间被偷走
            // 打开全屏对话框，传递 WebView 容器以复用
            val appName = message.mcpAppToolName ?: message.content.takeIf { it.isNotBlank() } ?: "Interactive App"
            MCPAppFullscreenDialog.show(
                context = binding.root.context,
                appName = appName,
                serverId = serverId,
                uiUri = uiUri,
                instanceId = message.id,
                mcpAppsRenderer = mcpAppsRenderer,
                originalContainer = binding.webViewContainer,
                activity = binding.root.context.findActivity(),
                onWebViewDetached = { wv -> onWebViewRestored(wv) },
                onFullscreenExited = { isWaitingFullscreenRestore = false }
            )
        }

        // 关闭按钮 - 在所有情况下都设置（包括 TTL 过期）
        // 点击后停止 WebView 加载、销毁 WebView、显示已关闭蒙版
        binding.btnClose.setOnClickListener {
            android.util.Log.d("MCPAppMessageViewHolder", "Close button clicked for message: ${message.id}")
            // 如果当前处于分屏状态，先还原再关闭
            if (SplitViewEngine.getInstance().isSplitView(message.id)) {
                SplitViewEngine.getInstance().restoreFromSplit(message.id)
            }
            // 标记为已关闭
            setMessageClosed(message.id, true)
            // 停止 WebView 加载
            webView?.stopLoading()
            // 销毁 WebView（从内存中移除，使用引用销毁避免误删其他 WebView）
            webView?.let { wv ->
                mcpAppsRenderer?.destroyWebViewByReference(wv)
            }
            webView = null
            // 不再清空 LRU 缓存：让 LRU + 30 分钟 Fresh / 2 小时 Stale 自然管理
            // 重新连接时若缓存仍在 30 分钟内会走 Fresh 命中，30-120 分钟内走 Stale-While-Revalidate
            // 超过 2 小时则从服务器重新拉取（fetchUIResourceFromServer 路径会走网络）
            // 显示已关闭蒙版
            showClosedOverlay(serverId, uiUri, message.id, mcpAppsRenderer, mcpManager, onReload, onTtlRenew)
            // 隐藏其他容器
            binding.skeletonContainer.visibility = View.GONE
            binding.webViewContainer.visibility = View.GONE
            binding.errorContainer.visibility = View.GONE
            binding.expiredOverlay.visibility = View.GONE
            binding.splitOverlay.visibility = View.GONE
        }

        // 分屏按钮
        binding.btnFloat.setOnClickListener {
            android.util.Log.d("MCPAppMessageViewHolder", "Split button clicked for message: ${message.id}")
            // 优先从容器中取真实 WebView，避免 webView 字段失效
            val wv = (binding.webViewContainer.getChildAt(0) as? WebView) ?: webView
                ?: return@setOnClickListener
            // 将 WebView 分屏化
            val success = SplitViewEngine.getInstance().addSplitPane(
                messageId = message.id,
                webView = wv,
                appName = appName,
                viewHolder = this
            )
            if (success) {
                webView = null
                // 隐藏 WebView 容器，显示分屏化蒙版
                binding.webViewContainer.visibility = View.GONE
                binding.skeletonContainer.visibility = View.GONE
                binding.splitOverlay.visibility = View.VISIBLE
                binding.splitOverlay.alpha = 0f
                binding.splitOverlay.animate()
                    .alpha(1f)
                    .setDuration(200)
                    .start()
                // 分屏后自动折叠卡片（只保留头部栏，减少干扰）
                val splitCollapseKey = "collapsed_${message.id}"
                collapsedStates[splitCollapseKey] = true
                binding.contentContainer.visibility = View.GONE
                updateCollapseButtonVisual(binding.btnCollapse, true)
            } else {
                // 已达上限，提示用户
                android.widget.Toast.makeText(binding.root.context, "分屏最多支持4个窗口", android.widget.Toast.LENGTH_SHORT).show()
            }
        }

        // 分屏化蒙版还原按钮
        binding.btnRestoreFromSplit.setOnClickListener {
            android.util.Log.d("MCPAppMessageViewHolder", "Restore from split button clicked for message: ${message.id}")
            SplitViewEngine.getInstance().restoreFromSplit(message.id)
        }

        // 折叠/展开按钮
        val collapseKey = "collapsed_${message.id}"
        val isCurrentlyCollapsed = collapsedStates.getOrDefault(collapseKey, false)
        updateCollapseButtonVisual(binding.btnCollapse, isCurrentlyCollapsed)
        if (isCurrentlyCollapsed) {
            binding.contentContainer.visibility = View.GONE
        } else {
            binding.contentContainer.visibility = View.VISIBLE
        }
        binding.btnCollapse.setOnClickListener {
            val collapsed = collapsedStates.getOrDefault(collapseKey, false)
            val newState = !collapsed
            collapsedStates[collapseKey] = newState
            binding.contentContainer.visibility = if (newState) View.GONE else View.VISIBLE
            updateCollapseButtonVisual(binding.btnCollapse, newState)
        }

        // 检查 TTL 是否过期（类似 Redis TTL 机制）
        val ttlExpiresAt = if (message.mcpAppTtlExpiresAt > 0) message.mcpAppTtlExpiresAt else (message.timestamp + DEFAULT_TTL_MS)
        val isTtlExpired = System.currentTimeMillis() > ttlExpiresAt

        android.util.Log.d("MCPAppMessageViewHolder", "ttlExpiresAt=${ttlExpiresAt}, now=${System.currentTimeMillis()}, isTtlExpired=$isTtlExpired")

        if (isTtlExpired) {
            // TTL 已过期，显示失效蒙版
            android.util.Log.d("MCPAppMessageViewHolder", "TTL expired, showing expired overlay")
            showExpiredOverlay(serverId, uiUri, message.id, mcpAppsRenderer, mcpManager, onReload, onTtlRenew)
            // 隐藏骨架屏和 WebView 容器
            binding.skeletonContainer.visibility = View.GONE
            binding.webViewContainer.visibility = View.GONE
            binding.errorContainer.visibility = View.GONE
            return
        }

        // TTL 未过期，检查缓存失效状态
        val cacheKey = mcpManager?.uiCache?.generateKey(serverId, uiUri, message.id)
        val isCacheExpired = cacheKey != null && mcpManager.uiCache.isExpired(cacheKey)

        if (isCacheExpired) {
            // 显示失效蒙版
            showExpiredOverlay(serverId, uiUri, message.id, mcpAppsRenderer, mcpManager, onReload, onTtlRenew)
        } else {
            // 正常加载，使用 message.id 作为 instanceId
            hideExpiredOverlay()
            loadWebView(mcpAppsRenderer, serverId, uiUri, message.id)
        }

        // 重试按钮（错误状态）
        binding.btnRetry.setOnClickListener {
            // 重新加载：renderer 为全应用共享单例，只精确销毁当前实例，避免误伤其它界面的 WebView
            mcpAppsRenderer.destroyWebViewByInstance(message.id)
            hideExpiredOverlay()
            loadWebView(mcpAppsRenderer, serverId, uiUri, message.id)
        }

        // 双击头像显示日志
        binding.imageAvatar.setOnClickListener {
            if (doubleClickDetector.isDoubleClick(message.id)) {
                onDoubleClick?.invoke(message.id)
            }
        }
    }

    /**
     * 加载 WebView（支持多实例）
     */
    private fun loadWebView(
        mcpAppsRenderer: MCPAppsRenderer,
        serverId: String,
        uiUri: String,
        instanceId: String
    ) {
        // 每个 ViewHolder 自己拥有 WebView，不跨 ViewHolder 共享。
        // 只检查自己的容器中是否已有 WebView。

        // 1. 容器中已有 WebView（同一消息重新 bind，或从全屏移回）
        if (binding.webViewContainer.childCount > 0) {
            val childWebView = binding.webViewContainer.getChildAt(0) as? WebView
            if (childWebView != null) {
                webView = childWebView
                // 使用 WebViewInfo 的 isPageLoaded 判断加载状态
                val isLoaded = mcpAppsRenderer.findWebViewByInstance(instanceId)?.isPageLoaded ?: false
                if (isLoaded) {
                    // 已加载完成，直接显示
                    android.util.Log.d("MCPAppMessageViewHolder", "WebView already loaded in container, skip reload, instanceId=$instanceId")
                    stopSkeletonAnimation()
                    binding.skeletonContainer.visibility = View.GONE
                    binding.webViewContainer.alpha = 1f
                    binding.webViewContainer.visibility = View.VISIBLE
                    // 同步 WebView ID 并通知 Renderer 可以补发
                    mcpAppsRenderer.findWebViewByInstance(instanceId)?.let { info ->
                        currentWebViewId = info.id
                        mcpAppsRenderer.markSkeletonFadedOut(info.id)
                    }
                    return
                }
                // WebView 还在加载中，保持骨架框可见
                android.util.Log.d("MCPAppMessageViewHolder", "WebView in container but still loading, keeping skeleton, instanceId=$instanceId")
                scheduleSkeletonTimeout()
                binding.webViewContainer.visibility = View.VISIBLE
                return
            }
        }

        // 2. ViewHolder 持有 WebView 引用但不在容器中（unbind 后又 bind 同一消息）
        webView?.let { wv ->
            if (wv.parent == null) {
                // 关键守卫：WebView 正在全屏中，等待 onWebViewRestored 还原
                // 此时 WebView 带有全屏 CSS 样式（position:fixed, inset:0 等），
                // 不能直接显示在嵌入容器中，否则会白屏/布局错乱
                if (isWaitingFullscreenRestore) {
                    android.util.Log.d("MCPAppMessageViewHolder", "loadWebView: WebView is in fullscreen, waiting for onWebViewRestored, instanceId=$instanceId")
                    // 显示骨架屏占位，等 onWebViewRestored 处理还原
                    binding.skeletonContainer.visibility = View.VISIBLE
                    binding.skeletonContainer.alpha = 1f
                    startSkeletonAnimation()
                    scheduleSkeletonTimeout()
                    binding.webViewContainer.visibility = View.GONE
                    return
                }

                // WebView 不在全屏中，正常重新附加
                // 执行全屏 CSS 重置（防止 WebView 从全屏退出后仍带有全屏样式）
                wv.evaluateJavascript("""
                    (function() {
                        var html = document.documentElement;
                        html.style.height = '';
                        html.style.width = '';
                        html.style.overflow = '';
                        html.style.backgroundColor = '';
                        var body = document.body;
                        body.style.position = '';
                        body.style.inset = '';
                        body.style.width = '';
                        body.style.height = '';
                        body.style.margin = '';
                        body.style.padding = '';
                        body.style.overflow = '';
                        body.style.backgroundColor = '';
                        void document.body.offsetHeight;
                    })();
                """.trimIndent(), null)
                // 重置缩放
                wv.setInitialScale(100)
                wv.scaleX = 1f
                wv.scaleY = 1f
                wv.requestLayout()

                android.util.Log.d("MCPAppMessageViewHolder", "Reattaching own WebView to container, instanceId=$instanceId")
                binding.webViewContainer.removeAllViews()
                binding.webViewContainer.addView(wv)
                wv.layoutParams = FrameLayout.LayoutParams(
                    FrameLayout.LayoutParams.MATCH_PARENT,
                    FrameLayout.LayoutParams.MATCH_PARENT
                )
                // 同步 WebView ID
                mcpAppsRenderer.findWebViewByInstance(instanceId)?.let {
                    currentWebViewId = it.id
                }
                // 更新 onPageFinished 回调
                mcpAppsRenderer.updateOnPageFinished(instanceId) {
                    cancelSkeletonTimeout()
                    crossfadeToWebView()
                }
                // 使用 WebViewInfo 的 isPageLoaded 判断加载状态
                val isLoaded = mcpAppsRenderer.findWebViewByInstance(instanceId)?.isPageLoaded ?: false
                if (isLoaded) {
                    stopSkeletonAnimation()
                    binding.skeletonContainer.visibility = View.GONE
                    binding.webViewContainer.alpha = 1f
                    binding.webViewContainer.visibility = View.VISIBLE
                    // WebView 已加载完成，骨架屏已隐藏，通知 Renderer 可以补发
                    currentWebViewId?.let { mcpAppsRenderer.markSkeletonFadedOut(it) }
                } else {
                    // WebView 还在加载中，显示骨架框
                    binding.skeletonContainer.visibility = View.VISIBLE
                    startSkeletonAnimation()
                    scheduleSkeletonTimeout()
                    binding.webViewContainer.alpha = 0f
                    binding.webViewContainer.visibility = View.VISIBLE
                }
                return
            }
        }

        // 3. 需要创建新 WebView
        // 守卫：防止并发创建（RecyclerView 可能在同一帧内多次 bind 同一消息）
        if (isCreatingWebView) {
            android.util.Log.d("MCPAppMessageViewHolder", "loadWebView: already creating WebView, skip, instanceId=$instanceId")
            return
        }

        // 守卫：如果 Renderer 中已有同 instanceId 的 WebView，复用而非新建
        // 两种情况：1) WebView 在另一个容器中（parent != null）2) WebView 已从容器移除但未销毁（parent == null）
        mcpAppsRenderer.findWebViewByInstance(instanceId)?.let { existingInfo ->
            val existingWv = existingInfo.webView
            val isInAnotherContainer = existingWv.parent != null

            // 关键守卫：WebView 正在全屏中，等待 onWebViewRestored 还原
            // 不能从全屏容器偷走 WebView，否则全屏对话框内容消失 + 嵌入模式显示全屏样式
            if (isWaitingFullscreenRestore) {
                android.util.Log.d("MCPAppMessageViewHolder", "loadWebView: WebView is in fullscreen, waiting for onWebViewRestored, instanceId=$instanceId")
                binding.skeletonContainer.visibility = View.VISIBLE
                binding.skeletonContainer.alpha = 1f
                startSkeletonAnimation()
                scheduleSkeletonTimeout()
                binding.webViewContainer.visibility = View.GONE
                return
            }

            if (isInAnotherContainer) {
                val oldParent = existingWv.parent as FrameLayout
                oldParent.removeView(existingWv)
            }
            // 复用 WebView
            android.util.Log.d("MCPAppMessageViewHolder", "loadWebView: reusing existing WebView (inAnotherContainer=$isInAnotherContainer), instanceId=$instanceId")
            binding.webViewContainer.removeAllViews()
            binding.webViewContainer.addView(existingWv)
            existingWv.layoutParams = FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT
            )
            webView = existingWv
            currentWebViewId = existingInfo.id
            // 更新 onPageFinished 回调，使其指向当前 ViewHolder
            mcpAppsRenderer.updateOnPageFinished(instanceId) {
                cancelSkeletonTimeout()
                crossfadeToWebView()
            }
            // 判断 WebView 是否已加载完成（使用 WebViewInfo 的 isPageLoaded 标记）
            if (existingInfo.isPageLoaded) {
                stopSkeletonAnimation()
                binding.skeletonContainer.visibility = View.GONE
                binding.webViewContainer.alpha = 1f
                binding.webViewContainer.visibility = View.VISIBLE
                // WebView 已加载完成，骨架屏已隐藏，通知 Renderer 可以补发
                mcpAppsRenderer.markSkeletonFadedOut(existingInfo.id)
            } else {
                // WebView 还在加载中，显示骨架框直到 onPageFinished 回调
                binding.skeletonContainer.visibility = View.VISIBLE
                startSkeletonAnimation()
                scheduleSkeletonTimeout()
                binding.webViewContainer.alpha = 0f
                binding.webViewContainer.visibility = View.VISIBLE
            }
            return
        }

        isCreatingWebView = true
        binding.skeletonContainer.visibility = View.VISIBLE
        startSkeletonAnimation()
        scheduleSkeletonTimeout()
        // 关键：用 VISIBLE + alpha=0 而非 GONE
        // GONE 不参与布局，MATCH_PARENT 高度无法正确计算
        // VISIBLE + alpha=0 让容器参与布局但视觉上不可见
        binding.webViewContainer.visibility = View.VISIBLE
        binding.webViewContainer.alpha = 0f
        binding.errorContainer.visibility = View.GONE
        binding.expiredOverlay.visibility = View.GONE

        binding.webViewContainer.removeAllViews()
        val info = mcpAppsRenderer.createEmbeddedWebView(
            container = binding.webViewContainer,
            serverId = serverId,
            uiUri = uiUri,
            onPageFinished = {
                cancelSkeletonTimeout()
                crossfadeToWebView()
            },
            instanceId = instanceId  // 使用 message.id 作为 instanceId，确保全屏时能正确查找
        )
        webView = info.webView
        currentWebViewId = info.id
        isCreatingWebView = false
    }

    /**
     * 点击重新加载后加载 WebView（骨架屏已显示，跳过设置，支持多实例）
     */
    private fun loadWebViewAfterClick(
        mcpAppsRenderer: MCPAppsRenderer,
        serverId: String,
        uiUri: String,
        instanceId: String
    ) {
        // 先销毁当前 WebView（重试场景）
        destroyWebView()
        webView = null

        // 确保骨架屏可见并启动动画
        binding.skeletonContainer.visibility = View.VISIBLE
        binding.skeletonContainer.alpha = 1f
        startSkeletonAnimation()
        scheduleSkeletonTimeout()
        binding.errorContainer.visibility = View.GONE

        // 关键：用 VISIBLE + alpha=0 而非 GONE
        // GONE 不参与布局，MATCH_PARENT 高度无法正确计算
        // VISIBLE + alpha=0 让容器参与布局但视觉上不可见
        binding.webViewContainer.visibility = View.VISIBLE
        binding.webViewContainer.alpha = 0f

        // 创建 WebView，传入页面加载完成回调和 instanceId
        binding.webViewContainer.removeAllViews()
        val info = mcpAppsRenderer.createEmbeddedWebView(
            container = binding.webViewContainer,
            serverId = serverId,
            uiUri = uiUri,
            onPageFinished = {
                cancelSkeletonTimeout()
                crossfadeToWebView()
            },
            instanceId = instanceId  // 使用 message.id 作为 instanceId，确保全屏时能正确查找
        )
        webView = info.webView
        currentWebViewId = info.id
    }

    /**
     * 淡入淡出过渡动画：骨架屏淡出，WebView 淡入
     * @param fadeInAfterSkeleton 骨架屏完全消失后再开始 WebView 淡入（还原场景需要）
     */
    private fun crossfadeToWebView(fadeInAfterSkeleton: Boolean = false) {
        // 防止 ViewHolder 已回收后脏回调修改视图状态
        if (!isBound) {
            android.util.Log.d("MCPAppMessageViewHolder", "crossfadeToWebView skipped: ViewHolder not bound (stale callback)")
            return
        }

        // 停止骨架屏动画
        stopSkeletonAnimation()

        // 关键：在 WebView 开始可见时立即通知 Renderer 补发 tool 通知
        // 这样前端在用户看到 UI 的同时收到初始状态，没有时间差
        currentRenderer?.let { renderer ->
            currentWebViewId?.let { renderer.markSkeletonFadedOut(it) }
        }

        // 骨架屏淡出
        binding.skeletonContainer.animate()
            .alpha(0f)
            .setDuration(200)
            .withEndAction {
                binding.skeletonContainer.visibility = View.GONE
                binding.skeletonContainer.alpha = 1f
                // 骨架屏消失后，开始 WebView 淡入
                if (fadeInAfterSkeleton) {
                    binding.webViewContainer.animate()
                        .alpha(1f)
                        .setDuration(300)
                        .start()
                }
            }
            .start()

        // WebView 淡入
        if (fadeInAfterSkeleton) {
            // 还原场景：骨架屏先消失，WebView 再淡入
            // 容器已经是 VISIBLE + alpha=0，不需要再设置
        } else {
            // 正常加载场景：骨架屏和 WebView 同时过渡
            binding.webViewContainer.alpha = 0f
            binding.webViewContainer.visibility = View.VISIBLE
            binding.webViewContainer.animate()
                .alpha(1f)
                .setDuration(200)
                .start()
        }
    }

    /**
     * 启动骨架屏闪烁动画
     */
    private fun startSkeletonAnimation() {
        // 重置骨架屏透明度
        binding.skeletonContainer.alpha = 1f

        val shimmerAnim = android.view.animation.AnimationUtils.loadAnimation(
            binding.root.context,
            R.anim.skeleton_shimmer
        )
        // 为骨架屏中的每个子 View 启动动画
        for (i in 0 until binding.skeletonContainer.childCount) {
            val child = binding.skeletonContainer.getChildAt(i)
            child?.clearAnimation()
            child?.startAnimation(shimmerAnim)
        }
        android.util.Log.d("MCPAppMessageViewHolder", "Skeleton animation started, childCount=${binding.skeletonContainer.childCount}")
    }

    /**
     * 停止骨架屏闪烁动画
     */
    private fun stopSkeletonAnimation() {
        for (i in 0 until binding.skeletonContainer.childCount) {
            binding.skeletonContainer.getChildAt(i)?.clearAnimation()
        }
    }

    /**
     * 启动骨架框超时机制：30s 后强制隐藏骨架框，直接显示 WebView
     */
    private fun scheduleSkeletonTimeout() {
        cancelSkeletonTimeout()
        skeletonTimeoutRunnable = Handler(android.os.Looper.getMainLooper()).apply {
            postDelayed({
                android.util.Log.d("MCPAppMessageViewHolder", "Skeleton timeout (30s), forcing WebView visible")
                // 超时后强制隐藏骨架框，直接显示 WebView
                stopSkeletonAnimation()
                binding.skeletonContainer.visibility = View.GONE
                binding.webViewContainer.alpha = 1f
                binding.webViewContainer.visibility = View.VISIBLE
                skeletonTimeoutRunnable = null
            }, 30_000L)
        }
    }

    /**
     * 取消骨架框超时
     */
    private fun cancelSkeletonTimeout() {
        skeletonTimeoutRunnable?.removeCallbacksAndMessages(null)
        skeletonTimeoutRunnable = null
    }

    /**
     * 显示失效蒙版
     * 与关闭蒙版 UI 一致：居中 GIF 动画 + 关闭按钮变为刷新图标
     */
    private fun showExpiredOverlay(
        serverId: String,
        uiUri: String,
        messageId: String,
        mcpAppsRenderer: MCPAppsRenderer?,
        mcpManager: MCPManager?,
        onReload: ((String, String, String) -> Unit)?,
        onTtlRenew: ((String) -> Unit)?
    ) {
        binding.expiredOverlay.visibility = View.VISIBLE
        binding.expiredOverlay.animate().cancel()
        binding.expiredOverlay.alpha = 0f
        binding.expiredOverlay.animate()
            .alpha(1f)
            .setDuration(200)
            .start()

        // 加载失效状态 GIF 动画
        Glide.with(binding.imageExpiredGif.context)
            .asGif()
            .load(R.raw.nothing)
            .dontTransform()
            .into(binding.imageExpiredGif)

        // 将关闭按钮变为重新加载按钮
        binding.btnClose.setImageResource(R.drawable.ic_refresh)
        binding.btnClose.setOnClickListener {
            android.util.Log.d("MCPAppMessageViewHolder", "Reload (expired) clicked, renewing TTL and loading WebView")

            // 1. 隐藏失效蒙版
            binding.expiredOverlay.animate().cancel()
            binding.expiredOverlay.visibility = View.GONE

            // 2. 显示骨架屏
            binding.skeletonContainer.visibility = View.VISIBLE
            binding.skeletonContainer.alpha = 1f
            startSkeletonAnimation()
            binding.webViewContainer.visibility = View.GONE
            binding.errorContainer.visibility = View.GONE
            binding.closedOverlay.visibility = View.GONE

            // 3. 清除缓存失效状态
            val cacheKey = mcpManager?.uiCache?.generateKey(serverId, uiUri, messageId)
            if (cacheKey != null) {
                mcpManager.uiCache.clearExpiredState(cacheKey)
            }

            // 4. TTL 续期
            onTtlRenew?.invoke(messageId)

            // 5. 触发重新加载回调
            onReload?.invoke(serverId, uiUri, messageId)

            // 6. 加载 WebView
            if (mcpAppsRenderer != null) {
                loadWebViewAfterClick(mcpAppsRenderer, serverId, uiUri, messageId)
            }

            // 7. 恢复关闭按钮的图标和行为
            restoreCloseButton(messageId, serverId, uiUri, mcpAppsRenderer, mcpManager, onReload, onTtlRenew)
        }
    }

    /**
     * 隐藏失效蒙版
     */
    fun hideExpiredOverlay() {
        binding.expiredOverlay.animate().cancel()
        binding.expiredOverlay.animate()
            .alpha(0f)
            .setDuration(200)
            .withEndAction {
                binding.expiredOverlay.visibility = View.GONE
            }
            .start()
    }

    /**
     * 显示已关闭蒙版
     */
    private fun showClosedOverlay(
        serverId: String,
        uiUri: String,
        messageId: String,
        mcpAppsRenderer: MCPAppsRenderer?,
        mcpManager: MCPManager?,
        onReload: ((String, String, String) -> Unit)?,
        onTtlRenew: ((String) -> Unit)?
    ) {
        binding.closedOverlay.visibility = View.VISIBLE
        binding.closedOverlay.animate().cancel()
        binding.closedOverlay.alpha = 0f
        binding.closedOverlay.animate()
            .alpha(1f)
            .setDuration(200)
            .start()

        // 加载关闭状态 GIF 动画
        Glide.with(binding.imageClosedGif.context)
            .asGif()
            .load(R.raw.nothing)
            .dontTransform()
            .into(binding.imageClosedGif)

        // 将关闭按钮变为重新连接按钮
        binding.btnClose.setImageResource(R.drawable.ic_refresh)
        binding.btnClose.setOnClickListener {
            android.util.Log.d("MCPAppMessageViewHolder", "Reconnect (close btn) clicked, clearing closed state")

            // 1. 清除关闭状态
            setMessageClosed(messageId, false)

            // 2. 隐藏关闭蒙版
            binding.closedOverlay.animate().cancel()
            binding.closedOverlay.visibility = View.GONE

            // 3. 显示骨架屏
            binding.skeletonContainer.visibility = View.VISIBLE
            binding.skeletonContainer.alpha = 1f
            startSkeletonAnimation()
            binding.webViewContainer.visibility = View.GONE
            binding.errorContainer.visibility = View.GONE
            binding.expiredOverlay.visibility = View.GONE

            // 4. 清除缓存失效状态
            val cacheKey = mcpManager?.uiCache?.generateKey(serverId, uiUri, messageId)
            if (cacheKey != null) {
                mcpManager.uiCache.clearExpiredState(cacheKey)
            }

            // 5. TTL 续期
            onTtlRenew?.invoke(messageId)

            // 6. 触发重新加载回调
            onReload?.invoke(serverId, uiUri, messageId)

            // 7. 创建 WebView
            if (mcpAppsRenderer != null) {
                loadWebViewAfterClick(mcpAppsRenderer, serverId, uiUri, messageId)
            }

            // 8. 恢复关闭按钮的图标和行为
            restoreCloseButton(messageId, serverId, uiUri, mcpAppsRenderer, mcpManager, onReload, onTtlRenew)
        }
    }

    /**
     * 恢复关闭按钮的图标和行为（从重新连接状态切回）
     */
    private fun restoreCloseButton(
        messageId: String,
        serverId: String,
        uiUri: String,
        mcpAppsRenderer: MCPAppsRenderer?,
        mcpManager: MCPManager?,
        onReload: ((String, String, String) -> Unit)?,
        onTtlRenew: ((String) -> Unit)?
    ) {
        binding.btnClose.setImageResource(R.drawable.ic_close)
        binding.btnClose.setOnClickListener {
            android.util.Log.d("MCPAppMessageViewHolder", "Close button clicked for message: $messageId")
            if (SplitViewEngine.getInstance().isSplitView(messageId)) {
                SplitViewEngine.getInstance().restoreFromSplit(messageId)
            }
            setMessageClosed(messageId, true)
            webView?.stopLoading()
            webView?.let { wv -> mcpAppsRenderer?.destroyWebViewByReference(wv) }
            webView = null
            // 不再清空 LRU 缓存（与 bind 时的关闭按钮保持一致）
            showClosedOverlay(serverId, uiUri, messageId, mcpAppsRenderer, mcpManager, onReload, onTtlRenew)
            binding.skeletonContainer.visibility = View.GONE
            binding.webViewContainer.visibility = View.GONE
            binding.errorContainer.visibility = View.GONE
            binding.expiredOverlay.visibility = View.GONE
            binding.splitOverlay.visibility = View.GONE
        }
    }

    /**
     * 更新失效状态（Payload 更新）
     * 仅显示蒙版，不处理点击事件（因为 Payload 更新时没有 renderer 参数）
     */
    fun updateExpiredState(message: ChatUiMessage, mcpManager: MCPManager?) {
        val uiUri = message.mcpAppUri
        val serverId = message.mcpAppServerId

        if (uiUri.isNullOrBlank() || serverId.isNullOrBlank() || mcpManager == null) {
            return
        }

        val cacheKey = mcpManager.uiCache.generateKey(serverId, uiUri, message.id)
        if (mcpManager.uiCache.isExpired(cacheKey)) {
            // 直接显示蒙版，不处理点击事件
            binding.expiredOverlay.visibility = View.VISIBLE
            binding.expiredOverlay.alpha = 1f
        }
    }

    private fun showError(message: String) {
        stopSkeletonAnimation()
        binding.skeletonContainer.visibility = View.GONE
        binding.webViewContainer.visibility = View.GONE
        binding.errorContainer.visibility = View.VISIBLE
        binding.textError.text = message
    }

    /** 更新折叠按钮图标 */
    private fun updateCollapseButtonVisual(btn: android.widget.ImageButton, collapsed: Boolean) {
        if (collapsed) {
            btn.setImageResource(R.drawable.ic_expand_more)
            btn.rotation = 0f  // 朝下：点击展开
            btn.contentDescription = "展开"
        } else {
            btn.setImageResource(R.drawable.ic_expand_more)
            btn.rotation = 180f  // 朝上：点击收起
            btn.contentDescription = "收起"
        }
    }

    fun unbind() {
        isBound = false  // 标记已解绑，阻止脏回调修改视图
        stopSkeletonAnimation()
        cancelSkeletonTimeout()
        // 不移除 WebView，保留在容器中以便缓存期间滑回时直接显示
        // 不清空 currentMessageId 等引用，bind 时用于判断是否同一消息
    }

    /**
     * 真正销毁 WebView（ViewHolder 被回收时调用）
     */
    /**
     * ViewHolder 被回收时调用（轻量级回收）
     * 只从容器移除 WebView，不销毁它，保留在 Renderer 活跃列表中以便复用
     * 这样滑出再滑回时不需要重新创建 WebView 和加载 HTML
     */
    fun destroy() {
        isBound = false
        isCreatingWebView = false
        // 关键：不要清除 isWaitingFullscreenRestore！
        // WebView 可能还在全屏中，等待 onWebViewRestored 还原
        // 如果清除，bind() 会从全屏容器偷走 WebView
        stopSkeletonAnimation()
        cancelSkeletonTimeout()
        // 只从容器移除，不销毁 WebView
        binding.webViewContainer.removeAllViews()
        webView = null
        currentWebViewId = null
        currentServerId = null
        currentUiUri = null
        currentMessageId = null
        currentMessage = null
        currentRenderer = null
    }

    /**
     * WebView 从悬浮窗还原回调
     * 由 SplitViewEngine 调用
     */
    fun onWebViewRestored(restoredWebView: WebView) {
        isWaitingFullscreenRestore = false  // 清除全屏等待标志，WebView 正在还原
        webView = restoredWebView
        // 分屏还原时自动展开卡片（分屏进入时卡片被自动折叠了）
        val restoreCollapseKey = "collapsed_${currentMessageId}"
        if (collapsedStates.getOrDefault(restoreCollapseKey, false)) {
            collapsedStates[restoreCollapseKey] = false
            binding.contentContainer.visibility = View.VISIBLE
            updateCollapseButtonVisual(binding.btnCollapse, false)
        }
        // 暂停 Renderer 的高度调整，防止稳定检测期间 layoutParams 变化导致 Y 坐标抖动
        // 稳定检测完成后会 resumeHeightAdjust 恢复
        currentRenderer?.pauseHeightAdjust(restoredWebView)
        // 立即隐藏分屏化蒙版（骨架屏会接管过度）
        binding.splitOverlay.animate().cancel()
        binding.splitOverlay.visibility = View.GONE
        // 显示骨架屏过渡动画（盖住 WebView）
        binding.skeletonContainer.visibility = View.VISIBLE
        binding.skeletonContainer.alpha = 1f
        binding.skeletonContainer.bringToFront()
        startSkeletonAnimation()
        // 关键：用 VISIBLE + alpha=0 而非 GONE
        // GONE 不参与布局，center_vertical gravity 不会计算真实位置
        // VISIBLE + alpha=0 让容器参与布局但视觉上不可见，gravity 和高度计算都是真实的
        binding.webViewContainer.visibility = View.VISIBLE
        binding.webViewContainer.alpha = 0f
        // 将 WebView 添加回容器
        binding.webViewContainer.removeAllViews()
        binding.webViewContainer.addView(restoredWebView, FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.MATCH_PARENT,
            FrameLayout.LayoutParams.MATCH_PARENT
        ))
        // 关键：在 WebView 已添加到容器后重置缩放
        // detachFullscreenWebView 中的 setInitialScale(100) 在 WebView 脱离容器时调用可能不生效
        // 这里再次确保缩放重置，并强制触发布局重算
        restoredWebView.setInitialScale(100)
        restoredWebView.scaleX = 1f
        restoredWebView.scaleY = 1f
        restoredWebView.requestLayout()
        // 精确清除全屏注入的内联样式（不使用 style.cssText = '' 核弹级清除）
        // 全屏进入时 applyFullscreenLayoutWithAnimation 注入的属性：
        //   html: height, width, overflow, backgroundColor
        //   body: position, inset, width, height, margin, padding, overflow, backgroundColor
        // 逐个清除，保留原始页面可能设置的其他内联样式，避免页面白屏
        restoredWebView.evaluateJavascript("""
            (function() {
                // html 元素：只清除全屏注入的属性
                var html = document.documentElement;
                html.style.height = '';
                html.style.width = '';
                html.style.overflow = '';
                html.style.backgroundColor = '';
                // body 元素：只清除全屏注入的属性
                var body = document.body;
                body.style.position = '';
                body.style.inset = '';
                body.style.width = '';
                body.style.height = '';
                body.style.margin = '';
                body.style.padding = '';
                body.style.overflow = '';
                body.style.backgroundColor = '';
                // 重置滚动位置
                window.scrollTo(0, 0);
                var viewport = document.querySelector('meta[name=viewport]');
                if (viewport) {
                    viewport.setAttribute('content', 'width=device-width, initial-scale=1.0, maximum-scale=1.0, user-scalable=no');
                }
                // 强制重排，让 WebView 按嵌入容器尺寸重新计算布局
                void document.body.offsetHeight;
            })();
        """.trimIndent(), null)
        // 等布局真正稳定后再淡出骨架屏
        // 稳定条件：WebView 高度 + 容器 Y 坐标（center_vertical gravity 下高度变化会导致 Y 变化）
        // 连续 3 次检测（间隔 50ms）都相同才认为稳定
        // 超时兜底：2 秒后强制淡入，防止布局持续抖动导致永远白屏
        var stableCheckDone = false
        val stableChecker = object : Runnable {
            var lastWebViewHeight = -1
            var lastContainerY = Int.MIN_VALUE
            var stableCount = 0
            override fun run() {
                if (stableCheckDone) return
                val h = restoredWebView.height
                val y = binding.webViewContainer.y.toInt()
                if (h == lastWebViewHeight && y == lastContainerY && h > 0) {
                    stableCount++
                    if (stableCount >= 3) {
                        stableCheckDone = true
                        // 稳定检测完成，恢复高度调整（同时重置高度状态）
                        currentRenderer?.resumeHeightAdjust(restoredWebView)
                        crossfadeToWebView(fadeInAfterSkeleton = true)
                        return
                    }
                } else {
                    lastWebViewHeight = h
                    lastContainerY = y
                    stableCount = 0
                }
                restoredWebView.postDelayed(this, 50)
            }
        }
        // 延迟 150ms 后开始检测，让 JS 重置 + 首次布局重排有时间执行
        restoredWebView.postDelayed(stableChecker, 150)
        // 超时兜底：2 秒后如果稳定检测仍未通过，强制淡入
        // 防止布局持续抖动导致 WebView 永远 alpha=0（白屏）
        restoredWebView.postDelayed({
            if (!stableCheckDone) {
                stableCheckDone = true
                android.util.Log.w("MCPAppMessageViewHolder", "Stability check timeout, forcing crossfade")
                currentRenderer?.resumeHeightAdjust(restoredWebView)
                crossfadeToWebView(fadeInAfterSkeleton = true)
            }
        }, 2000)
        android.util.Log.d("MCPAppMessageViewHolder", "WebView restored from floating window, waiting for layout stability")
    }

    /**
     * 销毁当前 WebView（从容器移除 + 从 Renderer 全局池按引用移除）
     * 使用引用销毁而非 instanceId，避免误删同 instanceId 的其他 WebView
     */
    private fun destroyWebView() {
        webView?.let { wv ->
            currentRenderer?.destroyWebViewByReference(wv)
        }
        binding.webViewContainer.removeAllViews()
    }
}
