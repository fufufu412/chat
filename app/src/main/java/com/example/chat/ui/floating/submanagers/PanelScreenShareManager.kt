package com.example.chat.ui.floating.submanagers

import android.content.Context
import android.graphics.Bitmap
import android.net.Uri
import android.util.Log
import android.view.View
import android.widget.ImageButton
import com.example.chat.R
import com.example.chat.ui.common.ToastTop
import com.example.chat.ui.floating.auth.ScreenCaptureAuthActivity
import com.example.chat.infra.service.capture.ScreenCaptureService
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

/**
 * AI 面板屏幕共享管理器
 *
 * 负责：
 * - 屏幕共享开关
 * - 截屏功能
 * - 屏幕共享 UI 状态
 */
class PanelScreenShareManager(
    private val context: Context,
    private val scope: kotlinx.coroutines.CoroutineScope,
    private val getFloatingView: () -> View?,
    private val setPendingImage: (String) -> Unit
) {
    companion object {
        private const val TAG = "PanelScreenShareManager"
    }

    private var isScreenSharing = false

    /**
     * 切换屏幕共享状态
     */
    fun toggleScreenShare() {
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
                isScreenSharing = true
                updateScreenShareUI()
                ToastTop.show(context, "屏幕共享已开启")
            } else {
                Log.w(TAG, "屏幕共享授权失败")
                ToastTop.show(context, "屏幕共享授权失败")
            }
        }
    }

    /**
     * 停止屏幕共享
     */
    private fun stopScreenShare() {
        Log.i(TAG, "停止屏幕共享")

        ScreenCaptureService.stop(context)
        isScreenSharing = false
        updateScreenShareUI()

        ToastTop.show(context, "屏幕共享已关闭")
    }

    /**
     * 截取屏幕
     */
    fun captureScreen() {
        if (!isScreenSharing) {
            ToastTop.show(context, "请先开启屏幕共享")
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
                    saveScreenshot(bitmap)
                } else {
                    Log.e(TAG, "截屏失败")
                    ToastTop.show(context, "截屏失败")
                }
            }
        }, 100)
    }

    /**
     * 保存截图
     */
    private fun saveScreenshot(bitmap: Bitmap) {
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
                    ToastTop.show(context, "截图已添加到预览")
                }
            } catch (e: Exception) {
                Log.e(TAG, "保存截图失败", e)
                withContext(Dispatchers.Main) {
                    ToastTop.show(context, "保存截图失败")
                }
            }
        }
    }

    /**
     * 更新屏幕共享 UI
     */
    fun updateScreenShareUI() {
        getFloatingView()?.let { view ->
            val btnScreenShare = view.findViewById<ImageButton>(R.id.btnScreenShare)
            val btnScreenshot = view.findViewById<ImageButton>(R.id.btnScreenshot)

            if (isScreenSharing) {
                btnScreenShare?.visibility = View.GONE
                btnScreenshot?.visibility = View.VISIBLE
            } else {
                btnScreenShare?.visibility = View.VISIBLE
                btnScreenshot?.visibility = View.GONE
            }
        }
    }

    /**
     * 是否正在共享
     */
    fun isSharing(): Boolean = isScreenSharing
}