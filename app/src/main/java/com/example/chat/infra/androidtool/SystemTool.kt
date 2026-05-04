package com.example.chat.infra.androidtool

import android.app.ActivityManager
import android.content.Context
import android.content.Intent
import android.media.AudioManager
import android.net.wifi.WifiManager
import android.os.Build
import android.os.PowerManager
import android.provider.Settings
import java.io.BufferedReader
import java.io.File
import java.io.FileReader
import java.io.InputStreamReader

/**
 * 系统操作工具类
 */
class SystemTool(private val context: Context) {

    /**
     * 获取系统开机时间（毫秒）
     */
    fun getBootTime(): Long {
        return try {
            System.currentTimeMillis() - android.os.SystemClock.elapsedRealtime()
        } catch (e: Exception) {
            0L
        }
    }

    /**
     * 获取系统启动至今的时间（毫秒）
     */
    fun getUptime(): Long {
        return android.os.SystemClock.elapsedRealtime()
    }

    /**
     * 获取系统语言
     */
    fun getLanguage(): String {
        return java.util.Locale.getDefault().language
    }

    /**
     * 获取系统语言（完整）
     */
    fun getLocale(): String {
        val locale = java.util.Locale.getDefault()
        return "${locale.language}_${locale.country}"
    }

    /**
     * 获取时区
     */
    fun getTimeZone(): String {
        return java.util.TimeZone.getDefault().displayName
    }

    /**
     * 获取当前时间戳（秒）
     */
    fun getCurrentTimestamp(): Long {
        return System.currentTimeMillis() / 1000
    }

    /**
     * 获取格式化当前时间
     */
    fun getCurrentTime(): String {
        val sdf = java.text.SimpleDateFormat("yyyy-MM-dd HH:mm:ss", java.util.Locale.getDefault())
        return sdf.format(java.util.Date())
    }

    /**
     * 获取Host名称
     */
    fun getHostName(): String {
        return try {
            java.net.InetAddress.getLocalHost().hostName
        } catch (e: Exception) {
            "Unknown"
        }
    }

    /**
     * 获取IP地坦
     */
    fun getIpAddress(): String {
        return try {
            val wifiManager = context.applicationContext.getSystemService(Context.WIFI_SERVICE) as WifiManager
            val wifiInfo = wifiManager.connectionInfo
            val ip = wifiInfo.ipAddress
            String.format(
                "%d.%d.%d.%d",
                ip and 0xff,
                ip shr 8 and 0xff,
                ip shr 16 and 0xff,
                ip shr 24 and 0xff
            )
        } catch (e: Exception) {
            "0.0.0.0"
        }
    }

    /**
     * 获取系统进程数
     */
    fun getProcessCount(): Int {
        return try {
            val activityManager = context.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
            val processes = activityManager.runningAppProcesses
            processes?.size ?: 0
        } catch (e: Exception) {
            0
        }
    }

    /**
     * 获取当前进程名
     */
    fun getCurrentProcessName(): String {
        return try {
            val pid = android.os.Process.myPid()
            BufferedReader(InputStreamReader(Runtime.getRuntime().exec("ps -p $pid").inputStream)).use { reader ->
                reader.readLines().getOrNull(1)?.split("\\s+".toRegex())?.getOrNull(4) ?: "Unknown"
            }
        } catch (e: Exception) {
            try {
                val activityManager = context.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
                val processes = activityManager.runningAppProcesses
                processes?.firstOrNull { it.pid == android.os.Process.myPid() }?.processName ?: "Unknown"
            } catch (ex: Exception) {
                "Unknown"
            }
        }
    }

    /**
     * 获取系统内存信息
     */
    fun getMemoryInfo(): Map<String, Long> {
        return try {
            val activityManager = context.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
            val memInfo = ActivityManager.MemoryInfo()
            activityManager.getMemoryInfo(memInfo)
            mapOf(
                "totalMem" to memInfo.totalMem,
                "availMem" to memInfo.availMem,
                "usedMem" to (memInfo.totalMem - memInfo.availMem),
                "threshold" to memInfo.threshold,
                "lowMemory" to if (memInfo.lowMemory) 1L else 0L
            )
        } catch (e: Exception) {
            emptyMap()
        }
    }

    /**
     * 检查设备是否在充电
     */
    fun isCharging(): Boolean {
        val intent = context.registerReceiver(null, android.content.IntentFilter(android.content.Intent.ACTION_BATTERY_CHANGED))
        val status = intent?.getIntExtra(android.os.BatteryManager.EXTRA_STATUS, -1) ?: -1
        return status == android.os.BatteryManager.BATTERY_STATUS_CHARGING ||
                status == android.os.BatteryManager.BATTERY_STATUS_FULL
    }

    /**
     * 获取系统亮度（0-255）
     */
    fun getScreenBrightness(): Int {
        return try {
            Settings.System.getInt(context.contentResolver, Settings.System.SCREEN_BRIGHTNESS)
        } catch (e: Exception) {
            -1
        }
    }

    /**
     * 获取媒体音量
     */
    fun getMediaVolume(): Int {
        return try {
            val audioManager = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
            audioManager.getStreamVolume(AudioManager.STREAM_MUSIC)
        } catch (e: Exception) {
            -1
        }
    }

    /**
     * 获取通知音量
     */
    fun getNotificationVolume(): Int {
        return try {
            val audioManager = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
            audioManager.getStreamVolume(AudioManager.STREAM_NOTIFICATION)
        } catch (e: Exception) {
            -1
        }
    }

    /**
     * 获取最大媒体音量
     */
    fun getMaxMediaVolume(): Int {
        return try {
            val audioManager = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
            audioManager.getStreamMaxVolume(AudioManager.STREAM_MUSIC)
        } catch (e: Exception) {
            -1
        }
    }

    /**
     * 获取Root状态
     */
    fun isRooted(): Boolean {
        val paths = arrayOf(
            "/system/app/Superuser.apk",
            "/sbin/su",
            "/system/bin/su",
            "/system/xbin/su",
            "/data/local/xbin/su",
            "/data/local/bin/su",
            "/system/sd/xbin/su",
            "/system/bin/failsafe/su",
            "/data/local/su"
        )
        return paths.any { File(it).exists() }
    }

    /**
     * 获取系统属性
     */
    fun getSystemProperty(key: String): String {
        return try {
            val process = Runtime.getRuntime().exec("getprop $key")
            BufferedReader(InputStreamReader(process.inputStream)).use { reader ->
                reader.readLine()?.trim() ?: ""
            }
        } catch (e: Exception) {
            "Error: ${e.message}"
        }
    }

    /**
     * 获取Build指纹
     */
    fun getBuildFingerprint(): String {
        return Build.FINGERPRINT
    }

    /**
     * 获取内核版本
     */
    fun getKernelVersion(): String {
        return try {
            BufferedReader(FileReader("/proc/version")).use { reader ->
                reader.readLine()
            }.split("(")[0].trim()
        } catch (e: Exception) {
            "Unknown"
        }
    }
}
