package com.example.chat.core.protocol.mcpapps

import android.content.Context
import android.webkit.WebView
import com.example.chat.core.protocol.mcpapps.config.CSSGenerator
import com.example.chat.core.protocol.mcpapps.config.CSPolicy
import com.example.chat.core.protocol.mcpapps.config.HTMLPackager
import com.example.chat.core.protocol.mcpapps.config.HostContext
import com.example.chat.core.protocol.mcpapps.config.RuntimeScriptProvider
import com.example.chat.core.protocol.mcpapps.config.WebViewConfigurator

/**
 * MCP Apps 配置门面
 *
 * 委托到以下职责单一的对象：
 * - WebViewConfigurator：WebView 安全/渲染配置
 * - CSPolicy：CSP 策略
 * - CSSGenerator：CSS 变量与基础样式（HostContext 也在此定义）
 * - HTMLPackager：HTML 包装 + 缓存
 * - RuntimeScriptProvider：Runtime 脚本加载 + origin 生成
 *
 * 保留此类作为门面，确保现有调用方（MCPAppsRenderer、MCPAppsWebViewPool、MCPAppsUICache）
 * 的公共 API 完全不变。
 */
object MCPAppsConfig {

    // ============ WebView 配置 ============

    fun configureWebView(webView: WebView, enableZoom: Boolean = false) {
        WebViewConfigurator.configure(webView, enableZoom)
    }

    // ============ Runtime 脚本 ============

    suspend fun getRuntimeScript(context: Context): String = RuntimeScriptProvider.get(context)

    fun originForInstance(instanceId: String): String = RuntimeScriptProvider.originForInstance(instanceId)

    // ============ Wrapped HTML 缓存 ============

    fun getWrappedHtml(cacheKey: String): String? = HTMLPackager.getCached(cacheKey)

    fun putWrappedHtml(cacheKey: String, html: String) = HTMLPackager.putCached(cacheKey, html)

    fun clearWrappedHtmlCache() = HTMLPackager.clearCache()

    fun removeWrappedHtml(cacheKey: String) = HTMLPackager.removeCached(cacheKey)

    // ============ HTML 包装 ============

    suspend fun wrapHTMLContent(
        html: String,
        context: Context,
        baseUrl: String = "about:blank",
        enableZoom: Boolean = false,
        instanceId: String? = null,
        hostContext: HostContext = HostContext(),
        cacheKey: String? = null
    ): String = HTMLPackager.wrap(html, context, baseUrl, enableZoom, instanceId, hostContext, cacheKey)
}
