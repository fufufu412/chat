package com.example.chat.ui.floating.auth

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.media.projection.MediaProjectionManager
import android.os.Bundle
import android.util.Log
import android.view.Window
import android.view.WindowManager
import androidx.appcompat.app.AppCompatActivity
import com.example.chat.infra.service.capture.ScreenCaptureService
import com.example.chat.R

/**
 * 透明 Activity，用于处理屏幕截取授权请求
 *
 * 设计要点：
 * - 透明主题，不影响用户体验
 * - 在请求授权时保持悬浮窗可见
 * - 授权成功后启动 ScreenCaptureService
 * - 避免 Activity 切换时杀死悬浮窗
 */
class ScreenCaptureAuthActivity : AppCompatActivity() {

    companion object {
        private const val TAG = "ScreenCaptureAuthActivity"
        private const val REQUEST_CODE_MEDIA_PROJECTION = 1001

        private const val EXTRA_MODE = "mode"
        private const val MODE_START_CAPTURE = "start_capture"
        private const val MODE_CAPTURE_SCREEN = "capture_screen"

        // 授权结果回调
        private var authResultCallback: ((Boolean) -> Unit)? = null
        private var captureCallback: ((android.graphics.Bitmap?) -> Unit)? = null

        /**
         * 启动屏幕共享授权
         * @param context 上下文
         * @param onResult 授权结果回调
         */
        fun startScreenCapture(context: Context, onResult: (Boolean) -> Unit) {
            authResultCallback = onResult
            val intent = Intent(context, ScreenCaptureAuthActivity::class.java).apply {
                putExtra(EXTRA_MODE, MODE_START_CAPTURE)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                addFlags(Intent.FLAG_ACTIVITY_EXCLUDE_FROM_RECENTS)
            }
            context.startActivity(intent)
        }

        /**
         * 请求截屏（如果已授权则直接截屏，否则先授权）
         * @param context 上下文
         * @param onCapture 截屏结果回调
         */
        fun requestCapture(context: Context, onCapture: (android.graphics.Bitmap?) -> Unit) {
            captureCallback = onCapture
            val intent = Intent(context, ScreenCaptureAuthActivity::class.java).apply {
                putExtra(EXTRA_MODE, MODE_CAPTURE_SCREEN)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                addFlags(Intent.FLAG_ACTIVITY_EXCLUDE_FROM_RECENTS)
            }
            context.startActivity(intent)
        }

        /**
         * 清除回调
         */
        fun clearCallbacks() {
            authResultCallback = null
            captureCallback = null
        }
    }

    private var callbackInvoked = false
    private var mediaProjectionManager: MediaProjectionManager? = null

    // 缓存授权结果，用于后续截屏
    private var cachedResultCode: Int? = null
    private var cachedResultData: Intent? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        Log.i(TAG, "onCreate: mode=${intent.getStringExtra(EXTRA_MODE)}")

        // 设置透明背景
        window?.setBackgroundDrawableResource(android.R.color.transparent)
        requestWindowFeature(Window.FEATURE_NO_TITLE)

        // 获取 MediaProjectionManager
        mediaProjectionManager = getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager

        val mode = intent.getStringExtra(EXTRA_MODE) ?: MODE_START_CAPTURE

        when (mode) {
            MODE_START_CAPTURE -> {
                // 请求屏幕共享授权
                requestMediaProjection()
            }
            MODE_CAPTURE_SCREEN -> {
                // 如果服务已运行，直接截屏；否则先请求授权
                if (ScreenCaptureService.isRunning()) {
                    Log.i(TAG, "服务已运行，直接截屏")
                    ScreenCaptureService.captureScreen(this) { bitmap ->
                        invokeCaptureCallback(bitmap)
                        finish()
                    }
                } else {
                    Log.i(TAG, "服务未运行，请求授权")
                    requestMediaProjection()
                }
            }
        }
    }

    /**
     * 请求 MediaProjection 授权
     */
    private fun requestMediaProjection() {
        Log.i(TAG, "请求 MediaProjection 授权")

        try {
            val intent = mediaProjectionManager?.createScreenCaptureIntent()
            if (intent != null) {
                startActivityForResult(intent, REQUEST_CODE_MEDIA_PROJECTION)
            } else {
                Log.e(TAG, "创建授权 Intent 失败")
                invokeAuthCallback(false)
                finish()
            }
        } catch (e: Exception) {
            Log.e(TAG, "请求授权失败", e)
            invokeAuthCallback(false)
            finish()
        }
    }

    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)

        Log.i(TAG, "onActivityResult: requestCode=$requestCode, resultCode=$resultCode")

        if (requestCode == REQUEST_CODE_MEDIA_PROJECTION) {
            if (resultCode == Activity.RESULT_OK && data != null) {
                Log.i(TAG, "授权成功")

                // 缓存授权结果
                cachedResultCode = resultCode
                cachedResultData = data

                // 启动屏幕截取服务
                ScreenCaptureService.start(this, resultCode, data)

                invokeAuthCallback(true)

                // 检查是否需要截屏
                val mode = intent.getStringExtra(EXTRA_MODE)
                if (mode == MODE_CAPTURE_SCREEN) {
                    // 等待服务启动后再截屏
                    ScreenCaptureService.setServiceStateCallback { running ->
                        if (running) {
                            ScreenCaptureService.captureScreen(this) { bitmap ->
                                invokeCaptureCallback(bitmap)
                                finish()
                            }
                        } else {
                            invokeCaptureCallback(null)
                            finish()
                        }
                    }
                } else {
                    finish()
                }
            } else {
                Log.w(TAG, "授权被拒绝")
                invokeAuthCallback(false)
                invokeCaptureCallback(null)
                finish()
            }
        }
    }

    override fun onDestroy() {
        super.onDestroy()
        Log.i(TAG, "onDestroy")

        // 确保回调被调用
        if (!callbackInvoked) {
            invokeAuthCallback(false)
            invokeCaptureCallback(null)
        }
    }

    override fun finish() {
        super.finish()
        // 无动画，避免视觉干扰
        overridePendingTransition(0, 0)
    }

    /**
     * 调用授权回调
     */
    private fun invokeAuthCallback(result: Boolean) {
        if (!callbackInvoked) {
            callbackInvoked = true
            authResultCallback?.invoke(result)
            authResultCallback = null
        }
    }

    /**
     * 调用截屏回调
     */
    private fun invokeCaptureCallback(bitmap: android.graphics.Bitmap?) {
        captureCallback?.invoke(bitmap)
        captureCallback = null
    }
}