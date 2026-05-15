package com.example.chat.core.protocol.mcpapps

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.util.Log
import android.webkit.WebChromeClient
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.FrameLayout
import com.example.chat.core.protocol.MCPManager
import com.example.chat.core.protocol.UIResource
import com.example.chat.core.protocol.InvokeResult
import com.google.gson.Gson
import com.google.gson.JsonObject
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.UUID
import androidx.core.net.toUri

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
    private val scope: CoroutineScope
) {
    companion object {
        private const val TAG = "MCPAppsRenderer"
        private const val MAX_ACTIVE_WEBVIEWS = 2  // 最多同时存在 2 个 WebView
    }

    // R-03: 使用线程安全集合，确保多协程访问安全
    private val activeWebViews = java.util.Collections.synchronizedList(mutableListOf<WebViewInfo>())

    // 全屏 WebView（单独管理，不参与池化）
    private var fullscreenWebView: WebView? = null
    private var fullscreenBridge: MCPAppsBridge? = null

    /**
     * WebView 信息封装（支持多实例）
     */
    data class WebViewInfo(
        val id: String,
        val webView: WebView,
        val bridge: MCPAppsBridge,
        val serverId: String,
        val uiUri: String,
        val instanceId: String  // 实例 ID，用于区分同一 App 的多个实例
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

    private val _renderState = kotlinx.coroutines.flow.MutableStateFlow<RenderState>(RenderState.Idle)
    val renderState: kotlinx.coroutines.flow.StateFlow<RenderState> = _renderState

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
        instanceId: String? = null
    ): WebView {
        val effectiveInstanceId = instanceId ?: UUID.randomUUID().toString()

        // 1. 先销毁相同 instanceId 的旧 WebView（重新加载场景）
        findWebViewByInstance(effectiveInstanceId)?.let { existing ->
            activeWebViews.remove(existing)
            destroyWebView(existing)
            Log.d(TAG, "Destroyed existing WebView for instanceId=$effectiveInstanceId, remaining: ${activeWebViews.size}")
        }

        // 2. 内存优化：超过限制时销毁最旧的 WebView（其他实例）
        while (activeWebViews.size >= MAX_ACTIVE_WEBVIEWS) {
            val oldest = activeWebViews.removeAt(0)
            destroyWebView(oldest)
            Log.d(TAG, "Destroyed oldest WebView to limit memory, remaining: ${activeWebViews.size}")
        }

        val webViewId = UUID.randomUUID().toString()
        val density = context.resources.displayMetrics.density

        val webView = WebView(context).apply {
            // 设置初始高度为 wrap_content，让 WebView 根据内容自适应
            layoutParams = FrameLayout.LayoutParams(width, FrameLayout.LayoutParams.WRAP_CONTENT)
            Log.d(TAG, "WebView created with wrap_content height")
        }

        // R-08: 传递 webViewId 给 setupWebView
        val bridge = setupWebView(webView, webViewId, serverId, onPageFinished)
        container.addView(webView)

        loadUIResource(webView, serverId, uiUri, effectiveInstanceId)

        val info = WebViewInfo(
            id = webViewId,
            webView = webView,
            bridge = bridge,
            serverId = serverId,
            uiUri = uiUri,
            instanceId = effectiveInstanceId
        )
        activeWebViews.add(info)

        Log.d(TAG, "Created WebView $webViewId, total active: ${activeWebViews.size}")
        return webView
    }

    /**
     * 创建全屏 WebView
     * 用于显示完整的交互式 UI
     * 复用缓存的 HTML 内容，避免重新加载
     *
     * @param serverId MCP 服务器 ID
     * @param uiUri UI 资源 URI
     * @param instanceId 实例 ID（可选，用于区分同一 App 的多个实例）
     */
    fun createFullscreenWebView(
        serverId: String,
        uiUri: String,
        instanceId: String? = null
    ): WebView {
        // 先清理之前的全屏 WebView
        cleanupFullscreen()

        // R-08: 为全屏 WebView 创建唯一 ID
        val fullscreenWebViewId = UUID.randomUUID().toString()

        val webView = WebView(context).apply {
            layoutParams = FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT
            )
        }

        // 全屏模式启用缩放支持
        // R-08: 传递 webViewId 给 setupWebView
        fullscreenBridge = setupWebView(webView, fullscreenWebViewId, serverId, enableZoom = true)

        // 从缓存获取资源并渲染（fetchUIResource 会自动使用缓存）
        scope.launch {
            try {
                val resource = mcpManager.fetchUIResource(serverId, uiUri, instanceId)
                renderResourceToWebView(webView, resource, enableZoom = true)
            } catch (e: Exception) {
                Log.e(TAG, "Failed to load UI resource for fullscreen", e)
                withContext(Dispatchers.Main) {
                    // A-02: 使用通用错误描述，不暴露详细信息
                    _renderState.value = RenderState.Error("Failed to load UI resource")
                    loadErrorPage(webView, "加载失败")
                }
            }
        }

        fullscreenWebView = webView

        Log.d(TAG, "Created fullscreen WebView (using cache)")
        return webView
    }

    /**
     * 配置 WebView
     * @param webViewId WebView 唯一标识符（用于高度调整防抖）
     * @param serverId MCP 服务器 ID
     * @param onPageFinished 页面加载完成回调
     * @param enableZoom 是否启用缩放（全屏模式需要）
     * @return 创建的 MCPAppsBridge 实例
     */
    private fun setupWebView(webView: WebView, webViewId: String, serverId: String, onPageFinished: (() -> Unit)? = null, enableZoom: Boolean = false): MCPAppsBridge {
        // 应用安全配置
        MCPAppsConfig.configureWebView(webView, enableZoom)

        // 创建 JavaScript Bridge
        val bridge = MCPAppsBridge(
            mcpManager = mcpManager,
            serverId = serverId,
            scope = scope,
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
                adjustWebViewHeight(webView, webViewId, contentWidth, contentHeight)
            },
            onInitialized = {
                // WebView 初始化完成，发送缓存的工具结果
                sendPendingToolResult(serverId)
            }
        )

        // 注入 JavaScript Interface
        webView.addJavascriptInterface(bridge, "MCPAppsHost")

        // 设置 WebViewClient
        webView.webViewClient = object : WebViewClient() {
            override fun onPageFinished(view: WebView?, url: String?) {
                super.onPageFinished(view, url)
                Log.d(TAG, "Page finished loading: $url")
                _renderState.value = RenderState.Loaded(url ?: "")

                // 通知页面加载完成
                onPageFinished?.invoke()
                // 高度调整由 size-changed 通知处理
            }

            override fun onReceivedError(view: WebView?, errorCode: Int, description: String?, failingUrl: String?) {
                super.onReceivedError(view, errorCode, description, failingUrl)
                Log.e(TAG, "WebView error: $description")
                _renderState.value = RenderState.Error(description ?: "Unknown error")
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
                Log.d("MCPApps-Console", message?.message() ?: "")
                return true
            }
        }

        return bridge
    }

    /**
     * 加载 UI 资源
     */
    private fun loadUIResource(webView: WebView, serverId: String, uiUri: String, instanceId: String) {
        _renderState.value = RenderState.Loading(uiUri)
        val cacheKey = mcpManager.uiCache.generateKey(serverId, uiUri, instanceId)
        // R-07: 使用 contains() 正确判断缓存是否存在，而非依赖 isExpired()
        val isCached = mcpManager.uiCache.contains(cacheKey)
        Log.d(TAG, "loadUIResource: serverId=$serverId, uiUri=$uiUri, instanceId=$instanceId, cacheKey=$cacheKey, isCached=$isCached")

        scope.launch {
            try {
                val resource = mcpManager.fetchUIResource(serverId, uiUri, instanceId)
                Log.d(TAG, "loadUIResource: resource fetched, text length=${resource?.text?.length ?: 0}")
                renderResourceToWebView(webView, resource)
            } catch (e: Exception) {
                Log.e(TAG, "Failed to load UI resource", e)
                withContext(Dispatchers.Main) {
                    // A-02: 使用通用错误描述
                    _renderState.value = RenderState.Error("Failed to load UI resource")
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
    private suspend fun renderResourceToWebView(webView: WebView, resource: UIResource?, enableZoom: Boolean = false) {
        if (resource == null) {
            withContext(Dispatchers.Main) {
                _renderState.value = RenderState.Error("Failed to fetch UI resource")
                loadErrorPage(webView, "无法加载 UI 资源")
            }
            return
        }

        // 检查 MIME 类型
        if (!resource.mimeType.contains("text/html", ignoreCase = true)) {
            withContext(Dispatchers.Main) {
                _renderState.value = RenderState.Error("Invalid MIME type: ${resource.mimeType}")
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

        // 包装 HTML 内容
        val wrappedHtml = MCPAppsConfig.wrapHTMLContent(htmlContent, enableZoom = enableZoom)

        withContext(Dispatchers.Main) {
            webView.loadDataWithBaseURL(
                "https://mcp-apps.local/",  // 基础 URL
                wrappedHtml,
                "text/html",
                "UTF-8",
                null
            )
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
        _renderState.value = RenderState.Loading(uiUri)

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

                renderResourceToWebView(webView, resource)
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
        _renderState.value = RenderState.Loading(uiUri)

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

                renderResourceToWebView(webView, resource)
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
        // 使用 Gson 进行安全的 JSON 字符串转义
        val safeJsonStr = rendererGson.toJson(json)
        val js = """
            (function() {
                try {
                    var msg = JSON.parse($safeJsonStr);
                    // 使用自定义事件，避免触发 SDK 的 message listener 循环
                    var event = new CustomEvent('mcp-apps-host-message', { detail: msg });
                    window.dispatchEvent(event);
                } catch(e) {
                    console.error('[Host] sendToWebView error:', e);
                }
            })();
        """.trimIndent()
        webView.evaluateJavascript(js, null)
    }

    /**
     * 加载错误页面（从 assets 加载模板）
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
            // 从 assets 加载 HTML 模板
            val htmlTemplate = context.assets.open("mcp-apps/error_page.html").bufferedReader().use { it.readText() }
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

    // 记录上次设置的高度，用于防抖
    private val lastSetHeights = mutableMapOf<String, Int>()

    /**
     * 调整 WebView 高度以适应内容
     * R-08: 使用 webViewId 参数作为唯一标识符，而非 hashCode()
     */
    private fun adjustWebViewHeight(webView: WebView, webViewId: String, contentWidth: Int, contentHeight: Int) {
        if (contentWidth <= 0 || contentHeight <= 0) return

        val viewWidth = webView.width
        if (viewWidth <= 0) return

        // 根据宽度比例计算高度
        val scale = viewWidth.toFloat() / contentWidth.toFloat()
        val finalHeight = (contentHeight.toFloat() * scale).toInt()

        // 检查是否需要调整（避免不必要的布局更新和无限循环）
        val currentHeight = webView.layoutParams.height

        // 使用百分比容差：高度变化超过 10% 才调整
        val tolerance = if (currentHeight > 0) {
            (currentHeight * 0.1).toInt().coerceAtLeast(80)  // 至少 80 像素容差
        } else {
            80
        }

        if (currentHeight > 0 && kotlin.math.abs(currentHeight - finalHeight) < tolerance) {
            return
        }

        // 防抖：检查是否与上次设置的高度相同
        // R-08: 使用传入的 webViewId，而非 hashCode()
        val lastHeight = lastSetHeights[webViewId]
        if (lastHeight != null && kotlin.math.abs(lastHeight - finalHeight) < tolerance) {
            return
        }

        webView.post {
            // 再次检查（可能在 post 期间已变化）
            val currentHeightInPost = webView.layoutParams.height
            if (currentHeightInPost > 0 && kotlin.math.abs(currentHeightInPost - finalHeight) < tolerance) {
                return@post
            }

            webView.layoutParams = webView.layoutParams.apply {
                this.height = finalHeight
            }
            lastSetHeights[webViewId] = finalHeight
            Log.d(TAG, "Adjusted WebView height: content=${contentWidth}x${contentHeight}, view=$viewWidth, final height=$finalHeight")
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
     * 销毁单个 WebView
     * R-06: 先执行 teardown 脚本，等待完成后再清空页面和销毁
     */
    private fun destroyWebView(info: WebViewInfo) {
        // R-06: 先发送 teardown 通知，使用 evaluateJavascript 确保脚本执行
        info.webView.evaluateJavascript(
            "(function() { window.dispatchEvent(new CustomEvent('mcp-apps-host-message', {detail: JSON.stringify({jsonrpc:'2.0',method:'ui/resource-teardown'})})); })();",
            null
        )

        // R-06: 延迟执行清空和销毁，给 teardown 脚本执行时间
        mainHandler.postDelayed({
            info.webView.apply {
                removeJavascriptInterface("MCPAppsHost")
                loadUrl("about:blank")
                // 从父容器移除
                (parent as? FrameLayout)?.removeView(this)
                destroy()
            }
        }, 100)  // 100ms 延迟，足够让 teardown 脚本执行
    }

    /**
     * 清理全屏 WebView（销毁 WebView，避免内存泄漏）
     * R-06: 先执行 teardown 脚本，等待完成后再清空页面和销毁
     */
    fun cleanupFullscreen() {
        fullscreenWebView?.let { webView ->
            // R-06: 先发送 teardown 通知
            webView.evaluateJavascript(
                "(function() { window.dispatchEvent(new CustomEvent('mcp-apps-host-message', {detail: JSON.stringify({jsonrpc:'2.0',method:'ui/resource-teardown'})})); })();",
                null
            )

            // R-06: 延迟执行清空和销毁
            mainHandler.postDelayed({
                webView.apply {
                    removeJavascriptInterface("MCPAppsHost")
                    loadUrl("about:blank")
                    (parent as? FrameLayout)?.removeView(this)
                    destroy()
                }
            }, 100)
        }
        fullscreenWebView = null
        fullscreenBridge = null
    }

    /**
     * 根据 instanceId 查找已存在的 WebView（支持多实例）
     */
    fun findWebViewByInstance(instanceId: String): WebViewInfo? {
        return activeWebViews.find { it.instanceId == instanceId }
    }

    /**
     * 销毁指定 instanceId 的 WebView
     * @param instanceId 实例 ID
     * @return 是否成功销毁
     */
    fun destroyWebViewByInstance(instanceId: String): Boolean {
        val info = findWebViewByInstance(instanceId) ?: return false
        activeWebViews.remove(info)
        destroyWebView(info)
        Log.d(TAG, "Destroyed WebView for instanceId=$instanceId, remaining: ${activeWebViews.size}")
        return true
    }

    /**
     * 根据 serverId 和 uiUri 查找已存在的 WebView（兼容旧逻辑）
     * 注意：如果有多个实例，返回第一个匹配的
     */
    fun findWebView(serverId: String, uiUri: String): WebViewInfo? {
        return activeWebViews.find { it.serverId == serverId && it.uiUri == uiUri }
    }

    /**
     * 将 WebView 从原容器移动到新容器（支持多实例）
     * @param instanceId 实例 ID，用于查找特定的 WebView
     * @return 返回原容器，用于关闭全屏时移回
     */
    fun moveWebViewToContainer(
        serverId: String,
        uiUri: String,
        instanceId: String,
        newContainer: FrameLayout
    ): FrameLayout? {
        val info = findWebViewByInstance(instanceId) ?: return null
        val webView = info.webView
        val oldContainer = webView.parent as? FrameLayout ?: return null

        // 从原容器移除
        oldContainer.removeView(webView)

        // 更新布局参数为全屏
        webView.layoutParams = FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.MATCH_PARENT,
            FrameLayout.LayoutParams.MATCH_PARENT
        )

        // 启用全屏模式的缩放支持
        webView.settings.apply {
            setSupportZoom(true)
            builtInZoomControls = true
            displayZoomControls = false
        }

        // 通过 JavaScript 动态修改 viewport，允许用户缩放
        webView.evaluateJavascript(
            """
            (function() {
                var viewport = document.querySelector('meta[name="viewport"]');
                if (viewport) {
                    viewport.setAttribute('content', 'width=device-width, initial-scale=1.0, minimum-scale=0.5, maximum-scale=3.0, user-scalable=yes');
                } else {
                    viewport = document.createElement('meta');
                    viewport.name = 'viewport';
                    viewport.content = 'width=device-width, initial-scale=1.0, minimum-scale=0.5, maximum-scale=3.0, user-scalable=yes';
                    document.head.appendChild(viewport);
                }
            })();
            """.trimIndent(),
            null
        )

        // 添加到新容器
        newContainer.addView(webView)

        // 标记为全屏模式
        fullscreenWebView = webView
        fullscreenBridge = info.bridge

        Log.d(TAG, "Moved WebView to fullscreen container with zoom enabled, instanceId=$instanceId")
        return oldContainer
    }

    /**
     * 将 WebView 从全屏容器移回原容器（支持多实例）
     * 使用淡入动画平滑过渡
     * @param instanceId 实例 ID，用于查找特定的 WebView
     */
    fun moveWebViewBack(
        serverId: String,
        uiUri: String,
        instanceId: String,
        originalContainer: FrameLayout
    ) {
        val info = findWebViewByInstance(instanceId) ?: return
        val webView = info.webView
        val currentContainer = webView.parent as? FrameLayout ?: return

        // 从当前容器移除
        currentContainer.removeView(webView)

        // 恢复布局参数为 wrap_content
        webView.layoutParams = FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.MATCH_PARENT,
            FrameLayout.LayoutParams.WRAP_CONTENT
        )

        // 禁用缩放（恢复内嵌模式）
        webView.settings.apply {
            setSupportZoom(false)
            builtInZoomControls = false
        }

        // 通过 JavaScript 恢复 viewport，禁止用户缩放
        webView.evaluateJavascript(
            """
            (function() {
                var viewport = document.querySelector('meta[name="viewport"]');
                if (viewport) {
                    viewport.setAttribute('content', 'width=device-width, initial-scale=1.0, maximum-scale=1.0, user-scalable=no');
                }
            })();
            """.trimIndent(),
            null
        )

        // 设置初始透明度为 0，准备淡入动画
        webView.alpha = 0f

        // 添加回原容器
        originalContainer.addView(webView)

        // 淡入动画
        webView.animate()
            .alpha(1f)
            .setDuration(200)
            .start()

        // 清除全屏标记
        if (fullscreenWebView == webView) {
            fullscreenWebView = null
            fullscreenBridge = null
        }

        Log.d(TAG, "Moved WebView back to original container with fade-in, instanceId=$instanceId")
    }

    /**
     * 清理所有资源
     */
    fun cleanup() {
        // 清理所有活跃的 WebView
        activeWebViews.forEach { info ->
            destroyWebView(info)
        }
        activeWebViews.clear()

        // 清理全屏 WebView
        cleanupFullscreen()

        _renderState.value = RenderState.Idle
        Log.d(TAG, "All WebViews cleaned up")
    }

    /**
     * 释放非可见的 WebView（内存压力时调用）
     * @param visibleWebViewIds 当前可见的 WebView ID 列表
     */
    fun releaseInactiveWebViews(visibleWebViewIds: Set<String>) {
        val toRemove = activeWebViews.filter { it.id !in visibleWebViewIds }
        toRemove.forEach { info ->
            destroyWebView(info)
            activeWebViews.remove(info)
        }
        Log.d(TAG, "Released ${toRemove.size} inactive WebViews, remaining: ${activeWebViews.size}")
    }

    /**
     * 获取当前活跃 WebView 数量
     */
    fun getActiveWebViewCount(): Int = activeWebViews.size

    /**
     * 获取当前活跃 WebView ID 列表
     */
    fun getActiveWebViewIds(): Set<String> = activeWebViews.map { it.id }.toSet()

    /**
     * 根据 ID 获取 WebView
     */
    fun getWebViewById(id: String): WebView? {
        return activeWebViews.find { it.id == id }?.webView
    }

    /**
     * 暂停所有 WebView（Activity onPause 时调用）
     */
    fun onPause() {
        activeWebViews.forEach { it.webView.onPause() }
        fullscreenWebView?.onPause()
    }

    /**
     * 恢复所有 WebView（Activity onResume 时调用）
     */
    fun onResume() {
        activeWebViews.forEach { it.webView.onResume() }
        fullscreenWebView?.onResume()
    }

    // ============ MCP Apps 工具通知方法 ============

    private val rendererGson = Gson()

    // R-04: 使用 MutableList 存储多个工具结果，避免覆盖丢失
    private val pendingToolResults = mutableMapOf<String, MutableList<Map<String, Any?>>>()

    // 主线程 Handler
    private val mainHandler = android.os.Handler(android.os.Looper.getMainLooper())

    /**
     * 通知 WebView 工具开始执行
     * @param serverId MCP 服务器 ID
     * @param arguments 工具调用参数
     */
    fun notifyToolInput(serverId: String, arguments: Map<String, Any?>) {
        Log.d(TAG, "notifyToolInput: serverId=$serverId, arguments=${arguments.keys}, activeWebViews=${activeWebViews.size}")
        val matchingViews = activeWebViews.filter { it.serverId == serverId }
        Log.d(TAG, "notifyToolInput: matchingViews count=${matchingViews.size}")
        // 确保在主线程调用 WebView 方法
        mainHandler.post {
            matchingViews.forEach { info ->
                info.bridge.notifyToolInput(arguments)
            }
        }
    }

    /**
     * 通知 WebView 工具执行结果
     * 只发送成功的结果，失败结果不发送（等待重试或最终失败时不渲染）
     * @param serverId MCP 服务器 ID
     * @param invokeResult MCP 工具执行结果
     */
    fun notifyToolResult(serverId: String, invokeResult: InvokeResult) {
        Log.d(TAG, "notifyToolResult: serverId=$serverId, success=${invokeResult.success}, activeWebViews=${activeWebViews.size}")

        // 构建 CallToolResult 格式
        val callToolResult: Map<String, Any?> = if (invokeResult.success) {
            // 成功时，从 result 中提取 content 数组
            val contentArray = invokeResult.result?.getAsJsonArray("content")?.map { element ->
                rendererGson.fromJson(element, Map::class.java)
            } ?: emptyList<Any>()

            mapOf(
                "content" to contentArray,
                "isError" to false
            )
        } else {
            // 失败时，构建错误 content
            mapOf(
                "content" to listOf(
                    mapOf("type" to "text", "text" to (invokeResult.error ?: "Unknown error"))
                ),
                "isError" to true
            )
        }

        val matchingViews = activeWebViews.filter { it.serverId == serverId }
        Log.d(TAG, "notifyToolResult: matchingViews count=${matchingViews.size}")

        if (matchingViews.isEmpty()) {
            // WebView 还未创建，缓存结果
            Log.d(TAG, "notifyToolResult: no active WebView, caching result for serverId=$serverId")
            // 只保留最后一个结果（覆盖之前的），避免重试时显示多个结果
            pendingToolResults[serverId] = mutableListOf(callToolResult)
        } else {
            // WebView 已存在，只发送成功的结果
            val isError = callToolResult["isError"] as? Boolean ?: false
            if (!isError) {
                // 确保在主线程调用 WebView 方法
                mainHandler.post {
                    matchingViews.forEach { info ->
                        info.bridge.notifyToolResult(callToolResult)
                    }
                }
            } else {
                Log.d(TAG, "notifyToolResult: error result, not sending to WebView (waiting for retry)")
            }
        }
    }

    /**
     * 发送缓存的工具结果到 WebView（在 WebView 初始化后调用）
     * 只发送最后一个成功的结果，失败的结果不渲染
     * @param serverId MCP 服务器 ID
     */
    fun sendPendingToolResult(serverId: String) {
        val pending = pendingToolResults.remove(serverId)
        if (pending != null && pending.isNotEmpty()) {
            // 只取最后一个结果
            val lastResult = pending.last()
            val isError = lastResult["isError"] as? Boolean ?: false

            if (!isError) {
                Log.d(TAG, "sendPendingToolResult: sending last successful result for serverId=$serverId")
                // 确保在主线程调用 WebView 方法
                mainHandler.post {
                    activeWebViews.filter { it.serverId == serverId }.forEach { info ->
                        info.bridge.notifyToolResult(lastResult)
                    }
                }
            } else {
                Log.d(TAG, "sendPendingToolResult: last result is error, not sending for serverId=$serverId")
            }
        }
    }
}