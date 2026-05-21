package com.example.chat.infra.scheduler.trigger

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.util.Log
import androidx.core.app.ActivityCompat
import com.amap.api.fence.GeoFenceClient
import com.amap.api.fence.GeoFenceListener
import com.amap.api.location.DPoint
import com.example.chat.infra.scheduler.model.Trigger
import com.example.chat.infra.scheduler.model.TriggerConfig
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton

/**
 * 位置触发处理器
 * 使用高德地图 GeoFenceClient 实现进入/离开位置时触发
 *
 * 高德地理围栏 API 文档：https://lbs.amap.com/api/android-location-sdk/guide/android-fence
 */
@Singleton
class LocationTriggerHandler @Inject constructor(
    @ApplicationContext private val context: Context
) {
    private val tag = "LocationTriggerHandler"

    private var geoFenceClient: GeoFenceClient? = null

    // 存储围栏ID与触发器信息的映射
    private val fenceIdToTriggerMap = mutableMapOf<String, FenceTriggerInfo>()

    /**
     * 初始化 GeoFenceClient
     */
    private fun initGeoFenceClient(): GeoFenceClient? {
        if (geoFenceClient == null) {
            try {
                geoFenceClient = GeoFenceClient(context)
                // 设置地理围栏触发后的广播接收器
                geoFenceClient?.setGeoFenceListener(geoFenceListener)

                // 设置触发动作类型：进入 + 离开 + 停留
                // 高德SDK会自动发送广播，需在 AndroidManifest 注册 GeofenceBroadcastReceiver
                geoFenceClient?.setActivateAction(
                    GeoFenceClient.GEOFENCE_IN or GeoFenceClient.GEOFENCE_OUT or GeoFenceClient.GEOFENCE_STAYED
                )

                Log.d(tag, "GeoFenceClient initialized with activate action")
            } catch (e: Exception) {
                Log.e(tag, "Failed to init GeoFenceClient: ${e.message}", e)
            }
        }
        return geoFenceClient
    }

    /**
     * 地理围栏监听器
     */
    private val geoFenceListener = GeoFenceListener { geoFenceList, errorCode, customId ->
        if (errorCode == 0) {
            Log.d(tag, "GeoFence add success, count: ${geoFenceList?.size ?: 0}, customId=$customId")
            // 通过 customId 找到对应的触发器信息并更新 fenceId 映射
            val info = fenceIdToTriggerMap.values.find { it.customId == customId }
            if (info != null) {
                geoFenceList?.forEach { fence ->
                    Log.d(tag, "Fence registered: fenceId=${fence.fenceId}, triggerId=${info.triggerId}, customId=$customId")
                }
            } else {
                Log.w(tag, "No trigger info found for customId: $customId")
            }
        } else {
            Log.e(tag, "GeoFence add failed, error code: $errorCode")
        }
    }

    /**
     * 注册位置触发器（用于行程触发）
     * @param trigger 触发器配置
     * @param itineraryDate 行程日期 (yyyy-MM-dd)
     * @param roleId 角色ID
     */
    fun registerItinerary(trigger: Trigger, itineraryDate: String, roleId: String) {
        val config = trigger.config as? TriggerConfig.GeofenceConfig
            ?: throw IllegalArgumentException("Expected GeofenceConfig for GEOFENCE trigger")

        Log.d(tag, "Registering geofence trigger: id=${trigger.id}, lat=${config.latitude}, lng=${config.longitude}, date=$itineraryDate, roleId=$roleId")

        // 检查权限
        if (!hasLocationPermission()) {
            Log.e(tag, "Missing location permission")
            return
        }

        val client = initGeoFenceClient()
        if (client == null) {
            Log.e(tag, "GeoFenceClient not initialized")
            return
        }

        // customId 格式: {itemId}:{itineraryDate}:{roleId}
        // 用于触发时解析并执行对应任务
        val customId = "${trigger.taskId}:$itineraryDate:$roleId"

        // 存储触发器信息（包含围栏配置，用于重新注册）
        fenceIdToTriggerMap[trigger.id] = FenceTriggerInfo(
            triggerId = trigger.id,
            taskId = trigger.taskId,
            itineraryDate = itineraryDate,
            roleId = roleId,
            customId = customId,
            latitude = config.latitude,
            longitude = config.longitude,
            radiusMeters = config.radiusMeters,
            enter = config.enter,
            exit = config.exit
        )

        try {
            // 创建圆形围栏
            val point = DPoint(config.latitude, config.longitude)
            client.addGeoFence(point, config.radiusMeters, customId)

            Log.d(tag, "GeoFence add requested: customId=$customId, radius=${config.radiusMeters}m")
        } catch (e: Exception) {
            Log.e(tag, "Failed to add geofence: ${e.message}", e)
        }
    }

    /**
     * 注册位置触发器（简化版本，用于非行程触发）
     */
    fun register(trigger: Trigger) {
        registerItinerary(trigger, "", "")
    }

    /**
     * 注销位置触发器
     */
    fun unregister(triggerId: String) {
        Log.d(tag, "Unregistering geofence trigger: id=$triggerId")

        val removedInfo = fenceIdToTriggerMap.remove(triggerId)
        if (removedInfo == null) {
            Log.w(tag, "No fence found for triggerId: $triggerId")
            return
        }

        val client = initGeoFenceClient() ?: return

        try {
            // 高德API不支持按ID移除单个围栏，需要移除所有后重新添加
            client.removeGeoFence()
            Log.d(tag, "All geofences removed, re-adding remaining ${fenceIdToTriggerMap.size} fences")

            // 重新注册剩余的围栏
            fenceIdToTriggerMap.values.forEach { info ->
                try {
                    val point = DPoint(info.latitude, info.longitude)
                    client.addGeoFence(point, info.radiusMeters, info.customId)
                    Log.d(tag, "Re-registered fence: triggerId=${info.triggerId}, customId=${info.customId}")
                } catch (e: Exception) {
                    Log.e(tag, "Failed to re-register fence: ${e.message}", e)
                }
            }
        } catch (e: Exception) {
            Log.e(tag, "Failed to remove geofence: ${e.message}", e)
        }
    }

    /**
     * 获取围栏触发信息
     * 用于 GeofenceBroadcastReceiver 解析触发事件
     */
    fun getTriggerInfoByCustomId(customId: String): FenceTriggerInfo? {
        return fenceIdToTriggerMap.values.find { it.customId == customId }
    }

    /**
     * 获取所有已注册的围栏信息
     * 用于调试
     */
    fun getAllFences(): List<FenceTriggerInfo> {
        return fenceIdToTriggerMap.values.toList()
    }

    private fun hasLocationPermission(): Boolean {
        return ActivityCompat.checkSelfPermission(
            context,
            Manifest.permission.ACCESS_FINE_LOCATION
        ) == PackageManager.PERMISSION_GRANTED ||
        ActivityCompat.checkSelfPermission(
            context,
            Manifest.permission.ACCESS_COARSE_LOCATION
        ) == PackageManager.PERMISSION_GRANTED
    }
}

/**
 * 围栏触发信息
 * 用于存储触发器与行程的关联，以及围栏配置
 */
data class FenceTriggerInfo(
    val triggerId: String,
    val taskId: String,
    val itineraryDate: String,
    val roleId: String,
    val customId: String,  // 格式: {itemId}:{itineraryDate}:{roleId}
    val latitude: Double,
    val longitude: Double,
    val radiusMeters: Float,
    val enter: Boolean = true,
    val exit: Boolean = false
)