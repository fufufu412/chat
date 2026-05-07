package com.example.chat.ui.chat

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager as SystemLocationManager
import android.os.Bundle
import android.os.Looper
import android.util.Log
import androidx.appcompat.app.AppCompatActivity
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import com.example.chat.R
import com.example.chat.core.prompt.PromptRuntime
import com.example.chat.core.response.LocationInfo
import com.example.chat.infra.cache.ContactCache
import com.example.chat.infra.cache.LocationCache
import com.example.chat.infra.location.LocationManager
import com.example.chat.infra.service.VoiceAssistantService
import com.example.chat.infra.storage.SecureStorage
import com.example.chat.ui.role.RoleConfigActivity
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.atomic.AtomicBoolean
import javax.inject.Inject

@AndroidEntryPoint
class SplashActivity : AppCompatActivity() {

    @Inject
    lateinit var contactCache: ContactCache

    @Inject
    lateinit var locationCache: LocationCache

    @Inject
    lateinit var locationManager: LocationManager

    @Inject
    lateinit var secureStorage: SecureStorage

    @Inject
    lateinit var promptRuntime: PromptRuntime

    // 用于确保只导航一次，防止重复导航
    private val hasNavigated = AtomicBoolean(false)

    companion object {
        private const val LOCATION_PERMISSION_REQUEST_CODE = 1001
        private const val TAG = "SplashActivity"
        private const val MAX_WAIT_TIME_MS = 8000L // 最大等待时间8秒
        private const val MIN_DISPLAY_TIME_MS = 1500L // 最小显示时间1.5秒
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_splash)

        // 记录开始时间，确保动画至少显示一段时间
        val startTime = System.currentTimeMillis()

