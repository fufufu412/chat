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
     * 获取缓存的 Runtime 脚本（避免重复生成 900 行 JS 字符串）
     * 首次调用时生成并缓存，后续直接返回
     */
    fun getRuntimeScript(context: Context? = null): String {
        return cachedRuntimeScript ?: synchronized(this) {
            cachedRuntimeScript ?: run {
                val script = if (context != null) {
                    try {
                        context.assets.open("mcp-apps/runtime.js")
                            .bufferedReader().use { it.readText() }
                    } catch (e: Exception) {
                        Log.d(TAG, "runtime.js not found in assets, using inline generation")
                        generateRuntimeScript()
                    }
                } else {
                    generateRuntimeScript()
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
                    },

                    // ========== 滚动状态管理 API ==========

                    /**
                     * 保存所有滚动容器的滚动位置
                     * @returns {string} JSON 字符串，包含所有滚动状态
                     */
                    saveScrollState: function() {
                        return window.__MCP_SCROLL_MANAGER__.serialize();
                    },

                    /**
                     * 恢复滚动位置
                     * @param {string} jsonString - saveScrollState 返回的 JSON
                     * @param {object} options - { animate: boolean, duration: number }
                     */
                    restoreScrollState: function(jsonString, options) {
                        window.__MCP_SCROLL_MANAGER__.restore(jsonString, options || {});
                    }
                };

                // ========== 滚动状态管理器 ==========
                (function() {
                    var ScrollManager = {
                        /**
                         * 查找所有滚动容器
                         */
                        findScrollableElements: function() {
                            var elements = [];

                            // 始终包含 document
                            elements.push({
                                type: 'document',
                                selector: 'document',
                                scrollX: window.scrollX,
                                scrollY: window.scrollY
                            });

                            // 查找所有可滚动元素
                            var allElements = document.querySelectorAll('*');
                            for (var i = 0; i < allElements.length; i++) {
                                var el = allElements[i];
                                var style = getComputedStyle(el);

                                var overflowX = style.overflowX;
                                var overflowY = style.overflowY;
                                var canScrollX = (overflowX === 'auto' || overflowX === 'scroll') && el.scrollWidth > el.clientWidth;
                                var canScrollY = (overflowY === 'auto' || overflowY === 'scroll') && el.scrollHeight > el.clientHeight;

                                if (canScrollX || canScrollY) {
                                    var selector = this.generateSelector(el);
                                    elements.push({
                                        type: 'element',
                                        selector: selector,
                                        scrollX: el.scrollLeft,
                                        scrollY: el.scrollTop
                                    });
                                }
                            }

                            return elements;
                        },

                        /**
                         * 生成元素的唯一选择器
                         */
                        generateSelector: function(el) {
                            if (el.id) return '#' + el.id;

                            var path = [];
                            var current = el;

                            while (current && current !== document.body) {
                                var tag = current.tagName.toLowerCase();
                                var siblings = current.parentElement ?
                                    Array.from(current.parentElement.children).filter(function(c) {
                                        return c.tagName === current.tagName;
                                    }) : [current];

                                if (siblings.length > 1) {
                                    var index = siblings.indexOf(current) + 1;
                                    path.unshift(tag + ':nth-of-type(' + index + ')');
                                } else {
                                    path.unshift(tag);
                                }

                                current = current.parentElement;
                            }

                            return path.join(' > ');
                        },

                        /**
                         * 序列化滚动状态
                         */
                        serialize: function() {
                            return JSON.stringify({
                                version: 1,
                                timestamp: Date.now(),
                                elements: this.findScrollableElements()
                            });
                        },

                        /**
                         * 恢复滚动状态
                         */
                        restore: function(jsonString, options) {
                            try {
                                var data = JSON.parse(jsonString);
                                if (data.version !== 1) {
                                    console.warn('[ScrollManager] Unsupported version:', data.version);
                                    return;
                                }

                                var self = this;
                                data.elements.forEach(function(item) {
                                    self._restoreElement(item, options);
                                });

                                console.log('[ScrollManager] Restored ' + data.elements.length + ' scroll positions');
                            } catch (e) {
                                console.error('[ScrollManager] Failed to restore:', e);
                            }
                        },

                        /**
                         * 恢复单个元素
                         */
                        _restoreElement: function(item, options) {
                            var el;

                            if (item.type === 'document') {
                                if (options.animate) {
                                    this._animateScroll(window, item.scrollX, item.scrollY, options.duration || 200);
                                } else {
                                    window.scrollTo(item.scrollX, item.scrollY);
                                }
                                return;
                            }

                            try {
                                el = document.querySelector(item.selector);
                            } catch (e) {
                                return;
                            }

                            if (!el) return;

                            if (options.animate) {
                                this._animateScroll(el, item.scrollX, item.scrollY, options.duration || 200);
                            } else {
                                el.scrollLeft = item.scrollX;
                                el.scrollTop = item.scrollY;
                            }
                        },

                        /**
                         * 动画滚动
                         */
                        _animateScroll: function(target, targetX, targetY, duration) {
                            var startX = target.scrollX || target.scrollLeft;
                            var startY = target.scrollY || target.scrollTop;
                            var startTime = performance.now();
                            var self = this;

                            var animate = function(currentTime) {
                                var elapsed = currentTime - startTime;
                                var progress = Math.min(elapsed / duration, 1);

                                // ease-out
                                var eased = 1 - Math.pow(1 - progress, 3);

                                var x = startX + (targetX - startX) * eased;
                                var y = startY + (targetY - startY) * eased;

                                if (target === window) {
                                    target.scrollTo(x, y);
                                } else {
                                    target.scrollLeft = x;
                                    target.scrollTop = y;
                                }

                                if (progress < 1) {
                                    requestAnimationFrame(animate);
                                }
                            };

                            requestAnimationFrame(animate);
                        }
                    };

                    window.__MCP_SCROLL_MANAGER__ = ScrollManager;
                    console.log('[ScrollManager] Initialized');
                })();

                // ========== 高度管理器（改进版：持续监听 + 振荡检测） ==========
                (function() {
                    var HeightManager = {
                        _lastReportedHeight: 0,
                        _stableHeight: 0,
                        _oscillationCount: 0,
                        _lockedHeight: null,
                        _pendingFrame: null,
                        _recentHeights: [],
                        MIN_CHANGE_THRESHOLD: 50,
                        OSCILLATION_THRESHOLD: 3,
                        MAX_RECENT_HEIGHTS: 5,

                        /**
                         * 计算内容高度（多策略取最大值）
                         */
                        calculateContentHeight: function() {
                            var heights = [];

                            // 策略 1: 文档高度
                            heights.push(document.documentElement.scrollHeight);
                            if (document.body) heights.push(document.body.scrollHeight);

                            // 策略 2: 遍历 body 直系子元素，找最大 bottom
                            if (document.body) {
                                var children = document.body.children;
                                var maxBottom = 0;
                                for (var i = 0; i < children.length; i++) {
                                    var child = children[i];
                                    var style = getComputedStyle(child);
                                    // 跳过不可见和 fixed 定位元素
                                    if (style.display === 'none' || style.visibility === 'hidden') continue;
                                    if (style.position === 'fixed') continue;

                                    var rect = child.getBoundingClientRect();
                                    var bottom = rect.bottom + window.scrollY;
                                    if (bottom > maxBottom) maxBottom = bottom;
                                }
                                heights.push(maxBottom);
                            }

                            return Math.max.apply(null, heights);
                        },

                        /**
                         * 上报高度变化（带防抖 + 振荡检测）
                         */
                        reportHeightChange: function(source) {
                            var self = this;

                            if (this._lockedHeight !== null) {
                                console.log('[HeightManager] Height locked at ' + this._lockedHeight);
                                return;
                            }

                            // 防抖：合并同一帧内的多次调用
                            if (this._pendingFrame) {
                                cancelAnimationFrame(this._pendingFrame);
                            }

                            this._pendingFrame = requestAnimationFrame(function() {
                                self._pendingFrame = null;
                                self._doReportHeight(source);
                            });
                        },

                        /**
                         * 执行高度上报
                         */
                        _doReportHeight: function(source) {
                            var newHeight = this.calculateContentHeight();
                            var change = Math.abs(newHeight - this._lastReportedHeight);

                            // 变化太小，不上报
                            if (change < this.MIN_CHANGE_THRESHOLD && this._lastReportedHeight > 0) {
                                return;
                            }

                            // 添加到历史
                            this._recentHeights.push(newHeight);
                            if (this._recentHeights.length > this.MAX_RECENT_HEIGHTS) {
                                this._recentHeights.shift();
                            }

                            // 计算中位数
                            var medianHeight = this._recentHeights.length >= 3 ?
                                this._recentHeights.slice().sort(function(a, b) { return a - b; })[Math.floor(this._recentHeights.length / 2)] :
                                newHeight;

                            // 振荡检测：A→B→A 模式
                            if (this._recentHeights.length >= 3) {
                                var prev = this._recentHeights[this._recentHeights.length - 3];
                                var last = this._recentHeights[this._recentHeights.length - 2];
                                if (prev !== last && newHeight === prev) {
                                    this._oscillationCount++;
                                    if (this._oscillationCount >= this.OSCILLATION_THRESHOLD) {
                                        this._lockedHeight = Math.max(prev, last);
                                        console.log('[HeightManager] Oscillation detected, locking to ' + this._lockedHeight);
                                        newHeight = this._lockedHeight;
                                    }
                                } else {
                                    this._oscillationCount = 0;
                                    this._stableHeight = medianHeight;
                                }
                            }

                            this._lastReportedHeight = newHeight;

                            // 上报
                            if (window.MCPAppsHost) {
                                window.MCPAppsHost.postMessage(JSON.stringify({
                                    jsonrpc: '2.0',
                                    method: 'ui/notifications/size-changed',
                                    params: {
                                        width: document.documentElement.scrollWidth,
                                        height: newHeight,
                                        source: source || 'height-manager',
                                        timestamp: Date.now()
                                    }
                                }));
                            }

                            console.log('[HeightManager] Reported: ' + newHeight + ' (source: ' + source + ', median: ' + medianHeight + ')');
                        },

                        /**
                         * 解锁高度
                         */
                        unlock: function() {
                            this._lockedHeight = null;
                            this._oscillationCount = 0;
                            this._recentHeights = [];
                            console.log('[HeightManager] Unlocked');
                        }
                    };

                    window.__MCP_HEIGHT_MANAGER__ = HeightManager;

                    // 性能优化：合并 MutationObserver，避免多次回调
                    var _pendingMutationCheck = false;
                    var _combinedMutationObserver = new MutationObserver(function(mutations) {
                        // 节流：同一帧内只处理一次
                        if (_pendingMutationCheck) return;
                        _pendingMutationCheck = true;

                        requestAnimationFrame(function() {
                            _pendingMutationCheck = false;

                            var hasContent = false;
                            var hasPortalChange = false;

                            for (var i = 0; i < mutations.length; i++) {
                                var m = mutations[i];

                                // 检查是否有内容变化（高度计算用）
                                if (!hasContent && m.addedNodes.length > 0) {
                                    for (var j = 0; j < m.addedNodes.length; j++) {
                                        var n = m.addedNodes[j];
                                        if (n.nodeType === 1 && !['SCRIPT', 'STYLE', 'META', 'LINK'].includes(n.tagName)) {
                                            hasContent = true;
                                            break;
                                        }
                                    }
                                }

                                // 检查是否有弹窗变化（PortalManager 用）
                                if (!hasPortalChange) {
                                    for (var j = 0; j < m.addedNodes.length; j++) {
                                        var node = m.addedNodes[j];
                                        if (node.nodeType === 1 && window.__MCP_PORTAL_MANAGER__ &&
                                            window.__MCP_PORTAL_MANAGER__._isPortalQuick(node)) {
                                            hasPortalChange = true;
                                            break;
                                        }
                                    }
                                }

                                if (hasContent && hasPortalChange) break;
                            }

                            // 高度变化
                            if (hasContent) {
                                HeightManager.reportHeightChange('mutation');
                            }

                            // 弹窗变化
                            if (hasPortalChange && window.__MCP_PORTAL_MANAGER__) {
                                window.__MCP_PORTAL_MANAGER__._processMutations(mutations);
                            }
                        });
                    });

                    _combinedMutationObserver.observe(document.body || document.documentElement, {
                        childList: true,
                        subtree: true
                    });

                    // ResizeObserver 单独保留（性能开销小）
                    if (typeof ResizeObserver !== 'undefined') {
                        var resizeObserver = new ResizeObserver(function(entries) {
                            requestAnimationFrame(function() {
                                HeightManager.reportHeightChange('resize-observer');
                            });
                        });
                        resizeObserver.observe(document.documentElement);
                        if (document.body) resizeObserver.observe(document.body);
                    }

                    // 图片加载监听（使用事件委托，无需单独监听）
                    document.addEventListener('load', function(e) {
                        if (e.target.tagName === 'IMG') {
                            requestAnimationFrame(function() {
                                HeightManager.reportHeightChange('image-loaded');
                            });
                        }
                    }, true);

                    // 字体加载监听（一次性）
                    if (document.fonts && document.fonts.ready) {
                        document.fonts.ready.then(function() {
                            HeightManager.reportHeightChange('fonts-loaded');
                        });
                    }
                })();

                // ========== 弹窗管理器（检测弹窗打开/关闭） ==========
                // 注意：实际监听由合并的 MutationObserver 处理（见上方 _combinedMutationObserver）
                (function() {
                    var PortalManager = {
                        _activePortals: new Set(),
                        _initialized: false,

                        /**
                         * 初始化
                         */
                        init: function() {
                            if (this._initialized) return;
                            this._initialized = true;
                            console.log('[PortalManager] Initialized');
                        },

                        /**
                         * 快速检测弹窗（避免 getComputedStyle 导致重排）
                         */
                        _isPortalQuick: function(el) {
                            if (el.nodeType !== 1) return false;

                            var role = el.getAttribute('role');
                            if (role === 'dialog' || role === 'alertdialog') return true;

                            if (el.hasAttribute('data-mcp-portal')) return true;
                            if (el.hasAttribute('aria-modal')) return true;

                            var className = el.className;
                            if (typeof className === 'string') {
                                var cn = className.toLowerCase();
                                if (cn.indexOf('modal') >= 0 ||
                                    cn.indexOf('dialog') >= 0 ||
                                    cn.indexOf('popup') >= 0 ||
                                    cn.indexOf('overlay') >= 0 ||
                                    cn.indexOf('lightbox') >= 0) return true;
                            }

                            return false;
                        },

                        /**
                         * 判断元素是否是弹窗（完整版，含样式检测）
                         */
                        _isPortal: function(el) {
                            if (this._isPortalQuick(el)) return true;

                            // 通过 position: fixed + 高 z-index 判断（会触发重排，谨慎使用）
                            try {
                                var style = getComputedStyle(el);
                                if (style.position === 'fixed' && parseInt(style.zIndex) > 1000) return true;
                            } catch (e) {}

                            return false;
                        },

                        /**
                         * 处理 MutationObserver 回调（由合并的 observer 调用）
                         */
                        _processMutations: function(mutations) {
                            var self = this;

                            for (var i = 0; i < mutations.length; i++) {
                                var m = mutations[i];

                                // 检测新增的弹窗
                                var added = m.addedNodes;
                                for (var j = 0; j < added.length; j++) {
                                    var node = added[j];
                                    if (node.nodeType !== 1) continue;
                                    if (this._isPortalQuick(node)) {
                                        this._onPortalOpen(node);
                                    }
                                    // 只检查直接子元素，限制数量（性能优化）
                                    if (node.children && node.children.length > 0) {
                                        var children = node.children;
                                        for (var k = 0; k < children.length && k < 10; k++) {
                                            if (this._isPortalQuick(children[k])) {
                                                this._onPortalOpen(children[k]);
                                            }
                                        }
                                    }
                                }

                                // 检测移除的弹窗
                                var removed = m.removedNodes;
                                for (var j = 0; j < removed.length; j++) {
                                    var node = removed[j];
                                    if (node.nodeType !== 1) continue;
                                    if (this._activePortals.has(node)) {
                                        this._onPortalClose(node);
                                    }
                                }
                            }
                        },

                        /**
                         * 弹窗打开处理
                         */
                        _onPortalOpen: function(el) {
                            if (this._activePortals.has(el)) return;
                            this._activePortals.add(el);

                            if (window.MCPAppsHost) {
                                window.MCPAppsHost.postMessage(JSON.stringify({
                                    jsonrpc: '2.0',
                                    method: 'ui/message',
                                    params: {
                                        type: 'portal-open',
                                        data: { count: this._activePortals.size }
                                    }
                                }));
                            }

                            console.log('[PortalManager] Portal opened, total=' + this._activePortals.size);
                        },

                        /**
                         * 弹窗关闭处理
                         */
                        _onPortalClose: function(el) {
                            this._activePortals.delete(el);

                            if (this._activePortals.size === 0 && window.MCPAppsHost) {
                                window.MCPAppsHost.postMessage(JSON.stringify({
                                    jsonrpc: '2.0',
                                    method: 'ui/message',
                                    params: { type: 'portal-close-all' }
                                }));
                            }

                            console.log('[PortalManager] Portal closed, remaining=' + this._activePortals.size);
                        },

                        /**
                         * 销毁
                         */
                        destroy: function() {
                            this._activePortals.clear();
                            this._initialized = false;
                        }
                    };

                    // 初始化
                    if (document.readyState === 'loading') {
                        document.addEventListener('DOMContentLoaded', function() {
                            PortalManager.init();
                        });
                    } else {
                        PortalManager.init();
                    }

                    window.__MCP_PORTAL_MANAGER__ = PortalManager;
                })();

                // ========== 下拉菜单定位器（防止超出视口） ==========
                (function() {
                    var DropdownPositioner = {
                        /**
                         * 初始化
                         */
                        init: function() {
                            var self = this;

                            // 监听点击事件，检测下拉菜单触发
                            document.addEventListener('click', function(e) {
                                var target = e.target;

                                // 向上查找触发元素
                                var trigger = target.closest('[data-mcp-dropdown-trigger], .dropdown-trigger, [aria-haspopup="menu"], [aria-haspopup="listbox"]');
                                if (!trigger) return;

                                // 延迟处理，等待下拉菜单渲染
                                requestAnimationFrame(function() {
                                    self._positionDropdown(trigger);
                                });
                            }, true);

                            // 监听 focus 事件（键盘导航）
                            document.addEventListener('focus', function(e) {
                                var trigger = e.target.closest('[aria-haspopup]');
                                if (trigger) {
                                    requestAnimationFrame(function() {
                                        self._positionDropdown(trigger);
                                    });
                                }
                            }, true);

                            console.log('[DropdownPositioner] Initialized');
                        },

                        /**
                         * 定位下拉菜单
                         */
                        _positionDropdown: function(trigger) {
                            // 查找下拉菜单（常见模式：trigger 的下一个兄弟元素，或通过 aria-controls 指定）
                            var dropdown = null;

                            // 方式 1: aria-controls
                            var controlsId = trigger.getAttribute('aria-controls');
                            if (controlsId) {
                                dropdown = document.getElementById(controlsId);
                            }

                            // 方式 2: 下一个兄弟元素
                            if (!dropdown) {
                                dropdown = trigger.nextElementSibling;
                            }

                            // 方式 3: 父容器内的菜单
                            if (!dropdown) {
                                dropdown = trigger.parentElement.querySelector('.dropdown-menu, .menu, [role="menu"], [role="listbox"]');
                            }

                            if (!dropdown) return;

                            // 获取触发元素位置
                            var triggerRect = trigger.getBoundingClientRect();
                            var dropdownStyle = getComputedStyle(dropdown);

                            // 确保 dropdown 可见（有些需要设置 display）
                            if (dropdownStyle.display === 'none' || dropdownStyle.visibility === 'hidden') {
                                return;
                            }

                            // 计算最佳位置
                            var viewportWidth = window.innerWidth;
                            var viewportHeight = window.innerHeight;

                            // 获取下拉菜单尺寸（强制渲染以获取真实尺寸）
                            dropdown.style.visibility = 'hidden';
                            dropdown.style.display = 'block';
                            dropdown.style.position = 'absolute';  // 临时设置，获取真实尺寸
                            var dropdownRect = dropdown.getBoundingClientRect();
                            dropdown.style.position = '';  // 恢复

                            // 计算水平位置
                            var spaceRight = viewportWidth - triggerRect.right;
                            var spaceLeft = triggerRect.left;

                            if (dropdownRect.width > spaceRight && spaceLeft > spaceRight) {
                                // 右侧空间不足，向左展开
                                dropdown.style.left = 'auto';
                                dropdown.style.right = '0';
                                console.log('[DropdownPositioner] Positioned left');
                            } else if (dropdownRect.width > spaceRight) {
                                // 右侧不足但左侧也不够，对齐到右侧边缘
                                dropdown.style.left = 'auto';
                                dropdown.style.right = (viewportWidth - triggerRect.right) + 'px';
                            }

                            // 计算垂直位置
                            var spaceBelow = viewportHeight - triggerRect.bottom;
                            var spaceAbove = triggerRect.top;

                            if (dropdownRect.height > spaceBelow && spaceAbove > spaceBelow) {
                                // 下方空间不足，向上展开
                                dropdown.style.top = 'auto';
                                dropdown.style.bottom = '100%';
                                console.log('[DropdownPositioner] Positioned above');
                            } else if (dropdownRect.height > spaceBelow) {
                                // 下方不足但上方也不够，限制最大高度
                                dropdown.style.maxHeight = (spaceBelow - 20) + 'px';
                                dropdown.style.overflowY = 'auto';
                            }

                            // 恢复可见性
                            dropdown.style.visibility = '';
                        }
                    };

                    // 初始化
                    if (document.readyState === 'loading') {
                        document.addEventListener('DOMContentLoaded', function() {
                            DropdownPositioner.init();
                        });
                    } else {
                        DropdownPositioner.init();
                    }

                    window.__MCP_DROPDOWN_POSITIONER__ = DropdownPositioner;
                })();

                // 兼容接口
                window.mcpPostMessage = function(message) {
                    window.MCPAppsHost.postMessage(JSON.stringify(message));
                };

                // ===== 软键盘弹出时自动滚动到焦点输入框 =====
                // Android WebView 的 adjustResize 会缩小 WebView 高度，
                // 但不会自动把被键盘遮挡的 input/textarea 滚到可视区。
                // 用 focusin + 延时 scrollIntoView 解决。
                document.addEventListener('focusin', function(e) {
                    var el = e.target;
                    if (!el) return;
                    var tag = el.tagName;
                    var isEditable = (tag === 'INPUT' || tag === 'TEXTAREA' || el.isContentEditable);
                    if (!isEditable) return;
                    // 延时等待键盘动画完成、WebView resize 生效后再滚动
                    setTimeout(function() {
                        el.scrollIntoView({ behavior: 'smooth', block: 'center' });
                    }, 300);
                });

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
        // P0 优化：使用缓存的 Runtime 脚本，避免重复生成 900 行 JS
        val origin = if (instanceId != null) "https://${toOriginHostname(instanceId)}" else DEFAULT_ORIGIN
        head.appendElement("script").text(
            getRuntimeScript().replace("__MCP_APPS_ORIGIN__", origin)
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
