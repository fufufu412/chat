package com.example.chat.core.protocol.mcpapps

import android.util.Log
import android.util.LruCache
import com.example.chat.core.protocol.UIResource
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import java.util.Collections
import java.util.concurrent.ConcurrentHashMap

/**
 * MCP Apps UI 缓存管理器
 *
 * 功能：
 * - LRU 缓存：按字节数控制内存（10MB 上限）
 * - Single Flight：防止并发穿透（使用 computeIfAbsent 保证原子性）
 * - 失效状态管理：支持蒙版提示
 * - 服务器缓存映射：支持按服务器清理
 *
 * 设计原则：
 * - 缓存生命周期跟随 App（@Singleton）
 * - 10 分钟自动失效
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
        private const val MAX_AGE_MS = 10 * 60 * 1000L  // 10 分钟失效
    }

    /**
     * 缓存条目
     */
    data class CacheEntry(
        val resource: UIResource,
        val timestamp: Long
    )

    // LRU 缓存，按字节数控制内存（而非条目数）
    private val cache = object : LruCache<String, CacheEntry>(MAX_CACHE_BYTES.toInt()) {
        override fun sizeOf(key: String, value: CacheEntry): Int {
            // 按实际字节数计算，更精确的内存控制
            return value.resource.text?.toByteArray()?.size ?: 0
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
     * 缓存 key 只包含 serverId + uiUri，不含 instanceId。
     * 因为 HTML 内容由 serverId + uiUri 唯一决定，instanceId 只用于
     * localStorage 隔离（loadDataWithBaseURL 的 origin），不影响 HTML 内容。
     * 这样同一 App 的 HTML 可以跨消息实例共享缓存，避免重复请求服务器。
     *
     * @param serverId MCP 服务器 ID
     * @param uiUri UI 资源 URI
     * @param instanceId 实例 ID（已忽略，保留参数兼容性）
     */
    fun generateKey(serverId: String, uiUri: String, @Suppress("UNUSED_PARAMETER") instanceId: String? = null): String {
        return "$serverId:$uiUri"
    }

    /**
     * 获取或加载资源（Single Flight 模式）
     *
     * 使用 computeIfAbsent() 保证原子性，防止 check -> create -> put 之间的竞态
     * 内部再做 double-check，确保不会重复加载
     */
    suspend fun getOrLoad(
        key: String,
        loader: suspend () -> UIResource?
    ): UIResource? {
        // 1. 检查缓存（带失效检查）
        synchronized(cache) {
            cache.get(key)?.let { entry ->
                if (System.currentTimeMillis() - entry.timestamp < MAX_AGE_MS) {
                    Log.d(TAG, "Cache hit: $key")
                    return entry.resource
                }
                Log.d(TAG, "Cache expired: $key")
                cache.remove(key)
                markExpired(key)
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
                        synchronized(cache) {
                            cache.put(key, CacheEntry(resource, System.currentTimeMillis()))
                        }
                        // 记录服务器 -> key 映射（使用 computeIfAbsent 保证原子性）
                        val serverId = key.substringBefore(":")
                        serverKeys.computeIfAbsent(serverId) { Collections.newSetFromMap(ConcurrentHashMap()) }.add(key)
                        Log.d(TAG, "Cached: $key, size=${resource.text?.toByteArray()?.size ?: 0} bytes")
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
     * R-07: 检查缓存是否存在（且未过期）
     * 用于正确判断缓存命中，而非依赖 isExpired
     */
    fun contains(key: String): Boolean {
        synchronized(cache) {
            val entry = cache.get(key) ?: return false
            // 检查是否过期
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
     * 删除单个缓存条目
     */
    fun remove(key: String) {
        synchronized(cache) { cache.remove(key) }
        expiredKeys.remove(key)
        loadingMap.remove(key)?.cancel()
        // 从服务器映射中移除
        val serverId = key.substringBefore(":")
        serverKeys[serverId]?.remove(key)
        Log.d(TAG, "Removed cache: $key")
    }

    /**
     * 清空所有缓存
     */
    fun clear() {
        synchronized(cache) { cache.evictAll() }
        loadingMap.clear()
        expiredKeys.clear()
        serverKeys.clear()
        Log.d(TAG, "Cache cleared")
    }

    /**
     * 清空指定服务器的缓存（使用 serverKeys 映射，避免 snapshot 竞态）
     */
    fun clearForServer(serverId: String) {
        serverKeys[serverId]?.let { keys ->
            val count = keys.size  // 先获取数量，再清空
            keys.forEach { key ->
                synchronized(cache) { cache.remove(key) }
                expiredKeys.remove(key)
                loadingMap.remove(key)?.cancel()
            }
            keys.clear()
            Log.d(TAG, "Cleared cache for server: $serverId, count=$count")
        }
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
    }
}