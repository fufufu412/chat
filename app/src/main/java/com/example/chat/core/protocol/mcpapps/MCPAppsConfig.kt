package com.example.chat.core.protocol.mcpapps

import android.content.Context
import android.util.Log
import android.util.LruCache
import android.view.View
import android.webkit.WebSettings
import android.webkit.WebView
import org.jsoup.Jsoup
import org.jsoup.nodes.Document

/**
 * MCP Apps WebView 配置与安全策略
 *
 * 使用 Jsoup 进行安全的 HTML DOM 操作，避免字符串拼接导致的问题
 *
 * 性能优化：
 * - 包装后 HTML 缓存：避免重复 Jsoup 解析（P0）
 * - Runtime 脚本缓存：避免重复生成 900 行 JS（P0）
 */
object MCPAppsConfig {

    private const val TAG = "MCPAppsConfig"

    /**
     * 默认 origin（无 instanceId 时使用）
     */
    private const val DEFAULT_ORIGIN = "https://mcp-apps.local"

    // ============ 包装后 HTML 缓存（P0 优化） ============

    /**
     * 包装后 HTML 缓存
     * 避免对同一资源重复执行 Jsoup.parse + outerHtml
     * 缓存上限 5MB，TTL 30 分钟（与 MCPAppsUICache 新鲜期对齐）
     */
    private val wrappedHtmlCache = object : LruCache<String, WrappedHtmlEntry>(5 * 1024 * 1024) {
        override fun sizeOf(key: String, value: WrappedHtmlEntry): Int =
            value.wrappedHtml.length * 2
    }

    private data class WrappedHtmlEntry(
        val wrappedHtml: String,
        val timestamp: Long = System.currentTimeMillis()
    )

    private const val WRAPPED_HTML_TTL_MS = 30 * 60 * 1000L

    fun getWrappedHtml(cacheKey: String): String? {
        synchronized(wrappedHtmlCache) {
            val entry = wrappedHtmlCache.get(cacheKey) ?: return null
            if (System.currentTimeMillis() - entry.timestamp > WRAPPED_HTML_TTL_MS) {
                wrappedHtmlCache.remove(cacheKey)
                return null
            }
            return entry.wrappedHtml
        }
    }

    fun putWrappedHtml(cacheKey: String, html: String) {
        synchronized(wrappedHtmlCache) {
            wrappedHtmlCache.put(cacheKey, WrappedHtmlEntry(html))
        }
    }

    fun clearWrappedHtmlCache() {
        synchronized(wrappedHtmlCache) { wrappedHtmlCache.evictAll() }
    }

    /**
     * 删除单个 wrappedHtmlCache 条目（联动清理）
     * @param cacheKey 格式: serverId:uiUri:embed 或 serverId:uiUri:zoom
     */
    fun removeWrappedHtml(cacheKey: String) {
        synchronized(wrappedHtmlCache) {
            wrappedHtmlCache.remove(cacheKey)
        }
    }

    // ============ Runtime 脚本缓存（P0 优化） ============

    @Volatile
    private var cachedRuntimeScript: String? = null

    /**
     * 获取缓存的 Runtime 脚本
     * 首次调用时从 assets/mcp-apps/runtime.js 读取并缓存，后续直接返回
     */
    fun getRuntimeScript(context: Context): String {
        return cachedRuntimeScript ?: synchronized(this) {
            cachedRuntimeScript ?: run {
                val script = try {
                    context.assets.open("mcp-apps/runtime.js")
                        .bufferedReader().use { it.readText() }
                } catch (e: Exception) {
                    Log.e(TAG, "Failed to load runtime.js from assets", e)
                    "// runtime.js not found"
                }
                script.also { cachedRuntimeScript = it }
            }
        }
    }

    /**
     * 将 instanceId 编码为 RFC 1123 兼容的 hostname
     * 使用 hex 编码，保证不含非法字符（下划线、特殊符号等）
     */
    private fun toOriginHostname(instanceId: String): String {
        val hex = instanceId.toByteArray(Charsets.UTF_8).joinToString("") { "%02x".format(it) }
        return "mcpapp-$hex.internal"
    }

    /**
     * 根据 instanceId 生成唯一 origin
     * @param instanceId 实例 ID，用于隔离 localStorage
     * @return 唯一 origin URL（如 "https://mcpapp-<hex>.internal/"）
     */
    fun originForInstance(instanceId: String): String {
        return "https://${toOriginHostname(instanceId)}/"
    }

