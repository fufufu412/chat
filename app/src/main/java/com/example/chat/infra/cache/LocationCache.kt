package com.example.chat.infra.cache

import com.example.chat.core.response.LocationInfo
import javax.inject.Inject
import javax.inject.Singleton

/**
 * 位置信息缓存
 * 在应用启动时进行一次定位，缓存位置信息供后续使用
 */
@Singleton
class LocationCache @Inject constructor() {

    private var cachedLocation: LocationInfo? = null
    private var lastUpdateTime: Long = 0

    /**
     * 缓存位置信息
     */
    fun cacheLocation(locationInfo: LocationInfo) {
        cachedLocation = locationInfo
        lastUpdateTime = System.currentTimeMillis()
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
    }

    /**
     * 判断缓存是否有效（24小时内）
     */
    fun isCacheValid(): Boolean {
        if (cachedLocation == null) return false
        val oneDayMs = 24 * 60 * 60 * 1000L
        return System.currentTimeMillis() - lastUpdateTime < oneDayMs
    }
}
