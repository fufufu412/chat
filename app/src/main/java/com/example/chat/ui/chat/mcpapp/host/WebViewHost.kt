package com.example.chat.ui.chat.mcpapp.host

import android.view.View
import android.webkit.WebView
import android.widget.FrameLayout
import com.example.chat.ui.components.MCPAppFullscreenDialog
import com.example.chat.ui.components.SplitPane

/**
 * WebView 归属追踪
 *
 * 单一职责：回答 "WebView 现在挂在哪个容器里 / 是否在 UI 树中"，
 * 消除 ViewHolder 中"webView 字段与容器不一致"的隐式状态。
 *
 * 替代原有 ViewHolder 里的：
 * - `webView: WebView?` 字段
 * - `binding.webViewContainer.getChildAt(0) as? WebView` 三处重复判断
 * - `isWaitingFullscreenRestore` 等守卫状态
 *
 * 用法：ViewHolder 持有 [host] 字段，每次状态变化时更新；
 * 任何代码想知道 WebView 在哪，调 [host] 的属性即可。
 */
sealed class WebViewHost {

    /** WebView 当前是否在某个 UI 容器中（Embedded / Fullscreen / Split） */
    abstract val isAttached: Boolean

    /** 当前持有的 WebView（Detached 时为 null） */
    abstract val webView: WebView?

    /** WebView 所在容器（用于 attach / detach 操作），Detached 时为 null */
    abstract val containerView: FrameLayout?

    /**
     * WebView 不在任何容器中
     */
    object Detached : WebViewHost() {
        override val isAttached: Boolean get() = false
        override val webView: WebView? get() = null
        override val containerView: FrameLayout? get() = null
    }

    /**
     * WebView 在 ViewHolder 的嵌入式容器中
     */
    data class EmbeddedIn(val container: FrameLayout) : WebViewHost() {
        override val isAttached: Boolean
            get() = (container.getChildAt(0) as? WebView) != null
        override val webView: WebView?
            get() = container.getChildAt(0) as? WebView
        override val containerView: FrameLayout get() = container
    }

    /**
     * WebView 在全屏对话框中
     */
    data class FullscreenIn(val dialog: MCPAppFullscreenDialog) : WebViewHost() {
        override val isAttached: Boolean
            get() = dialog.webViewContainer?.getChildAt(0) as? WebView != null
        override val webView: WebView?
            get() = dialog.webViewContainer?.getChildAt(0) as? WebView
        override val containerView: FrameLayout?
            get() = dialog.webViewContainer
    }

    /**
     * WebView 在分屏面板中
     */
    data class SplitIn(val pane: SplitPane) : WebViewHost() {
        override val isAttached: Boolean
            get() = pane.currentWebView != null
        override val webView: WebView?
            get() = pane.currentWebView
        override val containerView: FrameLayout?
            get() = pane.webViewContainer as? FrameLayout
    }

    /**
     * 用于日志和调试
     */
    val label: String
        get() = when (this) {
            Detached -> "Detached"
            is EmbeddedIn -> "EmbeddedIn"
            is FullscreenIn -> "FullscreenIn"
            is SplitIn -> "SplitIn"
        }

    /** 用于日志的伴随对象：便于打 host 快照 */
    companion object {
        fun snapshot(host: WebViewHost?): String =
            if (host == null) "null" else "${host.label}(attached=${host.isAttached}, wv=${host.webView != null})"
    }

    /** 兼容旧 ViewHolder 用的 View import 占位（避免其他模块误删） */
    @Suppress("unused")
    private val _viewType: View? = null
}