        // 启动所有初始化任务
        lifecycleScope.launch {
            try {
                // 并行执行所有初始化任务
                val deferredTasks = mutableListOf<kotlinx.coroutines.Deferred<*>>()

                // 任务1：预加载联系人列表
                deferredTasks.add(async(Dispatchers.IO) {
                    try {
                        contactCache.preloadContacts()
                    } catch (e: Exception) {
                        Log.e(TAG, "预加载联系人失败: ${e.message}")
                    }
                })

                // 任务2：预加载表情贴纸（在 IO 线程执行，避免阻塞主线程）
                deferredTasks.add(async(Dispatchers.IO) {
                    try {
                        EmojiStickerLoader.preloadAllStickers(this@SplashActivity)
                    } catch (e: Exception) {
                        Log.e(TAG, "预加载表情贴纸失败: ${e.message}")
                    }
                })

                // 任务3：预加载唤醒词模型（如果已开启）
                if (secureStorage.wakeWordEnabled) {
                    Log.i(TAG, "语音唤醒已开启，预加载模型")
                    deferredTasks.add(async(Dispatchers.IO) {
                        try {
                            VoiceAssistantService.preload(this@SplashActivity)
                        } catch (e: Exception) {
                            Log.e(TAG, "预加载唤醒词模型失败: ${e.message}")
                        }
                    })
                }

                // 任务4：定位（如果有权限）
                val hasLocationPermission = checkLocationPermission()
                if (hasLocationPermission) {
                    deferredTasks.add(async(Dispatchers.IO) {
                        try {
                            performLocationUpdate()
                        } catch (e: Exception) {
                            Log.e(TAG, "定位失败: ${e.message}")
                        }
                    })
                } else {
                    // 没有权限，请求权限（异步处理）
                    requestLocationPermission()
                }

                // 任务5：初始化 Prompt Runtime
                deferredTasks.add(async(Dispatchers.IO) {
                    try {
                        val result = promptRuntime.initialize()
                        if (result.isSuccess) {
                            Log.i(TAG, "Prompt Runtime 初始化成功: ${promptRuntime.getStats()}")
                        } else {
                            Log.e(TAG, "Prompt Runtime 初始化失败: ${result.exceptionOrNull()?.message}")
                        }
                    } catch (e: Exception) {
                        Log.e(TAG, "Prompt Runtime 初始化异常: ${e.message}")
                    }
                })

                // 等待所有任务完成，设置超时保护
                withTimeoutOrNull(MAX_WAIT_TIME_MS) {
                    deferredTasks.awaitAll()
                }

                // 确保动画至少显示最小时间
                val elapsed = System.currentTimeMillis() - startTime
                if (elapsed < MIN_DISPLAY_TIME_MS) {
                    delay(MIN_DISPLAY_TIME_MS - elapsed)
                }

                // 所有任务完成，导航到下一页
                navigateIfNotYet()
            } catch (e: Exception) {
                Log.e(TAG, "初始化任务异常: ${e.message}")
                // 即使出错也要导航，避免卡死
                navigateIfNotYet()
            }
        }
    }

    /**
     * 安全导航，确保只导航一次
     */
    private fun navigateIfNotYet() {
        if (hasNavigated.compareAndSet(false, true)) {
            navigateToRoleConfig()
        }
    }

    /**
     * 检查是否有定位权限
     */
    private fun checkLocationPermission(): Boolean {
        val fineLocation = ContextCompat.checkSelfPermission(
            this, Manifest.permission.ACCESS_FINE_LOCATION
        ) == PackageManager.PERMISSION_GRANTED
        val coarseLocation = ContextCompat.checkSelfPermission(
            this, Manifest.permission.ACCESS_COARSE_LOCATION
        ) == PackageManager.PERMISSION_GRANTED
        return fineLocation || coarseLocation
    }

    /**
     * 请求定位权限
     */
    private fun requestLocationPermission() {
        ActivityCompat.requestPermissions(
            this,
            arrayOf(
                Manifest.permission.ACCESS_FINE_LOCATION,
                Manifest.permission.ACCESS_COARSE_LOCATION
            ),
            LOCATION_PERMISSION_REQUEST_CODE
        )
    }

    /**
     * 权限请求结果回调
     */
    override fun onRequestPermissionsResult(
        requestCode: Int,
        permissions: Array<out String>,
        grantResults: IntArray
    ) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == LOCATION_PERMISSION_REQUEST_CODE) {
            if (grantResults.isNotEmpty() && grantResults[0] == PackageManager.PERMISSION_GRANTED) {
                // 权限授予成功，在后台执行定位
                Log.d(TAG, "Location permission granted")
                lifecycleScope.launch(Dispatchers.IO) {
                    try {
                        performLocationUpdate()
                    } catch (e: Exception) {
                        Log.e(TAG, "权限授予后定位失败: ${e.message}")
                    }
                }
            } else {
                Log.w(TAG, "Location permission denied")
            }
        }
    }

    /**
     * 执行定位更新
     * 优先使用高德地图定位，失败时使用系统定位作为兜底
     */
    private suspend fun performLocationUpdate() {
        try {
            val location = locationManager.getCurrentLocation(timeoutMs = 10000)
            if (location != null && location.errorCode == 0) {
                val locationInfo = LocationInfo(
                    latitude = location.latitude,
                    longitude = location.longitude,
                    address = locationManager.getAddressDescription(location),
                    city = location.city
                )
                locationCache.cacheLocation(locationInfo)
                Log.d(TAG, "高德定位成功: ${locationInfo.address}, lat=${locationInfo.latitude}, lng=${locationInfo.longitude}")
            } else {
                Log.w(TAG, "高德定位失败: errorCode=${location?.errorCode}, errorInfo=${location?.errorInfo}，尝试系统定位兜底")
                // 高德定位失败，使用系统定位作为兜底
                fallbackToSystemLocation()
            }
        } catch (e: Exception) {
            Log.e(TAG, "高德定位异常: ${e.message}，尝试系统定位兜底")
            // 高德定位异常，使用系统定位作为兜底
            fallbackToSystemLocation()
        }
    }

    /**
     * 系统定位兜底方案
     * 使用 Android 系统 LocationManager 获取经纬度
     */
    private suspend fun fallbackToSystemLocation() = withContext(Dispatchers.IO) {
        try {
            val systemLocationManager = getSystemService(LOCATION_SERVICE) as? SystemLocationManager
            if (systemLocationManager == null) {
                Log.e(TAG, "系统 LocationManager 不可用")
                return@withContext
            }

            // 检查权限
            if (ContextCompat.checkSelfPermission(this@SplashActivity, Manifest.permission.ACCESS_FINE_LOCATION)
                != PackageManager.PERMISSION_GRANTED &&
                ContextCompat.checkSelfPermission(this@SplashActivity, Manifest.permission.ACCESS_COARSE_LOCATION)
                != PackageManager.PERMISSION_GRANTED) {
                Log.e(TAG, "无定位权限，无法使用系统定位")
                return@withContext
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
                        // 选择最新的位置
                        if (lastKnownLocation == null || location.time > lastKnownLocation.time) {
                            lastKnownLocation = location
                            Log.d(TAG, "从 $provider 获取到最后已知位置")
                        }
                    }
                } catch (e: Exception) {
                    Log.w(TAG, "从 $provider 获取位置失败: ${e.message}")
                }
            }

            if (lastKnownLocation != null) {
                // 使用最后已知位置
                cacheLocationFromSystem(lastKnownLocation)
            } else {
                // 没有最后已知位置，请求单次定位
                Log.d(TAG, "无最后已知位置，请求系统单次定位")
                requestSingleLocation(systemLocationManager)
            }
        } catch (e: Exception) {
            Log.e(TAG, "系统定位兜底失败: ${e.message}")
        }
    }

    /**
     * 请求单次系统定位
     */
    private suspend fun requestSingleLocation(systemLocationManager: SystemLocationManager) = withContext(Dispatchers.IO) {
        if (ContextCompat.checkSelfPermission(this@SplashActivity, Manifest.permission.ACCESS_FINE_LOCATION)
            != PackageManager.PERMISSION_GRANTED &&
            ContextCompat.checkSelfPermission(this@SplashActivity, Manifest.permission.ACCESS_COARSE_LOCATION)
            != PackageManager.PERMISSION_GRANTED) {
            return@withContext
        }

        // 使用 CompletableDeferred 来等待定位结果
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

            // 等待定位结果，最多5秒
            val location = withTimeoutOrNull(5000L) {
                locationResult.await()
            }

            // 移除监听器
            systemLocationManager.removeUpdates(locationListener)

            if (location != null) {
                cacheLocationFromSystem(location)
            } else {
                Log.w(TAG, "系统单次定位超时")
            }
        } catch (e: Exception) {
            Log.e(TAG, "系统单次定位异常: ${e.message}")
            systemLocationManager.removeUpdates(locationListener)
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
            city = null // 系统定位无法直接获取城市，需要逆地理编码
        )
        locationCache.cacheLocation(locationInfo)
        Log.d(TAG, "系统定位缓存成功: lat=${locationInfo.latitude}, lng=${locationInfo.longitude}")
    }

    private fun navigateToRoleConfig() {
        startActivity(Intent(this, RoleConfigActivity::class.java))
        finish()
        overridePendingTransition(android.R.anim.fade_in, android.R.anim.fade_out)
    }
}
