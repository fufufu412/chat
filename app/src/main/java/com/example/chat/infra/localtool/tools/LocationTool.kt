package com.example.chat.infra.localtool.tools

import android.content.Context
import android.content.pm.PackageManager
import android.util.Log
import androidx.core.content.ContextCompat
import com.google.android.gms.location.FusedLocationProviderClient
import com.google.android.gms.location.LocationServices
import com.google.android.gms.location.Priority
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlin.coroutines.resume

/**
 * 定位工具类
 * 使用 FusedLocationProviderClient 获取经纬度
 * 混合定位模式：优先 GPS，回退网络定位
 */
class LocationTool(private val context: Context) {

    companion object {
        private const val TAG = "LocationTool"
    }

    private val fusedLocationClient: FusedLocationProviderClient =
        LocationServices.getFusedLocationProviderClient(context)

    /**
     * 获取当前位置的经纬度
     * 混合定位：优先高精度（GPS），不可用时回退到低功耗（网络）
     * 需要运行时权限：ACCESS_FINE_LOCATION 或 ACCESS_COARSE_LOCATION
     *
     * @return JSON 格式的定位结果，包含 latitude、longitude、accuracy、provider
     */
    suspend fun getLocation(): String = withContext(Dispatchers.IO) {
        try {
            // 检查权限
            val hasFineLocation = ContextCompat.checkSelfPermission(
                context, android.Manifest.permission.ACCESS_FINE_LOCATION
            ) == PackageManager.PERMISSION_GRANTED

            val hasCoarseLocation = ContextCompat.checkSelfPermission(
                context, android.Manifest.permission.ACCESS_COARSE_LOCATION
            ) == PackageManager.PERMISSION_GRANTED

            if (!hasFineLocation && !hasCoarseLocation) {
                return@withContext "错误: 缺少定位权限，需要 ACCESS_FINE_LOCATION 或 ACCESS_COARSE_LOCATION"
            }

            // 根据权限选择优先级
            val priority = if (hasFineLocation) {
                Priority.PRIORITY_HIGH_ACCURACY  // GPS + 网络
            } else {
                Priority.PRIORITY_BALANCED_POWER_ACCURACY  // 网络 + WiFi
            }

            val location = suspendCancellableCoroutine<android.Location?> { continuation ->
                try {
                    fusedLocationClient.getCurrentLocation(priority, null)
                        .addOnSuccessListener { location ->
                            Log.i(TAG, "定位成功: $location")
                            continuation.resume(location)
                        }
                        .addOnFailureListener { e ->
                            Log.e(TAG, "定位失败", e)
                            continuation.resume(null)
                        }
                } catch (e: SecurityException) {
                    Log.e(TAG, "定位权限异常", e)
                    continuation.resume(null)
                }
            }

            if (location != null) {
                val result = buildString {
                    append("定位成功：\n")
                    append("纬度: ${location.latitude}\n")
                    append("经度: ${location.longitude}\n")
                    append("精度: ${location.accuracy}米\n")
                    append("定位方式: ${if (hasFineLocation) "GPS+网络混合" else "网络定位"}\n")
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
}