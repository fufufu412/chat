package com.example.chat.core.protocol.mcpapps.fullscreen

import android.webkit.WebView
import com.example.chat.core.protocol.mcpapps.MCPAppsBridge
import android.widget.FrameLayout

/**
 * 全屏 WebView 信息（独立定义，避免与 MCPAppsRenderer 循环依赖）
 */
data class FullscreenWebViewInfo(
    val webView: WebView,
    val bridge: MCPAppsBridge
)

/**
 * 全屏状态密封类
 *
 * 区分两种全屏来源，统一生命周期管理
 */
sealed class FullscreenState {
    /** 路径A：独立创建的全屏 WebView，生命周期独立 */
    data class Standalone(val info: FullscreenWebViewInfo) : FullscreenState()

    /** 路径B：从 activeWebViews 移过来的，不能被独立销毁 */
    data class MovedFromActive(
        val info: FullscreenWebViewInfo,
        val originalContainer: FrameLayout,
        val embeddedWidth: Int = 0,    // 嵌入状态的宽度
        val embeddedHeight: Int = 0,   // 嵌入状态的高度
        val embeddedScrollX: Int = 0,  // 嵌入状态的滚动位置
        val embeddedScrollY: Int = 0
    ) : FullscreenState()
}

/**
 * 全屏状态机
 *
 * 职责：
 * - 维护当前全屏状态
 * - 提供 isFullscreenWebView 查询接口
 * - 提供 fullscreenWebView / fullscreenBridge 访问器
 *
 * 复杂生命周期方法（createFullscreenWebView、cleanupFullscreen 等）仍由
 * MCPAppsRenderer 实现，本类只负责状态机本身。这样：
 * - 状态机可独立单元测试
 * - 避免与 MCPAppsRenderer 的复杂依赖（_activeWebViews、setupWebView、pool 等）耦合
 */
class FullscreenManager {

    @Volatile
    var state: FullscreenState? = null
        private set

    /**
     * 兼容旧代码的访问接口
     */
    val fullscreenWebView: WebView?
        get() = when (val s = state) {
            is FullscreenState.Standalone -> s.info.webView
            is FullscreenState.MovedFromActive -> s.info.webView
            null -> null
        }

    val fullscreenBridge: MCPAppsBridge?
        get() = when (val s = state) {
            is FullscreenState.Standalone -> s.info.bridge
            is FullscreenState.MovedFromActive -> s.info.bridge
            null -> null
        }

    /**
     * 判断给定 WebView 是否处于全屏状态
     */
    fun isFullscreenWebView(webView: WebView): Boolean = when (val s = state) {
        is FullscreenState.Standalone -> s.info.webView === webView
        is FullscreenState.MovedFromActive -> s.info.webView === webView
        null -> false
    }

    /**
     * 获取当前状态（用于复杂生命周期方法判断）
     */
    fun getCurrent(): FullscreenState? = state

    /**
     * 清除状态（用于 cleanup/dismiss 流程）
     */
    fun clear() {
        state = null
    }
}
