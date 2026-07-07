package com.example.chat.core.protocol.mcpapps

import android.app.ActivityManager
import android.content.ComponentCallbacks2
import android.content.Context
import android.content.MutableContextWrapper
import android.os.Handler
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
 * P1 优化：动态池大小
 * - 根据设备可用内存动态调整池大小
 * - 分阶段预热：启动时预热 1 个，空闲时补齐
 * - 延迟回收：池满时不立即销毁，延迟 30 秒等可能的复用
 *
 * 使用方式：
 * 1. Application.onCreate() 中调用 warmUp() 预热
 * 2. 通过 acquire() 获取预热的 WebView
 * 3. 使用完毕后调用 release() 归还到池中
 */
object MCPAppsWebViewPool {

    private const val TAG = "MCPAppsWebViewPool"
    private const val MIN_POOL_SIZE = 1
    private const val MAX_POOL_SIZE = 4
    private const val DELAYED_DESTROY_MS = 30_000L

    private val pool = ArrayDeque<WebView>()
    private val lock = Any()
    private val mainHandler = Handler(Looper.getMainLooper())

    /**
     * P1: 根据设备内存动态计算池大小
     * 高端机（6GB+）→ 4，中端机（4GB+）→ 3，低端机 → 2，内存紧张 → 1
     */
    private fun calculatePoolSize(context: Context): Int {
        return try {
            val am = context.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
            val memInfo = ActivityManager.MemoryInfo()
            am.getMemoryInfo(memInfo)
            val totalMB = memInfo.totalMem / (1024 * 1024)
            val availMB = memInfo.availMem / (1024 * 1024)

            when {
                availMB < 200 -> MIN_POOL_SIZE
                availMB < 500 -> MIN_POOL_SIZE
                totalMB > 6000 -> MAX_POOL_SIZE
                totalMB > 4000 -> 3
                else -> 2
            }
        } catch (_: Exception) {
            2
        }
    }

    /**
     * 预热 WebView
     *
     * P1 优化：分阶段预热
     * - 阶段1：启动时立即预热 1 个（不阻塞启动）
     * - 阶段2：5秒后补齐剩余（等启动完成）
     *
     * 优化：不加载空白页，只创建 WebView + 配置 settings。
     * V8 引擎在 javaScriptEnabled=true 时已初始化，
     * 无需额外 loadData 触发一次无意义的页面渲染。
     */
    fun warmUp(context: Context) {
        val targetSize = calculatePoolSize(context)
        Log.d(TAG, "warmUp: starting WebView pool warm-up, target size=$targetSize")

        // 阶段1：空闲时预热 1 个（只创建 + 配置，不加载空白页）
        Looper.myQueue().addIdleHandler {
            try {
                val wv = createWebView(context)
                synchronized(lock) { pool.addLast(wv) }
                Log.d(TAG, "warmUp phase1: 1 WebView created (no blank page load)")
            } catch (e: Exception) {
                Log.e(TAG, "warmUp phase1: failed", e)
            }
            false
        }

        // 阶段2：5秒后补齐剩余
        mainHandler.postDelayed({
            val current = synchronized(lock) { pool.size }
            val remaining = targetSize - current
            if (remaining > 0) {
                var warmed = 0
                repeat(remaining) {
                    try {
                        val wv = createWebView(context)
                        synchronized(lock) { pool.addLast(wv) }
                        warmed++
                    } catch (e: Exception) {
                        Log.e(TAG, "warmUp phase2: failed", e)
                    }
                }
                Log.d(TAG, "warmUp phase2: $warmed WebViews created, pool size=${synchronized(lock) { pool.size }}")
            }
        }, 5000)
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
     * P1 优化：延迟回收
     * - 池未满时直接归还
     * - 池已满时延迟 30 秒再决定是否销毁（等待可能的复用）
     *
     * 优化：不加载 about:blank，改用轻量级清理。
     * loadUrl("about:blank") 会触发完整的页面导航流程（V8 上下文切换），
     * 而 evaluateJavascript("document.open();document.close()") 只清空 DOM，开销更小。
     *
     * @param webView 要归还的 WebView
     */
    fun release(webView: WebView) {
        try {
            webView.stopLoading()
            webView.removeJavascriptInterface("MCPAppsHost")
            // 轻量级清空：只清空 DOM，不触发完整页面导航
            webView.evaluateJavascript("document.open();document.close();", null)
            webView.clearHistory()

            synchronized(lock) {
                val poolSize = calculatePoolSize(webView.context)
                if (pool.size < poolSize) {
                    pool.addLast(webView)
                    Log.d(TAG, "release: WebView returned to pool, size=${pool.size}")
                } else {
                    // P1: 延迟销毁，等待可能的复用
                    Log.d(TAG, "release: pool full, scheduling delayed destroy")
                    mainHandler.postDelayed({
                        synchronized(lock) {
                            if (pool.size >= poolSize) {
                                try { webView.destroy() } catch (_: Exception) {}
                                Log.d(TAG, "release: delayed destroy executed")
                            } else {
                                pool.addLast(webView)
                                Log.d(TAG, "release: pool has space, WebView returned")
                            }
                        }
                    }, DELAYED_DESTROY_MS)
                }
            }
        } catch (e: Exception) {
            Log.e(TAG, "release: error returning WebView to pool", e)
            try {
                synchronized(lock) {
                    if (pool.contains(webView)) pool.remove(webView)
                }
                webView.destroy()
            } catch (_: Exception) {}
        }
    }

    /**
     * 清空池中所有 WebView
     *
     * 在应用退出或内存压力时调用
     */
    fun clear() {
        mainHandler.removeCallbacksAndMessages(null)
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
     * P1-1: 响应系统内存压力（按级别渐进释放）
     *
     * 与 [clear] 的区别：按压力级别采用不同策略，避免 LOW 级压力就全量清空
     * 导致后续创建 WebView 必须走慢路径。
     *
     * @param level [ComponentCallbacks2.TRIM_MEMORY_*] 常量
     */
    fun onTrimMemory(level: Int) {
        val currentSize = synchronized(lock) { pool.size }
        if (currentSize == 0) return

        when {
            // 严重/后台 → 全量清空
            level >= ComponentCallbacks2.TRIM_MEMORY_RUNNING_CRITICAL ||
            level == ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN -> {
                Log.w(TAG, "onTrimMemory: CRITICAL/UI_HIDDEN, clearing pool of $currentSize WebViews")
                clear()
            }
            // 中压 → 释放一半
            level >= ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW -> {
                val destroyCount = (currentSize + 1) / 2  // 向上取整一半
                Log.w(TAG, "onTrimMemory: LOW, releasing $destroyCount/$currentSize WebViews")
                var destroyed = 0
                synchronized(lock) {
                    repeat(destroyCount) {
                        if (pool.isNotEmpty()) {
                            try { pool.removeFirst().destroy() } catch (_: Exception) {}
                            destroyed++
                        }
                    }
                }
                Log.d(TAG, "onTrimMemory: $destroyed WebViews destroyed, ${synchronized(lock) { pool.size }} remaining")
            }
            // 轻度 → 不释放（仅在后续 acquire/release 时自然缩减）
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
