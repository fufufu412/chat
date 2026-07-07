package com.example.chat.core.protocol.mcpapps

import android.util.Log
import android.util.LruCache
import com.example.chat.core.protocol.UIResource
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import java.util.Collections
import java.util.concurrent.ConcurrentHashMap

/**
 * MCP Apps UI 缓存管理器
 *
 * 功能：
 * - LRU 缓存：按字节数控制内存（10MB 上限）
 * - Stale-While-Revalidate：过期后先返回旧数据，后台异步刷新
 * - Single Flight：防止并发穿透（使用 computeIfAbsent 保证原子性）
 * - 失效状态管理：支持蒙版提示
 * - 服务器缓存映射：支持按服务器清理
 * - 联动清理：缓存变更时同步清理 wrappedHtmlCache
 *
 * 设计原则：
 * - 缓存生命周期跟随 App（@Singleton）
 * - 30 分钟新鲜期 + 2 小时可用期（Stale-While-Revalidate）
 * - ViewHolder 通过 isExpired() 查询状态
 *
 * 线程安全：
 * - cache 操作使用 synchronized 保护
 * - loadingMap 使用 ConcurrentHashMap.computeIfAbsent 原子操作
 * - serverKeys 使用 ConcurrentHashMap + ConcurrentHashSet
 */
class MCPAppsUICache {

    companion object {
        private const val TAG = "MCPAppsUICache"
        private const val MAX_CACHE_BYTES = 10 * 1024 * 1024L  // 10MB 缓存上限
        private const val MAX_AGE_MS = 30 * 60 * 1000L       // 新鲜期: 30 分钟
        private const val STALE_AGE_MS = 120 * 60 * 1000L    // 可用期: 2 小时（过期但仍可 serve stale）
    }

    /**
     * 缓存条目
     * @param byteSize 预计算的字节大小，避免 sizeOf 中重复调用 toByteArray()
     */
    data class CacheEntry(
        val resource: UIResource,
        val timestamp: Long,
        val byteSize: Int = resource.text?.toByteArray()?.size ?: 0
    )

    // LRU 缓存，按字节数控制内存（而非条目数）
    private val cache = object : LruCache<String, CacheEntry>(MAX_CACHE_BYTES.toInt()) {
        override fun sizeOf(key: String, value: CacheEntry): Int {
            // 直接返回预计算的字节大小，O(1) 操作
            return value.byteSize
        }
    }

    // Single Flight: 防止并发穿透
    private val loadingMap = ConcurrentHashMap<String, kotlinx.coroutines.Deferred<UIResource?>>()

    // 已失效的 key 集合（使用 ConcurrentHashMap.newKeySet，更轻量）
    private val expiredKeys = ConcurrentHashMap.newKeySet<String>()

    // 服务器 -> key 映射（用于按服务器清理缓存）
    private val serverKeys = ConcurrentHashMap<String, MutableSet<String>>()

    // 协程作用域
    private val scope = CoroutineScope(Dispatchers.IO + SupervisorJob())

    /**
     * 生成缓存 Key
     *
     * P1-5 修复：key 必须包含 instanceId
     *
     * 旧版问题：key 只用 serverId + uiUri，导致多 instance 共享同一缓存条目。
     * 后果：HTML 中嵌入的 per-instance `__MCP_APPS_ORIGIN__` 占位符在第一次
     * wrap 时被替换并缓存；后续 instance 取到同一 HTML，origin 不再是 per-instance，
     * WebView localStorage 隔离失效（跨 instance 数据竞争）。
     *
     * 修复：把 instanceId 加入 key，确保每个 MCP App 实例有独立的缓存条目，
     * 各自维护自己的 per-instance origin。cache 命中率下降但正确性优先。
     *
     * @param serverId MCP 服务器 ID
     * @param uiUri UI 资源 URI
     * @param instanceId 实例 ID（必填，per-MCP-App 实例唯一）
     */
    fun generateKey(serverId: String, uiUri: String, instanceId: String?): String {
        // instanceId 为 null 时退化为 legacy key（兼容旧调用方，但不再发生）
        return if (instanceId == null) "$serverId:$uiUri" else "$serverId:$uiUri:$instanceId"
    }

    // 正在后台刷新的 key 集合（防止重复触发 stale revalidate）
    private val revalidatingKeys = ConcurrentHashMap.newKeySet<String>()

