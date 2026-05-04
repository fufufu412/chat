package com.example.chat.infra.androidtool

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.wifi.WifiManager

/**
 * 网络相关工具类
 */
class NetworkTool(private val context: Context) {

    /**
     * 检查网络是否连接
     */
    fun isNetworkConnected(): Boolean {
        val connectivityManager = context.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        val network = connectivityManager.activeNetwork ?: return false
        val capabilities = connectivityManager.getNetworkCapabilities(network) ?: return false
        return capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
    }

    /**
     * 获取网络类型
     */
    fun getNetworkType(): String {
        val connectivityManager = context.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        val network = connectivityManager.activeNetwork ?: return "None"

        val capabilities = connectivityManager.getNetworkCapabilities(network) ?: return "Unknown"

        return when {
            capabilities.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) -> "WiFi"
            capabilities.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) -> "Cellular"
            capabilities.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) -> "Ethernet"
            capabilities.hasTransport(NetworkCapabilities.TRANSPORT_BLUETOOTH) -> "Bluetooth"
            capabilities.hasTransport(NetworkCapabilities.TRANSPORT_VPN) -> "VPN"
            else -> "Unknown"
        }
    }

    /**
     * 检查WiFi是否连接
     */
    fun isWifiConnected(): Boolean {
        val connectivityManager = context.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        val network = connectivityManager.activeNetwork ?: return false
        val capabilities = connectivityManager.getNetworkCapabilities(network) ?: return false
        return capabilities.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)
    }

    /**
     * 获取WiFi名称(SSID)
     */
    fun getWifiSsid(): String {
        return try {
            val wifiManager = context.applicationContext.getSystemService(Context.WIFI_SERVICE) as WifiManager
            val wifiInfo = wifiManager.connectionInfo
            wifiInfo.ssid?.replace("\"", "") ?: "Unknown"
        } catch (e: Exception) {
            "Error: ${e.message}"
        }
    }

    /**
     * 获取WiFi信号强度(dBm)
     */
    fun getWifiRssi(): Int {
        return try {
            val wifiManager = context.applicationContext.getSystemService(Context.WIFI_SERVICE) as WifiManager
            wifiManager.connectionInfo.rssi
        } catch (e: Exception) {
            -100
        }
    }

    /**
     * 获取WiFi信号等级(0-4)
     */
    fun getWifiSignalLevel(): Int {
        val rssi = getWifiRssi()
        return WifiManager.calculateSignalLevel(rssi, 5)
    }

    /**
     * 获取WiFi链接速度(Mbps)
     */
    fun getWifiLinkSpeed(): Int {
        return try {
            val wifiManager = context.applicationContext.getSystemService(Context.WIFI_SERVICE) as WifiManager
            wifiManager.connectionInfo.linkSpeed
        } catch (e: Exception) {
            -1
        }
    }

    /**
     * 获取WiFi MAC地址
     */
    fun getWifiMacAddress(): String {
        return try {
            val wifiManager = context.applicationContext.getSystemService(Context.WIFI_SERVICE) as WifiManager
            val macBytes = wifiManager.connectionInfo.macAddress
            macBytes ?: "Unknown"
        } catch (e: Exception) {
            "Error: ${e.message}"
        }
    }

    /**
     * 获取WiFi网络ID
     */
    fun getWifiNetworkId(): Int {
        return try {
            val wifiManager = context.applicationContext.getSystemService(Context.WIFI_SERVICE) as WifiManager
            wifiManager.connectionInfo.networkId
        } catch (e: Exception) {
            -1
        }
    }

    /**
     * 检查移动数据是否启用
     */
    fun isMobileDataEnabled(): Boolean {
        return try {
            val connectivityManager = context.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
            val mobileNetwork = connectivityManager.getNetworkCapabilities(connectivityManager.activeNetwork)
            mobileNetwork?.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) ?: false
        } catch (e: Exception) {
            false
        }
    }

    /**
     * 获取网络信息摘要
     */
    fun getNetworkInfoSummary(): Map<String, Any> {
        return mapOf(
            "isConnected" to isNetworkConnected(),
            "networkType" to getNetworkType(),
            "isWifiConnected" to isWifiConnected(),
            "wifiSsid" to getWifiSsid(),
            "wifiRssi" to getWifiRssi(),
            "wifiLinkSpeed" to getWifiLinkSpeed(),
            "ipAddress" to SystemTool(context).getIpAddress()
        )
    }

    /**
     * 获取IP地址
     */
    fun getIpAddress(): String {
        return SystemTool(context).getIpAddress()
    }
}