    /**
     * 配置 WebView 安全设置
     * @param enableZoom 是否启用缩放（全屏模式需要）
     */
    fun configureWebView(webView: WebView, enableZoom: Boolean = false) {
        webView.settings.apply {
            // 基础设置
            javaScriptEnabled = true
            domStorageEnabled = true
            databaseEnabled = true

            // 安全设置
            allowFileAccess = false
            allowFileAccessFromFileURLs = false
            allowUniversalAccessFromFileURLs = false
            allowContentAccess = false

            // 禁用自动打开窗口
            javaScriptCanOpenWindowsAutomatically = false
            setSupportMultipleWindows(false)

            // 缓存设置
            // 使用 LOAD_DEFAULT 允许 WebView 使用 HTTP 缓存
            // 内嵌资源通过 loadDataWithBaseURL 加载，不受 HTTP 缓存影响
            // 外部 CDN 资源（如 React、Tailwind）可以缓存，减少网络请求
            cacheMode = WebSettings.LOAD_DEFAULT

            // 混合内容模式
            mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW

            // User Agent
            userAgentString = "MCP-Apps-Android/1.0"

            // 缩放支持（全屏模式启用）
            if (enableZoom) {
                setSupportZoom(true)
                builtInZoomControls = true
                displayZoomControls = false  // 隐藏缩放按钮，只保留手势
            }

            // 提升渲染优先级
            setRenderPriority(WebSettings.RenderPriority.HIGH)
        }

        // 关键：启用硬件加速层，将 WebView 合成交给 GPU RenderThread
        // 这样即使主线程被其他操作阻塞，WebView 渲染也不会丢帧
        webView.setLayerType(View.LAYER_TYPE_HARDWARE, null)

        // 禁用 WebView 滚动
        webView.isVerticalScrollBarEnabled = false
        webView.isHorizontalScrollBarEnabled = false
        webView.overScrollMode = View.OVER_SCROLL_NEVER

        webView.setInitialScale(100)
    }

    /**
     * 生成 CSP 内容（不含 meta 标签）
     * CF-02: 允许外部字体加载，支持 MCP App 使用 Google Fonts 等 CDN
     *
     * 注意：动态 import() 需要：
     * - script-src 允许模块加载的域名
     * - connect-src 允许模块 URL（因为 import() 本质是 fetch）
     */
    private fun generateCSPContent(): String {
        return """
            default-src 'self' 'unsafe-inline' 'unsafe-eval' blob: data:;
            img-src 'self' data: blob: https: http:;
            media-src 'self' blob: data: https: http:;
            connect-src 'self' https: http: wss: ws:;
            font-src 'self' data: https://fonts.googleapis.com https://fonts.gstatic.com https:;
            style-src 'self' 'unsafe-inline' https://fonts.googleapis.com https:;
            script-src 'self' 'unsafe-inline' 'unsafe-eval' blob: data: https:;
        """.trimIndent().replace("\n", " ").replace("\\s+".toRegex(), " ")
    }

    /**
     * Host 上下文配置
     * 用于注入 CSS 变量，让 MCP App 适配 Host 环境
     */
    data class HostContext(
        val safeAreaTop: Int = 0,
        val safeAreaBottom: Int = 0,
        val safeAreaLeft: Int = 0,
        val safeAreaRight: Int = 0,
        val colorScheme: String = "light",  // "light" or "dark"
        val fontScale: Float = 1.0f,
        val viewportWidth: Int = 0,
        val viewportHeight: Int = 0
    )

