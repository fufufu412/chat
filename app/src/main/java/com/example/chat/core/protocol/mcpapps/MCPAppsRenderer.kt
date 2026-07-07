package com.example.chat.core.protocol.mcpapps

import android.app.Activity
import android.content.ComponentCallbacks2
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.webkit.RenderProcessGoneDetail
import android.webkit.ValueCallback
import android.webkit.WebChromeClient
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.FrameLayout
import com.example.chat.core.protocol.MCPManager
import com.example.chat.core.protocol.UIResource
import com.example.chat.core.protocol.InvokeResult
import com.example.chat.infra.utils.SecureLog
import com.google.gson.Gson
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.flow.*
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import androidx.core.net.toUri
import com.example.chat.core.protocol.mcpapps.callback.OnShowFileChooserCallback
import com.example.chat.core.protocol.mcpapps.height.HeightAdjuster
import com.example.chat.core.protocol.mcpapps.metrics.RenderMetricsCollector
import com.example.chat.core.protocol.mcpapps.scroll.ScrollStateManager
/**
 * MCP Apps 渲染管理器
 *
 * 负责：
 * 1. 管理 WebView 生命周期（含内存优化）
 * 2. 加载 UI 资源内容
 * 3. 处理 JavaScript Bridge 通信
 * 4. 提供内嵌和全屏两种渲染模式
 *
 * 内存优化策略：
 * - 限制最多 MAX_ACTIVE_WEBVIEWS 个活跃 WebView
 * - 超过限制时销毁最旧的
 * - 支持内存压力时主动释放
 */
