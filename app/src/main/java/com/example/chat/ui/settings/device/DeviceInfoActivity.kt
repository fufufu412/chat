package com.example.chat.ui.settings.device

import android.content.Intent
import android.os.Bundle
import android.view.MenuItem
import androidx.appcompat.app.AppCompatActivity
import com.example.chat.databinding.ActivityDeviceInfoBinding
import com.example.chat.infra.utils.AppInfoProvider
import com.example.chat.infra.utils.DeviceInfoProvider
import dagger.hilt.android.AndroidEntryPoint

@AndroidEntryPoint
class DeviceInfoActivity : AppCompatActivity() {

    private lateinit var binding: ActivityDeviceInfoBinding

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityDeviceInfoBinding.inflate(layoutInflater)
        setContentView(binding.root)

        setupToolbar()
        loadAppCount()
        loadDeviceInfo()
        loadNetworkInfo()
        setupListeners()
    }

    private fun setupToolbar() {
        setSupportActionBar(binding.toolbar)
        supportActionBar?.apply {
            setDisplayHomeAsUpEnabled(true)
            setDisplayShowHomeEnabled(true)
            title = "关于本机"
        }
    }

    private fun setupListeners() {
        binding.btnRefreshDeviceInfo.setOnClickListener { loadDeviceInfo() }
        binding.btnViewInstalledApps.setOnClickListener {
            startActivity(Intent(this, InstalledAppsActivity::class.java))
        }
        binding.btnRefreshNetworkInfo.setOnClickListener { loadNetworkInfo() }
    }

    private fun loadAppCount() {
        binding.textAppCount.text = "${AppInfoProvider.getInstalledApps(this).size}个应用"
    }

    private fun loadDeviceInfo() {
        val ctx = this
        binding.textDeviceName.text = "设备名称: ${DeviceInfoProvider.getDeviceName()}"
        binding.textManufacturer.text = "制造商: ${DeviceInfoProvider.getManufacturer()}"
        binding.textModel.text = "型号: ${DeviceInfoProvider.getModel()}"
        binding.textAndroidVersion.text = "Android版本: ${DeviceInfoProvider.getAndroidVersion()}"
        binding.textSdkVersion.text = "SDK版本: ${DeviceInfoProvider.getAndroidSdk()}"
        binding.textCpuArch.text = "CPU架构: ${DeviceInfoProvider.getHardware()}"
        val mem = DeviceInfoProvider.getMemInfo(ctx)
        binding.textTotalMemory.text = "总内存: ${formatMemory(mem["totalMem"] ?: 0L)}"
        binding.textAvailableMemory.text = "可用内存: ${formatMemory(mem["availMem"] ?: 0L)}"
        binding.textScreenResolution.text = "屏幕分辨率: ${DeviceInfoProvider.getScreenBrightness(ctx)}/255"
        binding.textBatteryLevel.text = "电池电量: ${DeviceInfoProvider.getBatteryLevel(ctx)}%"
        binding.textUniqueId.text = "唯一ID: ${DeviceInfoProvider.getBuildFingerprint()}"
    }

    private fun loadNetworkInfo() {
        val ctx = this
        binding.textNetworkStatus.text = "网络状态: ${if (DeviceInfoProvider.isNetworkConnected(ctx)) "已连接" else "未连接"}"
        binding.textWifiSsid.text = "WiFi名称: ${DeviceInfoProvider.getWifiSsid(ctx)}"
        binding.textWifiRssi.text = "WiFi信号: N/A"
        binding.textIpAddress.text = "IP地址: ${DeviceInfoProvider.getIpAddress(ctx)}"
    }

    private fun formatMemory(bytes: Long): String {
        if (bytes <= 0) return "未知"
        val gb = bytes / (1024.0 * 1024.0 * 1024.0)
        return if (gb >= 1) String.format("%.2f GB", gb) else String.format("%.2f MB", bytes / (1024.0 * 1024.0))
    }

    override fun onResume() {
        super.onResume()
        loadAppCount()
        loadDeviceInfo()
        loadNetworkInfo()
    }

    override fun onOptionsItemSelected(item: MenuItem): Boolean {
        return when (item.itemId) {
            android.R.id.home -> { finish(); true }
            else -> super.onOptionsItemSelected(item)
        }
    }
}