    /**
     * 生成 CSS 变量（Host 上下文）
     *
     * 允许 MCP App 使用 CSS 变量适配 Host 环境：
     * --mcp-safe-area-top/bottom：安全区域（刘海屏、底部手势栏）
     * --mcp-theme-color：主题色（深色/浅色模式）
     * --mcp-font-scale：字体缩放比例（无障碍）
     * --mcp-viewport-width/height：WebView 尺寸
     */
    private fun generateCSSVariables(hostContext: HostContext): String {
        val bgPrimary = if (hostContext.colorScheme == "dark") "#1a1a1a" else "#ffffff"
        val bgSecondary = if (hostContext.colorScheme == "dark") "#2d2d2d" else "#f5f5f5"
        val textPrimary = if (hostContext.colorScheme == "dark") "#ffffff" else "#1a1a1a"
        val textSecondary = if (hostContext.colorScheme == "dark") "#b3b3b3" else "#666666"

        return """
            :root {
                /* 安全区域（适配刘海屏、底部手势栏） */
                --mcp-safe-area-top: ${hostContext.safeAreaTop}px;
                --mcp-safe-area-bottom: ${hostContext.safeAreaBottom}px;
                --mcp-safe-area-left: ${hostContext.safeAreaLeft}px;
                --mcp-safe-area-right: ${hostContext.safeAreaRight}px;

                /* 主题色（支持深色/浅色模式） */
                --mcp-color-scheme: ${hostContext.colorScheme};
                --mcp-bg-primary: $bgPrimary;
                --mcp-bg-secondary: $bgSecondary;
                --mcp-text-primary: $textPrimary;
                --mcp-text-secondary: $textSecondary;

                /* 字体缩放（支持无障碍大字体） */
                --mcp-font-scale: ${hostContext.fontScale};

                /* WebView 尺寸（供 Container Queries 使用） */
                --mcp-viewport-width: ${hostContext.viewportWidth}px;
                --mcp-viewport-height: ${hostContext.viewportHeight}px;
            }

            /* 自动适配系统深色模式 */
            @media (prefers-color-scheme: dark) {
                :root:not([data-mcp-theme="light"]) {
                    --mcp-color-scheme: dark;
                    --mcp-bg-primary: #1a1a1a;
                    --mcp-bg-secondary: #2d2d2d;
                    --mcp-text-primary: #ffffff;
                    --mcp-text-secondary: #b3b3b3;
                }
            }
        """.trimIndent()
    }

    /**
     * 生成基础样式（改进版）
     *
     * 改进点：
     * 1. 移除对 dialog/popup 的 transform: none !important，保留动画效果
     * 2. 弹窗使用 fixed 定位突破容器限制
     * 3. 下拉菜单保持 transform，但限制最大高度
     */
    private fun generateBaseStyles(): String {
        return """
            * { box-sizing: border-box; }
            html, body {
                margin: 0;
                padding: 0;
                font-family: -apple-system, BlinkMacSystemFont, 'Segoe UI', Roboto, sans-serif;
                -webkit-font-smoothing: antialiased;
                width: 100%;
                height: 100%;
                /* 允许内容溢出，确保弹窗/下拉菜单可见 */
                overflow: auto;
            }

            /* GPU 合成层优化：仅对明确需要动画的元素设置 */
            .loading, .spinner, .animate {
                will-change: transform, opacity;
            }

            /* 弹窗安全区：使用 fixed 定位突破 WebView 高度限制 */
            [data-mcp-portal],
            [role="dialog"]:not([data-mcp-inline]),
            [role="alertdialog"]:not([data-mcp-inline]),
            .modal:not(.inline-modal),
            .dialog:not(.inline-dialog) {
                position: fixed !important;
                z-index: 9999 !important;
            }

            /* 弹窗背景遮罩 */
            .modal-backdrop,
            .dialog-backdrop,
            [data-mcp-backdrop] {
                position: fixed !important;
                inset: 0 !important;
                z-index: 9998 !important;
                background: rgba(0, 0, 0, 0.5);
            }

            /* 下拉菜单：限制最大高度，防止超出视口 */
            .dropdown-menu,
            .popover,
            [data-mcp-dropdown] {
                max-height: calc(100vh - 100px);
                overflow-y: auto;
            }

            /* P2 修复：弹窗遮罩层需要覆盖整个视口 */
            .modal-mask {
                position: fixed !important;
                inset: 0 !important;
                z-index: 9998 !important;
                justify-content: center !important;
                align-items: center !important;
                background: rgba(0, 0, 0, 0.55) !important;
                overflow-y: auto !important;
            }

            /* P2 修复：确保 hidden 类能正常隐藏弹窗 */
            .modal-mask.hidden {
                display: none !important;
            }

            /* P2 修复：弹窗内容区域 */
            .modal-box {
                position: relative !important;
                z-index: 9999 !important;
                max-height: 80vh !important;
                overflow-y: auto !important;
            }

            /* P2 修复：搜索结果网格 - 确保两列布局 */
            .search-results-grid {
                display: grid !important;
                grid-template-columns: 1fr 1fr !important;
                gap: 10px !important;
            }

            /* P2 修复：搜索结果卡片 - 确保水平排列 */
            .search-result-card {
                display: flex !important;
                flex-direction: row !important;
                align-items: stretch !important;
            }

            /* Container Queries 支持 */
            [data-mcp-container] {
                container-type: inline-size;
                container-name: mcp-app;
            }

            @container mcp-app (max-width: 300px) {
                [data-mcp-compact] {
                    flex-direction: column;
                }
            }
        """.trimIndent()
    }

