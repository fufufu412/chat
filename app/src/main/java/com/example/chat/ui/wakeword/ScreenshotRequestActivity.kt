package com.example.chat.ui.wakeword

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.media.projection.MediaProjectionManager
import android.os.Bundle
import android.util.Log

/**
 * 透明 Activity，用于请求截屏权限
 */
class ScreenshotRequestActivity : Activity() {

    companion object {
        private const val TAG = "ScreenshotRequestActivity"
        private const val REQUEST_MEDIA_PROJECTION = 1001

        private var pendingScreenshotCallback: ((Int, Intent) -> Unit)? = null

        fun start(context: Context, callback: (Int, Intent) -> Unit) {
            pendingScreenshotCallback = callback
            val intent = Intent(context, ScreenshotRequestActivity::class.java).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                addFlags(Intent.FLAG_ACTIVITY_EXCLUDE_FROM_RECENTS)
            }
            context.startActivity(intent)
        }
    }

    private var callbackInvoked = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        Log.i(TAG, "请求截屏权限")

        // 设置为透明背景，不影响其他窗口
        window?.setBackgroundDrawableResource(android.R.color.transparent)

        val mediaProjectionManager = getSystemService(MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
        val intent = mediaProjectionManager.createScreenCaptureIntent()
        startActivityForResult(intent, REQUEST_MEDIA_PROJECTION)
    }

    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)

        if (requestCode == REQUEST_MEDIA_PROJECTION) {
            Log.i(TAG, "截屏权限结果: resultCode=$resultCode")

            invokeCallback(resultCode, data ?: Intent())
            finish()
        }
    }

    override fun onDestroy() {
        super.onDestroy()
        // 确保回调被调用，防止悬浮窗无法恢复
        if (!callbackInvoked) {
            Log.w(TAG, "Activity 销毁但回调未执行，强制调用回调")
            invokeCallback(RESULT_CANCELED, Intent())
        }
    }

    private fun invokeCallback(resultCode: Int, data: Intent) {
        if (!callbackInvoked) {
            callbackInvoked = true
            pendingScreenshotCallback?.invoke(resultCode, data)
            pendingScreenshotCallback = null
        }
    }

    override fun finish() {
        super.finish()
        // 移除退出动画
        overridePendingTransition(0, 0)
    }
}
