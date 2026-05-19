package com.example.chat.core.protocol.mcpapps

import android.content.Context
import android.content.MutableContextWrapper
import android.os.Looper
import android.util.Log
import android.webkit.WebView
import java.util.ArrayDeque

/**
 * WebView 预热池
 *
 * 解决 WebView 冷启动慢的问题：
 * - WebView 首次创建需要初始化 V8 引擎（50-300ms）
 * - 预热池在应用空闲时提前创建 WebView 并加载空白页
 * - 使用时直接从池中获取，跳过初始化阶段
 *
 * 使用方式：
 * 1. Application.onCreate() 中调用 warmUp() 预热
 * 2. 通过 acquire() 获取预热的 WebView
 * 3. 使用完毕后调用 release() 归还到池中
 */
object MCPAppsWebViewPool {

    private const val TAG = "MCPAppsWebViewPool"
    private const val POOL_SIZE = 2

    private val pool = ArrayDeque<WebView>()
    private val lock = Any()

    /**
     * 预热 WebView
     *
     * 在应用空闲时调用，提前创建 WebView 并触发 V8 初始化
     * 建议在 Application.onCreate() 里用 IdleHandler 触发
     */
    fun warmUp(context: Context) {
        Log.d(TAG, "warmUp: starting WebView pool warm-up, target size=$POOL_SIZE")

        // 使用 IdleHandler 在主线程空闲时预热
        Looper.myQueue().addIdleHandler {
            var warmed = 0
            repeat(POOL_SIZE) {
                try {
                    val wv = createWebView(context)
                    // 加载空白页触发 V8 初始化
                    wv.loadData("<html><body></body></html>", "text/html", "UTF-8")
                    synchronized(lock) { pool.addLast(wv) }
                    warmed++
                    Log.d(TAG, "warmUp: WebView #$warmed created and added to pool")
                } catch (e: Exception) {
                    Log.e(TAG, "warmUp: failed to create WebView", e)
                }
            }
            Log.d(TAG, "warmUp: completed, warmed=$warmed, pool size=${synchronized(lock) { pool.size }}")
            false // 只执行一次
        }
    }

    /**
     * 从池中获取 WebView
     *
     * 如果池中有预热的 WebView，直接返回
     * 否则同步创建新的 WebView（慢路径）
     *
     * @param context Context 用于创建 WebView
     * @return 预热或新创建的 WebView
     */
    fun acquire(context: Context): WebView {
        val pooledWebView: WebView? = synchronized(lock) {
            if (pool.isNotEmpty()) pool.removeFirst() else null
        }
        return pooledWebView?.also {
            // 从父容器移除（如果有的话）
            (it.parent as? android.widget.FrameLayout)?.removeView(it)
            Log.d(TAG, "acquire: got WebView from pool, remaining=${synchronized(lock) { pool.size }}")
        } ?: createWebView(context).also {
            Log.d(TAG, "acquire: pool empty, created new WebView")
        }
    }

    /**
     * 将 WebView 归还到池中
     *
     * 如果池未满，清理 WebView 状态后归还
     * 如果池已满，直接销毁 WebView
     *
     * @param webView 要归还的 WebView
     */
    fun release(webView: WebView) {
        try {
            webView.stopLoading()
            webView.loadUrl("about:blank")
            webView.removeJavascriptInterface("MCPAppsHost")

            synchronized(lock) {
                if (pool.size < POOL_SIZE) {
                    pool.addLast(webView)
                    Log.d(TAG, "release: WebView returned to pool, size=${pool.size}")
                } else {
                    // 池已满，销毁 WebView
                    webView.destroy()
                    Log.d(TAG, "release: pool full, WebView destroyed")
                }
            }
        } catch (e: Exception) {
            Log.e(TAG, "release: error returning WebView to pool", e)
            // 发生异常时尝试销毁
            try {
                synchronized(lock) {
                    if (pool.contains(webView)) {
                        pool.remove(webView)
                    }
                }
                webView.destroy()
            } catch (_: Exception) {
                // 忽略销毁失败
            }
        }
    }

    /**
     * 清空池中所有 WebView
     *
     * 在应用退出或内存压力时调用
     */
    fun clear() {
        synchronized(lock) {
            while (pool.isNotEmpty()) {
                try {
                    pool.removeFirst().destroy()
                } catch (e: Exception) {
                    Log.e(TAG, "clear: error destroying WebView", e)
                }
            }
            Log.d(TAG, "clear: pool cleared")
        }
    }

    /**
     * 获取池中可用 WebView 数量
     */
    fun size(): Int = synchronized(lock) { pool.size }

    /**
     * 创建并配置 WebView
     *
     * 使用 MutableContextWrapper 以便后续复用
     */
    private fun createWebView(context: Context): WebView {
        // 使用 MutableContextWrapper 允许 WebView 在不同 Context 间复用
        val contextWrapper = MutableContextWrapper(context.applicationContext)
        val webView = WebView(contextWrapper)

        // 应用基础配置（不包含 serverId 相关配置）
        MCPAppsConfig.configureWebView(webView)

        return webView
    }
}