    /**
     * 使用 Jsoup 安全地包装 HTML 内容
     *
     * 确保：
     * 1. 完整的 HTML 文档结构
     * 2. CSP meta 标签正确插入到 <head> 内
     * 3. Runtime 脚本正确注入（含唯一 origin，用于隔离 localStorage）
     * 4. CSS 变量注入（Host 上下文）
     * 5. 基础样式注入
     *
     * @param enableZoom 是否启用缩放（全屏模式需要）
     * @param instanceId 实例 ID，为 null 时使用默认 origin（兼容旧行为）
     * @param hostContext Host 上下文配置，用于 CSS 变量注入
     */
    fun wrapHTMLContent(
        html: String,
        context: Context,
        baseUrl: String = "about:blank",
        enableZoom: Boolean = false,
        instanceId: String? = null,
        hostContext: HostContext = HostContext(),
        cacheKey: String? = null
    ): String {
        // P0 优化：优先查缓存，避免重复 Jsoup 解析
        cacheKey?.let { key ->
            getWrappedHtml(key)?.let {
                Log.d(TAG, "Wrapped HTML cache hit: $key")
                return it
            }
        }

        // 使用 Jsoup 解析 HTML
        val doc: Document = try {
            Jsoup.parse(html, baseUrl)
        } catch (e: Exception) {
            // 解析失败，创建空文档
            Jsoup.parse("", baseUrl)
        }

        // 确保 <head> 存在
        var head = doc.head()
        if (head == null) {
            // 如果没有 head，创建一个
            doc.prependElement("head")
            head = doc.head()
        }

        // 1. 注入 CSP meta 标签到 <head> 开头
        val cspMeta = head.prependElement("meta")
            .attr("http-equiv", "Content-Security-Policy")
            .attr("content", generateCSPContent())

        // 2. 注入 charset meta（如果不存在）
        if (head.select("meta[charset]").isEmpty() && head.select("meta[http-equiv=Content-Type]").isEmpty()) {
            head.prependElement("meta").attr("charset", "UTF-8")
        }

        // 3. 注入 viewport meta（如果不存在）
        //    追加 interactive-widget=resizes-content：Chrome 84+ WebView 会在软键盘弹出时
        //    把可视视口缩到键盘上方，CSS 中 100dvh / sticky 定位的输入框可以正确响应。
        //    旧的 WebView 忽略该字段，行为保持不变。
        if (head.select("meta[name=viewport]").isEmpty()) {
            val viewportContent = if (enableZoom) {
                // 全屏模式：允许用户缩放
                "width=device-width, initial-scale=1.0, minimum-scale=0.5, maximum-scale=3.0, user-scalable=yes, interactive-widget=resizes-content"
            } else {
                // 内嵌模式：禁止缩放，保持固定尺寸
                "width=device-width, initial-scale=1.0, maximum-scale=1.0, user-scalable=no, interactive-widget=resizes-content"
            }
            head.appendElement("meta")
                .attr("name", "viewport")
                .attr("content", viewportContent)
        }

        // 4. 注入 CSS 变量（Host 上下文）
        head.appendElement("style")
            .attr("data-mcp-css", "variables")
            .text(generateCSSVariables(hostContext))

        // 5. 注入基础样式（使用改进版）
        head.appendElement("style")
            .attr("data-mcp-css", "base")
            .text(generateBaseStyles())

        // 6. 注入 Runtime 脚本（替换 origin 占位符为实际 origin）
        // 从 assets/mcp-apps/runtime.js 读取（首次会缓存）
        val origin = if (instanceId != null) "https://${toOriginHostname(instanceId)}" else DEFAULT_ORIGIN
        head.appendElement("script").text(
            getRuntimeScript(context).replace("__MCP_APPS_ORIGIN__", origin)
        )

        // 确保 <body> 存在
        if (doc.body() == null) {
            doc.appendElement("body")
        }

        // 设置文档类型声明
        doc.outputSettings()
            .syntax(Document.OutputSettings.Syntax.html)
            .prettyPrint(false)

        val result = doc.outerHtml()

        // P0 优化：写入缓存
        cacheKey?.let { key ->
            putWrappedHtml(key, result)
            Log.d(TAG, "Wrapped HTML cached: $key, size=${result.length}")
        }

        return result
    }
}
