package com.example.chat.core.prompt

import android.util.Log
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Prompt 渲染缓存
 *
 * 会话级缓存，避免相同变量组合的重复渲染
 *
 * 缓存策略：
 * 1. 基于变量哈希的渲染结果缓存
 * 2. 子模板级别的缓存（比完整渲染更细粒度）
 * 3. LRU 淘汰策略，防止内存溢出
 *
 * 适用场景：
 * - 同一会话内，相同角色、相同行为参数的子模板可复用
 * - 跨会话不共享（避免缓存污染）
 */
@Singleton
class PromptRenderCache @Inject constructor() {

    companion object {
        private const val TAG = "PromptRenderCache"

        // 最大缓存条目数（子模板级别）
        private const val MAX_CACHE_SIZE = 100

        // 缓存命中统计（线程安全）
        private val hitCount = AtomicLong(0)
        private val missCount = AtomicLong(0)
    }

    /**
     * 缓存条目
     */
    private data class CacheEntry(
        val result: String,
        val createdAt: Long = System.currentTimeMillis()
    )

    /**
     * 子模板渲染缓存
     * Key: templateId + 变量哈希
     * Value: 渲染结果
     */
    private val renderCache = ConcurrentHashMap<String, CacheEntry>()

    /**
     * 静态部分缓存
     * Key: templateId
     * Value: 不依赖变量的静态内容
     */
    private val staticCache = ConcurrentHashMap<String, String>()

    /**
     * 当前会话 ID（用于区分不同会话）
     */
    private var currentSessionId: String? = null

    /**
     * 开始新会话
     * 清除上一会话的动态缓存，保留静态缓存
     */
    fun startNewSession(sessionId: String) {
        val previousSession = currentSessionId
        currentSessionId = sessionId

        if (previousSession != null && previousSession != sessionId) {
            // 清除动态缓存
            renderCache.clear()
            Log.d(TAG, "Session changed: $previousSession -> $sessionId, dynamic cache cleared")
        }
    }

    /**
     * 获取缓存的渲染结果
     *
     * @param templateId 模板 ID
     * @param context 渲染上下文
     * @return 缓存的结果，如果不存在返回 null
     */
    fun get(templateId: String, context: Map<String, Any>): String? {
        val cacheKey = buildCacheKey(templateId, context)
        val entry = renderCache[cacheKey]

        return if (entry != null) {
            hitCount.incrementAndGet()
            Log.v(TAG, "Cache hit: $templateId (hit rate: ${getHitRate()})")
            entry.result
        } else {
            missCount.incrementAndGet()
            null
        }
    }

    /**
     * 缓存渲染结果
     *
     * @param templateId 模板 ID
     * @param context 渲染上下文
     * @param result 渲染结果
     */
    fun put(templateId: String, context: Map<String, Any>, result: String) {
        // 检查是否需要淘汰
        if (renderCache.size >= MAX_CACHE_SIZE) {
            evictOldest()
        }

        val cacheKey = buildCacheKey(templateId, context)
        renderCache[cacheKey] = CacheEntry(result)
        Log.v(TAG, "Cache put: $templateId (size: ${renderCache.size})")
    }

    /**
     * 获取静态部分缓存
     *
     * @param templateId 模板 ID
     * @return 静态内容，如果不存在返回 null
     */
    fun getStatic(templateId: String): String? {
        return staticCache[templateId]
    }

    /**
     * 缓存静态部分
     *
     * @param templateId 模板 ID
     * @param content 静态内容
     */
    fun putStatic(templateId: String, content: String) {
        staticCache[templateId] = content
        Log.v(TAG, "Static cache put: $templateId")
    }

    /**
     * 清除所有缓存
     */
    fun clear() {
        renderCache.clear()
        staticCache.clear()
        hitCount.set(0)
        missCount.set(0)
        Log.d(TAG, "All cache cleared")
    }

    /**
     * 清除动态缓存（保留静态缓存）
     */
    fun clearDynamic() {
        renderCache.clear()
        hitCount.set(0)
        missCount.set(0)
        Log.d(TAG, "Dynamic cache cleared")
    }

