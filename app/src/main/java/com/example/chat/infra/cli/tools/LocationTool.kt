package com.example.chat.infra.cli.tools

import android.content.Context
import android.util.Log
import com.example.chat.annotations.Tool
import com.example.chat.annotations.ToolMethod
import com.example.chat.core.response.LocationInfo
import com.example.chat.infra.cache.LocationCache
import com.example.chat.infra.location.LocationManager
import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.android.EntryPointAccessors
import dagger.hilt.components.SingletonComponent

/**
 * 定位工具
 *
 * 薄 adapter：
 * - 优先复用 [LocationCache]（应用启动时已经定过一次，30 分钟内直接命中）
 * - 缓存失效或不存在时才调 [LocationManager.getCurrentLocation]，避免每轮对话都重新发 GPS
 * - 拿到新结果同步写回 [LocationCache]，与启动初始化保持一致
 *
 * 与 LLM 的契约：
 * - 成功：单行可读文本（地址 + 经纬度 + 是否缓存）
 * - 失败：以「错误:」前缀开头的单行说明，[com.example.chat.core.agent.tool.ToolExecutor] 会据此把 isError 置 true，LLM 收到失败信号
 */
@Tool(name = "LocationTool", category = "信息获取")
class LocationTool(private val context: Context) {

    companion object {
        private const val TAG = "LocationTool"
        /** LLM 工具调用使用的缓存有效期：30 分钟。比启动用的 24h 更短，对话场景下用户可能在移动 */
        private const val LLM_CACHE_VALIDITY_MS = 30 * 60 * 1000L
        /** 单次定位超时：与启动初始化对齐 */
        private const val LOCATION_TIMEOUT_MS = 10_000L
    }

    @EntryPoint
    @InstallIn(SingletonComponent::class)
    interface LocationToolEntryPoint {
        fun locationCache(): LocationCache
        fun locationManager(): LocationManager
    }

    private val deps by lazy {
        EntryPointAccessors.fromApplication(
            context.applicationContext,
            LocationToolEntryPoint::class.java
        )
    }
    private val locationCache: LocationCache get() = deps.locationCache()
    private val locationManager: LocationManager get() = deps.locationManager()

    @ToolMethod(
        title = "获取位置",
        description = "获取设备当前位置（地址 + 经纬度）。30 分钟内复用应用启动时的定位缓存，避免重复定位。"
    )
    suspend fun getLocation(): String {
        runCatching { locationCache.initialize() }
            .onFailure { Log.w(TAG, "缓存初始化失败，继续走实时定位: ${it.message}") }

        // 1) 命中 30min 缓存：直接返回
        if (locationCache.isCacheValid(LLM_CACHE_VALIDITY_MS)) {
            val cached = locationCache.getCachedLocation()
            if (cached != null) {
                Log.d(TAG, "命中位置缓存: ${cached.address}")
                return formatSuccess(cached, fromCache = true)
            }
        }

        // 2) 缓存失效：发起单次定位，并把结果写回缓存
        val location = locationManager.getCurrentLocation(timeoutMs = LOCATION_TIMEOUT_MS)
        if (location == null || location.errorCode != 0) {
            val reason = when (location?.errorCode) {
                null -> "定位超时（${LOCATION_TIMEOUT_MS / 1000}秒未返回）"
                12 -> "缺少定位权限"
                13 -> "定位服务未开启"
                14 -> "GPS 信号弱，请到开阔地带重试"
                else -> location.errorInfo?.takeIf { it.isNotBlank() }
                    ?: "errorCode=${location.errorCode}"
            }
            Log.w(TAG, "定位失败: $reason")
            return "错误: $reason"
        }

        val info = LocationInfo(
            latitude = location.latitude,
            longitude = location.longitude,
            address = locationManager.getAddressDescription(location),
            city = location.city
        )
        locationCache.cacheLocation(info)
        return formatSuccess(info, fromCache = false)
    }

    private fun formatSuccess(info: LocationInfo, fromCache: Boolean): String {
        val tag = if (fromCache) "（缓存）" else ""
        return "当前位置$tag：${info.address.orEmpty()}（${info.latitude}, ${info.longitude}）"
    }
}
