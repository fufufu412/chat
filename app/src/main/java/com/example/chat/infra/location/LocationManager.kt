package com.example.chat.infra.location

import android.content.Context
import android.os.Handler
import android.os.Looper
import com.amap.api.location.AMapLocation
import com.amap.api.location.AMapLocationClient
import com.amap.api.location.AMapLocationClientOption
import com.amap.api.location.AMapLocationListener
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.coroutines.resume

/**
 * 高德地图定位管理器
 * 提供获取当前位置（经纬度 + 地址）的功能
 * API Key 配置在 AndroidManifest.xml 中
 */
@Singleton
class LocationManager @Inject constructor(
    private val context: Context
) {
    private var locationClient: AMapLocationClient? = null
    private val mainHandler = Handler(Looper.getMainLooper())

    /**
     * 获取当前位置
     * @param timeoutMs 超时时间（毫秒），默认 15000ms
     * @return AMapLocation? 定位结果，失败返回 null
     */
    suspend fun getCurrentLocation(timeoutMs: Long = 15000): AMapLocation? {
        return withTimeoutOrNull(timeoutMs) {
            suspendCancellableCoroutine { continuation ->
                mainHandler.post {
                    try {
                        // 1. 先设置隐私合规（必须在创建客户端之前）
                        AMapLocationClient.updatePrivacyShow(context, true, true)
                        AMapLocationClient.updatePrivacyAgree(context, true)

                        // 2. 创建定位客户端（API Key 从 AndroidManifest.xml 读取）
                        locationClient = AMapLocationClient(context)

                        // 3. 配置定位参数
                        val locationOption = AMapLocationClientOption().apply {
                            // 高精度定位模式：GPS + 网络
                            locationMode = AMapLocationClientOption.AMapLocationMode.Hight_Accuracy
                            // 是否返回地址信息
                            isNeedAddress = true
                            // 定位间隔（毫秒），单次定位时设置为 0
                            interval = 0
                            // 是否强制使用 GPS
                            isGpsFirst = false
                            // 超时时间
                            httpTimeOut = 30000
                        }

                        locationClient?.setLocationOption(locationOption)

                        // 4. 设置定位监听器
                        val locationListener = AMapLocationListener { location ->
                            if (location != null && location.errorCode == 0) {
                                // 定位成功
                                locationClient?.stopLocation()
                                continuation.resume(location)
                            } else {
                                // 定位失败，打印错误信息
                                android.util.Log.e("LocationManager", "定位失败: errorCode=${location?.errorCode}, errorInfo=${location?.errorInfo}")
                                locationClient?.stopLocation()
                                continuation.resume(null)
                            }
                        }

                        locationClient?.setLocationListener(locationListener)

                        // 5. 启动定位
                        locationClient?.startLocation()

                        // 取消时停止定位
                        continuation.invokeOnCancellation {
                            mainHandler.post {
                                locationClient?.stopLocation()
                                locationClient?.onDestroy()
                            }
                        }
                    } catch (e: Exception) {
                        e.printStackTrace()
                        continuation.resume(null)
                    }
                }
            }
        } ?: null
    }

    /**
     * 获取地址描述
     * @param location AMapLocation
     * @return String 地址字符串，如 "北京市朝阳区"
     */
    fun getAddressDescription(location: AMapLocation): String {
        return buildString {
            if (!location.province.isNullOrBlank()) {
                append(location.province)
            }
            if (!location.city.isNullOrBlank()) {
                append(location.city)
            }
            if (!location.district.isNullOrBlank()) {
                append(location.district)
            }
            if (!location.street.isNullOrBlank()) {
                append(location.street)
            }
            // 如果无法解析完整地址，返回描述
            if (isEmpty()) {
                append(location.address ?: "${location.latitude}, ${location.longitude}")
            }
        }
    }

    /**
     * 停止定位并释放资源
     */
    fun stopLocation() {
        mainHandler.post {
            try {
                locationClient?.stopLocation()
                locationClient?.onDestroy()
                locationClient = null
            } catch (e: Exception) {
                e.printStackTrace()
            }
        }
    }
}
