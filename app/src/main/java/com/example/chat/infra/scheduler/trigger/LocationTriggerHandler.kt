package com.example.chat.infra.scheduler.trigger

import android.Manifest
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.util.Log
import androidx.core.app.ActivityCompat
import com.example.chat.infra.scheduler.model.Trigger
import com.example.chat.infra.scheduler.model.TriggerConfig
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton

/**
 * 位置触发处理器
 * 使用 Geofencing API 实现进入/离开位置时触发
 *
 * 注意：需要依赖 Google Play Services Location 库
 * 如需使用，请确保在 build.gradle 中添加：
 * implementation 'com.google.android.gms:play-services-location:21.0.1'
 */
@Singleton
class LocationTriggerHandler @Inject constructor(
    @ApplicationContext private val context: Context
) {
    private val tag = "LocationTriggerHandler"

    // 缓存 pending intent 用于移除
    private val geofencePendingIntents = mutableMapOf<String, PendingIntent>()

    /**
     * 检查是否已配置 GeofencingClient
     * 如果没有 Play Services Location 库，此功能不可用
     */
    private val isGeofencingAvailable: Boolean
        get() = try {
            Class.forName("com.google.android.gms.location.GeofencingClient")
            true
        } catch (e: ClassNotFoundException) {
            Log.w(tag, "GeofencingClient not available, location triggers disabled")
            false
        }

    /**
     * 注册位置触发器
     */
    fun register(trigger: Trigger) {
        if (!isGeofencingAvailable) {
            Log.w(tag, "Geofencing not available, skipping trigger registration")
            return
        }

        val config = trigger.config as? TriggerConfig.GeofenceConfig
            ?: throw IllegalArgumentException("Expected GeofenceConfig for GEOFENCE trigger")

        Log.d(tag, "Registering geofence trigger: id=${trigger.id}, lat=${config.latitude}, lng=${config.longitude}")

        // 检查权限
        if (!hasLocationPermission()) {
            Log.e(tag, "Missing location permission")
            return
        }

        try {
            registerGeofenceInternal(trigger, config)
        } catch (e: Exception) {
            Log.e(tag, "Failed to register geofence: ${e.message}", e)
        }
    }

    private fun registerGeofenceInternal(trigger: Trigger, config: TriggerConfig.GeofenceConfig) {
        // 动态获取 GeofencingClient（避免编译时强依赖）
        val geofencingClientClass = Class.forName("com.google.android.gms.location.GeofencingClient")
        val locationServicesClass = Class.forName("com.google.android.gms.location.LocationServices")

        val getInstanceMethod = locationServicesClass.getMethod("getGeofencingClient", Context::class.java)
        val geofencingClient = getInstanceMethod.invoke(null, context)

        // 构建 Geofence
        val geofenceClass = Class.forName("com.google.android.gms.location.Geofence")
        val geofenceBuilderClass = Class.forName("com.google.android.gms.location.Geofence.Builder")

        val geofenceBuilder = geofenceBuilderClass.getConstructor(String::class.java).newInstance(trigger.id)

        // setCircularRegion
        val setCircularRegionMethod = geofenceBuilderClass.getMethod(
            "setCircularRegion",
            Double::class.java, Double::class.java, Float::class.java
        )
        setCircularRegionMethod.invoke(geofenceBuilder, config.latitude, config.longitude, config.radiusMeters)

        // setExpirationDuration
        val neverExpireField = geofenceClass.getField("NEVER_EXPIRE")
        val neverExpire = neverExpireField.get(null) as Long
        val setExpirationMethod = geofenceBuilderClass.getMethod("setExpirationDuration", Long::class.java)
        setExpirationMethod.invoke(geofenceBuilder, neverExpire)

        // setTransitionTypes
        var transitionTypes = 0
        if (config.enter) transitionTypes = transitionTypes or (geofenceClass.getField("GEOFENCE_TRANSITION_ENTER").get(null) as Int)
        if (config.exit) transitionTypes = transitionTypes or (geofenceClass.getField("GEOFENCE_TRANSITION_EXIT").get(null) as Int)
        if (transitionTypes == 0) transitionTypes = geofenceClass.getField("GEOFENCE_TRANSITION_ENTER").get(null) as Int

        val setTransitionTypesMethod = geofenceBuilderClass.getMethod("setTransitionTypes", Int::class.java)
        setTransitionTypesMethod.invoke(geofenceBuilder, transitionTypes)

        val buildMethod = geofenceBuilderClass.getMethod("build")
        val geofence = buildMethod.invoke(geofenceBuilder)

        // 构建 GeofencingRequest
        val geofencingRequestClass = Class.forName("com.google.android.gms.location.GeofencingRequest")
        val geofencingRequestBuilderClass = Class.forName("com.google.android.gms.location.GeofencingRequest.Builder")

        val geofencingRequestBuilder = geofencingRequestBuilderClass.getConstructor(null)
        val setInitialTriggerMethod = geofencingRequestBuilderClass.getMethod("setInitialTrigger", Int::class.java)
        val initialTriggerField = geofencingRequestClass.getField("INITIAL_TRIGGER_ENTER")
        setInitialTriggerMethod.invoke(geofencingRequestBuilder, initialTriggerField.get(null))

        val addGeofenceMethod = geofencingRequestBuilderClass.getMethod("addGeofence", geofenceClass)
        addGeofenceMethod.invoke(geofencingRequestBuilder, geofence)

        val geofencingRequestBuildMethod = geofencingRequestBuilderClass.getMethod("build")
        val geofencingRequest = geofencingRequestBuildMethod.invoke(geofencingRequestBuilder)

        // 创建 PendingIntent
        val intent = Intent(context, GeofenceBroadcastReceiver::class.java).apply {
            putExtra("trigger_id", trigger.id)
            putExtra("task_id", trigger.taskId)
        }

        val pendingIntent = PendingIntent.getBroadcast(
            context,
            trigger.id.hashCode(),
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_MUTABLE
        )

        geofencePendingIntents[trigger.id] = pendingIntent

        // 调用 addGeofences
        val addGeofencesMethod = geofencingClientClass.getMethod(
            "addGeofences",
            Class.forName("com.google.android.gms.location.GeofencingRequest"),
            PendingIntent::class.java
        )

        if (ActivityCompat.checkSelfPermission(
                context,
                Manifest.permission.ACCESS_FINE_LOCATION
            ) == PackageManager.PERMISSION_GRANTED
        ) {
            val listenerClass = Class.forName("com.google.android.gms.tasks.OnSuccessListener")
            val failureListenerClass = Class.forName("com.google.android.gms.tasks.OnFailureListener")

            addGeofencesMethod.invoke(geofencingClient, geofencingRequest, pendingIntent)
            Log.d(tag, "Geofence registered successfully: ${trigger.id}")
        }
    }

    /**
     * 注销位置触发器
     */
    fun unregister(triggerId: String) {
        if (!isGeofencingAvailable) {
            return
        }

        Log.d(tag, "Unregistering geofence trigger: id=$triggerId")

        val pendingIntent = geofencePendingIntents.remove(triggerId)
        if (pendingIntent != null) {
            try {
                val geofencingClientClass = Class.forName("com.google.android.gms.location.GeofencingClient")
                val locationServicesClass = Class.forName("com.google.android.gms.location.LocationServices")
                val getInstanceMethod = locationServicesClass.getMethod("getGeofencingClient", Context::class.java)
                val geofencingClient = getInstanceMethod.invoke(null, context)

                // removeGeofences with PendingIntent
                val removeWithPendingMethod = geofencingClientClass.getMethod(
                    "removeGeofences",
                    PendingIntent::class.java
                )
                removeWithPendingMethod.invoke(geofencingClient, pendingIntent)
                Log.d(tag, "Geofence removed successfully: $triggerId")
            } catch (e: Exception) {
                Log.e(tag, "Failed to remove geofence: ${e.message}", e)
            }
        }
    }

    private fun hasLocationPermission(): Boolean {
        return ActivityCompat.checkSelfPermission(
            context,
            Manifest.permission.ACCESS_FINE_LOCATION
        ) == PackageManager.PERMISSION_GRANTED
    }
}

/**
 * Geofence 广播接收器占位类
 * 实际使用时需要在 AndroidManifest.xml 中注册
 */
class GeofenceBroadcastReceiver : android.content.BroadcastReceiver() {
    override fun onReceive(context: android.content.Context?, intent: Intent?) {
        val triggerId = intent?.getStringExtra("trigger_id")
        val taskId = intent?.getStringExtra("task_id")
        android.util.Log.d("GeofenceBroadcastReceiver", "Geofence triggered: triggerId=$triggerId, taskId=$taskId")
        // TODO: 触发对应的任务执行
    }
}
