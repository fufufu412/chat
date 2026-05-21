package com.example.chat.infra.scheduler.trigger

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.util.Log
import com.example.chat.infra.scheduler.executor.ItineraryTaskExecutor
import dagger.hilt.android.AndroidEntryPoint
import javax.inject.Inject

/**
 * 高德地理围栏广播接收器
 * 当用户进入或离开围栏时，高德SDK会发送广播到此接收器
 *
 * 需要在 AndroidManifest.xml 中注册：
 * <receiver android:name=".infra.scheduler.trigger.GeofenceBroadcastReceiver"
 *     android:exported="false">
 *     <intent-filter>
 *         <action android:name="com.example.chat.GEOFENCE_ACTION" />
 *     </intent-filter>
 * </receiver>
 */
@AndroidEntryPoint
class GeofenceBroadcastReceiver : BroadcastReceiver() {

    companion object {
        private const val TAG = "GeofenceReceiver"

        // 高德地理围栏广播 Action
        const val GEOFENCE_ACTION = "com.example.chat.GEOFENCE_ACTION"

        // Bundle 中的 key
        const val KEY_FENCE_ID = "fenceId"
        const val KEY_CUSTOM_ID = "customId"
        const val KEY_STATUS = "status"
        const val KEY_GEOFENCE = "geoFence"

        // 围栏状态（高德SDK定义）
        const val STATUS_ADD_FAILED = 0   // 添加失败
        const val STATUS_ADD_SUCCESS = 1  // 添加成功
        const val STATUS_ENTER = 2        // 进入围栏
        const val STATUS_EXIT = 3         // 离开围栏
        const val STATUS_STAYED = 4      // 停留
    }

    @Inject
    lateinit var itineraryTaskExecutor: ItineraryTaskExecutor

    override fun onReceive(context: Context?, intent: Intent?) {
        if (context == null || intent == null) {
            Log.w(TAG, "Received null context or intent")
            return
        }

        Log.d(TAG, "Geofence broadcast received: action=${intent.action}")

        // 解析高德地理围栏广播数据
        val bundle = intent.getBundleExtra("geoFenceBundle")
        if (bundle == null) {
            Log.w(TAG, "No geoFenceBundle in intent")
            return
        }

        // 获取围栏信息
        val customId = bundle.getString(KEY_CUSTOM_ID)
        val status = bundle.getInt(KEY_STATUS, 0)

        Log.d(TAG, "Geofence triggered: customId=$customId, status=$status")

        if (customId.isNullOrBlank()) {
            Log.w(TAG, "Empty customId, ignoring")
            return
        }

        // 解析 customId: {itemId}:{itineraryDate}:{roleId}
        val parts = customId.split(":")
        if (parts.size < 3) {
            Log.w(TAG, "Invalid customId format: $customId")
            return
        }

        val itemId = parts[0]
        val itineraryDate = parts[1]
        // roleId 可能包含冒号（如 AI_AGENT:xxx），所以取剩余部分
        val roleId = parts.subList(2, parts.size).joinToString(":")

        Log.d(TAG, "Parsed: itemId=$itemId, date=$itineraryDate, roleId=$roleId")

        // 根据状态判断是否执行任务
        // 只在进入围栏时执行（离开围栏通常不需要触发提醒）
        when (status) {
            STATUS_ENTER -> {
                Log.i(TAG, "Entering geofence, executing task: $itemId")
                executeTask(context, itemId, itineraryDate, roleId)
            }
            STATUS_EXIT -> {
                Log.i(TAG, "Exiting geofence: $customId")
                // 离开围栏时不执行任务，但可以记录日志
            }
            STATUS_STAYED -> {
                Log.i(TAG, "Stayed in geofence: $customId")
                // 停留状态不执行任务
            }
            else -> {
                Log.w(TAG, "Unknown geofence status: $status")
            }
        }
    }

    /**
     * 执行行程任务
     */
    private fun executeTask(context: Context, itemId: String, itineraryDate: String, roleId: String) {
        try {
            itineraryTaskExecutor.execute(context, itemId, itineraryDate, roleId)
            Log.d(TAG, "Task execution started: itemId=$itemId")
        } catch (e: Exception) {
            Log.e(TAG, "Failed to execute task: ${e.message}", e)
        }
    }
}
