package com.example.chat.core.protocol.mcpapps.config

import android.content.Context
import android.util.Log
import android.util.LruCache
import org.jsoup.Jsoup
import org.jsoup.nodes.Document
import org.jsoup.safety.Safelist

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

    /**
     * HTML 净化白名单
     *
     * 允许大多数 HTML 元素和属性（结构、格式、链接、图片、列表、表格），
     * 但阻止：
     * - <script> 标签（宿主已注入 runtime 脚本，MCP 应用不应自行执行脚本）
     * - on* 事件处理器（onclick、onerror 等 XSS 常见入口）—— 在 wrap() 中通过 DOM
     *   遍历手动删除（Jsoup Safelist.removeAttributes 不支持通配符）
     *
     * 与 CSP 配合形成双重防护：CSP 限制内联脚本，Safelist 直接移除脚本标签。
     */
    private val htmlSafelist: Safelist = Safelist.relaxed()
        .removeTags("script", "iframe", "object", "embed", "form")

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
    fun wrap(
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

        // 净化 HTML 输入：移除 <script> 标签和 on* 事件处理器，防止 XSS
        // 双重防护：CSP 限制内联脚本，Safelist 直接移除脚本标签
        val safeHtml = try {
            Jsoup.clean(html, baseUrl, htmlSafelist)
        } catch (e: Exception) {
            Log.e(TAG, "HTML cleaning failed, using empty HTML", e)
            ""
        }

        // 使用 Jsoup 解析 HTML
        val doc: Document = try {
            Jsoup.parse(safeHtml, baseUrl)
        } catch (e: Exception) {
            // 解析失败，创建空文档
            Jsoup.parse("", baseUrl)
        }

        // Post-clean：移除所有 on* 事件处理器属性（Safelist 不支持通配符）
        // 遍历所有元素，删除 onclick/onload/onerror/onmouseover 等属性
        doc.getAllElements().forEach { element ->
            element.attributes().forEach { attr ->
                if (attr.key.startsWith("on", ignoreCase = true)) {
                    element.removeAttr(attr.key)
                }
            }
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

        // 6. 注入 Runtime 脚本（替换 origin 占位符为实际 origin）
        val origin = if (instanceId != null) RuntimeScriptProvider.originForInstance(instanceId).trimEnd('/')
                     else RuntimeScriptProvider.defaultOrigin()
        head.appendElement("script").text(
            RuntimeScriptProvider.get(context).replace("__MCP_APPS_ORIGIN__", origin)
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

    fun getCached(cacheKey: String): String? {
        synchronized(wrappedHtmlCache) {
            val entry = wrappedHtmlCache.get(cacheKey) ?: return null
            if (System.currentTimeMillis() - entry.timestamp > WRAPPED_HTML_TTL_MS) {
                wrappedHtmlCache.remove(cacheKey)
                return null
            }
            return entry.wrappedHtml
        }
    }

    fun putCached(cacheKey: String, html: String) {
        synchronized(wrappedHtmlCache) {
            wrappedHtmlCache.put(cacheKey, WrappedHtmlEntry(html))
        }
    }

    fun clearCache() {
        synchronized(wrappedHtmlCache) { wrappedHtmlCache.evictAll() }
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
