package com.example.chat.ui.splash.initializer

import android.util.Log
import com.example.chat.core.memory.SlidingWindowMemory
import com.example.chat.infra.cache.ShortTermMemoryStorage
import javax.inject.Inject
import javax.inject.Singleton

/**
 * 短期记忆预加载器
 *
 * 在应用启动时将所有持久化的会话消息预加载到内存缓存中，
 * 避免后续使用时的频繁 IO 操作
 */
@Singleton
class MemoryPreloader @Inject constructor(
    private val slidingWindowMemory: SlidingWindowMemory,
    private val storage: ShortTermMemoryStorage
) {
    companion object {
        private const val TAG = "MemoryPreloader"
    }

    /**
     * 预加载所有会话到内存
     * @return 预加载的会话数量
     */
    suspend fun preloadAllSessions(): Int {
        return try {
            // 先清理过期的会话文件
            storage.cleanupExpiredSessions()

            // 获取所有会话ID
            val sessionIds = storage.getAllSessionIds()
            if (sessionIds.isEmpty()) {
                Log.d(TAG, "没有需要预加载的会话")
                return 0
            }

            var loadedCount = 0
            sessionIds.forEach { sessionId ->
                try {
                    // 加载会话到内存（SlidingWindowMemory 内部会缓存）
                    val messages = slidingWindowMemory.loadSession(sessionId)
                    if (messages.isNotEmpty()) {
                        loadedCount++
                        Log.d(TAG, "预加载会话 $sessionId: ${messages.size} 条消息")
                    }
                } catch (e: Exception) {
                    Log.e(TAG, "预加载会话 $sessionId 失败: ${e.message}")
                }
            }

            Log.i(TAG, "预加载完成: $loadedCount/${sessionIds.size} 个会话")
            loadedCount
        } catch (e: Exception) {
            Log.e(TAG, "预加载会话失败: ${e.message}")
            0
        }
    }

    /**
     * 获取存储统计信息
     */
    suspend fun getStorageStats(): StorageStats {
        val sessionCount = storage.getSessionFileCount()
        return StorageStats(
            sessionCount = sessionCount
        )
    }

    data class StorageStats(
        val sessionCount: Int
    )
}
