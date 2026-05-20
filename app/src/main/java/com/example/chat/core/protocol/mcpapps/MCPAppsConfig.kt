package com.example.chat.core.protocol.mcpapps

import android.view.View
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
     * 默认 origin（无 instanceId 时使用）
     */
    private const val DEFAULT_ORIGIN = "https://mcp-apps.local"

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
     * 注入 MCP Apps 运行时脚本
     * 返回 JavaScript 代码字符串
     */
    private fun generateRuntimeScript(): String {
        return """
            (function() {
                'use strict';

                console.log('[MCP Apps] Runtime loading...');

                // Host -> Guest 消息桥接
                // sendToWebView 使用 CustomEvent('mcp-apps-host-message')，需要转发到标准 message 事件
                window.addEventListener('mcp-apps-host-message', function(event) {
                    if (event.detail && typeof event.detail === 'object' && event.detail.jsonrpc === '2.0') {
                        console.log('[MCP Apps] Bridging host message to SDK:', JSON.stringify(event.detail));
                        var syntheticEvent = new MessageEvent('message', {
                            data: event.detail,
                            origin: '__MCP_APPS_ORIGIN__',
                            source: window  // SDK 需要 source === window 才会接受消息
                        });
                        window.dispatchEvent(syntheticEvent);
                    }
                });

                // 消息转发：拦截 window.postMessage 并转发到 MCPAppsHost
                // SDK 使用 window.postMessage 发送消息，我们需要转发到原生 Bridge
                var originalPostMessage = window.postMessage;
                window.postMessage = function(message, targetOrigin, transfer) {
                    // 只转发请求消息（有 method 字段），不转发响应消息（有 error 或 result 字段）
                    if (typeof message === 'object' && message.jsonrpc === '2.0' && message.method) {
                        console.log('[MCP Apps] Forwarding request to host:', JSON.stringify(message));
                        if (window.MCPAppsHost && window.MCPAppsHost.postMessage) {
                            window.MCPAppsHost.postMessage(JSON.stringify(message));
                        }
                        return;
                    }
                    // 其他消息使用原始 postMessage
                    if (originalPostMessage) {
                        originalPostMessage.call(window, message, targetOrigin, transfer);
                    }
                };

                // 监听来自 Host 的消息（响应和通知）
                window.addEventListener('message', function(event) {
                    // 只处理来自 Host 的消息
                    if (event.data && typeof event.data === 'object' && event.data.jsonrpc === '2.0') {
                        console.log('[MCP Apps] Received from host:', JSON.stringify(event.data));
                        // 分发到等待的回调
                        if (event.data.id && window.__mcpCallbacks && window.__mcpCallbacks[event.data.id]) {
                            window.__mcpCallbacks[event.data.id](event.data);
                            delete window.__mcpCallbacks[event.data.id];
                        }
                    }
                });

                // MCP Apps Runtime API
                window.MCPApps = {
                    _callbacks: {},
                    _requestId: 0,

                    // 调用 MCP 工具
                    callTool: function(toolName, args) {
                        var self = this;
                        return new Promise(function(resolve, reject) {
                            var id = 'req-' + Date.now() + '-' + (++self._requestId);

                            // 注册回调
                            window.__mcpCallbacks = window.__mcpCallbacks || {};
                            window.__mcpCallbacks[id] = function(response) {
                                if (response.error) {
                                    reject(new Error(response.error.message || 'Tool call failed'));
                                } else {
                                    resolve(response.result);
                                }
                            };

                            window.MCPAppsHost.postMessage(JSON.stringify({
                                jsonrpc: '2.0',
                                id: id,
                                method: 'tools/call',
                                params: { name: toolName, arguments: args || {} }
                            }));

                            // 30秒超时
                            setTimeout(function() {
                                if (window.__mcpCallbacks[id]) {
                                    delete window.__mcpCallbacks[id];
                                    reject(new Error('Tool call timeout'));
                                }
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

                // ===== 视觉就绪检测 =====
                // 策略：DOMContentLoaded 后，等待两个 rAF（确保浏览器真正绘制了一帧）
                // 第一个 rAF：浏览器计算布局
                // 第二个 rAF：浏览器真正绘制到屏幕
                function notifyVisuallyReady(source) {
                    if (window.__MCP_APPS_VISUAL_READY__) return;
                    window.__MCP_APPS_VISUAL_READY__ = true;

                    var payload = JSON.stringify({
                        jsonrpc: '2.0',
                        method: 'ui/notifications/sandbox-resource-ready',
                        params: {
                            source: source,
                            timestamp: Date.now(),
                            documentHeight: document.documentElement.scrollHeight,
                            documentWidth: document.documentElement.scrollWidth
                        }
                    });

                    if (window.MCPAppsHost && window.MCPAppsHost.postMessage) {
                        window.MCPAppsHost.postMessage(payload);
                    }
                    console.log('[MCP Apps] Visually ready, source=' + source);
                }

                function waitForFirstPaint(source) {
                    // 双重 rAF 确保真正绘制
                    requestAnimationFrame(function() {
                        requestAnimationFrame(function() {
                            notifyVisuallyReady(source);
                        });
                    });
                }

                // 1. 如果 DOM 已经加载完毕（脚本在 body 底部时）
                if (document.readyState === 'complete' || document.readyState === 'interactive') {
                    waitForFirstPaint('immediate');
                } else {
                    // 2. 等待 DOMContentLoaded
                    document.addEventListener('DOMContentLoaded', function() {
                        waitForFirstPaint('DOMContentLoaded');
                    });
                }

                // 3. 监测动态内容变化（React/Vue 等 CSR 框架在 DOMContentLoaded 之后才渲染）
                // 使用 MutationObserver 检测 body 下的第一次有效 DOM 变化
                var mutationReady = false;
                var observer = new MutationObserver(function(mutations) {
                    if (mutationReady) return;
                    var hasContent = mutations.some(function(m) {
                        return m.addedNodes.length > 0 &&
                               Array.from(m.addedNodes).some(function(n) {
                                   // 忽略脚本/样式注入，只关心可见内容
                                   return n.nodeType === 1 &&
                                          !['SCRIPT','STYLE','META','LINK'].includes(n.tagName);
                               });
                    });
                    if (hasContent) {
                        mutationReady = true;
                        observer.disconnect();
                        waitForFirstPaint('mutation');
                    }
                });
                observer.observe(document.body || document.documentElement, {
                    childList: true, subtree: true
                });

                // 4. 兜底：5 秒超时强制上报（防止 App 永远不触发 mutation）
                setTimeout(function() {
                    notifyVisuallyReady('timeout-fallback');
                }, 5000);
            })();
        """
    }

    /**
     * 使用 Jsoup 安全地包装 HTML 内容
     *
     * 确保：
     * 1. 完整的 HTML 文档结构
     * 2. CSP meta 标签正确插入到 <head> 内
     * 3. Runtime 脚本正确注入（含唯一 origin，用于隔离 localStorage）
     * 4. 基础样式注入
     *
     * @param enableZoom 是否启用缩放（全屏模式需要）
     * @param instanceId 实例 ID，为 null 时使用默认 origin（兼容旧行为）
     */
    fun wrapHTMLContent(html: String, baseUrl: String = "about:blank", enableZoom: Boolean = false, instanceId: String? = null): String {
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
            val viewportContent = if (enableZoom) {
                // 全屏模式：允许用户缩放
                "width=device-width, initial-scale=1.0, minimum-scale=0.5, maximum-scale=3.0, user-scalable=yes"
            } else {
                // 内嵌模式：禁止缩放，保持固定尺寸
                "width=device-width, initial-scale=1.0, maximum-scale=1.0, user-scalable=no"
            }
            head.appendElement("meta")
                .attr("name", "viewport")
                .attr("content", viewportContent)
        }

        // 4. 注入基础样式
        // 注意：不设置 overflow:hidden，否则会裁剪下拉菜单、弹窗等溢出内容
        // 不设置 * { transform: translateZ(0) }，否则每个元素创建独立层叠上下文，破坏 z-index 体系
        // 不强制设置 background-color，让 HTML 页面的原始背景色生效
        head.appendElement("style").text("""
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

            /* 确保 fixed/absolute 定位的弹窗不受父级 transform 影响 */
            [role="dialog"],
            [role="alertdialog"],
            .modal, .dialog, .popup, .dropdown-menu, .popover {
                transform: none !important;
                will-change: auto;
            }
        """.trimIndent())

        // 5. 注入 Runtime 脚本（替换 origin 占位符为实际 origin）
        val origin = if (instanceId != null) "https://${toOriginHostname(instanceId)}" else DEFAULT_ORIGIN
        head.appendElement("script").text(
            generateRuntimeScript().replace("__MCP_APPS_ORIGIN__", origin)
        )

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
