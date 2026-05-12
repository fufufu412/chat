package com.example.chat.ui.splash

import android.Manifest
import android.app.Dialog
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Bundle
import android.util.Log
import androidx.appcompat.app.AppCompatActivity
import androidx.core.app.ActivityCompat
import androidx.lifecycle.lifecycleScope
import com.example.chat.R
import com.example.chat.ui.role.RoleConfigActivity
import com.example.chat.ui.splash.initializer.AppInitializer
import com.example.chat.ui.splash.initializer.PermissionHandler
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import java.util.concurrent.atomic.AtomicBoolean
import javax.inject.Inject

/**
 * 启动页 Activity
 *
 * 负责应用启动时的初始化和权限请求
 * 初始化逻辑委托给 AppInitializer 处理
 */
@AndroidEntryPoint
class SplashActivity : AppCompatActivity() {

    @Inject
    lateinit var appInitializer: AppInitializer

    @Inject
    lateinit var permissionHandler: PermissionHandler

    // 用于确保只导航一次，防止重复导航
    private val hasNavigated = AtomicBoolean(false)

    // 权限对话框
    private var permissionDialog: Dialog? = null

    companion object {
        private const val TAG = "SplashActivity"
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_splash)

        // 记录开始时间，确保动画至少显示一段时间
        val startTime = System.currentTimeMillis()

        // 启动初始化任务
        lifecycleScope.launch {
            try {
                val result = appInitializer.initialize(
                    context = this@SplashActivity,
                    startTime = startTime,
                    onLocationPermissionRequest = {
                        requestLocationPermission()
                    }
                )

                if (!result.success) {
                    Log.w(TAG, "初始化部分失败: ${result.errors}")
                }

                // 所有任务完成，导航到下一页
                navigateIfNotYet()
            } catch (e: Exception) {
                Log.e(TAG, "初始化任务异常: ${e.message}")
                // 即使出错也要导航，避免卡死
                navigateIfNotYet()
            }
        }
    }

    /**
     * 请求定位权限
     */
    private fun requestLocationPermission() {
        ActivityCompat.requestPermissions(
            this,
            arrayOf(
                Manifest.permission.ACCESS_FINE_LOCATION,
                Manifest.permission.ACCESS_COARSE_LOCATION
            ),
            PermissionHandler.LOCATION_PERMISSION_REQUEST_CODE
        )
    }

    /**
     * 权限请求结果回调
     */
    override fun onRequestPermissionsResult(
        requestCode: Int,
        permissions: Array<out String>,
        grantResults: IntArray
    ) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        permissionHandler.handlePermissionResult(
            requestCode = requestCode,
            grantResults = grantResults,
            onLocationGranted = {
                // 权限授予成功，由 AppInitializer 内部处理定位
                Log.d(TAG, "Location permission granted")
            },
            onLocationDenied = {
                Log.w(TAG, "Location permission denied")
            }
        )
    }

    /**
     * 安全导航，确保只导航一次
     */
    private fun navigateIfNotYet() {
        if (hasNavigated.compareAndSet(false, true)) {
            navigateToRoleConfig()
        }
    }

    private fun navigateToRoleConfig() {
        dismissPermissionDialog()
        startActivity(Intent(this, RoleConfigActivity::class.java))
        finish()
        overridePendingTransition(android.R.anim.fade_in, android.R.anim.fade_out)
    }

    private fun dismissPermissionDialog() {
        permissionDialog?.dismiss()
        permissionDialog = null
    }

    override fun onDestroy() {
        super.onDestroy()
        dismissPermissionDialog()
        permissionHandler.cleanup()
    }
}
