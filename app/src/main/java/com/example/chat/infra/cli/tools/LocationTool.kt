package com.example.chat.infra.cli.tools

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.util.Log
import com.amap.api.location.AMapLocation
import com.amap.api.location.AMapLocationClient
import com.amap.api.location.AMapLocationClientOption
import com.amap.api.location.AMapLocationListener
import com.example.chat.annotations.Tool
import com.example.chat.annotations.ToolMethod
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.coroutines.resume

/**
 * 定位工具类
 * 使用高德地图 SDK 获取精确位置（经纬度 + 详细地址）
 */
@Tool(name = "LocationTool", category = "信息获取")
class LocationTool(private val context: Context) {

    companion object {
        private const val TAG = "LocationTool"
    }

    private val mainHandler = Handler(Looper.getMainLooper())

    /**
     * 获取当前位置的经纬度和详细地址
     * 使用高德地图高精度定位：GPS + 网络混合模式
     *
     * @return 定位结果，包含 latitude、longitude、accuracy、地址信息
     */
    @ToolMethod(title = "获取位置", description = "获取当前设备的地理位置(经纬度和详细地址)，使用高德地图高精度定位")
    suspend fun getLocation(): String = withContext(Dispatchers.IO) {
        try {
            val location = getAMapLocation()

            if (location != null) {
                val address = buildString {
                    if (!location.province.isNullOrBlank()) append(location.province)
                    if (!location.city.isNullOrBlank()) append(location.city)
                    if (!location.district.isNullOrBlank()) append(location.district)
                    if (!location.street.isNullOrBlank()) append(location.street)
                    if (isEmpty()) {
                        append(location.address ?: "未知地址")
                    }
                }

                val result = buildString {
                    append("定位成功：\n")
                    append("纬度: ${location.latitude}\n")
                    append("经度: ${location.longitude}\n")
                    append("精度: ${location.accuracy}米\n")
                    append("地址: $address\n")
                    if (!location.poiName.isNullOrBlank()) {
                        append("POI: ${location.poiName}\n")
                    }
                    append("定位方式: ${getLocationType(location.locationType)}\n")
                    append("时间: ${java.text.SimpleDateFormat("yyyy-MM-dd HH:mm:ss", java.util.Locale.getDefault()).format(java.util.Date(location.time))}")
                }
                Log.i(TAG, result)
                return@withContext result
            } else {
                return@withContext "错误: 无法获取位置信息，可能是定位服务未开启或权限不足"
            }
        } catch (e: Exception) {
            Log.e(TAG, "定位异常", e)
            "错误: 定位失败 - ${e.message}"
        }
    }

    private suspend fun getAMapLocation(timeoutMs: Long = 15000): AMapLocation? {
        return withTimeoutOrNull(timeoutMs) {
            suspendCancellableCoroutine { continuation ->
                mainHandler.post {
                    var client: AMapLocationClient? = null
                    try {
                        AMapLocationClient.updatePrivacyShow(context, true, true)
                        AMapLocationClient.updatePrivacyAgree(context, true)

                        client = AMapLocationClient(context)

                        val locationOption = AMapLocationClientOption().apply {
                            locationMode = AMapLocationClientOption.AMapLocationMode.Hight_Accuracy
                            isNeedAddress = true
                            interval = 0
                            isGpsFirst = false
                            httpTimeOut = 30000
                        }

                        client.setLocationOption(locationOption)

                        val locationListener = AMapLocationListener { location ->
                            if (location != null && location.errorCode == 0) {
                                client?.stopLocation()
                                client?.onDestroy()
                                continuation.resume(location)
                            } else {
                                Log.e(TAG, "定位失败: errorCode=${location?.errorCode}, errorInfo=${location?.errorInfo}")
                                client?.stopLocation()
                                client?.onDestroy()
                                continuation.resume(null)
                            }
                        }

                        client.setLocationListener(locationListener)
                        client.startLocation()

                        continuation.invokeOnCancellation {
                            mainHandler.post {
                                client?.stopLocation()
                                client?.onDestroy()
                            }
                        }
                    } catch (e: Exception) {
                        Log.e(TAG, "创建定位客户端失败", e)
                        client?.onDestroy()
                        continuation.resume(null)
                    }
                }
            }
        }
    }

    private fun getLocationType(type: Int): String {
        return when (type) {
            1 -> "GPS定位"
            2 -> "前次定位缓存"
            4 -> "缓存定位"
            5 -> "WiFi定位"
            6 -> "基站定位"
            8 -> "离线定位"
            else -> "网络定位"
        }
    }
}
