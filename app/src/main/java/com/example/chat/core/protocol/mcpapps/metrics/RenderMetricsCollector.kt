package com.example.chat.core.protocol.mcpapps.metrics

import java.util.concurrent.ConcurrentHashMap

/**
 * 渲染性能指标收集器（对标 Web Vitals）
 *
 * 记录从 WebView 创建到首帧可见的各阶段耗时：
 * - createStart → poolAcquireDone: 预热池获取耗时
 * - poolAcquireDone → htmlWrapDone: HTML 包装耗时
 * - loadUrlStart → pageCommitVisible: 加载到可见耗时
 * - pageCommitVisible → jsRafReady: JS 渲染耗时
 * - createStart → skeletonFaded: 总渲染耗时
 */
class RenderMetricsCollector {

    /**
     * 单个 WebView 的渲染指标
     */
    data class RenderMetrics(
        val webViewId: String,
        val serverId: String,
        val createStart: Long = 0,
        val poolAcquireDone: Long = 0,
        val htmlWrapDone: Long = 0,
        val loadUrlStart: Long = 0,
        val pageCommitVisible: Long = 0,
        val jsRafReady: Long = 0,
        val sdkInitialized: Long = 0,
        val skeletonFaded: Long = 0,
        // P2-1: destroy 阶段埋点
        val destroyStart: Long = 0,
        val destroyDone: Long = 0,
        // P2-2: 8s 超时兜底触发次数（0 或 1 即可，多次=异常）
        var visualReadyTimeoutCount: Int = 0,
    ) {
        val poolAcquireMs: Long get() = if (poolAcquireDone > 0) poolAcquireDone - createStart else -1
        val htmlWrapMs: Long get() = if (htmlWrapDone > 0 && poolAcquireDone > 0) htmlWrapDone - poolAcquireDone else -1
        val loadToVisibleMs: Long get() = if (pageCommitVisible > 0 && loadUrlStart > 0) pageCommitVisible - loadUrlStart else -1
        val jsRenderMs: Long get() = if (jsRafReady > 0 && pageCommitVisible > 0) jsRafReady - pageCommitVisible else -1
        val totalRenderMs: Long get() = if (skeletonFaded > 0) skeletonFaded - createStart else -1
        val destroyMs: Long get() = if (destroyDone > 0 && destroyStart > 0) destroyDone - destroyStart else -1

        fun toMap(): Map<String, Any> = mapOf(
            "pool_acquire_ms" to poolAcquireMs,
            "html_wrap_ms" to htmlWrapMs,
            "load_to_visible_ms" to loadToVisibleMs,
            "js_render_ms" to jsRenderMs,
            "total_render_ms" to totalRenderMs,
            "destroy_ms" to destroyMs,
            "visual_ready_timeout_count" to visualReadyTimeoutCount,
            "server_id" to serverId,
        )
    }

    private val metrics = ConcurrentHashMap<String, RenderMetrics>()

    /**
     * 记录或更新指定 WebView 的指标
     * @param webViewId WebView 唯一标识
     * @param serverId MCP server ID
     * @param update 更新函数（首次调用时 existing 为 null）
     */
    fun record(webViewId: String, serverId: String, update: (RenderMetrics) -> RenderMetrics) {
        metrics.compute(webViewId) { _, existing ->
            update(existing ?: RenderMetrics(webViewId = webViewId, serverId = serverId))
        }
    }

    /**
     * 获取指定 WebView 的指标
     */
    fun get(webViewId: String): RenderMetrics? = metrics[webViewId]

    /**
     * 获取所有 WebView 的指标
     */
    fun getAll(): List<RenderMetrics> = metrics.values.toList()

    /**
     * 移除指定 WebView 的指标
     */
    fun remove(webViewId: String) {
        metrics.remove(webViewId)
    }

    /**
     * 清空所有指标
     */
    fun clear() {
        metrics.clear()
    }
}
