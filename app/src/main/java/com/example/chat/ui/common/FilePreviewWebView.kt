package com.example.chat.ui.common

import android.annotation.SuppressLint
import android.content.Context
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.webkit.WebViewAssetLoader

/**
 * 配置文件预览 WebView(markdown / 代码 / json / html / pdf 等)。
 *
 * 通过 [WebViewAssetLoader] 把 assets 根下的 `file_preview/` 目录映射到
 * `https://appassets.androidplatform.net/assets/file_preview/`,从根上避免
 * file:// 跨域限制以及 `allowFileAccessFromFileURLs` /
 * `allowUniversalAccessFromFileURLs` 的 Chromium deprecation。preview.html 与
 * 同目录的 marked.min.js / highlight.min.js / highlight.css 通过相对路径自动
 * 解析到该映射域名。
 *
 * 使用方在 [onPageReady] 回调里通过 `evaluateJavascript("renderContent(...)", null)`
 * 把内容注入页面即可;助手中转所有 [PREVIEW_URL] 同源子资源请求给 asset loader 提供。
 */
object FilePreviewWebView {

    /** 预览页入口 URL,通过 WebViewAssetLoader 映射到 assets/file_preview/preview.html。 */
    const val PREVIEW_URL: String =
        "https://appassets.androidplatform.net/assets/file_preview/preview.html"

    /**
     * 给 [webView] 配置好 settings / WebViewClient(拦截 asset 请求) / loadUrl,
     * 并在 preview.html 加载完成时回调 [onPageReady]。
     */
    @SuppressLint("SetJavaScriptEnabled")
    fun setup(
        webView: WebView,
        onPageReady: (WebView) -> Unit
    ) {
        val appContext: Context = webView.context.applicationContext
        val loader = WebViewAssetLoader.Builder()
            .addPathHandler("/assets/", WebViewAssetLoader.AssetsPathHandler(appContext))
            .build()

        webView.settings.apply {
            javaScriptEnabled = true
            defaultTextEncodingName = "UTF-8"
            setSupportZoom(true)
            builtInZoomControls = true
            displayZoomControls = false
        }

        webView.webViewClient = object : WebViewClient() {
            override fun shouldInterceptRequest(
                view: WebView,
                request: WebResourceRequest
            ): WebResourceResponse? = loader.shouldInterceptRequest(request.url)

            override fun onPageFinished(view: WebView, url: String?) {
                onPageReady(view)
            }
        }

        webView.loadUrl(PREVIEW_URL)
    }
}
