package com.example.chat.ui.splash

import android.Manifest
import android.app.AlarmManager
import android.app.Dialog
import android.content.Intent
import android.content.pm.PackageManager
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager as SystemLocationManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Looper
import android.provider.Settings
import android.util.Log
import androidx.appcompat.app.AppCompatActivity
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import androidx.lifecycle.ProcessLifecycleOwner
import androidx.lifecycle.lifecycleScope
import com.example.chat.R
import com.example.chat.core.protocol.MCPManager
import com.example.chat.core.prompt.PromptRuntime
import com.example.chat.core.response.LocationInfo
import com.example.chat.infra.cache.ContactCache
import com.example.chat.infra.cache.LocationCache
import com.example.chat.infra.location.LocationManager
import com.example.chat.infra.service.VoiceAssistantService
import com.example.chat.infra.storage.SecureStorage
import com.example.chat.ui.components.AuthDialogHelper
import com.example.chat.ui.components.AuthDialogConfig
import com.example.chat.ui.role.RoleConfigActivity
import com.example.chat.ui.chat.emoji.EmojiStickerLoader
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.CompletableDeferred
import android.widget.Toast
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

    @Inject
    lateinit var mcpManager: MCPManager

    // 用于确保只导航一次，防止重复导航
    private val hasNavigated = AtomicBoolean(false)

    // 权限对话框
    private var permissionDialog: Dialog? = null

    // 健身运动权限请求的 Deferred，用于阻塞式等待
    private var activityRecognitionDeferred: CompletableDeferred<Boolean>? = null

    // MCP 测试结果数据类
    private data class ServerTestResult(
        val serverId: String,
        val serverName: String,
        val success: Boolean,
        val message: String?
    )

    private data class MCPTestResult(
        val successCount: Int,
        val failedNames: List<String>
    )

    companion object {
        private const val LOCATION_PERMISSION_REQUEST_CODE = 1001
        private const val EXACT_ALARM_PERMISSION_REQUEST_CODE = 1002
        private const val ACTIVITY_RECOGNITION_REQUEST_CODE = 1003
        private const val TAG = "SplashActivity"
        private const val MAX_WAIT_TIME_MS = 8000L // 最大等待时间8秒
        private const val MIN_DISPLAY_TIME_MS = 1500L // 最小显示时间1.5秒
        private const val MCP_CACHE_TTL_MS = 3 * 60 * 60 * 1000L // MCP 缓存 TTL: 3小时
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_splash)

        // 记录开始时间，确保动画至少显示一段时间
        val startTime = System.currentTimeMillis()

        // 启动所有初始化任务
        lifecycleScope.launch {
            try {
                // 先检查并请求特殊权限（阻塞式）
                checkAndRequestSpecialPermissionsBlocking()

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

                // 启动 MCP 连通性测试（后台运行，不阻塞）
                startMCPConnectivityTest()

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
     * 检查并请求特殊权限（阻塞式）
     * 包括：精确闹钟权限、悬浮窗权限、健身运动权限等
     */
    private suspend fun checkAndRequestSpecialPermissionsBlocking() {
        // 等待 Activity 完全显示
        delay(500)

        // 检查健身运动权限 (Android 10+) - 阻塞式
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val permission = Manifest.permission.ACTIVITY_RECOGNITION
            val isGranted = ContextCompat.checkSelfPermission(this, permission) == PackageManager.PERMISSION_GRANTED

            if (!isGranted) {
                Log.w(TAG, "健身运动权限未授权，显示请求对话框")
                // 阻塞式等待用户响应
                val granted = showActivityRecognitionPermissionDialogBlocking()
                Log.d(TAG, "健身运动权限请求结果: $granted")
            }
        }

        // 检查精确闹钟权限 (Android 12+) - 非阻塞，因为需要跳转设置
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            val alarmManager = getSystemService(ALARM_SERVICE) as AlarmManager
            if (!alarmManager.canScheduleExactAlarms()) {
                Log.w(TAG, "精确闹钟权限未授权，显示引导对话框")
                showExactAlarmPermissionDialog()
            }
        }

        // 检查悬浮窗权限 - 非阻塞
        if (!Settings.canDrawOverlays(this)) {
            Log.w(TAG, "悬浮窗权限未授权")
        }
    }

    /**
     * 显示健身运动权限请求对话框（阻塞式）
     * @return 用户是否授权
     */
    private suspend fun showActivityRecognitionPermissionDialogBlocking(): Boolean {
        val deferred = CompletableDeferred<Boolean>()
        activityRecognitionDeferred = deferred

        withContext(Dispatchers.Main) {
            permissionDialog?.dismiss()
            permissionDialog = AuthDialogHelper.show(
                context = this@SplashActivity,
                config = AuthDialogConfig(
                    title = "需要健身运动权限",
                    message = "为了提供步数统计、运动记录等功能，需要获取健身运动权限。\n\n授权后可以：\n• 记录每日步数\n• 追踪运动数据\n• 提供健康建议",
                    iconRes = R.drawable.ic_directions_run,
                    confirmText = "授权",
                    cancelText = "暂不需要"
                ),
                onConfirm = {
                    // 用户确认，请求权限
                    ActivityCompat.requestPermissions(
                        this@SplashActivity,
                        arrayOf(Manifest.permission.ACTIVITY_RECOGNITION),
                        ACTIVITY_RECOGNITION_REQUEST_CODE
                    )
                    // 注意：结果在 onRequestPermissionsResult 中处理
                },
                onCancel = {
                    Log.d(TAG, "用户拒绝健身运动权限")
                    deferred.complete(false)
                },
                onDismiss = {
                    // 对话框消失时，如果还没完成，则视为拒绝
                    if (!deferred.isCompleted) {
                        deferred.complete(false)
                    }
                }
            )
        }

        return deferred.await()
    }

    /**
     * 显示精确闹钟权限引导对话框 - 使用共享组件
     */
    private fun showExactAlarmPermissionDialog() {
        permissionDialog?.dismiss()
        permissionDialog = AuthDialogHelper.showPermissionGuide(
            context = this,
            title = "需要精确闹钟权限",
            message = "为了让定时提醒能够准时触发，需要授权「设置精确闹钟」权限。\n\n请在设置页面中找到并开启「闹钟和提醒」权限。",
            iconRes = R.drawable.ic_timer,
            onGoSettings = {
                openExactAlarmSettings()
            },
            onLater = {
                // 用户选择稍后，不做处理
            }
        )
    }

    private fun dismissPermissionDialog() {
        permissionDialog?.dismiss()
        permissionDialog = null
    }

    /**
     * 打开精确闹钟设置页面
     */
    private fun openExactAlarmSettings() {
        try {
            val intent = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
                data = Uri.fromParts("package", packageName, null)
            }
            startActivity(intent)
        } catch (e: Exception) {
            Log.e(TAG, "无法打开应用设置页面: ${e.message}")
            // 回退到应用列表页面
            val intent = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
                data = Uri.fromParts("package", packageName, null)
            }
            startActivity(intent)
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
        when (requestCode) {
            LOCATION_PERMISSION_REQUEST_CODE -> {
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
            ACTIVITY_RECOGNITION_REQUEST_CODE -> {
                val granted = grantResults.isNotEmpty() && grantResults[0] == PackageManager.PERMISSION_GRANTED
                if (granted) {
                    Log.d(TAG, "Activity recognition permission granted")
                } else {
                    Log.w(TAG, "Activity recognition permission denied")
                }
                // 完成阻塞式等待
                activityRecognitionDeferred?.complete(granted)
                activityRecognitionDeferred = null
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

    /**
     * 启动 MCP 服务器连通性测试
     * 使用应用级 scope，确保任务完成
     * 带缓存机制，3小时内不重复测试
     */
    private fun startMCPConnectivityTest() {
        ProcessLifecycleOwner.get().lifecycleScope.launch(Dispatchers.IO) {
            try {
                val servers = secureStorage.getMCPServers()
                if (servers.isEmpty()) {
                    return@launch
                }

                val currentTime = System.currentTimeMillis()

                // 检查是否所有服务器都在缓存有效期内
                val allCached = servers.all { server ->
                    server.lastConnectTime != null &&
                    (currentTime - server.lastConnectTime) < MCP_CACHE_TTL_MS
                }

                if (allCached) {
                    // 所有服务器都在缓存有效期内，跳过测试
                    Log.d(TAG, "MCP 连接状态在缓存有效期内，跳过测试")
                    // 同步加载到 MCPManager
                    mcpManager.loadServers(servers)
                    return@launch
                }

                // 有服务器需要测试
                val result = testAllMCPServers(servers)
                withContext(Dispatchers.Main) {
                    handleMCPTestResult(result)
                }
            } catch (e: Exception) {
                Log.e(TAG, "MCP 测试异常: ${e.message}")
            }
        }
    }

    /**
     * 并发测试所有 MCP 服务器
     */
    private suspend fun testAllMCPServers(servers: List<com.example.chat.core.protocol.MCPServerConfig>): MCPTestResult {
        if (servers.isEmpty()) {
            return MCPTestResult(0, emptyList())
        }

        val currentTime = System.currentTimeMillis()

        // 过滤出需要测试的服务器（缓存过期或从未测试过）
        val serversToTest = servers.filter { server ->
            server.lastConnectTime == null ||
            (currentTime - server.lastConnectTime) >= MCP_CACHE_TTL_MS
        }

        // 缓存有效的服务器直接使用缓存结果
        val cachedResults = servers.filter { server ->
            server.lastConnectTime != null &&
            (currentTime - server.lastConnectTime) < MCP_CACHE_TTL_MS
        }.map { server ->
            ServerTestResult(
                serverId = server.id,
                serverName = server.name,
                success = server.lastConnectSuccess,
                message = null
            )
        }

        // 并发测试需要测试的服务器
        val testResults = if (serversToTest.isNotEmpty()) {
            coroutineScope {
                serversToTest.map { server ->
                    async(Dispatchers.IO) {
                        val testResult = mcpManager.testConnection(server)
                        ServerTestResult(
                            serverId = server.id,
                            serverName = server.name,
                            success = testResult.success,
                            message = testResult.message
                        )
                    }
                }.awaitAll()
            }
        } else {
            emptyList()
        }

        // 更新测试过的服务器状态
        testResults.forEach { result ->
            secureStorage.updateMCPServerStatus(
                serverId = result.serverId,
                success = result.success,
                time = currentTime
            )

            // 连接失败时清除工具缓存
            if (!result.success) {
                secureStorage.clearMCPTools(result.serverId)
                Log.w(TAG, "MCP 服务器 ${result.serverName} 连接失败: ${result.message}")
            }
        }

        // 合并结果
        val allResults = cachedResults + testResults

        // 同步更新 MCPManager 内存状态
        val updatedServers = secureStorage.getMCPServers()
        mcpManager.loadServers(updatedServers)

        val failedNames = allResults.filter { !it.success }.map { it.serverName }
        return MCPTestResult(
            successCount = allResults.count { it.success },
            failedNames = failedNames
        )
    }

    /**
     * 处理 MCP 测试结果，显示提示
     */
    private fun handleMCPTestResult(result: MCPTestResult) {
        if (result.failedNames.isNotEmpty()) {
            val message = buildString {
                append("MCP 连接: ${result.successCount}个成功")
                append("，失败: ")
                append(result.failedNames.joinToString(", "))
            }
            Toast.makeText(
                applicationContext,
                message,
                Toast.LENGTH_LONG
            ).show()
        }
    }

    private fun navigateToRoleConfig() {
        dismissPermissionDialog()
        startActivity(Intent(this, RoleConfigActivity::class.java))
        finish()
        overridePendingTransition(android.R.anim.fade_in, android.R.anim.fade_out)
    }

    override fun onDestroy() {
        super.onDestroy()
        dismissPermissionDialog()
    }
}