    /**
     * 获取或加载资源（Stale-While-Revalidate + Single Flight 模式）
     *
     * 三层判断：
     * 1. Fresh（timestamp + MAX_AGE > now）：直接返回
     * 2. Stale（MAX_AGE <= age < STALE_AGE）：返回旧数据 + 后台异步刷新
     * 3. Expired（age >= STALE_AGE）：移除 + 同步等待网络请求
     */
    suspend fun getOrLoad(
        key: String,
        loader: suspend () -> UIResource?
    ): UIResource? {
        val now = System.currentTimeMillis()

        // 1. 检查缓存（三层判断：Fresh / Stale / Expired）
        synchronized(cache) {
            cache.get(key)?.let { entry ->
                val age = now - entry.timestamp
                when {
                    // Fresh: 直接返回
                    age < MAX_AGE_MS -> {
                        Log.d(TAG, "Cache hit (fresh): $key")
                        return entry.resource
                    }
                    // Stale: 返回旧数据 + 后台异步刷新
                    age < STALE_AGE_MS -> {
                        Log.d(TAG, "Cache hit (stale, serving + revalidating): $key, age=${age / 1000}s")
                        // 防止重复触发后台刷新
                        if (revalidatingKeys.add(key)) {
                            scope.launch {
                                try {
                                    Log.d(TAG, "Background revalidation started: $key")
                                    val newResource = loader()
                                    if (newResource != null) {
                                        synchronized(cache) {
                                            cache.put(key, CacheEntry(newResource, System.currentTimeMillis()))
                                        }
                                        // 刷新成功，清除失效标记
                                        clearExpiredState(key)
                                        Log.d(TAG, "Background revalidation done: $key")
                                    } else {
                                        Log.w(TAG, "Background revalidation returned null: $key")
                                    }
                                } catch (e: Exception) {
                                    Log.e(TAG, "Background revalidation failed: $key", e)
                                } finally {
                                    revalidatingKeys.remove(key)
                                }
                            }
                        }
                        return entry.resource
                    }
                    // Expired: 超过可用期，必须同步刷新
                    else -> {
                        Log.d(TAG, "Cache expired (beyond stale window): $key, age=${age / 1000}s")
                        cache.remove(key)
                        // 联动清理 wrappedHtmlCache
                        clearLinkedWrappedHtml(key)
                        markExpired(key)
                    }
                }
            }
        }

        // 2. Single Flight: 使用 computeIfAbsent 保证原子性（Java 原子操作）
        Log.d(TAG, "Cache miss, loading: $key")
        return loadingMap.computeIfAbsent(key) {
            scope.async {
                try {
                    Log.d(TAG, "Loading resource: $key")

                    // Double-check: 在 loader 执行前再次检查缓存
                    // 防止在 computeIfAbsent 和 async 执行之间有其他协程已写入
                    synchronized(cache) {
                        cache.get(key)?.let { entry ->
                            if (System.currentTimeMillis() - entry.timestamp < MAX_AGE_MS) {
                                Log.d(TAG, "Double-check hit: $key")
                                return@synchronized entry.resource
                            }
                        }
                    }

                    loader()?.also { resource ->
                        val entry = CacheEntry(resource, System.currentTimeMillis())
                        synchronized(cache) {
                            cache.put(key, entry)
                        }
                        // 记录服务器 -> key 映射（使用 computeIfAbsent 保证原子性）
                        val serverId = key.substringBefore(":")
                        serverKeys.computeIfAbsent(serverId) { Collections.newSetFromMap(ConcurrentHashMap()) }.add(key)
                        // 刷新成功，清除失效标记
                        clearExpiredState(key)
                        Log.d(TAG, "Cached: $key, size=${entry.byteSize} bytes")
                    }
                } catch (e: Exception) {
                    Log.e(TAG, "Failed to load: $key", e)
                    null
                } finally {
                    loadingMap.remove(key)
                }
            }
        }.await()
    }

    /**
     * 强制刷新（跳过缓存，处理竞态）
     *
     * C-03: 不取消旧 Deferred，避免影响其他等待协程
     * 直接发起新请求，让新 Deferred 替换旧的
     */
    suspend fun refresh(
        key: String,
        loader: suspend () -> UIResource?
    ): UIResource? {
        Log.d(TAG, "Force refresh: $key")

        // 1. 清除缓存
        synchronized(cache) {
            cache.remove(key)
        }

        // 2. 清除失效标记
        clearExpiredState(key)

        // 3. 移除旧的 loading 条目（不取消，让等待者继续等待旧结果或超时）
        // 新请求会创建新的 Deferred
        loadingMap.remove(key)

        // 4. 创建新请求
        return getOrLoad(key, loader)
    }

    /**
     * 检查是否已失效
     */
    fun isExpired(key: String): Boolean = expiredKeys.contains(key)