class MCPAppsRenderer(
    private val context: Context,
    private val mcpManager: MCPManager,
    private val scope: CoroutineScope,
    private val onShowFileChooserCallback: OnShowFileChooserCallback? = null
) {
    companion object {
        private const val TAG = "MCPAppsRenderer"
        private const val MAX_ACTIVE_WEBVIEWS = 10  // 增大限制，配合 RecyclerView 缓存，避免 WebView 被过早销毁
        private const val VISUAL_READY_TIMEOUT_MS = 8_000L  // 8秒超时兜底

        // P3-1: 预编译 JS 字符串常量，避免每次 evaluateJavascript 重复分配模板字符串
        // sendToWebView 的 JS 包装器（保留 %s 占位符供 json 注入）
        private const val JS_SEND_TO_WEBVIEW = "" +
            "(function(){try{var msg=JSON.parse(%s);var event=new CustomEvent('mcp-apps-host-message',{detail:msg});window.dispatchEvent(event)}catch(e){console.error('[Host] sendToWebView error:',e)}})();"

        // 从全屏→嵌入布局恢复 JS（moveWebViewBackInternal 使用，含 %s scroll 占位符）
        private const val JS_RESTORE_EMBED_LAYOUT = "" +
            "(function(){" +
            "document.documentElement.style.overflow='auto';document.body.style.overflow='auto';" +
            "document.body.style.margin='';document.body.style.padding='';" +
            "document.body.style.width='';document.body.style.height='';" +
            "document.body.style.backgroundColor='';document.documentElement.style.backgroundColor='';" +
            "window.scrollTo(%s,%s);" +
            "})();"

        // 嵌入→全屏布局 JS（applyFullscreenLayoutWithAnimation 使用）
        private const val JS_APPLY_FULLSCREEN_LAYOUT = "" +
            "(function(){var h=document.documentElement;var b=document.body;h.style.height='100%';b.style.height='100%';b.style.margin='0';b.style.padding='0';h.style.overflow='hidden';b.style.overflow='hidden';b.style.position='relative';})();"
    }

    // ============ P1: 渲染性能指标（委托到 RenderMetricsCollector） ============

    private val renderMetricsCollector = RenderMetricsCollector()

    // ============ Phase 1 A-2: Capability 颁发器 ============
    // 每个 MCP App 实例（WebView）对应一个 capability，destroy 时主动 revoke；
    // 默认 TTL 30 分钟作为 WebView 销毁之外的兜底防线。
    private val capabilityIssuer = AppCapabilityIssuer()

    private fun recordMetric(webViewId: String, serverId: String, update: (RenderMetricsCollector.RenderMetrics) -> RenderMetricsCollector.RenderMetrics) {
        renderMetricsCollector.record(webViewId, serverId, update)
    }

    fun getMetrics(webViewId: String): RenderMetricsCollector.RenderMetrics? = renderMetricsCollector.get(webViewId)
    fun getAllMetrics(): List<RenderMetricsCollector.RenderMetrics> = renderMetricsCollector.getAll()

    // ============ P1: 错误页面模板缓存 ============

    @Volatile
    private var cachedErrorPageTemplate: String? = null

    // ============ P0: 内存压力响应（ComponentCallbacks2） ============

    private val memoryCallbacks = object : ComponentCallbacks2 {
        override fun onTrimMemory(level: Int) {
            when (level) {
                ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW -> {
                    Log.w(TAG, "Memory pressure: RUNNING_LOW, tiered release")
                    releaseInactiveWebViews(getActiveWebViewIds())
                    // P1-1: 分级释放池中一半而非全量清空
                    MCPAppsWebViewPool.onTrimMemory(level)
                    MCPAppsConfig.clearWrappedHtmlCache()
                }
                ComponentCallbacks2.TRIM_MEMORY_RUNNING_CRITICAL -> {
                    Log.w(TAG, "Memory pressure: CRITICAL, aggressive cleanup")
                    val visibleIds = getActiveWebViewIds()
                    releaseInactiveWebViews(visibleIds)
                    MCPAppsWebViewPool.onTrimMemory(level)
                    mcpManager.uiCache.clear()
                    MCPAppsConfig.clearWrappedHtmlCache()
                    cachedErrorPageTemplate = null
                }
                ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN -> {
                    Log.d(TAG, "App entering background, clearing pool")
                    MCPAppsWebViewPool.onTrimMemory(level)
                    onPause()
                }
            }
        }

        override fun onConfigurationChanged(newConfig: android.content.res.Configuration) {}
        override fun onLowMemory() {}
    }

    init {
        context.applicationContext.registerComponentCallbacks(memoryCallbacks)
        // P0-2: 删除同步预热 runtime.js（init 是同步块，预热是主线程 IO 阻塞）
        // runtime.js 改为 lazy 加载，首次 wrap 时通过 Dispatchers.IO 异步读

        // 阶段 5 Layer 3: 启动期异步校验 assets 完整性
        // 失败时 Log.w 告警，不阻塞 init；后续可接入独立 IntegrityMetrics 报告
        scope.launch {
            val checker = com.example.chat.core.protocol.local.AssetsIntegrityChecker(context)
            when (val result = checker.verify()) {
                is com.example.chat.core.protocol.local.AssetsIntegrityChecker.Result.Pass -> {
                    SecureLog.d(TAG, "assets integrity: pass (${result.entries} files, ${result.durationMs}ms)")
                }
                is com.example.chat.core.protocol.local.AssetsIntegrityChecker.Result.FirstTimeBaseline -> {
                    SecureLog.i(TAG, "assets integrity: 首次启动建立基线")
                }
                is com.example.chat.core.protocol.local.AssetsIntegrityChecker.Result.Fail -> {
                    SecureLog.w(
                        TAG,
                        "assets integrity: FAIL mismatched=${result.mismatched.size} " +
                            "missing=${result.missing.size} unexpected=${result.unexpected.size}"
                    )
                    result.mismatched.forEach { SecureLog.w(TAG, "  被篡改: $it") }
                }
                is com.example.chat.core.protocol.local.AssetsIntegrityChecker.Result.Error -> {
                    SecureLog.e(TAG, "assets integrity: error ${result.message}")
                }
            }
        }
    }

    /**
     * 动态设置文件选择器回调
     * 用于在 Activity 中设置，因为 ViewModel 创建时无法访问 Activity
     */
    var fileChooserCallback: OnShowFileChooserCallback? = onShowFileChooserCallback

    // R-03: 使用 StateFlow 保证线程安全与可观察性
    private val _activeWebViews = MutableStateFlow<List<WebViewInfo>>(emptyList())
    val activeWebViews: StateFlow<List<WebViewInfo>> = _activeWebViews.asStateFlow()

    /**
     * 实例 ID 计数器（按 serverId 分别计数）
     * 用于自动分配自增的实例 ID，格式：{serverId}-{N}
     * 使用 ConcurrentHashMap 保证线程安全
     */
    private val instanceCounters = java.util.concurrent.ConcurrentHashMap<String, java.util.concurrent.atomic.AtomicInteger>()

    /**
     * 分配自增实例 ID
     * 同一 server 的实例 ID 格式：{serverId}-1, {serverId}-2, ...
     * 使用 AtomicInteger 保证原子性自增
     */
    private fun allocateInstanceId(serverId: String): String {
        val counter = instanceCounters.computeIfAbsent(serverId) { java.util.concurrent.atomic.AtomicInteger(0) }
        val count = counter.incrementAndGet()
        return "$serverId-$count"
    }

    /**
     * 全屏状态封装
     * 区分两种全屏来源，统一生命周期管理
     */
    private sealed class FullscreenState {
        /** 路径A：独立创建的全屏 WebView，生命周期独立 */
        data class Standalone(val info: WebViewInfo) : FullscreenState()

        /** 路径B：从 activeWebViews 移过来的，不能被独立销毁 */
        data class MovedFromActive(
            val info: WebViewInfo,
            val originalContainer: FrameLayout,
            val embeddedWidth: Int = 0,    // 嵌入状态的宽度
            val embeddedHeight: Int = 0,   // 嵌入状态的高度
            val embeddedScrollX: Int = 0,  // 嵌入状态的滚动位置
            val embeddedScrollY: Int = 0
        ) : FullscreenState()
    }

    @Volatile
    private var fullscreenState: FullscreenState? = null

    // 兼容旧代码的访问接口
    private val fullscreenWebView: WebView?
        get() = when (val s = fullscreenState) {
            is FullscreenState.Standalone -> s.info.webView
            is FullscreenState.MovedFromActive -> s.info.webView
            null -> null
        }

    private val fullscreenBridge: MCPAppsBridge?
        get() = when (val s = fullscreenState) {
            is FullscreenState.Standalone -> s.info.bridge
            is FullscreenState.MovedFromActive -> s.info.bridge
            null -> null
        }

    /**
     * WebView 高度调整器（中位数稳定检测 + 防抖 + 振荡检测）
     * 独立组件，与 WebView 生命周期解耦
     */
    private val heightAdjuster = HeightAdjuster { webView ->
        when (val s = fullscreenState) {
            is FullscreenState.Standalone -> s.info.webView === webView
            is FullscreenState.MovedFromActive -> s.info.webView === webView
            null -> false
        }
    }

    /**
     * 滚动状态持久化管理器
     * 独立组件，封装滚动状态的保存/恢复/清除逻辑
     * 使用 lazy 避免与 rendererGson 的初始化顺序问题
     */
    private val scrollStateManager: ScrollStateManager by lazy {
        ScrollStateManager(
            findWebView = { instanceId -> findWebViewByInstance(instanceId)?.webView },
            gson = rendererGson
        )
    }

    /**
     * WebView 信息封装（支持多实例）
     */
    data class WebViewInfo(
        val id: String,
        val webView: WebView,
        val bridge: MCPAppsBridge,
        val serverId: String,
        val uiUri: String,
        val instanceId: String,  // 实例 ID，用于区分同一 App 的多个实例
        var onPageFinished: (() -> Unit)? = null,  // 页面加载完成回调，可更新（复用 WebView 时需要替换）
        var isPageLoaded: Boolean = false,  // 页面是否已加载完成（onPageFinished 已触发）
        /**
         * instance 关联的上下文（如 ClaudeCodeTool 的 sessionId / taskId）。
         * WebView onPageFinished 后会通过 bridge.notifyInstanceContext 推送给前端。
         * 留空表示没有上下文。
         */
        val instanceContext: Map<String, Any?> = emptyMap(),
    )

    /**
     * 渲染状态
     */
    sealed class RenderState {
        data object Idle : RenderState()
        data class Loading(val uri: String) : RenderState()
        data class Loaded(val uri: String) : RenderState()
        data class Error(val message: String) : RenderState()
    }

    /**
     * 渲染状态（已废弃：全局单例状态在多 WebView 场景下会互相覆盖）
     * 保留属性以保持 API 兼容性，但不再更新
     * 每个 WebView 的加载状态由 ViewHolder 的骨架屏独立管理
     */
    private val _renderState = kotlinx.coroutines.flow.MutableStateFlow<RenderState>(RenderState.Idle)
    val renderState: kotlinx.coroutines.flow.StateFlow<RenderState> = _renderState.asStateFlow()

    /**
     * 创建内嵌 WebView
     * 用于在消息气泡中显示小型 UI
     *
     * 内存优化：超过 MAX_ACTIVE_WEBVIEWS 时销毁最旧的
     *
     * @param onPageFinished 页面加载完成回调
     * @param instanceId 实例 ID（用于区分同一 App 的多个实例，默认使用 WebView ID）
     */
    fun createEmbeddedWebView(
        container: FrameLayout,
        serverId: String,
        uiUri: String,
        width: Int = FrameLayout.LayoutParams.MATCH_PARENT,
        height: Int = FrameLayout.LayoutParams.WRAP_CONTENT,
        onPageFinished: (() -> Unit)? = null,
        instanceId: String? = null,
        /**
         * instance 关联的上下文（如 ClaudeCodeTool 的 sessionId）。
         * onPageFinished 后会通过 bridge.notifyInstanceContext 推送给 HTML。
         */
        instanceContext: Map<String, Any?> = emptyMap(),
    ): WebViewInfo {
        val effectiveInstanceId = instanceId ?: allocateInstanceId(serverId)

        // 不再销毁同 instanceId 的旧 WebView。
        // 每个 ViewHolder 自己拥有 WebView，不跨 ViewHolder 共享。
        // 只有 destroyWebViewByInstance() 被显式调用时才销毁（如关闭按钮）。

        // 内存优化：超过限制时只销毁没有父容器的 WebView（已被 ViewHolder destroy 的残留）
        // 不销毁有父容器的 WebView，因为它们正在被其他 ViewHolder 显示
        val orphanedToDestroy = mutableListOf<WebViewInfo>()
        _activeWebViews.update { current ->
            val mutable = current.toMutableList()
            // 先清理无父容器的 WebView
            val orphaned = mutable.filter { it.webView.parent == null }
            orphanedToDestroy.addAll(orphaned)
            mutable.removeAll(orphaned)
            // 如果仍超限，销毁最旧的无父容器 WebView（安全降级）
            // 注意：有父容器的 WebView 不会被强制销毁
            mutable
        }
        orphanedToDestroy.forEach { destroyWebView(it) }

        val webViewId = UUID.randomUUID().toString()
        val createStartTime = System.currentTimeMillis()

        // 从预热池获取 WebView（跳过 V8 初始化延迟）
        val webView = MCPAppsWebViewPool.acquire(context).apply {
            // 设置高度为 MATCH_PARENT，让 WebView 填满容器（300dp）
            // 这样 HTML 背景色能覆盖整个区域，避免内容不足时出现上下白边框
            layoutParams = FrameLayout.LayoutParams(width, FrameLayout.LayoutParams.MATCH_PARENT)
            // 设置 WebView 背景色为白色，填充空白区域
            setBackgroundColor(android.graphics.Color.WHITE)
            Log.d(TAG, "WebView acquired from pool with MATCH_PARENT height to fill container")
        }

        // R-08: 传递 webViewId 给 setupWebView
        // Phase 1 A-2: 传递 uiUri + effectiveInstanceId 用于 capability 颁发
        val bridge = setupWebView(webView, webViewId, serverId, uiUri, effectiveInstanceId, onPageFinished)
        container.addView(webView)

        // 关键：在 attach 到 Window 后再确认硬件层设置生效
        // WebView 的硬件层需要在 View 树中才能真正激活
        webView.post {
            webView.setLayerType(android.view.View.LAYER_TYPE_HARDWARE, null)
            Log.d(TAG, "Hardware layer activated after attach to window")
        }

        loadUIResource(webView, serverId, uiUri, effectiveInstanceId)

        val info = WebViewInfo(
            id = webViewId,
            webView = webView,
            bridge = bridge,
            serverId = serverId,
            uiUri = uiUri,
            instanceId = effectiveInstanceId,
            onPageFinished = onPageFinished,
            instanceContext = instanceContext,
        )
        _activeWebViews.update { it + info }

        // P1: 记录渲染性能指标
        recordMetric(webViewId, serverId) {
            it.copy(createStart = createStartTime, poolAcquireDone = System.currentTimeMillis())
        }

        Log.d(TAG, "Created WebView $webViewId, instanceId=$effectiveInstanceId, total active: ${_activeWebViews.value.size}")
        return info
    }

    /**
     * 创建全屏 WebView
     * 用于显示完整的交互式 UI
     * 复用缓存的 HTML 内容，避免重新加载
     *
     * 修复：将 WebView 加入 activeWebViews，确保工具通知、pause/resume 都能覆盖到
     *
     * @param serverId MCP 服务器 ID
     * @param uiUri UI 资源 URI
     * @param instanceId 实例 ID（可选，用于区分同一 App 的多个实例）
     * @param onPageFinished 页面加载完成回调（用于隐藏骨架屏）
     */
    fun createFullscreenWebView(
        serverId: String,
        uiUri: String,
        instanceId: String? = null,
        onPageFinished: (() -> Unit)? = null
    ): WebViewInfo {
        // 修复：根据当前全屏状态类型决定清理方式
        when (val current = fullscreenState) {
            is FullscreenState.Standalone -> {
                // 独立创建的，从 activeWebViews 移除并销毁
                _activeWebViews.update { it - current.info }
                destroyWebView(current.info)
                Log.d(TAG, "Destroyed standalone fullscreen WebView")
            }
            is FullscreenState.MovedFromActive -> {
                // 移动过来的，归还给原容器，不销毁
                Log.w(TAG, "createFullscreenWebView: moving active WebView back before creating standalone")
                moveWebViewBackInternal(current.info, current.originalContainer, current.embeddedWidth, current.embeddedHeight, current.embeddedScrollX, current.embeddedScrollY)
            }
            null -> { /* no-op */ }
        }
        fullscreenState = null

        // R-08: 为全屏 WebView 创建唯一 ID
        val fullscreenWebViewId = UUID.randomUUID().toString()
        val effectiveInstanceId = instanceId ?: allocateInstanceId(serverId)

        // 从预热池获取 WebView（跳过 V8 初始化延迟）
        val webView = MCPAppsWebViewPool.acquire(context).apply {
            layoutParams = FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT
            )
        }

        // 全屏模式启用缩放支持
        // Phase 1 A-2: 传递 uiUri + effectiveInstanceId 用于 capability 颁发
        val bridge = setupWebView(webView, fullscreenWebViewId, serverId, uiUri, effectiveInstanceId, enableZoom = true, onPageFinished = onPageFinished)

        // 修复：创建 WebViewInfo 并加入 activeWebViews
        val info = WebViewInfo(
            id = fullscreenWebViewId,
            webView = webView,
            bridge = bridge,
            serverId = serverId,
            uiUri = uiUri,
            instanceId = effectiveInstanceId,
            onPageFinished = onPageFinished
        )
        _activeWebViews.update { it + info }

        // 标记为独立全屏状态
        fullscreenState = FullscreenState.Standalone(info)

        // 从缓存获取资源并渲染（fetchUIResource 会自动使用缓存）
        scope.launch {
            try {
                val resource = mcpManager.fetchUIResource(serverId, uiUri, instanceId)
                renderResourceToWebView(webView, resource, enableZoom = true, instanceId = effectiveInstanceId, serverId = serverId, uiUri = uiUri)
            } catch (e: Exception) {
                Log.e(TAG, "Failed to load UI resource for fullscreen", e)
                withContext(Dispatchers.Main) {
                    // A-02: 使用通用错误描述，不暴露详细信息
                    loadErrorPage(webView, "加载失败")
                }
            }
        }

        Log.d(TAG, "Created fullscreen WebView $fullscreenWebViewId, total active: ${_activeWebViews.value.size}")
        return info
    }

    /**
     * 配置 WebView
     * @param webViewId WebView 唯一标识符（用于高度调整防抖）
     * @param serverId MCP 服务器 ID
     * @param uiUri MCP App 资源 URI（Phase 1 A-2 用于 capability 颁发）
     * @param instanceId MCP App 实例 ID（Phase 1 A-2 用于 capability 颁发）
     * @param onPageFinished 页面加载完成回调
     * @param enableZoom 是否启用缩放（全屏模式需要）
     * @return 创建的 MCPAppsBridge 实例
     */
    private fun setupWebView(
        webView: WebView,
        webViewId: String,
        serverId: String,
        uiUri: String,
        instanceId: String,
        onPageFinished: (() -> Unit)? = null,
        enableZoom: Boolean = false,
    ): MCPAppsBridge {
        // 应用安全配置
        MCPAppsConfig.configureWebView(webView, enableZoom)

        // Phase 1 A-2: 为本 MCP App 实例颁发 capability
        // 默认 allowedMethods 覆盖 MCPAppsProtocol 所有常量，allowedTools 暂为 null（向后兼容）
        val capability = capabilityIssuer.issue(
            serverId = serverId,
            uiUri = uiUri,
            instanceId = instanceId,
        )

        // 创建 JavaScript Bridge
        val bridge = MCPAppsBridge(
            mcpManager = mcpManager,
            serverId = serverId,
            scope = scope,
            appCapability = capability,
            capabilityIssuer = capabilityIssuer,
            onResponse = { json ->
                sendToWebView(webView, json)
            },
            onOpenLink = { url ->
                openExternalLink(url)
            },
            onUIMessage = { type, data ->
                handleUIMessage(type, data)
            },
            onSizeChanged = { contentWidth, contentHeight ->
                // 根据内容尺寸调整 WebView 高度
                // R-08: 使用 webViewId 而非 hashCode 作为标识符
                heightAdjuster.adjust(webView, webViewId, contentHeight)
            },
            onInitialized = {
                // WebView SDK 初始化完成，检查是否可以补发 tool result
                markSdkInitialized(webViewId, serverId)
            },
            onJsRafReady = { jsSource ->
                // Layer2: JS Runtime 首帧绘制完成
                markJsRafReady(webViewId, serverId, jsSource)
            }
        )
        // 阶段 7.1: 绑定 metrics + 记录 capability 颁发
        bridge.bindMetrics(renderMetricsCollector, webViewId, serverId)
        renderMetricsCollector.recordCapabilityIssued(webViewId, serverId)

        // 注入 JavaScript Interface
        webView.addJavascriptInterface(bridge, "MCPAppsHost")

        // 启动超时计时器（Layer1/Layer2 未按时就绪时强制触发）
        startVisualReadyTimeout(webViewId, serverId)

        // 设置 WebViewClient
        webView.webViewClient = object : WebViewClient() {

            /**
             * Layer1：WebView 原生首帧绘制完成
             * 比 onPageFinished 更精确，代表第一批像素已绘制到屏幕
             * Android 6.0+ (API 23) 支持
             */
            override fun onPageCommitVisible(view: WebView?, url: String?) {
                super.onPageCommitVisible(view, url)
                Log.d(TAG, "onPageCommitVisible: webViewId=$webViewId, url=$url")
                // 标记 Layer1 就绪（原生首帧已绘制）
                markPageCommitVisible(webViewId, serverId)
            }

            override fun onPageFinished(view: WebView?, url: String?) {
                super.onPageFinished(view, url)
                Log.d(TAG, "Page finished loading: $url")

                // 标记页面加载完成（用于复用判断）
                val currentInfo = _activeWebViews.value.find { it.id == webViewId }
                if (currentInfo != null) {
                    currentInfo.isPageLoaded = true
                }

                // 推送 instance 上下文（ClaudeCodeTool sessionId 等）到 HTML
                // 必须在 HTML 端 ui/initialize 之前到达，否则会丢；JS 端在 init 后会监听
                val ctx = currentInfo?.instanceContext
                if (!ctx.isNullOrEmpty()) {
                    bridge.notifyInstanceContext(
                        sessionId = ctx["sessionId"] as? String,
                        taskId = ctx["taskId"] as? String,
                        extra = ctx,
                    )
                }

                // 等待首帧绘制完成后再标记 UI 可视化并触发动画
                // postVisualStateCallback 在内容真正上屏后回调
                webView.postVisualStateCallback(0L, object : WebView.VisualStateCallback() {
                    override fun onComplete(requestId: Long) {
                        Log.d(TAG, "Visual state ready: webViewId=$webViewId, requestId=$requestId")
                        // postVisualStateCallback 作为 Layer1 的补充信号
                        // 如果 onPageCommitVisible 已经触发，这里不会重复标记
                        markPageVisible(webViewId, serverId)
                        // 首帧绘制完成后，触发 ViewHolder 的动画回调
                        // 这样 markSkeletonFadedOut 在 markPageVisible 之后调用，三重条件检查正确
                        currentInfo?.onPageFinished?.invoke()
                    }
                })
                // 高度调整由 size-changed 通知处理
            }

            @Deprecated("Deprecated in Java")
            override fun onReceivedError(view: WebView?, errorCode: Int, description: String?, failingUrl: String?) {
                super.onReceivedError(view, errorCode, description, failingUrl)
                Log.e(TAG, "WebView error: $description")
            }

            /**
             * P0: WebView 渲染进程崩溃隔离
             * 单个 WebView 崩溃不会拖垮整个 App，销毁崩溃的 WebView 并通知上层重建
             */
            override fun onRenderProcessGone(view: WebView?, detail: RenderProcessGoneDetail?): Boolean {
                val didCrash = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    detail?.didCrash() == true
                } else {
                    true
                }

                if (didCrash) {
                    Log.e(TAG, "WebView renderer process CRASHED: webViewId=$webViewId")
                    view?.let { wv ->
                        _activeWebViews.value.find { it.webView === wv }?.let { info ->
                            _activeWebViews.update { it - info }
                            destroyWebView(info)
                        }
                        (wv.parent as? FrameLayout)?.removeView(wv)
                        wv.destroy()
                    }
                    return true
                }
                return false
            }

            /**
             * 拦截链接点击
             * - 外部链接（http/https）：通过系统浏览器打开
             * - 内部链接（mcp-apps.local）：在 WebView 内导航
             */
            override fun shouldOverrideUrlLoading(view: WebView?, request: android.webkit.WebResourceRequest?): Boolean {
                val url = request?.url?.toString() ?: return false
                Log.d(TAG, "shouldOverrideUrlLoading: $url")

                return when {
                    // 外部 http/https 链接：通过系统浏览器打开
                    url.startsWith("http://") || url.startsWith("https://") -> {
                        // 排除内部基础 URL
                        if (url.startsWith("https://mcp-apps.local/")) {
                            // 内部链接，允许 WebView 加载
                            Log.d(TAG, "Internal link, loading in WebView: $url")
                            return false
                        }
                        // 外部链接，打开系统浏览器
                        Log.d(TAG, "External link, opening in browser: $url")
                        openExternalLink(url)
                        true  // 拦截，不让 WebView 处理
                    }
                    // mailto: 链接：打开邮件应用
                    url.startsWith("mailto:") -> {
                        try {
                            val intent = Intent(Intent.ACTION_SENDTO, Uri.parse(url)).apply {
                                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                            }
                            context.startActivity(intent)
                        } catch (e: Exception) {
                            Log.e(TAG, "Failed to open mailto link: $url", e)
                        }
                        true
                    }
                    // tel: 链接：打开电话应用
                    url.startsWith("tel:") -> {
                        try {
                            val intent = Intent(Intent.ACTION_DIAL, Uri.parse(url)).apply {
                                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                            }
                            context.startActivity(intent)
                        } catch (e: Exception) {
                            Log.e(TAG, "Failed to open tel link: $url", e)
                        }
                        true
                    }
                    // 其他链接：在 WebView 内加载
                    else -> {
                        Log.d(TAG, "Unknown scheme, loading in WebView: $url")
                        false
                    }
                }
            }
        }

        // 设置 WebChromeClient（用于处理 console.log 等）
        webView.webChromeClient = object : WebChromeClient() {
            override fun onConsoleMessage(message: android.webkit.ConsoleMessage?): Boolean {
                SecureLog.d("MCPApps-Console", message?.message() ?: "")
                return true
            }

            /**
             * 处理文件选择请求（<input type="file">）
             * 将请求转发给回调接口，由调用方处理实际的文件选择
             */
            override fun onShowFileChooser(
                webView: WebView?,
                filePathCallback: ValueCallback<Array<Uri>>?,
                fileChooserParams: FileChooserParams?
            ): Boolean {
                Log.d(TAG, "onShowFileChooser: acceptTypes=${fileChooserParams?.acceptTypes?.toList()}, mode=${fileChooserParams?.mode}")

                val callback = fileChooserCallback
                if (callback == null) {
                    Log.w(TAG, "onShowFileChooser: no callback set, returning false")
                    // 不调用 onReceiveValue，让 WebView 自己处理
                    // 调用 onReceiveValue(null) 后返回 false 会导致 "Duplicate showFileChooser result" 错误
                    return false
                }

                val acceptTypes = fileChooserParams?.acceptTypes ?: emptyArray()
                val captureMode = when (fileChooserParams?.mode) {
                    FileChooserParams.MODE_OPEN -> "open"
                    FileChooserParams.MODE_OPEN_MULTIPLE -> "open_multiple"
                    FileChooserParams.MODE_SAVE -> "save"
                    else -> null
                }

                return callback.onShowFileChooser(filePathCallback, acceptTypes, captureMode)
            }
        }

        return bridge
    }

    /**
     * 加载 UI 资源
     */
    private fun loadUIResource(webView: WebView, serverId: String, uiUri: String, instanceId: String) {
        val cacheKey = mcpManager.uiCache.generateKey(serverId, uiUri, instanceId)
        // R-07: 使用 contains() 正确判断缓存是否存在，而非依赖 isExpired()
        val isCached = mcpManager.uiCache.contains(cacheKey)
        Log.d(TAG, "loadUIResource: serverId=$serverId, uiUri=$uiUri, instanceId=$instanceId, cacheKey=$cacheKey, isCached=$isCached")

        scope.launch {
            try {
                val resource = mcpManager.fetchUIResource(serverId, uiUri, instanceId)
                Log.d(TAG, "loadUIResource: resource fetched, text length=${resource?.text?.length ?: 0}")
                renderResourceToWebView(webView, resource, instanceId = instanceId, serverId = serverId, uiUri = uiUri)
            } catch (e: Exception) {
                Log.e(TAG, "Failed to load UI resource", e)
                withContext(Dispatchers.Main) {
                    // A-02: 使用通用错误描述
                    loadErrorPage(webView, "加载失败")
                }
            }
        }
    }

    /**
     * 渲染 UI 资源到 WebView（用于缓存命中场景）
     *
     * @param webView 目标 WebView
     * @param resource UI 资源（可能为 null 表示加载失败）
     * @param enableZoom 是否启用缩放（全屏模式需要）
     */
    private suspend fun renderResourceToWebView(webView: WebView, resource: UIResource?, enableZoom: Boolean = false, instanceId: String? = null, serverId: String? = null, uiUri: String? = null) {
        if (resource == null) {
            withContext(Dispatchers.Main) {
                loadErrorPage(webView, "无法加载 UI 资源")
            }
            return
        }

        // 检查 MIME 类型
        if (!resource.mimeType.contains("text/html", ignoreCase = true)) {
            withContext(Dispatchers.Main) {
                loadErrorPage(webView, "不支持的资源类型")
            }
            return
        }

        // 获取 HTML 内容
        val htmlContent = when {
            resource.text != null -> resource.text
            resource.blob != null -> {
                // Base64 解码
                try {
                    android.util.Base64.decode(resource.blob, android.util.Base64.DEFAULT)
                        .toString(Charsets.UTF_8)
                } catch (e: Exception) {
                    Log.e(TAG, "Failed to decode base64 content", e)
                    null
                }
            }
            else -> null
        }

        if (htmlContent.isNullOrBlank()) {
            withContext(Dispatchers.Main) {
                _renderState.value = RenderState.Error("Empty content")
                loadErrorPage(webView, "UI 资源内容为空")
            }
            return
        }

        // 包装 HTML 内容（注入 runtime 脚本，使用唯一 origin 隔离 localStorage）
        // P0-2: wrap 本身已 suspend，内部 IO 走 Dispatchers.IO、CPU 走 Default（wrap 内部决定）
        // 不再外层 withContext 包装线程（避免 Default 跑 IO 浪费 CPU 线程）
        val htmlCacheKey = if (serverId != null && uiUri != null) "${serverId}:${uiUri}:${if (enableZoom) "zoom" else "embed"}:v6" else null
        val wrappedHtml = MCPAppsConfig.wrapHTMLContent(
            htmlContent, context,
            enableZoom = enableZoom,
            instanceId = instanceId,
            cacheKey = htmlCacheKey,
        )
        val baseUrl = if (instanceId != null) MCPAppsConfig.originForInstance(instanceId) else "https://mcp-apps.local/"

        withContext(Dispatchers.Main) {
            // 延迟一帧执行 loadDataWithBaseURL，让 RecyclerView 布局先完成
            // 骨架框已在 bind() 时显示，延迟一帧不会造成视觉问题
            webView.post {
                webView.loadDataWithBaseURL(
                    baseUrl,  // 根据 instanceId 生成的唯一 origin
                    wrappedHtml,
                    "text/html",
                    "UTF-8",
                    null
                )
            }
        }
    }

    /**
     * 渲染 UI 资源（带回调，用于 ViewHolder 场景）
     *
     * @param webView 目标 WebView
     * @param serverId MCP 服务器 ID
     * @param uiUri UI 资源 URI
     * @param onSuccess 成功回调
     * @param onError 失败回调
     */
    fun renderUIResource(
        webView: WebView,
        serverId: String,
        uiUri: String,
        onSuccess: () -> Unit = {},
        onError: (String) -> Unit = {}
    ) {
        // 页面即将重新加载，重置该 WebView 的就绪状态
        _activeWebViews.value.find { it.webView === webView }?.let {
            webViewReadyStates.remove(it.id)
            cancelVisualReadyTimeout(it.id)
        }

        // 从 activeWebViews 中获取该 WebView 的 instanceId（用于 origin 隔离）
        val instanceId = _activeWebViews.value.find { it.webView === webView }?.instanceId

        scope.launch {
            try {
                val resource = mcpManager.fetchUIResource(serverId, uiUri)
                if (resource == null) {
                    withContext(Dispatchers.Main) {
                        _renderState.value = RenderState.Error("Failed to fetch UI resource")
                        loadErrorPage(webView, "无法加载 UI 资源")
                        onError("无法加载 UI 资源")
                    }
                    return@launch
                }

                renderResourceToWebView(webView, resource, instanceId = instanceId, serverId = serverId, uiUri = uiUri)
                withContext(Dispatchers.Main) { onSuccess() }
            } catch (e: Exception) {
                Log.e(TAG, "Failed to render UI resource", e)
                withContext(Dispatchers.Main) {
                    // A-02: 使用通用错误描述
                    _renderState.value = RenderState.Error("Failed to render UI resource")
                    loadErrorPage(webView, "加载失败")
                    onError("加载失败")
                }
            }
        }
    }

    /**
     * 强制刷新并渲染 UI 资源（跳过缓存）
     *
     * @param webView 目标 WebView
     * @param serverId MCP 服务器 ID
     * @param uiUri UI 资源 URI
     * @param onSuccess 成功回调
     * @param onError 失败回调
     */
    fun refreshAndRenderUIResource(
        webView: WebView,
        serverId: String,
        uiUri: String,
        onSuccess: () -> Unit = {},
        onError: (String) -> Unit = {}
    ) {
        // 页面即将重新加载，重置该 WebView 的就绪状态
        _activeWebViews.value.find { it.webView === webView }?.let {
            webViewReadyStates.remove(it.id)
            cancelVisualReadyTimeout(it.id)
        }

        // 从 activeWebViews 中获取该 WebView 的 instanceId（用于 origin 隔离）
        val instanceId = _activeWebViews.value.find { it.webView === webView }?.instanceId

        scope.launch {
            try {
                val resource = mcpManager.refreshUIResource(serverId, uiUri)
                if (resource == null) {
                    withContext(Dispatchers.Main) {
                        _renderState.value = RenderState.Error("Failed to refresh UI resource")
                        loadErrorPage(webView, "无法刷新 UI 资源")
                        onError("无法刷新 UI 资源")
                    }
                    return@launch
                }

                renderResourceToWebView(webView, resource, instanceId = instanceId, serverId = serverId, uiUri = uiUri)
                withContext(Dispatchers.Main) { onSuccess() }
            } catch (e: Exception) {
                Log.e(TAG, "Failed to refresh UI resource", e)
                withContext(Dispatchers.Main) {
                    // A-02: 使用通用错误描述
                    _renderState.value = RenderState.Error("Failed to refresh UI resource")
                    loadErrorPage(webView, "刷新失败")
                    onError("刷新失败")
                }
            }
        }
    }

    /**
     * 发送消息到 WebView
     * 使用自定义事件 'mcp-apps-host-message' 避免 SDK 的消息循环
     */
    private fun sendToWebView(webView: WebView, json: String) {
        // 使用 Gson 进行安全的 JSON 字符串转义，然后注入常规模板
        // P3-1: 用 String.format 替代模板字符串 + trimIndent，减少每次消息发送的 GC 分配
        val safeJsonStr = rendererGson.toJson(json)
        webView.evaluateJavascript(JS_SEND_TO_WEBVIEW.format(safeJsonStr), null)
    }

    /**
     * 加载错误页面（从 assets 加载模板）
     * P1 优化：缓存错误页模板，避免每次从 assets 读取
     */
    private fun loadErrorPage(webView: WebView, message: String) {
        // HTML 转义，防止 XSS
        val safeMessage = message
            .replace("&", "&amp;")
            .replace("<", "&lt;")
            .replace(">", "&gt;")
            .replace("\"", "&quot;")
            .replace("'", "&#39;")

        try {
            // P1: 使用缓存的错误页模板
            val htmlTemplate = cachedErrorPageTemplate ?: run {
                val template = context.assets.open("mcp-apps/error_page.html").bufferedReader().use { it.readText() }
                cachedErrorPageTemplate = template
                template
            }
            // 替换占位符
            val errorHtml = htmlTemplate.replace("{{MESSAGE}}", safeMessage)
            webView.loadDataWithBaseURL(null, errorHtml, "text/html", "UTF-8", null)
        } catch (e: Exception) {
            Log.e(TAG, "Failed to load error page template", e)
            // 降级处理：使用简单的错误信息（已转义）
            webView.loadDataWithBaseURL(null, "<html><body style='display:flex;justify-content:center;align-items:center;height:100vh;background:#667eea;'><div style='color:white;text-align:center;'><h2>加载失败</h2><p>$safeMessage</p></div></body></html>", "text/html", "UTF-8", null)
        }
    }

    /**
     * 打开外部链接
     */
    private fun openExternalLink(url: String) {
        try {
            val intent = Intent(Intent.ACTION_VIEW, url.toUri()).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            context.startActivity(intent)
        } catch (e: Exception) {
            Log.e(TAG, "Failed to open link: $url", e)
        }
    }

    /**
     * 处理 UI 自定义消息
     */
    private fun handleUIMessage(type: String, data: Map<String, Any?>?) {
        Log.d(TAG, "UI Message: type=$type, data=$data")
        // 子类可以覆盖此方法处理自定义消息
    }

    /**
     * 重置指定 WebView 的高度调整状态
     * 委托到 HeightAdjuster
     * @param webView 要重置状态的 WebView 实例
     */
    fun resetHeightState(webView: WebView) {
        val info = _activeWebViews.value.find { it.webView === webView } ?: return
        heightAdjuster.reset(info.id)
    }

    /**
     * 暂停指定 WebView 的高度调整
     * 委托到 HeightAdjuster
     */
    fun pauseHeightAdjust(webView: WebView) {
        heightAdjuster.pause(webView)
    }

    /**
     * 恢复指定 WebView 的高度调整
     * 委托到 HeightAdjuster（同时重置状态让振荡检测器重新学习）
     */
    fun resumeHeightAdjust(webView: WebView) {
        heightAdjuster.resume(webView)
        resetHeightState(webView)
    }

    // ============ 滚动状态持久化（委托到 ScrollStateManager） ============

    /**
     * 保存 WebView 滚动状态
     * @param instanceId 实例 ID
     */
    fun saveScrollState(instanceId: String) {
        scrollStateManager.save(instanceId)
    }

    /**
     * 恢复 WebView 滚动状态
     * @param instanceId 实例 ID
     * @param animate 是否使用动画过渡
     */
    fun restoreScrollState(instanceId: String, animate: Boolean = true) {
        scrollStateManager.restore(instanceId, animate)
    }

    /**
     * 清除滚动状态
     * @param instanceId 实例 ID，为 null 时清除所有
     */
    fun clearScrollState(instanceId: String? = null) {
        scrollStateManager.clear(instanceId)
    }

    /**
     * 全屏切换前保存滚动状态（内部方法）
     */
    private fun saveScrollStateBeforeFullscreen(instanceId: String) {
        scrollStateManager.saveBeforeFullscreen(instanceId)
    }

    /**
     * 全屏切换后恢复滚动状态（内部方法）
     */
    private fun restoreScrollStateAfterFullscreen(instanceId: String) {
        scrollStateManager.restoreAfterFullscreen(instanceId)
    }

    /**
     * 销毁单个 WebView
     * 简化流程：省略 evaluateJavascript teardown（WebView.destroy() 本身会清理 JS 环境），
     * 尝试归还到预热池，池满时才销毁
     */
    private fun destroyWebView(info: WebViewInfo) {
        // P2-1: 记录 destroy 开始时间
        val destroyStart = System.currentTimeMillis()
        recordMetric(info.id, info.serverId) { it.copy(destroyStart = destroyStart) }

        // Phase 1 A-2: 立即 revoke capability（让还在飞行中的 postMessage 调用立即失败）
        capabilityIssuer.revoke(info.bridge.appCapability.token)
        // 阶段 7.1: 记录 capability revoke 计数
        renderMetricsCollector.recordCapabilityRevoked(info.id, info.serverId)

        // 清理就绪状态，避免内存泄漏
        webViewReadyStates.remove(info.id)
        // 清理超时计时器
        cancelVisualReadyTimeout(info.id)
        // 清理高度调整状态
        heightAdjuster.reset(info.id)
        // 清理已发送追踪状态（复合键）
        val key = WebViewKey(info.serverId, info.uiUri)
        sentToolResults[key]?.remove(info.id)
        // 若该 uiUri 下已无活跃 WebView，移除整个 key 防止 Map 无限增长
        if (sentToolResults[key]?.isEmpty() == true) {
            sentToolResults.remove(key)
        }
        // 清理滚动状态
        scrollStateManager.clearFor(info.instanceId)
        // 清理渲染指标
        renderMetricsCollector.remove(info.id)

        try {
            info.webView.apply {
                stopLoading()
                removeJavascriptInterface("MCPAppsHost")
                // 从父容器移除
                (parent as? FrameLayout)?.removeView(this)
                // 归还到预热池（池满时自动销毁）
                MCPAppsWebViewPool.release(this)
            }
            // P2-1: 记录 destroy 结束时间
            val destroyDone = System.currentTimeMillis()
            recordMetric(info.id, info.serverId) { it.copy(destroyDone = destroyDone) }
        } catch (e: Exception) {
            Log.w(TAG, "Error destroying WebView: ${info.id}", e)
        }
    }

    /**
     * 清理全屏 WebView（销毁 WebView，避免内存泄漏）
     *
     * 修复：根据来源类型决定销毁还是归还
     * @param activity Activity 用于恢复屏幕方向（可选）
     */
    fun cleanupFullscreen(activity: Activity? = null) {
        when (val current = fullscreenState) {
            is FullscreenState.Standalone -> {
                // 独立创建的，从 activeWebViews 移除并销毁
                _activeWebViews.update { it - current.info }
                destroyWebView(current.info)
                Log.d(TAG, "Cleaned up standalone fullscreen WebView")
            }
            is FullscreenState.MovedFromActive -> {
                // 移回原容器，不销毁
                moveWebViewBackInternal(current.info, current.originalContainer, current.embeddedWidth, current.embeddedHeight, current.embeddedScrollX, current.embeddedScrollY)
                Log.d(TAG, "Moved fullscreen WebView back to original container with size and scroll restored")
            }
            null -> { /* no-op */ }
        }

        fullscreenState = null
    }

    /**
     * 从全屏容器中分离 WebView（仅移出 + 重置缩放设置）
     * 不做 JS 重置、不移回原容器、不做淡入——这些交给 onWebViewRestored 处理
     *
     * 用于全屏退出时走和悬浮窗还原一样的完整流程：
     * 骨架屏过渡 → JS 重置 → 稳定性检测 → 先骨架屏淡出再 WebView 淡入
     *
     * @return 分离出来的 WebView，null 表示没有全屏 WebView 或是独立创建的（应销毁）
     */
    fun detachFullscreenWebView(): WebView? {
        val current = fullscreenState
        fullscreenState = null

        when (current) {
            is FullscreenState.Standalone -> {
                // 独立创建的，销毁
                _activeWebViews.update { it - current.info }
                destroyWebView(current.info)
                Log.d(TAG, "Detached and destroyed standalone fullscreen WebView")
                return null
            }
            is FullscreenState.MovedFromActive -> {
                val webView = current.info.webView
                val currentContainer = webView.parent as? FrameLayout

                // 从全屏容器移出
                currentContainer?.removeView(webView)

                // 重置缩放设置（与嵌入式模式一致）
                webView.settings.apply {
                    setSupportZoom(false)
                    builtInZoomControls = false
                }
                webView.setInitialScale(100)

                // 重置高度调整状态（全屏期间的尺寸上报历史已失效）
                heightAdjuster.reset(current.info.id)

                Log.d(TAG, "Detached fullscreen WebView for restore, instanceId=${current.info.instanceId}")
                return webView
            }
            null -> {
                Log.d(TAG, "No fullscreen WebView to detach")
                return null
            }
        }
    }

    /**
     * 内部方法：将 WebView 移回原容器（无动画）
     * 用于 cleanupFullscreen 等内部调用
     * @param width 嵌入状态的宽度
     * @param height 嵌入状态的高度
     * @param scrollX 嵌入状态的滚动位置 X
     * @param scrollY 嵌入状态的滚动位置 Y
     */
    private fun moveWebViewBackInternal(info: WebViewInfo, originalContainer: FrameLayout, width: Int = 0, height: Int = 0, scrollX: Int = 0, scrollY: Int = 0) {
        val webView = info.webView
        val currentContainer = webView.parent as? FrameLayout ?: return

        // 从当前容器移除
        currentContainer.removeView(webView)

        // 恢复布局参数：宽度 MATCH_PARENT，高度使用保存的嵌入高度或 WRAP_CONTENT
        webView.layoutParams = FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.MATCH_PARENT,
            if (height > 0) height else FrameLayout.LayoutParams.WRAP_CONTENT
        )

        // 禁用缩放（恢复嵌入模式）
        webView.settings.apply {
            setSupportZoom(false)
            builtInZoomControls = false
        }

        // 关键：先设置透明度为 0，隐藏中间布局状态
        webView.alpha = 0f

        // 添加回原容器
        originalContainer.addView(webView)

        // P3-1: 使用预编译常量 + String.format 替代模板字符串 + trimIndent
        webView.evaluateJavascript(
            JS_RESTORE_EMBED_LAYOUT.format(scrollX, scrollY),
            null
        )

        // 延迟一帧后再淡入，确保 JavaScript 执行完成
        android.view.Choreographer.getInstance().postFrameCallback {
            webView.animate()
                .alpha(1f)
                .setDuration(200)
                .start()
        }
    }

    /**
     * 根据 instanceId 查找已存在的 WebView（支持多实例）
     */
    fun findWebViewByInstance(instanceId: String): WebViewInfo? {
        return _activeWebViews.value.find { it.instanceId == instanceId }
    }

    /**
     * 更新 WebView 的 onPageFinished 回调
     * 用于复用 WebView 时替换回调，使其指向当前 ViewHolder
     */
    fun updateOnPageFinished(instanceId: String, onPageFinished: (() -> Unit)? = null) {
        _activeWebViews.update { current ->
            current.map { info ->
                if (info.instanceId == instanceId) info.copy(onPageFinished = onPageFinished) else info
            }
        }
    }

    /**
     * 销毁指定 instanceId 的 WebView
     * @param instanceId 实例 ID
     * @return 是否成功销毁
     */
    fun destroyWebViewByInstance(instanceId: String): Boolean {
        val info = findWebViewByInstance(instanceId) ?: return false
        _activeWebViews.update { it - info }
        destroyWebView(info)
        Log.d(TAG, "Destroyed WebView for instanceId=$instanceId, remaining: ${_activeWebViews.value.size}")
        return true
    }

    /**
     * 根据 WebView 引用精确销毁（避免同 instanceId 误删其他 WebView）
     * @param webView 要销毁的 WebView 实例
     * @return 是否成功销毁
     */
    fun destroyWebViewByReference(webView: WebView): Boolean {
        val info = _activeWebViews.value.find { it.webView === webView } ?: return false
        _activeWebViews.update { it - info }
        destroyWebView(info)
        Log.d(TAG, "Destroyed WebView by reference, instanceId=${info.instanceId}, remaining: ${_activeWebViews.value.size}")
        return true
    }

    /**
     * 根据 serverId 和 uiUri 查找已存在的 WebView（兼容旧逻辑）
     * 注意：如果有多个实例，返回第一个匹配的
     */
    fun findWebView(serverId: String, uiUri: String): WebViewInfo? {
        return _activeWebViews.value.find { it.serverId == serverId && it.uiUri == uiUri }
    }

    /**
     * 将 WebView 从原容器移动到新容器（支持多实例）
     *
     * 使用淡入淡出过渡动画，避免显示中间布局状态
     *
     * @param instanceId 实例 ID，用于查找特定的 WebView
     * @param activity Activity 用于强制横屏（可选）
     * @param onPageFinished 页面加载完成回调（用于隐藏骨架屏）
     * @return 返回原容器，用于兼容旧调用方
     */
    fun moveWebViewToContainer(
        serverId: String,
        uiUri: String,
        instanceId: String,
        newContainer: FrameLayout,
        activity: Activity? = null,
        onPageFinished: (() -> Unit)? = null
    ): FrameLayout? {
        val info = findWebViewByInstance(instanceId)
        if (info == null) {
            Log.w(TAG, "moveWebViewToContainer: WebView not found for instanceId=$instanceId, activeInstances=${_activeWebViews.value.map { it.instanceId }}")
            return null
        }
        val webView = info.webView
        val oldContainer = webView.parent as? FrameLayout
        if (oldContainer == null) {
            Log.w(TAG, "moveWebViewToContainer: WebView parent is not FrameLayout, parent=${webView.parent}, instanceId=$instanceId")
            return null
        }

        // 关键：在 removeView 之前读取嵌入时的宽高和滚动位置
        val embeddedWidth = webView.width
        // 使用实际高度而不是 layoutParams.height（可能是 WRAP_CONTENT = -2）
        val embeddedHeight = if (webView.height > 0) webView.height else webView.layoutParams.height
        val embeddedScrollX = webView.scrollX
        val embeddedScrollY = webView.scrollY

        // 保存滚动状态（使用 JS 滚动管理器记录所有嵌套滚动容器）
        saveScrollStateBeforeFullscreen(instanceId)

        // 从原容器移除
        oldContainer.removeView(webView)

        // 容器撑满屏幕
        webView.layoutParams = FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.MATCH_PARENT,
            FrameLayout.LayoutParams.MATCH_PARENT
        )

        // 关键：先设置透明度为 0，隐藏中间布局状态
        webView.alpha = 0f

        newContainer.addView(webView)

        // 启用全屏缩放支持
        webView.settings.apply {
            setSupportZoom(true)
            builtInZoomControls = true
            displayZoomControls = false  // 隐藏缩放按钮，只保留手势
        }

        // 等容器 layout 完成，拿到真实屏幕尺寸再应用布局
        newContainer.post {
            applyFullscreenLayoutWithAnimation(webView, newContainer, onPageFinished)
        }

        // 修复：原容器、宽高和滚动位置记录在 FullscreenState 里
        fullscreenState = FullscreenState.MovedFromActive(
            info, oldContainer, embeddedWidth, embeddedHeight, embeddedScrollX, embeddedScrollY
        )

        Log.d(TAG, "Moved WebView to fullscreen container with zoom support, instanceId=$instanceId, saved size=${embeddedWidth}x${embeddedHeight}, scroll=($embeddedScrollX, $embeddedScrollY)")
        return oldContainer
    }

    /**
     * 应用全屏布局（带淡入动画）
     * 只设置全屏基础样式，不做 scale 放大，让 WebView 自然填满屏幕
     * @param onPageFinished 页面加载完成回调（用于隐藏骨架屏）
     */
    private fun applyFullscreenLayoutWithAnimation(webView: WebView, container: FrameLayout, onPageFinished: (() -> Unit)? = null) {
        // 设置全屏基础样式
        // 关键：让 <body> 真正成为「铺满 WebView 整屏的容器」，否则绝对定位 / 固定尺寸的子元素
        // 只会以原始像素大小居中渲染，剩余区域全为 body 背景色，看起来就是「组件很小、其余都是背景」。
        webView.evaluateJavascript("""
            (function() {
                var html = document.documentElement;
                var body = document.body;
                // html/body 撑满 WebView 整屏
                html.style.height = '100%';
                html.style.width = '100%';
                html.style.overflow = 'hidden';
                html.style.backgroundColor = '#f0f0f0';
                body.style.position = 'fixed';
                body.style.inset = '0';
                body.style.width = '100%';
                body.style.height = '100%';
                body.style.margin = '0';
                body.style.padding = '0';
                body.style.overflow = 'auto';
                body.style.backgroundColor = '#ffffff';
                // 用 resize 兜底：WebView 物理尺寸变化（横竖屏切换）时通知页面
                window.addEventListener('resize', function() {});
            })();
        """.trimIndent(), null)

        // 延迟一帧后再淡入，确保 JavaScript 执行完成
        android.view.Choreographer.getInstance().postFrameCallback {
            webView.animate()
                .alpha(1f)
                .setDuration(200)
                .withEndAction {
                    // 淡入完成后调用回调（隐藏骨架屏）
                    onPageFinished?.invoke()
                }
                .start()
        }

        Log.d(TAG, "Fullscreen layout applied with animation")
    }

    /**
     * 标记 WebView 已从嵌入容器移到全屏容器（由 MCPAppFullscreenDialog 手动移动时调用）
     * 确保 fullscreenState 为 MovedFromActive，退出全屏时走还原流程而非销毁
     */
    fun markWebViewMovedToFullscreen(instanceId: String, originalContainer: FrameLayout) {
        val info = findWebViewByInstance(instanceId)
        if (info == null) {
            Log.w(TAG, "markWebViewMovedToFullscreen: WebView not found for instanceId=$instanceId")
            return
        }
        // 读取当前 WebView 的嵌入状态信息
        val webView = info.webView
        val embeddedWidth = if (webView.width > 0) webView.width else 0
        val embeddedHeight = if (webView.height > 0) webView.height else webView.layoutParams.height
        fullscreenState = FullscreenState.MovedFromActive(
            info, originalContainer, embeddedWidth, embeddedHeight, 0, 0
        )
        Log.d(TAG, "Marked WebView as MovedFromActive for fullscreen, instanceId=$instanceId")
    }

    /**
     * 公开的全屏布局动画方法（供 MCPAppFullscreenDialog 手动移动 WebView 后调用）
     */
    fun applyFullscreenLayoutWithAnimationPublic(webView: WebView, container: FrameLayout, onPageFinished: (() -> Unit)? = null) {
        applyFullscreenLayoutWithAnimation(webView, container, onPageFinished)
    }

    /**
     * 将 WebView 从全屏容器移回原容器（支持多实例）
     * 使用淡入动画平滑过渡，先调整布局再显示
     * @param instanceId 实例 ID，用于查找特定的 WebView
     * @param activity Activity 用于恢复屏幕方向（可选）
     */
    fun moveWebViewBack(
        serverId: String,
        uiUri: String,
        instanceId: String,
        originalContainer: FrameLayout,
        activity: Activity? = null
    ) {
        val info = findWebViewByInstance(instanceId) ?: return
        val webView = info.webView
        val currentContainer = webView.parent as? FrameLayout ?: return

        // 从 fullscreenState 获取保存的嵌入状态
        val state = fullscreenState as? FullscreenState.MovedFromActive
        val savedWidth = state?.embeddedWidth ?: 0
        val savedHeight = state?.embeddedHeight ?: 0
        val savedScrollX = state?.embeddedScrollX ?: 0
        val savedScrollY = state?.embeddedScrollY ?: 0

        // 从当前容器移除
        currentContainer.removeView(webView)

        // 恢复布局参数：宽度 MATCH_PARENT，高度使用保存的嵌入高度或 WRAP_CONTENT
        webView.layoutParams = FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.MATCH_PARENT,
            if (savedHeight > 0) savedHeight else FrameLayout.LayoutParams.WRAP_CONTENT
        )

        // 设置初始透明度为 0，隐藏中间布局状态
        webView.alpha = 0f

        // 添加回原容器
        originalContainer.addView(webView)

        // 清除全屏状态
        fullscreenState = null

        // P3-1: 使用预编译常量恢复嵌入布局
        webView.evaluateJavascript(
            JS_RESTORE_EMBED_LAYOUT.format(savedScrollX, savedScrollY),
            null
        )

        // 恢复所有嵌套滚动容器的滚动状态
        restoreScrollStateAfterFullscreen(instanceId)

        // 延迟一帧后再淡入，确保 JavaScript 执行完成
        android.view.Choreographer.getInstance().postFrameCallback {
            webView.animate()
                .alpha(1f)
                .setDuration(200)
                .start()
        }

        Log.d(TAG, "Moved WebView back with size=${savedWidth}x${savedHeight}, scroll=($savedScrollX, $savedScrollY), instanceId=$instanceId")
    }

    /**
     * 清理所有资源
     *
     * 修复：activeWebViews 已包含所有 WebView，只需一次清理
     */
    fun cleanup() {
        // 清除全屏状态标记，防止 destroyWebView 的全屏保护干扰
        fullscreenState = null

        // 清理就绪状态
        webViewReadyStates.clear()

        // 清理超时计时器
        webViewTimeoutJobs.values.forEach { it.cancel() }
        webViewTimeoutJobs.clear()

        // 清理已发送追踪状态
        sentToolResults.clear()

        // 清理渲染指标
        renderMetricsCollector.clear()

        // 清理所有活跃的 WebView（已包含全屏 WebView）
        val toDestroy = _activeWebViews.value
        _activeWebViews.value = emptyList()
        toDestroy.forEach { info ->
            destroyWebView(info)
        }

        // 注销内存压力回调
        try {
            context.applicationContext.unregisterComponentCallbacks(memoryCallbacks)
        } catch (_: Exception) {}

        _renderState.value = RenderState.Idle
        Log.d(TAG, "All WebViews cleaned up")
    }

    /**
     * 释放非可见的 WebView（内存压力时调用）
     * @param visibleWebViewIds 当前可见的 WebView ID 列表
     */
    fun releaseInactiveWebViews(visibleWebViewIds: Set<String>) {
        val toRemove = mutableListOf<WebViewInfo>()
        _activeWebViews.update { current ->
            toRemove.addAll(current.filter { it.id !in visibleWebViewIds })
            current.filter { it.id in visibleWebViewIds }
        }
        toRemove.forEach { info -> destroyWebView(info) }
        Log.d(TAG, "Released ${toRemove.size} inactive WebViews, remaining: ${_activeWebViews.value.size}")
    }

    /**
     * 获取当前活跃 WebView 数量
     */
    fun getActiveWebViewCount(): Int = _activeWebViews.value.size

    /**
     * 获取当前活跃 WebView ID 列表
     */
    fun getActiveWebViewIds(): Set<String> = _activeWebViews.value.map { it.id }.toSet()

    /**
     * 根据 ID 获取 WebView
     */
    fun getWebViewById(id: String): WebView? {
        return _activeWebViews.value.find { it.id == id }?.webView
    }

    /**
     * 暂停所有 WebView（Activity onPause 时调用）
     *
     * 修复：activeWebViews 已包含所有 WebView，不需要单独处理全屏
     */
    fun onPause() {
        _activeWebViews.value.forEach { it.webView.onPause() }
    }

    /**
     * 恢复所有 WebView（Activity onResume 时调用）
     *
     * 修复：activeWebViews 已包含所有 WebView，不需要单独处理全屏
     */
    fun onResume() {
        _activeWebViews.value.forEach { it.webView.onResume() }
    }

    // ============ MCP Apps 工具通知方法 ============

    private val rendererGson = Gson()

    /**
     * 复合键：精确标识一个 MCP App（serverId + uiUri）。
     *
     * 之前用 serverId 单键做缓存/投递，导致同 server 下多个 MCP App 互相串味
     * （image-search-app 收到 schedule-app 的 result 等）。复合键确保隔离。
     */
    private data class WebViewKey(val serverId: String, val uiUri: String)

    // R-04: 使用 ConcurrentHashMap 保证线程安全（多协程/多线程访问）
    // 缓存键升级为 WebViewKey：每个 MCP App 独立一份 pending，互不污染
    private val pendingToolResults = java.util.concurrent.ConcurrentHashMap<WebViewKey, java.util.concurrent.CopyOnWriteArrayList<Map<String, Any?>>>()

    /**
     * 缓存最后一次 toolInput（按 WebViewKey）
     * WebView 不存在时 toolInput 会丢失，需要在 WebView 就绪后补发
     */
    private val pendingToolInputs = java.util.concurrent.ConcurrentHashMap<WebViewKey, Map<String, Any?>>()

    /**
     * 追踪已发送 tool result 的 WebView（WebViewKey -> Set<webViewId>）
     * 用于多 WebView 场景：同一 uiUri 下多个实例都收到一次，避免重复发
     */
    private val sentToolResults = java.util.concurrent.ConcurrentHashMap<WebViewKey, java.util.concurrent.ConcurrentHashMap<String, Boolean>>()

    /**
     * WebView 就绪状态：Layer1 + Layer2 + SDK 初始化完成 + 骨架屏淡出完成
     *
     * Layer1: WebView 原生首帧绘制（onPageCommitVisible 或 postVisualStateCallback）
     * Layer2: JS Runtime 首帧绘制（sandbox-resource-ready via rAF）
     *
     * 只有 Layer1 + Layer2 都就绪，才算真正"可视化就绪"
     */
    private data class WebViewReadyState(
        val layer1PageCommit: java.util.concurrent.atomic.AtomicBoolean = java.util.concurrent.atomic.AtomicBoolean(false),
        val layer2JsRaf: java.util.concurrent.atomic.AtomicBoolean = java.util.concurrent.atomic.AtomicBoolean(false),
        val sdkInitialized: java.util.concurrent.atomic.AtomicBoolean = java.util.concurrent.atomic.AtomicBoolean(false),
        val skeletonFadedOut: java.util.concurrent.atomic.AtomicBoolean = java.util.concurrent.atomic.AtomicBoolean(false)
    )

    /**
     * WebView 超时计时器（按 webViewId 存储）
     * 用于在 Layer1/Layer2 未按时就绪时强制触发
     */
    private val webViewTimeoutJobs = java.util.concurrent.ConcurrentHashMap<String, kotlinx.coroutines.Job>()

    /**
     * 每个 WebView 的就绪状态（线程安全）
     */
    private val webViewReadyStates = java.util.concurrent.ConcurrentHashMap<String, WebViewReadyState>()

    // 主线程 Handler
    private val mainHandler = android.os.Handler(android.os.Looper.getMainLooper())

    /**
     * 通知 WebView 工具开始执行
     * @param serverId MCP 服务器 ID
     * @param arguments 工具调用参数
     * @param uiUri UI 资源 URI（可选，传入时按 (serverId, uiUri) 精确定位）
     */
    fun notifyToolInput(serverId: String, arguments: Map<String, Any?>, uiUri: String? = null) {
        Log.d(TAG, "notifyToolInput: serverId=$serverId, uiUri=$uiUri, arguments=${arguments.keys}, activeWebViews=${_activeWebViews.value.size}")

        // 先切到主线程再使用 Choreographer（onToolStart 可能在后台线程回调）
        // 单层 postFrameCallback 已足够对齐 vsync、在当前动画帧之后执行；
        // 双层回调会额外延迟一帧（~16ms），无收益。
        mainHandler.post {
            android.view.Choreographer.getInstance().postFrameCallback {
                val matchingViews = if (uiUri != null) {
                    _activeWebViews.value.filter { it.serverId == serverId && it.uiUri == uiUri }
                } else {
                    _activeWebViews.value.filter { it.serverId == serverId }
                }
                Log.d(TAG, "notifyToolInput: matchingViews count=${matchingViews.size}")
                if (matchingViews.isEmpty()) {
                    // WebView 还未创建，按 (serverId, uiUri) 缓存 toolInput
                    // uiUri 为 null 时不缓存（与 notifyToolResult 对称）
                    if (uiUri != null) {
                        val key = WebViewKey(serverId, uiUri)
                        Log.d(TAG, "notifyToolInput: no active WebView, caching input for key=($serverId, $uiUri)")
                        pendingToolInputs[key] = arguments
                    } else {
                        Log.d(TAG, "notifyToolInput: no uiUri hint and no active WebView, dropping input (legacy path)")
                    }
                } else {
                    matchingViews.forEach { info ->
                        info.bridge.notifyToolInput(arguments)
                    }
                }
            }
        }
    }

    /**
     * 通知 WebView 工具执行结果
     * 只发送成功的结果，失败结果不发送（等待重试或最终失败时不渲染）
     * 优先按 (serverId, uiUri) 复合键精确定位到具体 MCP App，避免跨 app 串味
     *
     * @param serverId MCP 服务器 ID
     * @param invokeResult MCP 工具执行结果
     * @param uiUri UI 资源 URI（可选，传入时按 (serverId, uiUri) 精确定位；
     *              传入 null 时按原 serverId 行为广播给同 server 下所有 WebView，向后兼容）
     */
    fun notifyToolResult(serverId: String, invokeResult: InvokeResult, uiUri: String? = null) {
        Log.d(TAG, "notifyToolResult: serverId=$serverId, uiUri=$uiUri, success=${invokeResult.success}, activeWebViews=${_activeWebViews.value.size}")

        // 构建 CallToolResult 格式
        val callToolResult: Map<String, Any?> = if (invokeResult.success) {
            // 成功时，从 result 中提取 content 数组
            val contentArray = invokeResult.result?.getAsJsonArray("content")?.map { element ->
                rendererGson.fromJson(element, Map::class.java)
            } ?: emptyList<Any>()

            // 同时提取 structuredContent（如果存在）
            val structuredContent = invokeResult.result?.get("structuredContent")?.let {
                if (!it.isJsonNull) rendererGson.fromJson(it, Map::class.java) else null
            }

            // 构建结果，包含 structuredContent（如果存在）
            buildMap {
                put("content", contentArray)
                put("isError", false)
                if (structuredContent != null) {
                    put("structuredContent", structuredContent)
                    Log.d(TAG, "notifyToolResult: structuredContent included, keys=${(structuredContent as? Map<*, *>)?.keys}")
                }
            }
        } else {
            // 失败时，构建错误 content
            mapOf(
                "content" to listOf(
                    mapOf("type" to "text", "text" to (invokeResult.error ?: "Unknown error"))
                ),
                "isError" to true
            )
        }

        // 新的 tool result 到来，清除旧的缓存和追踪状态
        // 精度优化：传入 uiUri 时只清该 key 的缓存；
        // 未传 uiUri 时清空该 server 下所有 uiUri 的缓存（兼容旧调用方）
        if (uiUri != null) {
            val key = WebViewKey(serverId, uiUri)
            pendingToolResults.remove(key)
            sentToolResults.remove(key)
        } else {
            pendingToolResults.keys.filter { it.serverId == serverId }
                .forEach { pendingToolResults.remove(it); sentToolResults.remove(it) }
        }

        // 按 (serverId, uiUri) 复合键查找匹配的 WebView
        // uiUri 为 null 时降级到原 serverId-only 行为，向后兼容
        val matchingViews = if (uiUri != null) {
            _activeWebViews.value.filter { it.serverId == serverId && it.uiUri == uiUri }
        } else {
            _activeWebViews.value.filter { it.serverId == serverId }
        }
        Log.d(TAG, "notifyToolResult: matchingViews count=${matchingViews.size} (key=${if (uiUri != null) "serverId+uiUri" else "serverId-only"})")

        if (matchingViews.isEmpty()) {
            // WebView 还未创建，按复合键缓存
            if (uiUri != null) {
                val key = WebViewKey(serverId, uiUri)
                Log.d(TAG, "notifyToolResult: no active WebView, caching result for key=($serverId, $uiUri)")
                pendingToolResults.computeIfAbsent(key) { java.util.concurrent.CopyOnWriteArrayList() }.add(callToolResult)
            } else {
                // 旧调用方语义：缓存到每个 uiUri 的 key（覆盖性补发）
                // 这里保持向后兼容：不缓存，避免越界错发
                Log.d(TAG, "notifyToolResult: no uiUri hint and no active WebView, dropping result (legacy path)")
            }
        } else {
            // WebView 已存在，只发送成功的结果
            val isError = callToolResult["isError"] as? Boolean ?: false
            if (!isError) {
                // 使用 Choreographer 帧回调调度，确保在动画帧之后执行
                // 先切到主线程再使用 Choreographer（onToolResult 可能在后台线程回调）
                // 单层 postFrameCallback 已足够对齐 vsync、在当前动画帧之后执行；
                // 双层回调会额外延迟一帧（~16ms），无收益。
                mainHandler.post {
                    android.view.Choreographer.getInstance().postFrameCallback {
                        matchingViews.forEach { info ->
                            info.bridge.notifyToolResult(callToolResult)
                        }
                    }
                }
            } else {
                Log.d(TAG, "notifyToolResult: error result, not sending to WebView (waiting for retry)")
            }
        }
    }

    /**
     * Layer1：标记 WebView 原生首帧绘制完成（onPageCommitVisible）
     * 若 Layer2 + SDK 已初始化且骨架屏已淡出，则触发补发 tool result
     */
    private fun markPageCommitVisible(webViewId: String, serverId: String) {
        val state = webViewReadyStates.computeIfAbsent(webViewId) { WebViewReadyState() }
        if (!state.layer1PageCommit.compareAndSet(false, true)) return
        recordMetric(webViewId, serverId) { it.copy(pageCommitVisible = System.currentTimeMillis()) }
        Log.d(TAG, "markPageCommitVisible: webViewId=$webViewId, layer2=${state.layer2JsRaf.get()}, sdk=${state.sdkInitialized.get()}, skeleton=${state.skeletonFadedOut.get()}")
        checkAllLayersReady(webViewId, serverId)
    }

    /**
     * Layer1 补充：postVisualStateCallback 回调
     * 如果 onPageCommitVisible 已经触发，这里不会重复标记
     */
    private fun markPageVisible(webViewId: String, serverId: String) {
        val state = webViewReadyStates.computeIfAbsent(webViewId) { WebViewReadyState() }
        if (!state.layer1PageCommit.compareAndSet(false, true)) return
        recordMetric(webViewId, serverId) { it.copy(pageCommitVisible = System.currentTimeMillis()) }
        Log.d(TAG, "markPageVisible (postVisualStateCallback): webViewId=$webViewId, layer2=${state.layer2JsRaf.get()}, sdk=${state.sdkInitialized.get()}, skeleton=${state.skeletonFadedOut.get()}")
        checkAllLayersReady(webViewId, serverId)
    }

    /**
     * Layer2：标记 JS Runtime 首帧绘制完成（sandbox-resource-ready via rAF）
     * 若 Layer1 + SDK 已初始化且骨架屏已淡出，则触发补发 tool result
     */
    fun markJsRafReady(webViewId: String, serverId: String, jsSource: String) {
        val state = webViewReadyStates.computeIfAbsent(webViewId) { WebViewReadyState() }
        if (!state.layer2JsRaf.compareAndSet(false, true)) return
        recordMetric(webViewId, serverId) { it.copy(jsRafReady = System.currentTimeMillis()) }
        Log.d(TAG, "markJsRafReady: webViewId=$webViewId, source=$jsSource, layer1=${state.layer1PageCommit.get()}, sdk=${state.sdkInitialized.get()}, skeleton=${state.skeletonFadedOut.get()}")
        checkAllLayersReady(webViewId, serverId)
    }

    /**
     * 检查 Layer1 + Layer2 是否都就绪
     * 如果都就绪，再检查 SDK 初始化和骨架屏状态
     */
    private fun checkAllLayersReady(webViewId: String, serverId: String) {
        val state = webViewReadyStates.computeIfAbsent(webViewId) { WebViewReadyState() }
        val layer1Ready = state.layer1PageCommit.get()
        val layer2Ready = state.layer2JsRaf.get()

        Log.d(TAG, "checkAllLayersReady: webViewId=$webViewId, layer1=$layer1Ready, layer2=$layer2Ready")

        if (layer1Ready && layer2Ready) {
            // Layer1 + Layer2 都就绪，取消超时计时器
            cancelVisualReadyTimeout(webViewId)
            // 检查是否可以发送缓存的通知
            if (state.sdkInitialized.get() && state.skeletonFadedOut.get()) {
                sendPendingNotificationsIfReady(webViewId)
            }
        }
    }

    /**
     * 启动可视化就绪超时计时器
     * 如果 Layer1/Layer2 在超时时间内未就绪，强制标记为就绪
     */
    private fun startVisualReadyTimeout(webViewId: String, serverId: String) {
        val job = scope.launch {
            kotlinx.coroutines.delay(VISUAL_READY_TIMEOUT_MS)
            val state = webViewReadyStates.computeIfAbsent(webViewId) { WebViewReadyState() }
            val layer1Ready = state.layer1PageCommit.get()
            val layer2Ready = state.layer2JsRaf.get()

            if (!layer1Ready || !layer2Ready) {
                Log.w(TAG, "startVisualReadyTimeout: timeout after ${VISUAL_READY_TIMEOUT_MS}ms, " +
                        "layer1=$layer1Ready, layer2=$layer2Ready, forcing ready")

                // P2-2: 记录超时告警（每次 startVisualReadyTimeout 最多触发 1 次，
                // 反复超时意味着渲染层持续异常，需要告警关注）
                recordMetric(webViewId, serverId) {
                    it.copy(visualReadyTimeoutCount = it.visualReadyTimeoutCount + 1)
                }

                // 强制标记未就绪的层
                if (!layer1Ready) {
                    state.layer1PageCommit.set(true)
                }
                if (!layer2Ready) {
                    state.layer2JsRaf.set(true)
                }

                // 检查是否可以发送缓存的通知
                if (state.sdkInitialized.get() && state.skeletonFadedOut.get()) {
                    sendPendingNotificationsIfReady(webViewId)
                }
            }
        }
        webViewTimeoutJobs[webViewId] = job
    }

    /**
     * 取消可视化就绪超时计时器
     */
    private fun cancelVisualReadyTimeout(webViewId: String) {
        webViewTimeoutJobs.remove(webViewId)?.cancel()
    }

    /**
     * 标记 WebView SDK 初始化完成
     * 若 Layer1 + Layer2 已就绪且骨架屏已淡出，则触发补发 tool result
     */
    private fun markSdkInitialized(webViewId: String, serverId: String) {
        val state = webViewReadyStates.computeIfAbsent(webViewId) { WebViewReadyState() }
        if (!state.sdkInitialized.compareAndSet(false, true)) return
        recordMetric(webViewId, serverId) { it.copy(sdkInitialized = System.currentTimeMillis()) }
        Log.d(TAG, "markSdkInitialized: webViewId=$webViewId, layer1=${state.layer1PageCommit.get()}, layer2=${state.layer2JsRaf.get()}, skeleton=${state.skeletonFadedOut.get()}")
        val layer1Ready = state.layer1PageCommit.get()
        val layer2Ready = state.layer2JsRaf.get()
        if (layer1Ready && layer2Ready && state.skeletonFadedOut.get()) {
            sendPendingNotificationsIfReady(webViewId)
        }
    }

    /**
     * 标记骨架屏淡出完成
     * 若 Layer1 + Layer2 已就绪且 SDK 已初始化，则触发补发 tool result
     */
    fun markSkeletonFadedOut(webViewId: String) {
        val state = webViewReadyStates.computeIfAbsent(webViewId) { WebViewReadyState() }
        if (!state.skeletonFadedOut.compareAndSet(false, true)) return
        val serverId = _activeWebViews.value.find { it.id == webViewId }?.serverId ?: ""
        recordMetric(webViewId, serverId) { it.copy(skeletonFaded = System.currentTimeMillis()) }
        Log.d(TAG, "markSkeletonFadedOut: webViewId=$webViewId, layer1=${state.layer1PageCommit.get()}, layer2=${state.layer2JsRaf.get()}, sdk=${state.sdkInitialized.get()}")
        val layer1Ready = state.layer1PageCommit.get()
        val layer2Ready = state.layer2JsRaf.get()
        if (layer1Ready && layer2Ready && state.sdkInitialized.get()) {
            sendPendingNotificationsIfReady(webViewId)
        }
    }

    /**
     * 三重条件满足后发送缓存的通知（toolInput + toolResult）
     * 只发送最后一个成功的结果，失败的结果不渲染
     *
     * 关键：先补发 toolInput，紧接着补发 toolResult，两者间隔最小化。
     * 这样前端在开始游戏的同时就收到初始状态，没有时间产生状态漂移。
     *
     * 多 WebView 场景：同一个 serverId 的缓存结果需要发送给所有 WebView，
     * 使用 sentToolResults 追踪已发送的 WebView，而不是发送一次就清空缓存。
     *
     * @param webViewId WebView ID，用于查找对应的 instanceId
     */
    private fun sendPendingNotificationsIfReady(webViewId: String) {
        // 通过 webViewId 查找对应的 serverId + uiUri
        val info = _activeWebViews.value.find { it.id == webViewId } ?: return
        val key = WebViewKey(info.serverId, info.uiUri)

        // 检查是否已经发送过给这个 WebView（复合键粒度）
        val sentSet = sentToolResults.computeIfAbsent(key) { java.util.concurrent.ConcurrentHashMap() }
        if (sentSet.containsKey(webViewId)) {
            Log.d(TAG, "sendPendingNotificationsIfReady: already sent to webViewId=$webViewId, skipping")
            return
        }

        // 先检查是否有缓存的 toolInput（按 (serverId, uiUri) 复合键）
        val cachedInput = pendingToolInputs[key]
        // 再检查是否有缓存的 toolResult（按 (serverId, uiUri) 复合键）
        val pending = pendingToolResults[key]

        if (cachedInput == null && pending.isNullOrEmpty()) {
            // 没有任何缓存需要补发
            return
        }

        Log.d(TAG, "sendPendingNotificationsIfReady: sending cached notifications for key=($key), webViewId=$webViewId")

        // 1. 先发送缓存的 toolInput（如果有）
        // 这样前端在收到初始状态前先有 start 信号，可以准备好游戏状态
        if (cachedInput != null) {
            info.bridge.notifyToolInput(cachedInput)
            // toolInput 只需要发一次，发送后清除（同 uiUri 共享同一个 toolInput）
            pendingToolInputs.remove(key)
            Log.d(TAG, "sendPendingNotificationsIfReady: sent cached tool-input for key=($key)")
        }

        // 2. 紧接着发送缓存的 toolResult（如果有）
        if (!pending.isNullOrEmpty()) {
            val lastResult = pending.last()
            val isError = lastResult["isError"] as? Boolean ?: false
            if (!isError) {
                info.bridge.notifyToolResult(lastResult)
                Log.d(TAG, "sendPendingNotificationsIfReady: sent cached tool-result for key=($key) to webViewId=$webViewId")
                // 标记已发送给这个 WebView
                sentSet[webViewId] = true
            } else {
                Log.d(TAG, "sendPendingNotificationsIfReady: last result is error, not sending for key=($key)")
            }
            // 注意：不再清空 pendingToolResults，让同 uiUri 下其他 WebView 也能收到
        }
    }
}