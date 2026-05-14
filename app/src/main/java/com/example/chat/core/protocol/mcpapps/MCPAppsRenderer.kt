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

    // 活跃的 WebView 列表（按创建顺序）
    private val activeWebViews = mutableListOf<WebViewInfo>()

    // 全屏 WebView（单独管理，不参与池化）
    private var fullscreenWebView: WebView? = null
    private var fullscreenBridge: MCPAppsBridge? = null

    /**
     * WebView 信息封装
     */
    data class WebViewInfo(
        val id: String,
        val webView: WebView,
        val bridge: MCPAppsBridge,
        val serverId: String,
        val uiUri: String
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
     */
    fun createEmbeddedWebView(
        container: FrameLayout,
        serverId: String,
        uiUri: String,
        width: Int = FrameLayout.LayoutParams.MATCH_PARENT,
        height: Int = FrameLayout.LayoutParams.WRAP_CONTENT
    ): WebView {
        // 内存优化：超过限制时销毁最旧的 WebView
        while (activeWebViews.size >= MAX_ACTIVE_WEBVIEWS) {
            val oldest = activeWebViews.removeAt(0)
            destroyWebView(oldest)
            Log.d(TAG, "Destroyed oldest WebView to limit memory, remaining: ${activeWebViews.size}")
        }

        val webViewId = UUID.randomUUID().toString()
        val density = context.resources.displayMetrics.density

        val webView = WebView(context).apply {
            // 设置初始高度为屏幕宽度
            val screenWidth = context.resources.displayMetrics.widthPixels
            val initialHeight = screenWidth

            layoutParams = FrameLayout.LayoutParams(width, initialHeight)
            Log.d(TAG, "Initial WebView height: ${initialHeight}px (screen width: ${screenWidth}px)")
        }

        val bridge = setupWebView(webView, serverId)
        container.addView(webView)

        loadUIResource(webView, serverId, uiUri)

        val info = WebViewInfo(
            id = webViewId,
            webView = webView,
            bridge = bridge,
            serverId = serverId,
            uiUri = uiUri
        )
        activeWebViews.add(info)

        Log.d(TAG, "Created WebView $webViewId, total active: ${activeWebViews.size}")
        return webView
    }

    /**
     * 创建全屏 WebView
     * 用于显示完整的交互式 UI
     */
    fun createFullscreenWebView(
        serverId: String,
        uiUri: String
    ): WebView {
        // 先清理之前的全屏 WebView
        cleanupFullscreen()

        val webView = WebView(context).apply {
            layoutParams = FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT
            )
        }

        fullscreenBridge = setupWebView(webView, serverId)
        loadUIResource(webView, serverId, uiUri)

        fullscreenWebView = webView

        Log.d(TAG, "Created fullscreen WebView")
        return webView
    }

    /**
     * 配置 WebView
     * @return 创建的 MCPAppsBridge 实例
     */
    private fun setupWebView(webView: WebView, serverId: String): MCPAppsBridge {
        // 应用安全配置
        MCPAppsConfig.configureWebView(webView)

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

                // 获取内容尺寸并调整 WebView 高度
                view?.evaluateJavascript(
                    "(function() { " +
                    "var body = document.body, html = document.documentElement; " +
                    "var width = Math.max(body.scrollWidth, body.offsetWidth, html.clientWidth, html.scrollWidth, html.offsetWidth); " +
                    "var height = Math.max(body.scrollHeight, body.offsetHeight, html.clientHeight, html.scrollHeight, html.offsetHeight); " +
                    "return width + ',' + height; " +
                    "})();"
                ) { result ->
                    try {
                        val parts = result.replace("\"", "").split(",")
                        if (parts.size == 2) {
                            val contentWidth = parts[0].toFloat()
                            val contentHeight = parts[1].toFloat()

                            if (contentWidth > 0 && contentHeight > 0) {
                                // 获取 WebView 实际显示宽度
                                val viewWidth = view.width
                                // 根据宽度比例计算高度
                                val scale = viewWidth.toFloat() / contentWidth
                                val scaledHeight = (contentHeight * scale).toInt()

                                // 加上一些 padding
                                val finalHeight = scaledHeight + 20

                                view.post {
                                    view.layoutParams = view.layoutParams.apply {
                                        this.height = finalHeight
                                    }
                                    Log.d(TAG, "Adjusted WebView: content=${contentWidth}x${contentHeight}, view=$viewWidth, scaled height=$finalHeight")
                                }
                            }
                        }
                    } catch (e: Exception) {
                        Log.e(TAG, "Failed to parse size: $result", e)
                    }
                }
            }

            override fun onReceivedError(view: WebView?, errorCode: Int, description: String?, failingUrl: String?) {
                super.onReceivedError(view, errorCode, description, failingUrl)
                Log.e(TAG, "WebView error: $description")
                _renderState.value = RenderState.Error(description ?: "Unknown error")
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
    private fun loadUIResource(webView: WebView, serverId: String, uiUri: String) {
        _renderState.value = RenderState.Loading(uiUri)

        scope.launch {
            try {
                val resource = mcpManager.fetchUIResource(serverId, uiUri)

                if (resource == null) {
                    withContext(Dispatchers.Main) {
                        _renderState.value = RenderState.Error("Failed to fetch UI resource")
                        loadErrorPage(webView, "无法加载 UI 资源")
                    }
                    return@launch
                }

                // 检查 MIME 类型
                if (!resource.mimeType.contains("text/html", ignoreCase = true)) {
                    withContext(Dispatchers.Main) {
                        _renderState.value = RenderState.Error("Invalid MIME type: ${resource.mimeType}")
                        loadErrorPage(webView, "不支持的资源类型")
                    }
                    return@launch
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
                    return@launch
                }

                // 包装 HTML 内容
                val wrappedHtml = MCPAppsConfig.wrapHTMLContent(htmlContent)

                withContext(Dispatchers.Main) {
                    webView.loadDataWithBaseURL(
                        "https://mcp-apps.local/",  // 基础 URL
                        wrappedHtml,
                        "text/html",
                        "UTF-8",
                        null
                    )
                }
            } catch (e: Exception) {
                Log.e(TAG, "Failed to load UI resource", e)
                withContext(Dispatchers.Main) {
                    _renderState.value = RenderState.Error(e.message ?: "Unknown error")
                    loadErrorPage(webView, "加载失败: ${e.message}")
                }
            }
        }
    }

    /**
     * 发送消息到 WebView
     */
    private fun sendToWebView(webView: WebView, json: String) {
        val escapedJson = json.replace("'", "\\'").replace("\n", "\\n")
        val js = "window.postMessage($escapedJson, '*');"
        webView.evaluateJavascript(js, null)
    }

    /**
     * 加载错误页面
     */
    private fun loadErrorPage(webView: WebView, message: String) {
        val errorHtml = """
            <!DOCTYPE html>
            <html>
            <head>
                <meta charset="UTF-8">
                <meta name="viewport" content="width=device-width, initial-scale=1.0">
                <style>
                    body {
                        display: flex;
                        justify-content: center;
                        align-items: center;
                        height: 100vh;
                        margin: 0;
                        background: #f5f5f5;
                    }
                    .error {
                        text-align: center;
                        padding: 20px;
                    }
                    .icon { font-size: 48px; margin-bottom: 16px; }
                    .message { font-size: 14px; color: #666; }
                </style>
            </head>
            <body>
                <div class="error">
                    <div class="icon">⚠️</div>
                    <div class="message">$message</div>
                </div>
            </body>
            </html>
        """.trimIndent()

        webView.loadDataWithBaseURL(null, errorHtml, "text/html", "UTF-8", null)
    }

    /**
     * 打开外部链接
     */
    private fun openExternalLink(url: String) {
        try {
            val intent = Intent(Intent.ACTION_VIEW, url.toUri())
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
     * 销毁单个 WebView
     */
    private fun destroyWebView(info: WebViewInfo) {
        info.bridge.notifyResourceTeardown()
        info.webView.apply {
            removeJavascriptInterface("MCPAppsHost")
            loadUrl("about:blank")
            // 从父容器移除
            (parent as? FrameLayout)?.removeView(this)
            destroy()
        }
    }

    /**
     * 清理全屏 WebView
     */
    fun cleanupFullscreen() {
        fullscreenBridge?.notifyResourceTeardown()
        fullscreenWebView?.let { webView ->
            webView.removeJavascriptInterface("MCPAppsHost")
            webView.loadUrl("about:blank")
            (webView.parent as? FrameLayout)?.removeView(webView)
            webView.destroy()
        }
        fullscreenWebView = null
        fullscreenBridge = null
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
}