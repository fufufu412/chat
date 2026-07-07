package com.example.chat.infra.cli.tools

import android.content.Context
import android.util.Log
import com.example.chat.annotations.Tool
import com.example.chat.annotations.ToolMethod
import com.example.chat.core.agent.tool.ToolStructuredResult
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
 * - 优先复用 [LocationCache]（应用启动时已定过一次，30 分钟内直接命中）
 * - 缓存失效或不存在时才调 [LocationManager.getCurrentLocation]
 * - 拿到新结果同步写回 [LocationCache]
 *
 * 与 LLM 的契约（通过 [ToolStructuredResult] 三通道返回）：
 * - 成功：返回 [LocationToolResult]，含 userMessage（可读文本）+ structured（city/lat/lng 等字段）
 * - 失败：返回以「错误:」开头的字符串，ToolExecutor 据此标记 isError=true
 */
@Tool(name = "LocationTool", category = "信息获取")
class LocationTool(private val context: Context) {

    /** 成功返回结构：userMessage 给 LLM 看，structured 供 {{stepN.output.city}} 直接命中 */
    private data class LocationToolResult(
        override val userMessage: String,
        override val structured: Map<String, Any?>
    ) : ToolStructuredResult {
        override val extra: Map<String, Any?> get() = emptyMap()
    }

    companion object {
        private const val TAG = "LocationTool"
        private const val LLM_CACHE_VALIDITY_MS = 30 * 60 * 1000L
        private const val LOCATION_TIMEOUT_MS = 10_000L
    }

    @EntryPoint
    @InstallIn(SingletonComponent::class)
    interface LocationToolEntryPoint {
        fun locationCache(): LocationCache
        fun locationManager(): LocationManager
    }

    private val deps by lazy {
        EntryPointAccessors.fromApplication(context.applicationContext, LocationToolEntryPoint::class.java)
    }
    private val locationCache: LocationCache get() = deps.locationCache()
    private val locationManager: LocationManager get() = deps.locationManager()

    @ToolMethod(
        title = "获取位置",
        description = "获取用户当前位置，包含地址、经纬度。"
    )
    suspend fun getLocation(): Any {
        runCatching { locationCache.initialize() }
            .onFailure { Log.w(TAG, "缓存初始化失败，继续走实时定位: ${it.message}") }

        if (locationCache.isCacheValid(LLM_CACHE_VALIDITY_MS)) {
            val cached = locationCache.getCachedLocation()
            if (cached != null) {
                Log.d(TAG, "命中位置缓存: ${cached.address}")
                return formatSuccess(cached)
            }
        }

        val location = locationManager.getCurrentLocation(timeoutMs = LOCATION_TIMEOUT_MS)
        if (location == null || location.errorCode != 0) {
            val reason = when (location?.errorCode) {
                null -> "定位超时（${LOCATION_TIMEOUT_MS / 1000}秒未返回）"
                12 -> "缺少定位权限"
                13 -> "定位服务未开启"
                14 -> "GPS 信号弱，请到开阔地带重试"
                else -> location.errorInfo?.takeIf { it.isNotBlank() } ?: "errorCode=${location.errorCode}"
            }
            Log.w(TAG, "定位失败: $reason")
            return "错误: $reason"
        }

        val info = LocationInfo(
            latitude = location.latitude, longitude = location.longitude,
            address = locationManager.getAddressDescription(location), city = location.city
        )
        locationCache.cacheLocation(info)
        return LocationToolResult(
            userMessage = "当前位置：${info.address.orEmpty()}（${info.latitude}, ${info.longitude}）",
            structured = buildStructured(info, location.province, location.district, location.street)
        )
    }

    private fun formatSuccess(info: LocationInfo): LocationToolResult {
        return LocationToolResult(
            userMessage = "当前位置：${info.address.orEmpty()}（${info.latitude}, ${info.longitude}）",
            structured = buildStructured(info)
        )
    }

    /** 把可用字段填入 structured Map；空值跳过避免污染 */
    private fun buildStructured(
        info: LocationInfo,
        province: String? = null,
        district: String? = null,
        street: String? = null
    ): Map<String, Any?> = buildMap {
        put("latitude", info.latitude)
        put("longitude", info.longitude)
        info.city?.takeIf { it.isNotBlank() }?.let { put("city", it) }
        info.address?.takeIf { it.isNotBlank() }?.let { put("address", it) }
        province?.takeIf { it.isNotBlank() }?.let { put("province", it) }
        district?.takeIf { it.isNotBlank() }?.let { put("district", it) }
        street?.takeIf { it.isNotBlank() }?.let { put("street", it) }
    }
}
