package com.example.chat.infra.cli.tools

import android.content.Context
import com.example.chat.annotations.Tool
import com.example.chat.annotations.ToolMethod
import com.example.chat.annotations.ToolParam
import com.example.chat.infra.utils.DeviceInfoProvider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * 系统信息工具（Planner-First 精简版）。
 *
 * 内部非 LLM 方法已移至 [DeviceInfoProvider]。
 */
@Tool(name = "SystemTool", category = "系统信息")
class SystemTool(private val context: Context) {

    /** 获取系统信息摘要（供 LLM 了解当前设备状态） */
    @ToolMethod(title = "系统信息", description = "获取设备基础信息、网络、电量、内存等系统状态摘要")
    fun getSystemInfo(): Map<String, Any> = mapOf(
        "device" to "${DeviceInfoProvider.getManufacturer()} ${DeviceInfoProvider.getModel()}",
        "brand" to DeviceInfoProvider.getBrand(),
        "android" to DeviceInfoProvider.getAndroidVersion(),
        "sdk" to DeviceInfoProvider.getAndroidSdk(),
        "kernel" to DeviceInfoProvider.getKernelVersion(),
        "language" to DeviceInfoProvider.getLanguage(),
        "network" to DeviceInfoProvider.getNetworkType(context),
        "wifiSsid" to DeviceInfoProvider.getWifiSsid(context),
        "battery" to DeviceInfoProvider.getBatteryLevel(context),
        "charging" to DeviceInfoProvider.isCharging(context),
        "rooted" to DeviceInfoProvider.isRooted()
    )

    /** 获取单个 Android 系统属性（如 ro.build.version.sdk） */
    @ToolMethod(title = "系统属性", description = "读取指定 Android 系统属性（getprop）")
    suspend fun getSystemProperty(@ToolParam("key", description = "系统属性 key，如 ro.build.version.sdk") key: String): String =
        withContext(Dispatchers.IO) {
            try {
                val p = Runtime.getRuntime().exec("getprop $key")
                p.inputStream.bufferedReader().use { it.readLine()?.trim() ?: "" }
            } catch (e: Exception) { "Error: ${e.message}" }
        }
}
