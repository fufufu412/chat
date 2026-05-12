package com.example.chat.ui.splash.initializer

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager as SystemLocationManager
import android.os.Bundle
import android.os.Looper
import android.util.Log
import androidx.core.content.ContextCompat
import com.example.chat.core.response.LocationInfo
import com.example.chat.infra.cache.LocationCache
import com.example.chat.infra.location.LocationManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import javax.inject.Inject
import javax.inject.Singleton

/**
 * 定位初始化器
 *
 * 负责应用启动时的定位逻辑，支持：
 * - 高德地图定位（优先）
 * - 系统定位兜底
 * - 缓存有效性检查（24小时内不重复定位）
 */
@Singleton
class LocationInitializer @Inject constructor(
    private val locationManager: LocationManager,
    private val locationCache: LocationCache
) {
    companion object {
        private const val TAG = "LocationInitializer"
        private const val AMAP_TIMEOUT_MS = 10000L
        private const val SYSTEM_LOCATION_TIMEOUT_MS = 5000L
    }

    /**
     * 执行定位初始化
     * 检查缓存有效性，有效则跳过定位
     */
    suspend fun initialize(context: Context): Boolean {
        // 先初始化缓存（从持久化存储加载）
        locationCache.initialize()

        // 检查缓存有效性
        if (locationCache.isCacheValid()) {
            Log.d(TAG, "位置缓存有效，跳过定位。缓存地址: ${locationCache.getCachedLocation()?.address}")
            return true
        }

        // 检查权限
        if (!hasLocationPermission(context)) {
            Log.w(TAG, "无定位权限")
            return false
        }

        Log.d(TAG, "位置缓存无效或不存在，执行定位")
        return performLocationUpdate(context)
    }

    /**
     * 检查是否有定位权限
     */
    fun hasLocationPermission(context: Context): Boolean {
        val fineLocation = ContextCompat.checkSelfPermission(
            context, Manifest.permission.ACCESS_FINE_LOCATION
        ) == PackageManager.PERMISSION_GRANTED
        val coarseLocation = ContextCompat.checkSelfPermission(
            context, Manifest.permission.ACCESS_COARSE_LOCATION
        ) == PackageManager.PERMISSION_GRANTED
        return fineLocation || coarseLocation
    }

    /**
     * 执行定位更新
     * 优先使用高德地图定位，失败时使用系统定位作为兜底
     */
    private suspend fun performLocationUpdate(context: Context): Boolean {
        return try {
            val location = locationManager.getCurrentLocation(timeoutMs = AMAP_TIMEOUT_MS)
            if (location != null && location.errorCode == 0) {
                val locationInfo = LocationInfo(
                    latitude = location.latitude,
                    longitude = location.longitude,
                    address = locationManager.getAddressDescription(location),
                    city = location.city
                )
                locationCache.cacheLocation(locationInfo)
                Log.d(TAG, "高德定位成功: ${locationInfo.address}, lat=${locationInfo.latitude}, lng=${locationInfo.longitude}")
                true
            } else {
                Log.w(TAG, "高德定位失败: errorCode=${location?.errorCode}, errorInfo=${location?.errorInfo}，尝试系统定位兜底")
                fallbackToSystemLocation(context)
            }
        } catch (e: Exception) {
            Log.e(TAG, "高德定位异常: ${e.message}，尝试系统定位兜底")
            fallbackToSystemLocation(context)
        }
    }

    /**
     * 系统定位兜底方案
     */
    @SuppressLint("MissingPermission")
    private suspend fun fallbackToSystemLocation(context: Context): Boolean = withContext(Dispatchers.IO) {
        try {
            val systemLocationManager = context.getSystemService(Context.LOCATION_SERVICE) as? SystemLocationManager
            if (systemLocationManager == null) {
                Log.e(TAG, "系统 LocationManager 不可用")
                return@withContext false
            }

            if (!hasLocationPermission(context)) {
                Log.e(TAG, "无定位权限，无法使用系统定位")
                return@withContext false
            }

            // 尝试获取最后已知位置
            val providers = listOf(
                SystemLocationManager.GPS_PROVIDER,
                SystemLocationManager.NETWORK_PROVIDER,
                SystemLocationManager.PASSIVE_PROVIDER
            )

            var lastKnownLocation: Location? = null
            for (provider in providers) {
                try {
                    val location = systemLocationManager.getLastKnownLocation(provider)
                    if (location != null) {
                        if (lastKnownLocation == null || location.time > lastKnownLocation.time) {
                            lastKnownLocation = location
                            Log.d(TAG, "从 $provider 获取到最后已知位置")
                        }
                    }
                } catch (e: SecurityException) {
                    Log.w(TAG, "从 $provider 获取位置权限被拒绝: ${e.message}")
                } catch (e: Exception) {
                    Log.w(TAG, "从 $provider 获取位置失败: ${e.message}")
                }
            }

            if (lastKnownLocation != null) {
                cacheLocationFromSystem(lastKnownLocation)
                true
            } else {
                Log.d(TAG, "无最后已知位置，请求系统单次定位")
                requestSingleLocation(context, systemLocationManager)
            }
        } catch (e: Exception) {
            Log.e(TAG, "系统定位兜底失败: ${e.message}")
            false
        }
    }

    /**
     * 请求单次系统定位
     */
    @SuppressLint("MissingPermission")
    private suspend fun requestSingleLocation(
        context: Context,
        systemLocationManager: SystemLocationManager
    ): Boolean = withContext(Dispatchers.IO) {
        if (!hasLocationPermission(context)) {
            return@withContext false
        }

        val locationResult = kotlinx.coroutines.CompletableDeferred<Location?>()

        val locationListener = object : LocationListener {
            override fun onLocationChanged(location: Location) {
                Log.d(TAG, "系统单次定位成功")
                locationResult.complete(location)
            }

            override fun onProviderDisabled(provider: String) {
                Log.w(TAG, "定位提供者已禁用: $provider")
            }

            override fun onProviderEnabled(provider: String) {
                Log.d(TAG, "定位提供者已启用: $provider")
            }

            @Deprecated("Deprecated in Java")
            override fun onStatusChanged(provider: String?, status: Int, extras: Bundle?) {
                // 不处理
            }
        }

        try {
            // 尝试网络定位（更快）
            if (systemLocationManager.isProviderEnabled(SystemLocationManager.NETWORK_PROVIDER)) {
                systemLocationManager.requestLocationUpdates(
                    SystemLocationManager.NETWORK_PROVIDER,
                    0L,
                    0f,
                    locationListener,
                    Looper.getMainLooper()
                )
            }

            // 同时尝试 GPS 定位（更精确）
            if (systemLocationManager.isProviderEnabled(SystemLocationManager.GPS_PROVIDER)) {
                systemLocationManager.requestLocationUpdates(
                    SystemLocationManager.GPS_PROVIDER,
                    0L,
                    0f,
                    locationListener,
                    Looper.getMainLooper()
                )
            }

            // 等待定位结果
            val location = withTimeoutOrNull(SYSTEM_LOCATION_TIMEOUT_MS) {
                locationResult.await()
            }

            // 移除监听器
            systemLocationManager.removeUpdates(locationListener)

            if (location != null) {
                cacheLocationFromSystem(location)
                true
            } else {
                Log.w(TAG, "系统单次定位超时")
                false
            }
        } catch (e: SecurityException) {
            Log.e(TAG, "系统单次定位权限被拒绝: ${e.message}")
            systemLocationManager.removeUpdates(locationListener)
            false
        } catch (e: Exception) {
            Log.e(TAG, "系统单次定位异常: ${e.message}")
            systemLocationManager.removeUpdates(locationListener)
            false
        }
    }

    /**
     * 从系统 Location 缓存位置信息
     */
    private fun cacheLocationFromSystem(location: Location) {
        val locationInfo = LocationInfo(
            latitude = location.latitude,
            longitude = location.longitude,
            address = "经度: ${String.format("%.4f", location.longitude)}, 纬度: ${String.format("%.4f", location.latitude)}",
            city = null
        )
        locationCache.cacheLocation(locationInfo)
        Log.d(TAG, "系统定位缓存成功: lat=${locationInfo.latitude}, lng=${locationInfo.longitude}")
    }
}
