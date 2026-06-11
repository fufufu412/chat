package com.example.chat.ui.splash

import android.Manifest
import android.app.Dialog
import android.content.Intent
import android.graphics.SurfaceTexture
import android.media.MediaPlayer
import android.net.Uri
import android.os.Bundle
import android.util.Log
import android.view.Surface
import android.view.TextureView
import android.widget.VideoView
import androidx.appcompat.app.AppCompatActivity
import androidx.core.app.ActivityCompat
import androidx.lifecycle.lifecycleScope
import com.example.chat.R
import com.example.chat.ui.role.RoleConfigActivity
import com.example.chat.ui.splash.initializer.AppInitializer
import com.example.chat.ui.splash.initializer.InitStateHub
import com.example.chat.ui.splash.initializer.PermissionHandler
import dagger.hilt.android.AndroidEntryPoint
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
    lateinit var initStateHub: InitStateHub

    @Inject
    lateinit var permissionHandler: PermissionHandler

    private val hasNavigated = AtomicBoolean(false)
    private var permissionDialog: Dialog? = null
    private var mediaPlayer: MediaPlayer? = null

    companion object {
        private const val TAG = "SplashActivity"
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        // 设置状态栏为透明背景 + 白色图标
        window.statusBarColor = android.graphics.Color.TRANSPARENT
        window.navigationBarColor = android.graphics.Color.TRANSPARENT

        setContentView(R.layout.activity_splash)
        setupVideo()

        // 确保状态栏图标为白色（深色状态栏）
        if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.R) {
            window.insetsController?.setSystemBarsAppearance(
                0,
                android.view.WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS
            )
        } else {
            @Suppress("DEPRECATION")
            val flags = window.decorView.systemUiVisibility
            window.decorView.systemUiVisibility = flags and android.view.View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR.inv()
        }

        // 检测 Activity 重建（热启动场景）
        val isActivityRecreated = savedInstanceState != null
        val activityHash = this.hashCode()

        // 检测启动模式
        val launchMode = if (initStateHub.isAppInitialized()) {
            InitStateHub.LaunchMode.HOT_START
        } else {
            InitStateHub.LaunchMode.COLD_START
        }
        initStateHub.setLaunchMode(launchMode)
        Log.i(TAG, "Launch mode: $launchMode, activityHash: $activityHash, isActivityRecreated: $isActivityRecreated")

        // 记录开始时间
        val startTime = System.currentTimeMillis()

        // 启动初始化任务
        lifecycleScope.launch {
            try {
                val result = appInitializer.initialize(
                    context = this@SplashActivity,
                    startTime = startTime,
                    activityHash = activityHash,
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
        // 处理结果并继续下一个权限请求
        permissionHandler.handlePermissionResultAndContinue(
            context = this,
            requestCode = requestCode,
            grantResults = grantResults
        )
    }

    /**
     * 从设置页返回时检查权限状态并继续
     */
    override fun onResume() {
        super.onResume()
        // 检查设置页权限结果并继续下一个权限请求
        permissionHandler.checkSettingsResultAndContinue(this)
    }

    /**
     * 安全导航，确保只导航一次
     */
    private fun navigateIfNotYet() {
        if (hasNavigated.compareAndSet(false, true)) {
            navigateToRoleConfig()
        }
    }

    private fun setupVideo() {
        val textureView = findViewById<TextureView>(R.id.splashVideo)
        textureView.surfaceTextureListener = object : TextureView.SurfaceTextureListener {
            override fun onSurfaceTextureAvailable(st: SurfaceTexture, width: Int, height: Int) {
                createAndPlayVideo(textureView, Surface(st))
            }

            override fun onSurfaceTextureSizeChanged(st: SurfaceTexture, width: Int, height: Int) {}

            override fun onSurfaceTextureDestroyed(st: SurfaceTexture): Boolean {
                releaseVideo()
                return true
            }

            override fun onSurfaceTextureUpdated(st: SurfaceTexture) {}
        }
    }

    private fun createAndPlayVideo(textureView: TextureView, surface: Surface) {
        releaseVideo()
        try {
            mediaPlayer = MediaPlayer().apply {
                val videoUri = Uri.parse("android.resource://${packageName}/${R.raw.loading}")
                setDataSource(this@SplashActivity, videoUri)
                setSurface(surface)
                isLooping = true
                setOnPreparedListener { mp ->
                    val videoWidth = mp.videoWidth.toFloat()
                    val videoHeight = mp.videoHeight.toFloat()
                    if (videoWidth > 0 && videoHeight > 0) {
                        val screenWidth = resources.displayMetrics.widthPixels
                        val targetWidth = (screenWidth * 0.5f).toInt()
                        val targetHeight = (targetWidth * videoHeight / videoWidth).toInt()
                        textureView.layoutParams = textureView.layoutParams.apply {
                            width = targetWidth
                            height = targetHeight
                        }
                    }
                    mp.start()
                }
                prepareAsync()
            }
        } catch (e: Exception) {
            Log.e(TAG, "视频播放失败: ${e.message}")
        }
    }

    private fun releaseVideo() {
        try {
            mediaPlayer?.let { mp ->
                if (mp.isPlaying) mp.stop()
                mp.reset()
                mp.release()
            }
        } catch (_: Exception) {}
        mediaPlayer = null
    }

    private fun navigateToRoleConfig() {
        dismissPermissionDialog()
        releaseVideo()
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

        // 取消当前权限请求会话，防止 Activity 销毁后 Deferred 永不完成
        permissionHandler.cancelCurrentSession()
        permissionHandler.cleanup()
    }
}