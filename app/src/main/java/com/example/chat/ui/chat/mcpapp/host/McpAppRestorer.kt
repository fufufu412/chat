package com.example.chat.ui.chat.mcpapp.host

import android.util.Log
import android.webkit.WebView

/**
 * MCP App 跨容器还原器
 *
 * 单一职责：把"WebView 从全屏/分屏还原到嵌入容器"这一流程中的
 * **WebView 操作 + 稳定检测** 集中封装，避免 ViewHolder 中的
 * `onWebViewRestored` 重复 3 处（全屏退出 / 分屏退出 / 关闭后重载）。
 *
 * 不负责：
 * - 骨架屏 / overlay 切换（由 McpAppBodyView / McpAppOverlayView 处理）
 * - WebView attach / detach（由调用方协调容器）
 * - 业务回调（如 markSkeletonFadedOut、resumeHeightAdjust，由调用方在回调中触发）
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
     * 等待 WebView 高度 + 容器 Y 坐标连续 N 次稳定后回调 onStable。
     * 防止布局抖动期间用户看到 alpha=0 的 WebView（白屏）。
     * 超时后强制回调 onTimeout 兜底。
     *
     * @param webView 目标 WebView（用于读取高度）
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
        val checker = object : Runnable {
            var lastWebViewHeight = -1
            var lastContainerY = Int.MIN_VALUE
            var stableCount = 0

            override fun run() {
                if (stableCheckDone) return
                val h = webView.height
                val y = yProvider()
                if (h == lastWebViewHeight && y == lastContainerY && h > 0) {
                    stableCount++
                    if (stableCount >= STABLE_THRESHOLD) {
                        stableCheckDone = true
                        onStable()
                        return
                    }
                } else {
                    lastWebViewHeight = h
                    lastContainerY = y
                    stableCount = 0
                }
                webView.postDelayed(this, STABILITY_CHECK_INTERVAL_MS)
            }
        }
        // 延迟启动，让 JS 重置 + 首次 layout 重排有时间执行
        webView.postDelayed(checker, STABILITY_CHECK_DELAY_MS)
        // 超时兜底
        webView.postDelayed({
            if (!stableCheckDone) {
                stableCheckDone = true
                Log.w(TAG, "Stability check timeout (${STABILITY_TIMEOUT_MS}ms), forcing onStable")
                (onTimeout ?: onStable)()
            }
        }, STABILITY_TIMEOUT_MS)

        // 保存引用以便 cancel
        stabilityCheckers[webView] = checker
    }

    /**
     * 取消稳定检测（用于 ViewHolder 销毁 / WebView 重新附加等场景）
     */
    fun cancelStabilityCheck(webView: WebView) {
        stabilityCheckers.remove(webView)?.let { webView.removeCallbacks(it) }
    }

    /**
     * 清除所有未完成的稳定检测（ViewHolder 销毁时调用）
     */
    fun clear() {
        stabilityCheckers.clear()
    }

    companion object {
        private const val TAG = "McpAppRestorer"

        private const val STABILITY_CHECK_DELAY_MS = 150L
        private const val STABILITY_CHECK_INTERVAL_MS = 50L
        private const val STABLE_THRESHOLD = 3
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
