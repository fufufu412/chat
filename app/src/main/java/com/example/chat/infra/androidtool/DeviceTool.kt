package com.example.chat.infra.androidtool

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.provider.Settings
import android.telephony.TelephonyManager
import androidx.annotation.RequiresPermission
import java.io.BufferedReader
import java.io.FileReader

/**
 * 设备信息工具类
 */
class DeviceTool(private val context: Context) {

    /**
     * 获取设备制造商
     */
    fun getManufacturer(): String = Build.MANUFACTURER

    /**
     * 获取设备型号
     */
    fun getModel(): String = Build.MODEL

    /**
     * 获取设备品牌
     */
    fun getBrand(): String = Build.BRAND

    /**
     * 获取Android版本
     */
    fun getAndroidVersion(): String = Build.VERSION.RELEASE

    /**
     * 获取SDK版本
     */
    fun getSdkVersion(): Int = Build.VERSION.SDK_INT

    /**
     * 获取设备名称
     */
    fun getDeviceName(): String {
        return Settings.Global.getString(context.contentResolver, Settings.Global.DEVICE_NAME)
            ?: Settings.Secure.getString(context.contentResolver, "bluetooth_name")
            ?: Build.MODEL
    }

    /**
     * 获取IMEI（需要权限）
     */
    @RequiresPermission("android.permission.READ_PRIVILEGED_PHONE_STATE")
    fun getImei(): String {
        return try {
            val tm = context.getSystemService(Context.TELEPHONY_SERVICE) as TelephonyManager
            if (context.checkSelfPermission(Manifest.permission.READ_PHONE_STATE) == PackageManager.PERMISSION_GRANTED) {
                tm.deviceId ?: "Unknown"
            } else {
                "Permission denied"
            }
        } catch (e: Exception) {
            "Error: ${e.message}"
        }
    }

    /**
     * 获取CPU架构
     */
    fun getCpuArch(): String {
        return Build.SUPPORTED_ABIS.firstOrNull() ?: "Unknown"
    }

    /**
     * 获取CPU型号
     */
    fun getCpuModel(): String {
        return try {
            BufferedReader(FileReader("/proc/cpuinfo")).use { reader ->
                reader.lineSequence()
                    .find { it.startsWith("Hardware") || it.startsWith("model name") }
                    ?.split(":")
                    ?.getOrNull(1)
                    ?.trim()
                    ?: Build.HARDWARE
            }
        } catch (e: Exception) {
            Build.HARDWARE
        }
    }

    /**
     * 获取总内存（字节）
     */
    fun getTotalMemory(): Long {
        return try {
            val memInfo = android.app.ActivityManager.MemoryInfo()
            val activityManager = context.getSystemService(Context.ACTIVITY_SERVICE) as android.app.ActivityManager
            activityManager.getMemoryInfo(memInfo)
            memInfo.totalMem
        } catch (e: Exception) {
            0L
        }
    }

    /**
     * 获取可用内存（字节）
     */
    fun getAvailableMemory(): Long {
        return try {
            val memInfo = android.app.ActivityManager.MemoryInfo()
            val activityManager = context.getSystemService(Context.ACTIVITY_SERVICE) as android.app.ActivityManager
            activityManager.getMemoryInfo(memInfo)
            memInfo.availMem
        } catch (e: Exception) {
            0L
        }
    }

    /**
     * 获取屏幕分辨率
     */
    fun getScreenResolution(): String {
        return try {
            val displayMetrics = context.resources.displayMetrics
            "${displayMetrics.widthPixels}x${displayMetrics.heightPixels}"
        } catch (e: Exception) {
            "Unknown"
        }
    }

    /**
     * 获取屏幕密度
     */
    fun getScreenDensity(): Float {
        return context.resources.displayMetrics.density
    }

    /**
     * 获取电池电量百分比
     */
    fun getBatteryLevel(): Int {
        return try {
            val batteryManager = context.getSystemService(Context.BATTERY_SERVICE) as android.os.BatteryManager
            batteryManager.getIntProperty(android.os.BatteryManager.BATTERY_PROPERTY_CAPACITY)
        } catch (e: Exception) {
            -1
        }
    }

    /**
     * 获取电池充电状态
     */
    fun getBatteryStatus(): String {
        return try {
            val intent = context.registerReceiver(null, android.content.IntentFilter(android.content.Intent.ACTION_BATTERY_CHANGED))
            val status = intent?.getIntExtra(android.os.BatteryManager.EXTRA_STATUS, -1) ?: -1
            when (status) {
                android.os.BatteryManager.BATTERY_STATUS_CHARGING -> "Charging"
                android.os.BatteryManager.BATTERY_STATUS_DISCHARGING -> "Discharging"
                android.os.BatteryManager.BATTERY_STATUS_FULL -> "Full"
                android.os.BatteryManager.BATTERY_STATUS_NOT_CHARGING -> "Not Charging"
                else -> "Unknown"
            }
        } catch (e: Exception) {
            "Error: ${e.message}"
        }
    }

    /**
     * 获取唯一设备ID
     */
    fun getUniqueDeviceId(): String {
        return try {
            Settings.Secure.getString(context.contentResolver, Settings.Secure.ANDROID_ID) ?: "Unknown"
        } catch (e: Exception) {
            "Error: ${e.message}"
        }
    }

    /**
     * 获取Build信息摘要
     */
    fun getDeviceInfoSummary(): Map<String, Any> {
        return mapOf(
            "manufacturer" to getManufacturer(),
            "model" to getModel(),
            "brand" to getBrand(),
            "androidVersion" to getAndroidVersion(),
            "sdkVersion" to getSdkVersion(),
            "deviceName" to getDeviceName(),
            "cpuArch" to getCpuArch(),
            "totalMemory" to getTotalMemory(),
            "screenResolution" to getScreenResolution(),
            "batteryLevel" to getBatteryLevel(),
            "uniqueDeviceId" to getUniqueDeviceId()
        )
    }
}
