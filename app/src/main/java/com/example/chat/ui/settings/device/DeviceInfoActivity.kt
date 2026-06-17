package com.example.chat.ui.settings.device

import android.content.Intent
import android.os.Bundle
import android.view.MenuItem
import androidx.appcompat.app.AppCompatActivity
import com.example.chat.databinding.ActivityDeviceInfoBinding
import com.example.chat.infra.cli.core.LocalToolCenter
import com.example.chat.infra.llm.LLMProviderFactory
import com.example.chat.infra.storage.PreferencesStorage
import dagger.hilt.android.AndroidEntryPoint
import javax.inject.Inject

@AndroidEntryPoint
class DeviceInfoActivity : AppCompatActivity() {

    private lateinit var binding: ActivityDeviceInfoBinding
    private lateinit var toolCenter: LocalToolCenter

    @Inject
    lateinit var llmProviderFactory: LLMProviderFactory

    @Inject
    lateinit var preferencesStorage: PreferencesStorage

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityDeviceInfoBinding.inflate(layoutInflater)
        setContentView(binding.root)

        toolCenter = LocalToolCenter.getInstance(this, llmProviderFactory, preferencesStorage)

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
        binding.btnRefreshDeviceInfo.setOnClickListener {
            loadDeviceInfo()
        }

        binding.btnViewInstalledApps.setOnClickListener {
            startActivity(Intent(this, InstalledAppsActivity::class.java))
        }

        binding.btnRefreshNetworkInfo.setOnClickListener {
            loadNetworkInfo()
        }
    }

    private fun loadAppCount() {
        try {
            val packages = packageManager.getInstalledPackages(0)
            binding.textAppCount.text = "${packages.size}个应用"
        } catch (e: Exception) {
            binding.textAppCount.text = "未知"
        }
    }

    private fun loadDeviceInfo() {
        val deviceTool = toolCenter.getDeviceInfo()

        binding.textDeviceName.text = "设备名称: ${deviceTool.getDeviceName()}"
        binding.textManufacturer.text = "制造商: ${deviceTool.getManufacturer()}"
        binding.textModel.text = "型号: ${deviceTool.getModel()}"
        binding.textAndroidVersion.text = "Android版本: ${deviceTool.getAndroidVersion()}"
        binding.textSdkVersion.text = "SDK版本: ${deviceTool.getSdkVersion()}"
        binding.textCpuArch.text = "CPU架构: ${deviceTool.getCpuArch()}"
        binding.textTotalMemory.text = "总内存: ${formatMemory(deviceTool.getTotalMemory())}"
        binding.textAvailableMemory.text = "可用内存: ${formatMemory(deviceTool.getAvailableMemory())}"
        binding.textScreenResolution.text = "屏幕分辨率: ${deviceTool.getScreenResolution()}"
        binding.textBatteryLevel.text = "电池电量: ${deviceTool.getBatteryLevel()}%"
        binding.textUniqueId.text = "唯一ID: ${deviceTool.getUniqueDeviceId()}"
    }

    private fun loadNetworkInfo() {
        val networkTool = toolCenter.getNetworkInfo()

        binding.textNetworkStatus.text = "网络状态: ${if (networkTool.isNetworkConnected()) "已连接" else "未连接"}"
        binding.textWifiSsid.text = "WiFi名称: ${networkTool.getWifiSsid()}"
        binding.textWifiRssi.text = "WiFi信号: ${networkTool.getWifiRssi()} dBm"
        binding.textIpAddress.text = "IP地址: ${networkTool.getIpAddress()}"
    }

    private fun formatMemory(bytes: Long): String {
        if (bytes <= 0) return "未知"
        val gb = bytes / (1024.0 * 1024.0 * 1024.0)
        if (gb >= 1) {
            return String.format("%.2f GB", gb)
        }
        val mb = bytes / (1024.0 * 1024.0)
        return String.format("%.2f MB", mb)
    }

    override fun onResume() {
        super.onResume()
        loadAppCount()
        loadDeviceInfo()
        loadNetworkInfo()
    }

    override fun onOptionsItemSelected(item: MenuItem): Boolean {
        return when (item.itemId) {
            android.R.id.home -> {
                finish()
                true
            }
            else -> super.onOptionsItemSelected(item)
        }
    }
}
