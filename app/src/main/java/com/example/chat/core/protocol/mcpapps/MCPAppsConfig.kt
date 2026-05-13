package com.example.chat.core.protocol.mcpapps

import android.webkit.WebSettings
import android.webkit.WebView

/**
 * MCP Apps WebView 配置与安全策略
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
     * 生成 CSP meta 标签
     */
    fun generateCSPTag(): String {
        return """
            <meta http-equiv="Content-Security-Policy" content="
                default-src 'self' 'unsafe-inline' 'unsafe-eval';
                img-src 'self' data: blob: https:;
                connect-src 'self' https:;
                font-src 'self' data:;
                style-src 'self' 'unsafe-inline';
                script-src 'self' 'unsafe-inline' 'unsafe-eval';
            ">
        """.trimIndent()
    }

    /**
     * 注入 MCP Apps 运行时脚本
     */
    fun generateRuntimeScript(): String {
        return """
            (function() {
                window.MCPApps = {
                    callTool: function(toolName, args) {
                        return new Promise((resolve, reject) => {
                            const id = 'req-' + Date.now() + '-' + Math.random().toString(36).substr(2, 9);
                            const callback = function(event) {
                                if (event.data && event.data.id === id) {
                                    window.removeEventListener('message', callback);
                                    if (event.data.error) {
                                        reject(new Error(event.data.error.message));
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
                                params: { name: toolName, arguments: args }
                            }));
                            setTimeout(function() {
                                window.removeEventListener('message', callback);
                                reject(new Error('Tool call timeout'));
                            }, 30000);
                        });
                    },
                    sendMessage: function(type, data) {
                        window.MCPAppsHost.postMessage(JSON.stringify({
                            jsonrpc: '2.0',
                            method: 'ui/message',
                            params: { type: type, data: data }
                        }));
                    },
                    openLink: function(url) {
                        window.MCPAppsHost.postMessage(JSON.stringify({
                            jsonrpc: '2.0',
                            method: 'ui/open-link',
                            params: { url: url }
                        }));
                    },
                    log: function(message) {
                        window.MCPAppsHost.log(message);
                    }
                };
                window.mcpPostMessage = function(message) {
                    window.MCPAppsHost.postMessage(JSON.stringify(message));
                };
            })();
        """
    }

    /**
     * 包装 HTML 内容
     */
    fun wrapHTMLContent(html: String, baseUrl: String = "about:blank"): String {
        val cspTag = generateCSPTag()
        val runtimeScript = generateRuntimeScript()

        return if (html.contains("<head>", ignoreCase = true)) {
            html.replace(
                Regex("<head>", RegexOption.IGNORE_CASE),
                "<head>$cspTag\n<script>$runtimeScript</script>"
            )
        } else if (html.contains("<html>", ignoreCase = true)) {
            html.replace(
                Regex("<html>", RegexOption.IGNORE_CASE),
                "<html><head>$cspTag\n<script>$runtimeScript</script></head>"
            )
        } else {
            """
            <!DOCTYPE html>
            <html>
            <head>
                <meta charset="UTF-8">
                <meta name="viewport" content="width=device-width, initial-scale=1.0, maximum-scale=1.0, user-scalable=no">
                $cspTag
                <script>$runtimeScript</script>
                <style>
                    * { box-sizing: border-box; }
                    body { margin: 0; padding: 0; font-family: -apple-system, BlinkMacSystemFont, 'Segoe UI', Roboto, sans-serif; }
                </style>
            </head>
            <body>
                $html
            </body>
            </html>
            """.trimIndent()
        }
    }
}
