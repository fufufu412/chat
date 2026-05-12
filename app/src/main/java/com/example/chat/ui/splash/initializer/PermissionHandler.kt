package com.example.chat.ui.splash.initializer

import android.Manifest
import android.app.AlarmManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.Settings
import android.util.Log
import android.widget.Toast
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import com.example.chat.R
import com.example.chat.ui.components.AuthDialogConfig
import com.example.chat.ui.components.AuthDialogHelper
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import javax.inject.Inject
import javax.inject.Singleton

/**
 * 权限处理器
 *
 * 负责应用启动时的权限检查和请求，支持：
 * - 健身运动权限（Android 10+）
 * - 精确闹钟权限（Android 12+）
 * - 悬浮窗权限
 * - 定位权限
 */
@Singleton
class PermissionHandler @Inject constructor() {
    companion object {
        private const val TAG = "PermissionHandler"
        const val LOCATION_PERMISSION_REQUEST_CODE = 1001
        const val EXACT_ALARM_PERMISSION_REQUEST_CODE = 1002
        const val ACTIVITY_RECOGNITION_REQUEST_CODE = 1003
    }

    // 健身运动权限请求的 Deferred
    private var activityRecognitionDeferred: CompletableDeferred<Boolean>? = null

    /**
     * 检查定位权限
     */
    fun hasLocationPermission(context: Context): Boolean {
        val fineLocation = ContextCompat.checkSelfPermission(
            context, Manifest.permission.ACCESS_FINE_LOCATION
        ) == PackageManager.PERMISSION_GRANTED
        val coarseLocation = ContextCompat.checkSelfPermission(
            context, Manifest.permission.ACCESS_COARSE_LOCATION
        ) == PackageManager.PERMISSION_GRANTED
        return fineLocation || coarseLocation
    }

    /**
     * 检查健身运动权限
     */
    fun hasActivityRecognitionPermission(context: Context): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) {
            return true // Android 10 以下不需要此权限
        }
        return ContextCompat.checkSelfPermission(
            context, Manifest.permission.ACTIVITY_RECOGNITION
        ) == PackageManager.PERMISSION_GRANTED
    }

    /**
     * 检查精确闹钟权限
     */
    fun hasExactAlarmPermission(context: Context): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) {
            return true // Android 12 以下不需要此权限
        }
        val alarmManager = context.getSystemService(Context.ALARM_SERVICE) as AlarmManager
        return alarmManager.canScheduleExactAlarms()
    }

    /**
     * 检查悬浮窗权限
     */
    fun hasOverlayPermission(context: Context): Boolean {
        return Settings.canDrawOverlays(context)
    }

    /**
     * 显示健身运动权限请求对话框（阻塞式）
     * @return 用户是否授权
     */
    suspend fun showActivityRecognitionPermissionDialogBlocking(
        context: Context,
        onRequestPermission: () -> Unit
    ): Boolean {
        val deferred = CompletableDeferred<Boolean>()
        activityRecognitionDeferred = deferred

        withContext(Dispatchers.Main) {
            AuthDialogHelper.show(
                context = context,
                config = AuthDialogConfig(
                    title = "需要健身运动权限",
                    message = "为了提供步数统计、运动记录等功能，需要获取健身运动权限。\n\n授权后可以：\n• 记录每日步数\n• 追踪运动数据\n• 提供健康建议",
                    iconRes = R.drawable.ic_directions_run,
                    confirmText = "授权",
                    cancelText = "暂不需要"
                ),
                onConfirm = {
                    onRequestPermission()
                },
                onCancel = {
                    Log.d(TAG, "用户拒绝健身运动权限")
                    deferred.complete(false)
                },
                onDismiss = {
                    if (!deferred.isCompleted) {
                        deferred.complete(false)
                    }
                }
            )
        }

        return deferred.await()
    }

    /**
     * 显示精确闹钟权限引导对话框
     */
    fun showExactAlarmPermissionDialog(
        context: Context,
        onGoSettings: () -> Unit
    ) {
        AuthDialogHelper.showPermissionGuide(
            context = context,
            title = "需要精确闹钟权限",
            message = "为了让定时提醒能够准时触发，需要授权「设置精确闹钟」权限。\n\n请在设置页面中找到并开启「闹钟和提醒」权限。",
            iconRes = R.drawable.ic_timer,
            onGoSettings = onGoSettings,
            onLater = {
                Log.d(TAG, "用户选择稍后设置精确闹钟权限")
            }
        )
    }

    /**
     * 打开精确闹钟设置页面
     */
    fun openExactAlarmSettings(context: Context) {
        try {
            val intent = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
                data = Uri.fromParts("package", context.packageName, null)
            }
            context.startActivity(intent)
        } catch (e: Exception) {
            Log.e(TAG, "无法打开应用设置页面: ${e.message}")
        }
    }

    /**
     * 处理权限请求结果
     * @return 是否处理了该请求
     */
    fun handlePermissionResult(
        requestCode: Int,
        grantResults: IntArray,
        onLocationGranted: () -> Unit = {},
        onLocationDenied: () -> Unit = {},
        onActivityRecognitionGranted: () -> Unit = {},
        onActivityRecognitionDenied: () -> Unit = {}
    ): Boolean {
        when (requestCode) {
            LOCATION_PERMISSION_REQUEST_CODE -> {
                if (grantResults.isNotEmpty() && grantResults[0] == PackageManager.PERMISSION_GRANTED) {
                    Log.d(TAG, "Location permission granted")
                    onLocationGranted()
                } else {
                    Log.w(TAG, "Location permission denied")
                    onLocationDenied()
                }
                return true
            }
            ACTIVITY_RECOGNITION_REQUEST_CODE -> {
                val granted = grantResults.isNotEmpty() && grantResults[0] == PackageManager.PERMISSION_GRANTED
                if (granted) {
                    Log.d(TAG, "Activity recognition permission granted")
                    onActivityRecognitionGranted()
                } else {
                    Log.w(TAG, "Activity recognition permission denied")
                    onActivityRecognitionDenied()
                }
                // 完成阻塞式等待
                activityRecognitionDeferred?.complete(granted)
                activityRecognitionDeferred = null
                return true
            }
        }
        return false
    }

    /**
     * 清理资源
     */
    fun cleanup() {
        activityRecognitionDeferred?.complete(false)
        activityRecognitionDeferred = null
    }
}