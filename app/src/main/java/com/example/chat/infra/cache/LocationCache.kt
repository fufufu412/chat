package com.example.chat.infra.cache

import android.util.Log
import com.example.chat.core.response.LocationInfo
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import javax.inject.Inject
import javax.inject.Singleton

/**
 * 位置信息缓存
 *
 * 在应用启动时进行一次定位，缓存位置信息供后续使用
 * 支持持久化存储，应用重启后可恢复缓存
 *
 * 缓存有效期：24小时
 */
@Singleton
class LocationCache @Inject constructor(
    private val storage: ShortTermMemoryStorage
) {
    companion object {
        private const val TAG = "LocationCache"
        private const val CACHE_VALIDITY_MS = 24 * 60 * 60 * 1000L  // 24小时
    }

    private var cachedLocation: LocationInfo? = null
    private var lastUpdateTime: Long = 0
    private var initialized = false

    // 协程作用域用于后台保存
    private val ioScope = CoroutineScope(Dispatchers.IO)

    /**
     * 初始化缓存（从持久化存储加载）
     */
    suspend fun initialize() {
        if (initialized) return

        try {
            val dto = storage.loadLocation()
            if (dto != null) {
                cachedLocation = LocationInfo(
                    latitude = dto.latitude,
                    longitude = dto.longitude,
                    address = dto.address,
                    city = dto.city
                )
                lastUpdateTime = dto.timestamp
                Log.d(TAG, "Loaded location from storage: ${dto.address}, age=${(System.currentTimeMillis() - dto.timestamp) / 1000 / 60}min")
            }
            initialized = true
        } catch (e: Exception) {
            Log.e(TAG, "Failed to load location from storage", e)
            initialized = true
        }
    }

    /**
     * 缓存位置信息
     */
    fun cacheLocation(locationInfo: LocationInfo) {
        cachedLocation = locationInfo
        lastUpdateTime = System.currentTimeMillis()

        // 异步保存到持久化存储
        ioScope.launch {
            try {
                storage.saveLocation(
                    LocationDto(
                        latitude = locationInfo.latitude,
                        longitude = locationInfo.longitude,
                        address = locationInfo.address,
                        city = locationInfo.city,
                        timestamp = System.currentTimeMillis()
                    )
                )
                Log.d(TAG, "Saved location to storage")
            } catch (e: Exception) {
                Log.e(TAG, "Failed to save location to storage", e)
            }
        }
    }

    /**
     * 获取缓存的位置信息
     */
    fun getCachedLocation(): LocationInfo? = cachedLocation

    /**
     * 获取上次更新时间
     */
    fun getLastUpdateTime(): Long = lastUpdateTime

    /**
     * 清除缓存
     */
    fun clearCache() {
        cachedLocation = null
        lastUpdateTime = 0

        // 异步清除持久化存储
        ioScope.launch {
            storage.clearLocation()
        }
    }

    /**
     * 判断缓存是否有效（24小时内）
     */
    fun isCacheValid(): Boolean {
        if (cachedLocation == null) return false
        return System.currentTimeMillis() - lastUpdateTime < CACHE_VALIDITY_MS
    }

    /**
     * 判断缓存是否有效（自定义有效期）
     * @param validityMs 有效期（毫秒）
     */
    fun isCacheValid(validityMs: Long): Boolean {
        if (cachedLocation == null) return false
        return System.currentTimeMillis() - lastUpdateTime < validityMs
    }

    /**
     * 获取缓存剩余有效时间（毫秒）
     */
    fun getRemainingValidity(): Long {
        if (cachedLocation == null) return 0
        val remaining = CACHE_VALIDITY_MS - (System.currentTimeMillis() - lastUpdateTime)
        return remaining.coerceAtLeast(0)
    }
}
