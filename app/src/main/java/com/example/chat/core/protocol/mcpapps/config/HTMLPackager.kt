package com.example.chat.core.protocol.mcpapps.config

import android.content.Context
import android.util.Log
import android.util.LruCache
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.jsoup.Jsoup
import org.jsoup.nodes.Document

/**
 * HTML 包装器
 *
 * 职责：
 * - 使用 Jsoup 安全地包装 HTML 内容（注入 CSP、CSS 变量、基础样式、Runtime 脚本）
 * - 维护包装后 HTML 缓存（避免重复 Jsoup 解析）
 */
object HTMLPackager {

    private const val TAG = "HTMLPackager"

    /**
     * P1-6: 简化缓存 — 因 assets 资源永不变化，LRU 缓存无需 TTL 或 stale-while-revalidate。
     * 旧版含 TTL 30min + WrappedHtmlEntry(timestamp)，但 assets 没有版本概念，
     * 缓存只等 evictAll / 内存压力清空，TTL 检查是无效的开销。
     * 仍然 5MB 上限避免缓存膨胀。
     */
    private val wrappedHtmlCache = object : LruCache<String, String>(5 * 1024 * 1024) {
        override fun sizeOf(key: String, value: String): Int = value.length * 2
    }

    /**
     * P1-7: mcp-components 文件内容缓存（morandi-pixel.css 609 行 + mcp-components.js 338 行）
     * assets 永不变化，首次读取后永久缓存直到进程重启或 onTrimMemory 清空。
     * 避免每次 wrap 都从 assets IO 读相同文件。
     */
    private val mcpComponentCache = mutableMapOf<String, String>()

    /**
     * HTML 净化策略
     *
     * v4 修复：完全放弃 HTML 标签移除。
     *
     * 原因：MCP 应用大量使用 inline scripts 通过 window.MCPApps API 渲染内容，
     * 移除 <script> 会导致整个界面无法渲染（白屏）。v1 (Safelist 白名单)、
     * v2 (黑名单 + form/iframe) 和 v3 (黑名单只剩 script/iframe) 都导致 MCP 应用
     * 界面破坏（仅剩标题、完全白屏等）。
     *
     * 防护交给 CSP（script-src 限制可执行来源，'unsafe-inline' 保留兼容性）。
     * 未来如需更严格防护，可引入 nonce-based CSP（需要为每个 app 生成随机 nonce）。
     */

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
     * @param html 原始 HTML 内容
     * @param context 用于加载 Runtime 脚本的 Context
     * @param baseUrl 基础 URL
     * @param enableZoom 是否启用缩放（全屏模式需要）
     * @param instanceId 实例 ID，为 null 时使用默认 origin（兼容旧行为）
     * @param hostContext Host 上下文配置，用于 CSS 变量注入
     * @param cacheKey 缓存键，为 null 时不缓存
     */
    suspend fun wrap(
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
            getCached(key)?.let {
                Log.d(TAG, "Wrapped HTML cache hit: $key")
                return it
            }
        }

        // 解析 HTML（v4：不再做任何标签移除，保留原样以兼容 MCP inline scripts）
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
        head.prependElement("meta")
            .attr("http-equiv", "Content-Security-Policy")
            .attr("content", CSPolicy.generate())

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
            .text(CSSGenerator.generateVariables(hostContext))

        // 5. 注入基础样式
        head.appendElement("style")
            .attr("data-mcp-css", "base")
            .text(CSSGenerator.generateBaseStyles())

        // 5.5 内联 MCP 通用组件（data-mcp-include）
        // HTML 中可写：
        //   <style data-mcp-include="mcp-components/morandi-pixel.css"></style>
        //   <script data-mcp-include="mcp-components/mcp-components.js"></script>
        // 这里扫描 head 和 body，把 include 标签替换为对应 assets 文件内容
        // P0-2: IO 部分走 Dispatchers.IO，避免阻塞 CPU 线程
        inlineMcpIncludes(doc, context)

