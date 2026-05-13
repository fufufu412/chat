package com.example.chat.core.protocol.mcpapps

import android.webkit.WebSettings
import android.webkit.WebView
import org.jsoup.Jsoup
import org.jsoup.nodes.Document

/**
 * MCP Apps WebView 配置与安全策略
 *
 * 使用 Jsoup 进行安全的 HTML DOM 操作，避免字符串拼接导致的问题
 */
object MCPAppsConfig {

    /**
     * 配置 WebView 安全设置
     */
    fun configureWebView(webView: WebView) {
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
            cacheMode = WebSettings.LOAD_NO_CACHE

            // 混合内容模式
            mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW

            // User Agent
            userAgentString = "MCP-Apps-Android/1.0"
        }

        webView.setInitialScale(100)
    }

    /**
     * 生成 CSP 内容（不含 meta 标签）
     */
    private fun generateCSPContent(): String {
        return """
            default-src 'self' 'unsafe-inline' 'unsafe-eval' blob: data:;
            img-src 'self' data: blob: https: http:;
            connect-src 'self' https: http: wss: ws:;
            font-src 'self' data:;
            style-src 'self' 'unsafe-inline';
            script-src 'self' 'unsafe-inline' 'unsafe-eval' blob:;
        """.trimIndent().replace("\n", " ").replace("\\s+".toRegex(), " ")
    }

    /**
     * 注入 MCP Apps 运行时脚本
     * 返回 JavaScript 代码字符串
     */
    private fun generateRuntimeScript(): String {
        return """
            (function() {
                'use strict';

                // MCP Apps Runtime API
                window.MCPApps = {
                    _callbacks: new Map(),
                    _requestId: 0,

                    // 调用 MCP 工具
                    callTool: function(toolName, args) {
                        var self = this;
                        return new Promise(function(resolve, reject) {
                            var id = 'req-' + Date.now() + '-' + (++self._requestId);

                            var callback = function(event) {
                                if (event.data && event.data.id === id) {
                                    window.removeEventListener('message', callback);
                                    if (event.data.error) {
                                        reject(new Error(event.data.error.message || 'Tool call failed'));
                                    } else {
                                        resolve(event.data.result);
                                    }
                                }
                            };

                            window.addEventListener('message', callback);

                            window.MCPAppsHost.postMessage(JSON.stringify({
                                jsonrpc: '2.0',
                                id: id,
                                method: 'tools/call',
                                params: { name: toolName, arguments: args || {} }
                            }));

                            // 30秒超时
                            setTimeout(function() {
                                window.removeEventListener('message', callback);
                                reject(new Error('Tool call timeout'));
                            }, 30000);
                        });
                    },

                    // 发送 UI 消息
                    sendMessage: function(type, data) {
                        window.MCPAppsHost.postMessage(JSON.stringify({
                            jsonrpc: '2.0',
                            method: 'ui/message',
                            params: { type: type, data: data || {} }
                        }));
                    },

                    // 打开外部链接
                    openLink: function(url) {
                        window.MCPAppsHost.postMessage(JSON.stringify({
                            jsonrpc: '2.0',
                            method: 'ui/open-link',
                            params: { url: url }
                        }));
                    },

                    // 日志输出
                    log: function(message) {
                        if (window.MCPAppsHost && window.MCPAppsHost.log) {
                            window.MCPAppsHost.log(String(message));
                        }
                    }
                };

                // 兼容接口
                window.mcpPostMessage = function(message) {
                    window.MCPAppsHost.postMessage(JSON.stringify(message));
                };

                // 标记 Runtime 已加载
                window.__MCP_APPS_RUNTIME__ = true;

                console.log('[MCP Apps] Runtime loaded');
            })();
        """
    }

    /**
     * 使用 Jsoup 安全地包装 HTML 内容
     *
     * 确保：
     * 1. 完整的 HTML 文档结构
     * 2. CSP meta 标签正确插入到 <head> 内
     * 3. Runtime 脚本正确注入
     * 4. 基础样式注入
     */
    fun wrapHTMLContent(html: String, baseUrl: String = "about:blank"): String {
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
        if (head.select("meta[name=viewport]").isEmpty()) {
            head.appendElement("meta")
                .attr("name", "viewport")
                .attr("content", "width=device-width, initial-scale=1.0, maximum-scale=1.0, user-scalable=no")
        }

        // 4. 注入基础样式
        head.appendElement("style").text("""
            * { box-sizing: border-box; }
            body {
                margin: 0;
                padding: 0;
                font-family: -apple-system, BlinkMacSystemFont, 'Segoe UI', Roboto, sans-serif;
                -webkit-font-smoothing: antialiased;
            }
        """.trimIndent())

        // 5. 注入 Runtime 脚本
        head.appendElement("script").text(generateRuntimeScript())

        // 确保 <body> 存在
        if (doc.body() == null) {
            doc.appendElement("body")
        }

        // 设置文档类型声明
        doc.outputSettings()
            .syntax(Document.OutputSettings.Syntax.html)
            .prettyPrint(false)

        return doc.outerHtml()
    }
}