    /**
     * R-07: 检查缓存是否存在（且未完全过期，含 stale）
     * 用于正确判断缓存命中，而非依赖 isExpired
     */
    fun contains(key: String): Boolean {
        synchronized(cache) {
            val entry = cache.get(key) ?: return false
            // Fresh 或 Stale 都算"存在"
            return System.currentTimeMillis() - entry.timestamp < STALE_AGE_MS
        }
    }

    /**
     * 检查缓存是否处于新鲜状态（未过期、非 stale）
     */
    fun isFresh(key: String): Boolean {
        synchronized(cache) {
            val entry = cache.get(key) ?: return false
            return System.currentTimeMillis() - entry.timestamp < MAX_AGE_MS
        }
    }

    /**
     * 标记为失效
     */
    fun markExpired(key: String) {
        expiredKeys.add(key)
        Log.d(TAG, "Marked expired: $key")
    }

    /**
     * 清除失效标记
     */
    fun clearExpiredState(key: String) {
        expiredKeys.remove(key)
    }

    /**
     * 删除单个缓存条目（联动清理 wrappedHtmlCache）
     */
    fun remove(key: String) {
        synchronized(cache) { cache.remove(key) }
        expiredKeys.remove(key)
        loadingMap.remove(key)?.cancel()
        revalidatingKeys.remove(key)
        // 联动清理 wrappedHtmlCache
        clearLinkedWrappedHtml(key)
        // 从服务器映射中移除
        val serverId = key.substringBefore(":")
        serverKeys[serverId]?.remove(key)
        Log.d(TAG, "Removed cache: $key")
    }

    /**
     * 清空所有缓存（联动清理 wrappedHtmlCache）
     */
    fun clear() {
        synchronized(cache) { cache.evictAll() }
        loadingMap.clear()
        expiredKeys.clear()
        revalidatingKeys.clear()
        serverKeys.clear()
        // 联动清理 wrappedHtmlCache
        MCPAppsConfig.clearWrappedHtmlCache()
        Log.d(TAG, "Cache cleared (including wrappedHtmlCache)")
    }

    /**
     * 清空指定服务器的缓存（联动清理 wrappedHtmlCache）
     */
    fun clearForServer(serverId: String) {
        serverKeys[serverId]?.let { keys ->
            val count = keys.size  // 先获取数量，再清空
            keys.forEach { key ->
                synchronized(cache) { cache.remove(key) }
                expiredKeys.remove(key)
                loadingMap.remove(key)?.cancel()
                revalidatingKeys.remove(key)
                // 联动清理 wrappedHtmlCache
                clearLinkedWrappedHtml(key)
            }
            keys.clear()
            Log.d(TAG, "Cleared cache for server: $serverId, count=$count")
        }
    }

    /**
     * 联动清理 wrappedHtmlCache 中对应的条目
     *
     * UI 缓存 key 格式: serverId:uiUri
     * wrappedHtmlCache key 格式: serverId:uiUri:embed 或 serverId:uiUri:zoom
     * 需要清除 embed 和 zoom 两个变体
     */
    private fun clearLinkedWrappedHtml(key: String) {
        MCPAppsConfig.removeWrappedHtml("${key}:embed")
        MCPAppsConfig.removeWrappedHtml("${key}:zoom")
    }

    /**
     * 清理过期的 expiredKeys
     *
     * 移除那些缓存已被 LRU 驱逐但仍在 expiredKeys 中的 key。
     * 建议在低频操作时调用。
     */
    fun cleanupExpiredKeys() {
        val iterator = expiredKeys.iterator()
        while (iterator.hasNext()) {
            val key = iterator.next()
            // 如果缓存中不存在该 key，则从 expiredKeys 中移除
            synchronized(cache) {
                if (cache.get(key) == null) {
                    iterator.remove()
                    Log.d(TAG, "Cleaned up expired key: $key")
                }
            }
        }
        // 同时清理不再刷新的 key
        revalidatingKeys.removeIf { key ->
            synchronized(cache) { cache.get(key) == null }
        }
    }

    /**
     * 获取缓存统计（调试用）
     */
    fun getStats(): CacheStats {
        synchronized(cache) {
            return CacheStats(
                size = cache.size(),
                maxSize = cache.maxSize(),
                byteCount = cache.size(),  // 当前缓存占用的字节数
                hitCount = cache.hitCount(),
                missCount = cache.missCount()
            )
        }
    }

    /**
     * 缓存统计
     */
    data class CacheStats(
        val size: Int,
        val maxSize: Int,
        val byteCount: Int,
        val hitCount: Int,
        val missCount: Int
    )

    /**
     * 清理资源
     */
    fun onCleared() {
        scope.cancel()
        clear()
        revalidatingKeys.clear()
    }
}