        // 6. 注入 Runtime 脚本（替换 origin 占位符为实际 origin）
        // P0-2: Runtime 脚本 IO 走 Dispatchers.IO
        val origin = if (instanceId != null) RuntimeScriptProvider.originForInstance(instanceId).trimEnd('/')
                     else RuntimeScriptProvider.defaultOrigin()
        val runtimeScript = RuntimeScriptProvider.get(context)
        head.appendElement("script").text(
            runtimeScript.replace("__MCP_APPS_ORIGIN__", origin)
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
        cacheKey?.let { putCached(it, result) }

        return result
    }

    // ============ 缓存 API（供 MCPAppsConfig 门面转发） ============

    /**
     * 内联 MCP 通用组件：扫描 `data-mcp-include` 标签，从 assets 读取内容并原地替换。
     *
     * 用途：让 MCP App HTML 模块化引用通用 CSS/JS（莫兰迪像素风组件库等）。
     * 不依赖 WebView 加载额外资源（避免 baseURL 跨域问题）。
     *
     * 路径解析：
     * - `mcp-components/morandi-pixel.css` → `assets/mcp-components/morandi-pixel.css`（直接 assets 路径）
     * - 绝对路径（以 `/` 开头）去除前导 `/` 后作为 assets 路径
     *
     * 注意：HTML 自身已经位于 `assets/mcp-apps/xxx.html`，所以 `data-mcp-include` 写的是
     * 相对于 assets 根的路径（不是相对于 HTML 文件位置）。
     */
    private suspend fun inlineMcpIncludes(doc: Document, context: Context) {
        val includeAttrs = listOf("style[data-mcp-include]", "script[data-mcp-include]")
        includeAttrs.forEach { selector ->
            val elements = doc.select(selector)
            elements.forEach { el ->
                val rawPath = el.attr("data-mcp-include").trim()
                if (rawPath.isBlank()) {
                    el.remove()
                    return@forEach
                }
                // 直接作为 assets 路径（MCP 通用组件放在 assets/mcp-components/ 下）
                val assetPath = rawPath.removePrefix("/")
                // P1-7: 优先走进程级缓存（mcp-components 文件永不变化，避免重复 assets IO）
                val content = mcpComponentCache[assetPath] ?: withContext(Dispatchers.IO) {
                    try {
                        val text = context.assets.open(assetPath).bufferedReader().use { it.readText() }
                        mcpComponentCache[assetPath] = text
                        text
                    } catch (e: Exception) {
                        Log.e(TAG, "inlineMcpIncludes: failed to load asset '$assetPath' (raw='$rawPath')", e)
                        null
                    }
                } ?: run {
                    el.remove()
                    return@forEach
                }
                Log.d(TAG, "inlineMcpIncludes: inlined $assetPath (${content.length} chars)")
                val tagName = el.tagName()
                el.removeAttr("data-mcp-include")
                // 防御性转义：避免组件内容包含 "宿主标签结束字符串"（如 </style>、</script>）
                // 导致 Jsoup outerHtml 序列化后被 WebView 误解析
                val safeContent = if (tagName == "script") {
                    content.replace("</script", "<\\/script")
                } else {
                    content.replace("</style", "<\\/style")
                }
                if (tagName == "script") {
                    el.removeAttr("src")
                }
                el.text(safeContent)
            }
        }
    }

    // P1-6: 简化缓存 — 直接存储 String，无 TTL 检查
    fun getCached(cacheKey: String): String? = synchronized(wrappedHtmlCache) {
        wrappedHtmlCache.get(cacheKey)
    }

    fun putCached(cacheKey: String, html: String) {
        synchronized(wrappedHtmlCache) { wrappedHtmlCache.put(cacheKey, html) }
    }

    fun clearCache() {
        synchronized(wrappedHtmlCache) { wrappedHtmlCache.evictAll() }
        // P1-7: 同步清除 mcp-components 缓存（防止内存压力下残留）
        mcpComponentCache.clear()
    }

    /**
     * 删除单个 wrappedHtmlCache 条目（联动清理）
     * @param cacheKey 格式: serverId:uiUri:embed 或 serverId:uiUri:zoom
     */
    fun removeCached(cacheKey: String) {
        synchronized(wrappedHtmlCache) {
            wrappedHtmlCache.remove(cacheKey)
        }
    }
}
