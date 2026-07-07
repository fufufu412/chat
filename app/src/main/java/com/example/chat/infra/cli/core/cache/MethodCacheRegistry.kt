package com.example.chat.infra.cli.core.cache

import java.lang.ref.WeakReference
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong

/**
 * 缓存统计信息
 */
data class CacheStats(
    val size: Int,
    val hitCount: Long,
    val missCount: Long
)

/**
 * 方法缓存信息
 */
data class MethodInfo(
    val method: java.lang.reflect.Method,
    val paramNames: List<String>,  // 参数名列表（按顺序）
    val paramTypes: List<Class<*>>,
    val hasDangerousAnnotation: Boolean,
    val dangerousType: com.example.chat.infra.cli.anno.DangerousOperation?,
    val isSuspend: Boolean = false,  // 是否是 suspend 函数
    val filledArgs: Map<String, Any?>? = null,  // 默认参数填充后的完整参数（仅当有默认参数填充时使用）
    /** @DangerousOp.whitelistMethod 指向的同类方法；存在则按参数判定可跳过授权 */
    val whitelistMethod: java.lang.reflect.Method? = null
)

/**
 * 方法缓存注册表（进程级共享）
 *
 * 设计考量：
 * 1. ConcurrentHashMap 保证线程安全
 * 2. MethodInfo 永久缓存（热点稳定，不需要淘汰）
 * 3. ClassLoader 弱引用追踪（支持插件化场景）
 *
 * 层级关系：
 * - MethodInfo: 不需要 Weak（小对象，长期使用）
 * - Class: 不需要 Weak（JVM 元数据）
 * - ClassLoader: 需要 Weak（插件卸载时释放）
 *
 * 未来演进方向：
 * - MethodHandle 替代 Method 反射（Java 8+ MethodHandles.lookup()）
 * - 最终形态：ToolDefinition -> InvokerFactory -> MethodHandle -> Direct Call Site
 */
object MethodCacheRegistry {

    // MethodInfo 永久缓存（热点稳定，不需要淘汰）
    private val cache = ConcurrentHashMap<String, MethodInfo>()

    // ClassLoader 弱引用追踪（用于插件卸载检测）
    private val classLoaderRefs = ConcurrentHashMap<String, WeakReference<ClassLoader>>()

    // 统计信息
    private val hitCount = AtomicLong(0)
    private val missCount = AtomicLong(0)

    /**
     * 获取缓存的方法信息
     */
    fun get(key: String): MethodInfo? {
        val info = cache[key]
        if (info != null) {
            hitCount.incrementAndGet()
            return info
        }
        missCount.incrementAndGet()
        return null
    }

    /**
     * 存入方法信息
     * @param classLoader 可选，用于插件化场景的 ClassLoader 追踪
     */
    fun put(key: String, info: MethodInfo, classLoader: ClassLoader? = null) {
        cache[key] = info
        // 追踪 ClassLoader（用于插件卸载检测）
        if (classLoader != null) {
            classLoaderRefs[key] = WeakReference(classLoader)
        }
    }

    /**
     * 清理已卸载插件的缓存
     * 当 ClassLoader 被 GC 时，清理对应的方法缓存
     * 建议在低内存时或定期调用
     */
    fun cleanupOrphanedEntries() {
        val orphanedKeys = mutableListOf<String>()
        classLoaderRefs.forEach { (key, ref) ->
            if (ref.get() == null) {
                orphanedKeys.add(key)
            }
        }
        orphanedKeys.forEach { key ->
            cache.remove(key)
            classLoaderRefs.remove(key)
        }
    }

    /**
     * 获取缓存统计信息
     */
    fun getStats(): CacheStats {
        return CacheStats(
            size = cache.size,
            hitCount = hitCount.get(),
            missCount = missCount.get()
        )
    }

    /**
     * 清空缓存
     */
    fun clear() {
        cache.clear()
        classLoaderRefs.clear()
        hitCount.set(0)
        missCount.set(0)
    }
}