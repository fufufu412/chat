package com.example.chat.ui.splash

import android.Manifest
import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.app.Dialog
import android.content.Intent
import android.graphics.SurfaceTexture
import android.media.MediaPlayer
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.view.Surface
import android.view.TextureView
import android.view.animation.AccelerateDecelerateInterpolator
import androidx.appcompat.app.AppCompatActivity
import androidx.core.app.ActivityCompat
import androidx.lifecycle.lifecycleScope
import com.example.chat.R
import com.example.chat.ui.role.RoleConfigActivity
import com.example.chat.ui.splash.initializer.AppInitializer
import com.example.chat.ui.splash.initializer.InitStateHub
import com.example.chat.ui.splash.initializer.PermissionHandler
import com.example.chat.ui.splash.initializer.TermuxInitializer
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

    @Inject
    lateinit var termuxInitializer: TermuxInitializer

    private val hasNavigated = AtomicBoolean(false)
    private var permissionDialog: Dialog? = null
    private var mediaPlayer: MediaPlayer? = null
    private val handler = Handler(Looper.getMainLooper())
    private var lastPosition = 0L
    private var isFadingOut = false
    private var alphaAnimator: ValueAnimator? = null
    private var splashTextureView: TextureView? = null

    companion object {
        private const val TAG = "SplashActivity"
        private const val FADE_OUT_MS = 500L
        private const val FADE_IN_MS = 300L
        private const val CHECK_INTERVAL_MS = 60L
        private const val LOOP_DETECT_THRESHOLD_MS = 500L
        private const val FADE_OUT_START_OFFSET_MS = 600L
    }

    private val positionChecker = object : Runnable {
        override fun run() {
            val mp = mediaPlayer ?: return
            val tv = splashTextureView ?: return
            try {
                if (!mp.isPlaying) { handler.postDelayed(this, CHECK_INTERVAL_MS); return }

                val pos = mp.currentPosition.toLong()
                val dur = mp.duration.toLong()
                if (dur <= 0) { handler.postDelayed(this, CHECK_INTERVAL_MS); return }

                // 接近结尾 → 淡出
                if (!isFadingOut && pos >= dur - FADE_OUT_START_OFFSET_MS) {
                    isFadingOut = true
                    animateAlpha(tv, tv.alpha, 0f, FADE_OUT_MS)
                }

                // 位置大幅回落 → 循环发生，淡入
                if (isFadingOut && lastPosition > dur / 2 && pos < LOOP_DETECT_THRESHOLD_MS) {
                    isFadingOut = false
                    animateAlpha(tv, tv.alpha, 1f, FADE_IN_MS)
                }

                lastPosition = pos
            } catch (_: Exception) {}
            handler.postDelayed(this, CHECK_INTERVAL_MS)
        }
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
                    },
                    activity = this@SplashActivity,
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

    override fun onRequestPermissionsResult(
        requestCode: Int,
        permissions: Array<out String>,
        grantResults: IntArray
    ) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        permissionHandler.handlePermissionResultAndContinue(
            context = this,
            requestCode = requestCode,
            grantResults = grantResults
        )
    }

    override fun onResume() {
        super.onResume()
        permissionHandler.checkSettingsResultAndContinue(this)
        // 用户从 Termux 切回：若之前因 Termux 未就绪被拉过 Termux UI，这里重探测并清标志，
        // 让首条 Termux 命令可以直接执行，不再触发"未就绪"错误。
        lifecycleScope.launch {
            try {
                termuxInitializer.resumeIfPending(this@SplashActivity)
            } catch (e: Exception) {
                Log.w(TAG, "Termux resume 重探测失败（忽略）: ${e.message}")
            }
        }
    }

    private fun navigateIfNotYet() {
        if (hasNavigated.compareAndSet(false, true)) {
            navigateToRoleConfig()
        }
    }

    private fun setupVideo() {
        val textureView = findViewById<TextureView>(R.id.splashVideo)
        splashTextureView = textureView
        textureView.alpha = 0f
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
        lastPosition = 0L
        isFadingOut = false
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
                    animateAlpha(textureView, 0f, 1f, FADE_IN_MS)
                    handler.post(positionChecker)
                }
                prepareAsync()
            }
        } catch (e: Exception) {
            Log.e(TAG, "视频播放失败: ${e.message}")
        }
    }

    private fun animateAlpha(view: TextureView, from: Float, to: Float, duration: Long) {
        alphaAnimator?.cancel()
        alphaAnimator = ValueAnimator.ofFloat(from, to).apply {
            this.duration = duration
            interpolator = AccelerateDecelerateInterpolator()
            addUpdateListener { view.alpha = it.animatedValue as Float }
            addListener(object : AnimatorListenerAdapter() {
                override fun onAnimationEnd(animation: Animator) {
                    alphaAnimator = null
                }
            })
            start()
        }
    }

    private fun releaseVideo() {
        handler.removeCallbacks(positionChecker)
        alphaAnimator?.cancel()
        alphaAnimator = null
        val player = mediaPlayer ?: return
        mediaPlayer = null
        isFadingOut = false
        lastPosition = 0L
        try {
            if (player.isPlaying) player.stop()
            player.reset()
            player.release()
        } catch (_: Exception) {}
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
        releaseVideo()
        permissionHandler.cancelCurrentSession()
        permissionHandler.cleanup()
    }
}