    /**
     * 获取缓存统计信息
     */
    fun getStats(): CacheStats {
        return CacheStats(
            dynamicCacheSize = renderCache.size,
            staticCacheSize = staticCache.size,
            hitCount = hitCount.get(),
            missCount = missCount.get(),
            hitRate = getHitRate()
        )
    }

    /**
     * 构建缓存键
     *
     * 使用变量值的哈希作为键的一部分
     */
    private fun buildCacheKey(templateId: String, context: Map<String, Any>): String {
        val contextHash = computeContextHash(context)
        return "$templateId:$contextHash"
    }

    /**
     * 计算上下文哈希
     *
     * 只计算影响渲染结果的变量
     */
    private fun computeContextHash(context: Map<String, Any>): String {
        if (context.isEmpty()) return "empty"

        // 按键排序，确保相同内容产生相同哈希
        val sortedEntries = context.entries.sortedBy { it.key }

        val sb = StringBuilder()
        for ((key, value) in sortedEntries) {
            sb.append(key).append("=")
            sb.append(serializeValue(value))
            sb.append(";")
        }

        // 使用 SHA-256 替代 hashCode()，避免哈希碰撞导致返回错误的缓存结果
        return sb.toString().sha256Short()
    }

    /**
     * 递归序列化值为稳定的字符串表示
     *
     * 与旧实现不同：完整序列化 List/Map 的所有元素，而非仅 size + 首元素，
     * 防止不同内容因摘要相同而产生哈希碰撞。
     */
    private fun serializeValue(value: Any?): String {
        return when (value) {
            null -> "null"
            is Boolean -> if (value) "1" else "0"
            is Number -> value.toString()
            is String -> value
            is List<*> -> {
                val elements = value.joinToString(",") { serializeValue(it) }
                "list[$elements]"
            }
            is Map<*, *> -> {
                val entries = value.entries
                    .sortedBy { it.key.toString() }
                    .joinToString(",") { "${it.key}:${serializeValue(it.value)}" }
                "map[$entries]"
            }
            else -> value.toString()
        }
    }

    /**
     * 计算字符串的 SHA-256 哈希（取前 8 字节，16 个十六进制字符）
     *
     * 16 个十六进制字符即 64 bit，碰撞概率远低于旧的 32 bit hashCode。
     */
    private fun String.sha256Short(): String {
        return try {
            val bytes = this.toByteArray(Charsets.UTF_8)
            val digest = java.security.MessageDigest.getInstance("SHA-256")
            val hashBytes = digest.digest(bytes)
            hashBytes.take(8).joinToString("") { "%02x".format(it) }
        } catch (e: Exception) {
            // 降级：仅在 SHA-256 不可用时回退到 hashCode
            Log.e(TAG, "SHA-256 failed, using hashCode fallback", e)
            this.hashCode().toString(16)
        }
    }

    /**
     * 淘汰最旧的条目
     */
    private fun evictOldest() {
        if (renderCache.isEmpty()) return

        // 找到最旧的条目并移除
        val oldestKey = renderCache.minByOrNull { it.value.createdAt }?.key
        if (oldestKey != null) {
            renderCache.remove(oldestKey)
            Log.v(TAG, "Evicted oldest cache entry")
        }
    }

    /**
     * 计算缓存命中率
     */
    private fun getHitRate(): Double {
        val hits = hitCount.get()
        val total = hits + missCount.get()
        return if (total > 0) hits.toDouble() / total else 0.0
    }
}

/**
 * 缓存统计信息
 */
data class CacheStats(
    val dynamicCacheSize: Int,
    val staticCacheSize: Int,
    val hitCount: Long,
    val missCount: Long,
    val hitRate: Double
) {
    override fun toString(): String {
        return "CacheStats(dynamic=$dynamicCacheSize, static=$staticCacheSize, " +
                "hits=$hitCount, misses=$missCount, hitRate=${"%.1f".format(hitRate * 100)}%)"
    }
}
