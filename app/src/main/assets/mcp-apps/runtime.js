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
    // 稳定序列化：key 排序后 JSON.stringify，保证同参数同指纹
    function stableStringify(obj) {
        if (obj === null || typeof obj !== 'object') return JSON.stringify(obj);
        if (Array.isArray(obj)) return '[' + obj.map(stableStringify).join(',') + ']';
        var keys = Object.keys(obj).sort();
        return '{' + keys.map(function(k) { return JSON.stringify(k) + ':' + stableStringify(obj[k]); }).join(',') + '}';
    }

    window.MCPApps = {
        _callbacks: {},
        _requestId: 0,

        // 调用 MCP 工具
        // 修复：解构后调用时 `this` 不指向 window.MCPApps，改为通过 window.MCPApps 引用自增计数
        // 去重：自动生成 invokeToken（toolName + args 指纹），后端据此去重，防止双击重复调用
        callTool: function(toolName, args) {
            var invokeToken = toolName + ':' + stableStringify(args || {});

            return new Promise(function(resolve, reject) {
                // 直接通过 window.MCPApps 引用，避免 `this` 丢失问题
                var id = 'req-' + Date.now() + '-' + (++window.MCPApps._requestId);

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
                    params: { name: toolName, arguments: args || {}, invokeToken: invokeToken }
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
