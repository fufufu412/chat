package com.example.chat.ui.chat.mcpapp.host

import android.util.Log
import android.view.View
import android.webkit.WebView

/**
 * MCP App 跨容器还原器
 *
 * 单一职责：把"WebView 从全屏/分屏还原到嵌入容器"这一流程中的
 * **WebView 操作 + 稳定检测** 集中封装，避免 ViewHolder 中的
 * `onWebViewRestored` 重复 3 处（全屏退出 / 分屏退出 / 关闭后重载）。
 *
 * P1-2 改进：
 * - 改用 [ViewTreeObserver.OnGlobalLayoutListener] 替代 Runnable 轮询（50ms）。
 *   布局事件在系统自然刷新时触发，不再浪费 50ms 间隔的空轮询。
 * - 移除了 150ms 初始延迟：layout listener 在布局完成后立即触发。
 * - 保持 3 次稳定 + 2s 超时兜底不变。
 *
 * 用法：
 * ```
 * restorer.prepareForEmbedded(restoredWebView)
 * restorer.startStabilityCheck(
 *     webView = restoredWebView,
 *     yProvider = { binding.webViewContainer.y.toInt() },
 *     onStable = { crossfadeToWebView(fadeInAfterSkeleton = true) },
 *     onTimeout = { /* 兜底：仍然淡入 */ }
 * )
 * ```
 */
class McpAppRestorer {

    private val stabilityCheckers = mutableMapOf<WebView, Runnable>()

    /**
     * 准备 WebView 用于重新嵌入到小尺寸容器
     *
     * 关键操作：
     * 1. 清除全屏注入的 inline 样式（逐个属性，避免核弹级 style.cssText = ''）
     * 2. 重置缩放（setInitialScale + scaleX/Y = 1）
     * 3. 强制 layout 重算（requestLayout）
     * 4. 重置滚动位置
     * 5. 重置 viewport meta
     */
    fun prepareForEmbedded(webView: WebView) {
        webView.setInitialScale(100)
        webView.scaleX = 1f
        webView.scaleY = 1f
        webView.requestLayout()
        webView.evaluateJavascript(RESET_FULLSCREEN_JS, null)
    }

    /**
     * 启动稳定检测
     *
     * P1-2: 使用 [ViewTreeObserver.OnGlobalLayoutListener] 替代 Runnable 轮询。
     * 布局事件在系统自然刷新时触发（vsync 周期），消除了 50ms 间隔空轮询。
     *
     * @param webView 目标 WebView（用于读取高度 + 注册 layout listener）
     * @param yProvider 容器 Y 坐标提供者（稳定检测需要 Y 也稳定）
     * @param onStable 稳定后回调
     * @param onTimeout 超时兜底回调（默认等于 onStable）
     */
    fun startStabilityCheck(
        webView: WebView,
        yProvider: () -> Int,
        onStable: () -> Unit,
        onTimeout: (() -> Unit)? = null
    ) {
        cancelStabilityCheck(webView)

        var stableCheckDone = false
        var lastHeight = -1
        var lastY = Int.MIN_VALUE
        var stableCount = 0

        // P1-2: 使用 OnLayoutChangeListener 替代 Runnable 轮询。
        // 布局事件在系统 vsync 周期自然触发，消除 50ms 间隔的空轮询。
        val listener = object : View.OnLayoutChangeListener {
            override fun onLayoutChange(
                v: View?, left: Int, top: Int, right: Int, bottom: Int,
                oldLeft: Int, oldTop: Int, oldRight: Int, oldBottom: Int
            ) {
                if (stableCheckDone || v == null) return
                val h = v.height
                val y = yProvider()
                if (h == lastHeight && y == lastY && h > 0) {
                    stableCount++
                    if (stableCount >= STABLE_THRESHOLD) {
                        stableCheckDone = true
                        v.removeOnLayoutChangeListener(this)
                        onStable()
                    }
                } else {
                    lastHeight = h
                    lastY = y
                    stableCount = 0
                }
            }
        }
        webView.addOnLayoutChangeListener(listener)

        // 超时兜底：2s 后如果还没稳定，强制回调
        val timeoutRunnable = Runnable {
            if (!stableCheckDone) {
                stableCheckDone = true
                webView.removeOnLayoutChangeListener(listener)
                Log.w(TAG, "Stability check timeout (${STABILITY_TIMEOUT_MS}ms), forcing onStable")
                (onTimeout ?: onStable)()
            }
        }
        webView.postDelayed(timeoutRunnable, STABILITY_TIMEOUT_MS)

        // 保存引用以便 cancel
        stabilityCheckers[webView] = Runnable {
            webView.removeOnLayoutChangeListener(listener)
            webView.removeCallbacks(timeoutRunnable)
        }
    }

    /**
     * 取消稳定检测（用于 ViewHolder 销毁 / WebView 重新附加等场景）
     */
    fun cancelStabilityCheck(webView: WebView) {
        stabilityCheckers.remove(webView)?.let { it.run() }
    }

    /**
     * 清除所有未完成的稳定检测（ViewHolder 销毁时调用）
     */
    fun clear() {
        stabilityCheckers.clear()
    }

    companion object {
        private const val TAG = "McpAppRestorer"

        /** P1-2: 稳定检测计数（3 次连续稳定 → 回调） */
        private const val STABLE_THRESHOLD = 3
        /** P1-2: 2s 超时兜底（布局事件长期不来时强制回调） */
        private const val STABILITY_TIMEOUT_MS = 2000L

        /**
         * 清除全屏注入的 inline 样式（来自全屏布局动画 applyFullscreenLayoutWithAnimation）
         *
         * 全屏进入时注入的属性：
         *   html: height, width, overflow, backgroundColor
         *   body: position, inset, width, height, margin, padding, overflow, backgroundColor
         *
         * 逐个清除，保留原始页面可能设置的其他内联样式，避免页面白屏。
         */
        private val RESET_FULLSCREEN_JS = """
            (function() {
                var html = document.documentElement;
                html.style.height = '';
                html.style.width = '';
                html.style.overflow = '';
                html.style.backgroundColor = '';
                var body = document.body;
                body.style.position = '';
                body.style.inset = '';
                body.style.width = '';
                body.style.height = '';
                body.style.margin = '';
                body.style.padding = '';
                body.style.overflow = '';
                body.style.backgroundColor = '';
                window.scrollTo(0, 0);
                var viewport = document.querySelector('meta[name=viewport]');
                if (viewport) {
                    viewport.setAttribute('content', 'width=device-width, initial-scale=1.0, maximum-scale=1.0, user-scalable=no');
                }
                void document.body.offsetHeight;
            })();
        """.trimIndent()
    }
}
