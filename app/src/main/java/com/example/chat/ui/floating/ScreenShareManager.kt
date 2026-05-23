package com.example.chat.ui.floating

import android.content.Context
import android.graphics.Bitmap
import android.net.Uri
import android.util.Log
import android.view.View
import android.widget.Toast
import com.example.chat.ui.floating.auth.ScreenCaptureAuthActivity
import com.example.chat.infra.service.capture.ScreenCaptureService
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

/**
 * 屏幕共享管理器
 */
class ScreenShareManager(
    private val context: Context,
    private val onUpdateUI: () -> Unit,
    private val getFloatingView: () -> View?,
    private val setPendingImage: (String) -> Unit
) {
    companion object {
        private const val TAG = "ScreenShareManager"
    }

    /**
     * 切换屏幕共享状态
     * @param isScreenSharing 当前是否正在共享
     */
    fun toggleScreenShare(isScreenSharing: Boolean) {
        if (isScreenSharing) {
            stopScreenShare()
        } else {
            startScreenShare()
        }
    }

    /**
     * 开始屏幕共享
     */
    private fun startScreenShare() {
        Log.i(TAG, "开始屏幕共享")

        ScreenCaptureAuthActivity.startScreenCapture(context) { success ->
            if (success) {
                Log.i(TAG, "屏幕共享授权成功")
                onUpdateUI()

                ScreenCaptureService.setServiceStateCallback {
                    onUpdateUI()
                }

                Toast.makeText(context, "屏幕共享已开启", Toast.LENGTH_SHORT).show()
            } else {
                Log.w(TAG, "屏幕共享授权失败")
                Toast.makeText(context, "屏幕共享授权失败", Toast.LENGTH_SHORT).show()
            }
        }
    }

    /**
     * 停止屏幕共享
     */
    private fun stopScreenShare() {
        Log.i(TAG, "停止屏幕共享")

        ScreenCaptureService.stop(context)
        ScreenCaptureService.clearCallbacks()

        onUpdateUI()

        Toast.makeText(context, "屏幕共享已关闭", Toast.LENGTH_SHORT).show()
    }

    /**
     * 截取屏幕并添加到图片预览
     */
    fun captureScreen(isScreenSharing: Boolean, scope: kotlinx.coroutines.CoroutineScope) {
        if (!isScreenSharing) {
            Toast.makeText(context, "请先开启屏幕共享", Toast.LENGTH_SHORT).show()
            return
        }

        Log.i(TAG, "截取屏幕")

        val floatingView = getFloatingView()
        floatingView?.visibility = View.INVISIBLE

        floatingView?.postDelayed({
            ScreenCaptureService.captureScreen(context) { bitmap ->
                floatingView.visibility = View.VISIBLE

                if (bitmap != null) {
                    Log.i(TAG, "截屏成功")

                    scope.launch(Dispatchers.IO) {
                        try {
                            val tempFile = File(
                                context.cacheDir,
                                "screenshot_${System.currentTimeMillis()}.png"
                            )

                            val outputStream = java.io.FileOutputStream(tempFile)
                            bitmap.compress(Bitmap.CompressFormat.PNG, 90, outputStream)
                            outputStream.close()

                            val uri = Uri.fromFile(tempFile)

                            withContext(Dispatchers.Main) {
                                setPendingImage(uri.toString())
                                Toast.makeText(context, "截图已添加到预览", Toast.LENGTH_SHORT).show()
                            }
                        } catch (e: Exception) {
                            Log.e(TAG, "保存截图失败", e)
                            withContext(Dispatchers.Main) {
                                Toast.makeText(context, "保存截图失败", Toast.LENGTH_SHORT).show()
                            }
                        }
                    }
                } else {
                    Log.e(TAG, "截屏失败")
                    Toast.makeText(context, "截屏失败", Toast.LENGTH_SHORT).show()
                }
            }
        }, 100)
    }
}
