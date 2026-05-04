package com.example.chat.ui.settings

import android.content.pm.PackageInfo
import android.os.Bundle
import android.view.MenuItem
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.recyclerview.widget.LinearLayoutManager
import com.example.chat.R
import com.example.chat.databinding.ActivityInstalledAppsBinding

class InstalledAppsActivity : AppCompatActivity() {

    private lateinit var binding: ActivityInstalledAppsBinding

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityInstalledAppsBinding.inflate(layoutInflater)
        setContentView(binding.root)

        setupToolbar()
        loadInstalledApps()
    }

    private fun setupToolbar() {
        setSupportActionBar(binding.toolbar)
        supportActionBar?.apply {
            setDisplayHomeAsUpEnabled(true)
            setDisplayShowHomeEnabled(true)
        }
    }

    private fun loadInstalledApps() {
        val packages = packageManager.getInstalledPackages(0)
            .filter { packageInfo ->
                // 过滤掉系统应用（FLAG_SYSTEM 或 FLAG_UPDATED_SYSTEM_APP）
                try {
                    val appInfo = packageInfo.applicationInfo ?: return@filter false
                    val isSystemApp = (appInfo.flags and android.content.pm.ApplicationInfo.FLAG_SYSTEM) != 0
                    !isSystemApp  // 只显示用户安装的应用
                } catch (e: Exception) {
                    false
                }
            }
            .sortedBy { packageInfo ->
                try {
                    packageInfo.applicationInfo?.loadLabel(packageManager)?.toString() ?: packageInfo.packageName
                } catch (e: Exception) {
                    packageInfo.packageName
                }
            }

        binding.recyclerApps.layoutManager = LinearLayoutManager(this)
        binding.recyclerApps.adapter = InstalledAppAdapter(packages) { packageInfo ->
            showAppDetailsDialog(packageInfo)
        }
    }

    private fun showAppDetailsDialog(packageInfo: PackageInfo) {
        val appName = try {
            packageInfo.applicationInfo?.loadLabel(packageManager)?.toString() ?: packageInfo.packageName
        } catch (e: Exception) {
            packageInfo.packageName
        }

        val isSystemApp = try {
            val appInfo = packageInfo.applicationInfo
            appInfo != null && (appInfo.flags and android.content.pm.ApplicationInfo.FLAG_SYSTEM) != 0
        } catch (e: Exception) {
            false
        }

        val permissions = try {
            packageManager.getPackageInfo(packageInfo.packageName, android.content.pm.PackageManager.GET_PERMISSIONS)
                .requestedPermissions?.joinToString("\n") ?: "无"
        } catch (e: Exception) {
            "无"
        }

        val message = """
            包名: ${packageInfo.packageName}
            版本: ${packageInfo.versionName} (${packageInfo.versionCode})
            类型: ${if (isSystemApp) "系统应用" else "用户应用"}

            申请的权限:
            $permissions
        """.trimIndent()

        AlertDialog.Builder(this, R.style.PixelDialog)
            .setTitle(appName)
            .setMessage(message)
            .setPositiveButton("确定", null)
            .show()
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
