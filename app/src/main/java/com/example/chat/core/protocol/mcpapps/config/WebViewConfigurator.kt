package com.example.chat.core.protocol.mcpapps.config

import android.view.View
import android.webkit.WebSettings
import android.webkit.WebView

/**
 * WebView 安全与渲染配置
 *
 * 职责：
 * - 安全设置（文件访问、混合内容）
 * - 渲染优化（硬件层、缓存模式）
 * - 缩放支持（全屏模式）
 */
object WebViewConfigurator {

    /**
     * 应用 WebView 配置
     * @param webView 目标 WebView
     * @param enableZoom 是否启用缩放（全屏模式需要）
     */
    fun configure(webView: WebView, enableZoom: Boolean = false) {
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

            // User Agent：追加而非覆盖，保留系统默认 UA（避免破坏依赖 UA 嗅探的 CDN 资源）
            val defaultUA = System.getProperty("http.agent") ?: ""
            userAgentString = if (defaultUA.isNotEmpty()) "$defaultUA MCP-Apps-Android/1.0" else "MCP-Apps-Android/1.0"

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
}
