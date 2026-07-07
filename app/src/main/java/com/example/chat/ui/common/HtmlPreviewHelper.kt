package com.example.chat.ui.common

import android.annotation.SuppressLint
import android.content.Context
import android.util.Log
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import androidx.webkit.WebViewAssetLoader
import com.example.chat.core.protocol.mcpapps.config.HTMLPackager
import com.example.chat.core.protocol.mcpapps.config.HostContext
import com.example.chat.core.protocol.mcpapps.config.WebViewConfigurator
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

/**
 * HTML 文件预览统一入口（复用 mcpapps config 层）
 *
 * 设计：
 * - 直接 loadDataWithBaseURL(wrappedHtml)，不经过 preview.html 中转
 * - 复用 WebViewConfigurator / HTMLPackager / HostContext
 * - 共享 WebViewAssetLoader 单例（同进程多 Dialog 复用）
 *
 * 仅适用于 HTML / HTM 文件。MD / JSON / CSV / code 等仍走 [FilePreviewWebView]。
 */
object HtmlPreviewHelper {

    private const val TAG = "HtmlPreviewHelper"

    /**
     * WebViewAssetLoader 的标准 baseUrl（https 协议 + asset loader 域名）
     * - 作为 [android.webkit.WebView.loadDataWithBaseURL] 的 baseUrl，
     *   决定 WebView 的 origin（影响 fetch / XHR / localStorage 同源策略）
     * - 与 [WebViewAssetLoader] 拦截 `/assets/` 路径配合，HTML 中相对路径
     *   资源（指向 assets）能正常加载
     */
    private const val ASSETS_BASE_URL = "https://appassets.androidplatform.net/assets/"

    /** 进程级共享的 WebViewAssetLoader 单例 */
    @Volatile
    private var sharedLoader: WebViewAssetLoader? = null

    private fun loader(context: Context): WebViewAssetLoader {
        return sharedLoader ?: synchronized(this) {
            sharedLoader ?: WebViewAssetLoader.Builder()
                .addPathHandler("/assets/", WebViewAssetLoader.AssetsPathHandler(context.applicationContext))
                .build()
                .also { sharedLoader = it }
        }
    }

    /**
     * 在 Dialog 的 WebView 中预览 HTML 文件
     *
     * @param activity 持有 Dialog 生命周期的 Activity（用于 lifecycleScope）
     * @param webView  Dialog 中的 WebView（调用方需已 inflate）
     * @param filePath 本地文件绝对路径
     * @param fileName 文件名（当前未使用，预留扩展如错误展示）
     */
    @SuppressLint("SetJavaScriptEnabled")
    fun show(
        activity: AppCompatActivity,
        webView: WebView,
        filePath: String,
        fileName: String
    ) {
        // 复用 mcpapps 的 WebView 安全/性能配置（替代手写 settings）
        WebViewConfigurator.configure(webView, enableZoom = false)

        // 拦截 asset 路径的请求，让 HTML 中引用 /assets/ 路径的资源能正常加载
        val assetLoader = loader(webView.context)
        webView.webViewClient = object : WebViewClient() {
            override fun shouldInterceptRequest(
                view: WebView,
                request: WebResourceRequest
            ): WebResourceResponse? = assetLoader.shouldInterceptRequest(request.url)
        }

        // 异步：读取文件 → HTMLPackager.wrap（命中 LRU 复用）→ 加载到 WebView
        // P0-2: loadAndWrap 已 suspend，内部 IO 由 wrap 自行调度 IO 线程，
        // 此处仅控制文件读取的线程（file.readText 是 IO 操作）
        activity.lifecycleScope.launch {
            val rawHtml = withContext(Dispatchers.IO) {
                try {
                    File(filePath).readText(Charsets.UTF_8)
                } catch (e: Exception) {
                    Log.e(TAG, "Failed to read HTML file: $filePath", e)
                    null
                }
            } ?: return@launch

            val wrappedHtml = loadAndWrap(webView.context, filePath, rawHtml)
            if (wrappedHtml != null) {
                webView.loadDataWithBaseURL(
                    ASSETS_BASE_URL,
                    wrappedHtml,
                    "text/html",
                    "UTF-8",
                    null
                )
            }
        }
    }

    /**
     * 读取文件 → HTMLPackager.wrap
     *
     * cacheKey 用 filePath 隔离，30 分钟内重复预览同一文件命中 LRU 缓存，
     * 跳过 Jsoup.parse + outerHtml 序列化。
     *
     * P0-2: 改 suspend fun，wrap 内部 IO 走 Dispatchers.IO。
     * 文件读取由调用方在 withContext(Dispatchers.IO) 中完成。
     */
    private suspend fun loadAndWrap(context: Context, filePath: String, rawHtml: String): String? {
        val file = File(filePath)
        if (!file.exists()) return null

        // cacheKey 用 filePath 隔离；enableZoom=false 走嵌入式 viewport
        val cacheKey = "file:${filePath}:embed"

        return try {
            HTMLPackager.wrap(
                html = rawHtml,
                context = context,
                baseUrl = "about:blank",
                enableZoom = false,
                instanceId = null,    // 一次性预览，物理隔离已足够
                hostContext = HostContext(),
                cacheKey = cacheKey
            )
        } catch (e: Exception) {
            Log.e(TAG, "Failed to wrap HTML: $filePath", e)
            null
        }
    }
}